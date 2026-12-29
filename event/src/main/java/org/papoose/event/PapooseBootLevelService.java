// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.EventAdmin;
import org.papoose.core.Papoose;
import org.papoose.event.util.Util;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Starts and stops the Event Admin service of a Papoose framework.
 *
 * <p>The framework properties that this class reads have the names of the constants in this class.
 */
public class PapooseBootLevelService {
    private static final String CLASS_NAME = PapooseBootLevelService.class.getName();

    /**
     * If the value of this framework property is {@code true}, the service is a {@link
     * SecureEventAdminServiceFactory}. The default is {@code false}.
     */
    public static final String EVENT_ADMIN_SERVICE_USE_SECURE = CLASS_NAME + ".useSecure";

    /**
     * If this framework property has a value, the service uses the executor service of the
     * framework. The service then ignores the pool size, keep alive and time unit properties. The
     * value itself has no effect.
     */
    public static final String EVENT_ADMIN_SERVICE_USE_PAPOOSE_THREAD_POOL =
            CLASS_NAME + ".usePapooseThreadPool";

    /**
     * The framework property for the core size of the thread pool that calls event handlers. The
     * default is 1.
     */
    public static final String EVENT_ADMIN_SERVICE_CORE_POOL_SIZE = CLASS_NAME + ".corePoolSize";

    /**
     * The framework property for the maximum size of the thread pool that calls event handlers. The
     * default is 5.
     */
    public static final String EVENT_ADMIN_SERVICE_MAX_POOL_SIZE = CLASS_NAME + ".maximumPoolSize";

    /**
     * The framework property for the keep alive time of idle threads in the thread pool that calls
     * event handlers. The default is 1.
     */
    public static final String EVENT_ADMIN_SERVICE_KEEP_ALIVE_TIME = CLASS_NAME + ".keepAliveTime";

    /**
     * The framework property for the unit of the keep alive time. The value is the name of a {@link
     * TimeUnit} constant. The default is {@code SECONDS}.
     */
    public static final String EVENT_ADMIN_SERVICE_TIME_UNIT = CLASS_NAME + ".timeUnit";

    /**
     * The framework property for the core size of the thread pool that runs the handler timeouts.
     * The default is 1.
     */
    public static final String EVENT_ADMIN_SERVICE_SCHEDULE_CORE_POOL_SIZE =
            CLASS_NAME + ".scheduleCorePoolSize";

    private static final Logger LOGGER = Logger.getLogger(CLASS_NAME);

    /** The value is {@code true} while a start or a stop runs. */
    private final AtomicBoolean changing = new AtomicBoolean();

    private volatile EventAdminServiceFactory eventAdminService;
    private volatile ServiceRegistration registration;

    /**
     * The pool that calls the event handlers, or {@code null} if it is the pool of the framework.
     */
    private volatile ThreadPoolExecutor ownExecutor;

    private volatile ScheduledThreadPoolExecutor scheduledExecutor;

    /**
     * Creates the Event Admin service and registers it in the system bundle context. If the service
     * is already started, this method logs a warning and does nothing.
     *
     * <p>If a different start or stop runs, this method logs a warning and does nothing.
     *
     * @param papoose the framework that supplies the properties and the system bundle context
     * @throws IllegalArgumentException if {@code papoose} is {@code null}
     */
    public void start(Papoose papoose) {
        if (papoose == null) {
            throw new IllegalArgumentException("Papoose instance is null");
        }

        if (!changing.compareAndSet(false, true)) {
            LOGGER.log(Level.WARNING, "Event Admin service is starting or stopping");
            return;
        }

        try {
            doStart(papoose);
        } finally {
            changing.set(false);
        }
    }

    private void doStart(Papoose papoose) {
        if (eventAdminService != null) {
            LOGGER.log(Level.WARNING, "Event Admin service already started");
            return;
        }

        ExecutorService executor;

        if (papoose.getProperty(EVENT_ADMIN_SERVICE_USE_PAPOOSE_THREAD_POOL) != null) {
            LOGGER.finest("Using Papoose's thread pool");

            executor = papoose.getExecutorService();
        } else {
            int corePoolSize =
                    Util.parseInt(papoose.getProperty(EVENT_ADMIN_SERVICE_CORE_POOL_SIZE), 1);
            int maximumPoolSize =
                    Util.parseInt(papoose.getProperty(EVENT_ADMIN_SERVICE_MAX_POOL_SIZE), 5);
            int keepAliveTime =
                    Util.parseInt(papoose.getProperty(EVENT_ADMIN_SERVICE_KEEP_ALIVE_TIME), 1);
            TimeUnit unit =
                    Util.parseTimeUnit(
                            papoose.getProperty(EVENT_ADMIN_SERVICE_TIME_UNIT), TimeUnit.SECONDS);

            if (LOGGER.isLoggable(Level.FINEST)) {
                LOGGER.finest("Creating own thread pool");
                LOGGER.finest("corePoolSize: " + corePoolSize);
                LOGGER.finest("maximumPoolSize: " + maximumPoolSize);
                LOGGER.finest("keepAliveTime: " + keepAliveTime);
                LOGGER.finest("unit: " + unit);
            }

            ownExecutor =
                    new ThreadPoolExecutor(
                            corePoolSize,
                            maximumPoolSize,
                            keepAliveTime,
                            unit,
                            new LinkedBlockingQueue<>());
            executor = ownExecutor;
        }

        int scheduleCorePoolSize =
                Util.parseInt(papoose.getProperty(EVENT_ADMIN_SERVICE_SCHEDULE_CORE_POOL_SIZE), 1);

        if (LOGGER.isLoggable(Level.FINEST)) {
            LOGGER.finest("scheduleCorePoolSize: " + scheduleCorePoolSize);
        }

        scheduledExecutor = new ScheduledThreadPoolExecutor(scheduleCorePoolSize);

        // A cancelled timeout that stays in the queue keeps a thread alive until its delay ends.
        scheduledExecutor.setRemoveOnCancelPolicy(true);

        BundleContext bundleContext = papoose.getSystemBundleContext();

        if (Util.parseBoolean(papoose.getProperty(EVENT_ADMIN_SERVICE_USE_SECURE), false)) {
            eventAdminService =
                    new SecureEventAdminServiceFactory(bundleContext, executor, scheduledExecutor);
        } else {
            eventAdminService =
                    new EventAdminServiceFactory(bundleContext, executor, scheduledExecutor);
        }

        eventAdminService.start();

        registration =
                bundleContext.registerService(EventAdmin.class.getName(), eventAdminService, null);
    }

    /**
     * Unregisters and stops the Event Admin service. If the service is already stopped, this method
     * logs a warning and does nothing.
     *
     * <p>The service still delivers the events that it accepted before the stop. The threads that
     * the service created end when they are idle. This method does not wait for them.
     *
     * <p>If a different start or stop runs, this method logs a warning and does nothing.
     *
     * <p>If a step of the stop throws an exception, this method still does the other steps. It then
     * throws the first exception. The later exceptions are suppressed exceptions of the first one.
     * The caller can then start the service again.
     *
     * @throws IllegalStateException if other code unregistered the service before the stop
     */
    public void stop() {
        if (!changing.compareAndSet(false, true)) {
            LOGGER.log(Level.WARNING, "Event Admin service is starting or stopping");
            return;
        }

        try {
            doStop();
        } finally {
            changing.set(false);
        }
    }

    private void doStop() {
        EventAdminServiceFactory service = eventAdminService;
        if (service == null) {
            LOGGER.log(Level.WARNING, "Event Admin service already stopped");
            return;
        }

        ServiceRegistration serviceRegistration = registration;
        ThreadPoolExecutor executor = ownExecutor;
        ScheduledThreadPoolExecutor timeoutExecutor = scheduledExecutor;

        Throwable failure = runStep(() -> serviceRegistration.unregister(), null);
        failure = runStep(() -> service.stop(), failure);

        registration = null;
        ownExecutor = null;
        scheduledExecutor = null;
        eventAdminService = null;

        if (executor != null) {
            endIdleThreads(executor);
        }

        endIdleThreads(timeoutExecutor);

        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    /**
     * Runs a step and catches its exception.
     *
     * @param step the step
     * @param failure the first exception of the earlier steps, or {@code null}
     * @return the first exception of all steps until now, or {@code null}. A later exception is a
     *     suppressed exception of the first one.
     */
    private static Throwable runStep(Runnable step, Throwable failure) {
        try {
            step.run();
        } catch (RuntimeException | Error e) {
            if (failure == null) {
                return e;
            }

            // A Throwable cannot suppress itself.
            if (e != failure) {
                failure.addSuppressed(e);
            }
        }

        return failure;
    }

    /**
     * Lets each thread of a pool end after it is idle for one second. The pool still accepts tasks:
     * another thread can post an event during the stop, and a handler can have events in its queue.
     */
    private static void endIdleThreads(ThreadPoolExecutor executor) {
        executor.setKeepAliveTime(1, TimeUnit.SECONDS);
        executor.allowCoreThreadTimeOut(true);
    }
}
