// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Filter;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceFactory;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.osgi.service.event.TopicPermission;
import org.osgi.service.log.LogService;
import org.osgi.util.tracker.ServiceTracker;
import org.papoose.event.util.LogServiceTracker;
import org.papoose.event.util.SerialExecutor;

import java.security.AccessController;
import java.security.PrivilegedAction;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A service factory that gives each bundle an OSGi {@link EventAdmin} service.
 *
 * <p>The factory tracks {@link EventHandler} services. It delivers each event to each handler that
 * has a topic and a filter that match the event.
 *
 * <p>The factory puts a handler on a blacklist if the handler does not return within the timeout.
 * That handler gets no more events. The factory discards the events that wait for the handler. A
 * change of the service properties does not remove the handler from the blacklist. The handler can
 * get events again after a new registration of the service, or after a stop and a new start of the
 * factory.
 *
 * <p>After {@link #start()}, the factory also posts each framework, bundle and service event as an
 * Event Admin event.
 *
 * <p>The factory writes its log entries to each {@link LogService} on a separate thread. That
 * thread ends when it is idle. If one of these actions causes a log entry, the factory does not
 * write that entry to a log service:
 *
 * <ul>
 *   <li>The delivery of a log event. The topic of a log event starts with {@code
 *       org/osgi/service/log/LogEntry/}.
 *   <li>An action of a handler on the thread that delivers a log event to it.
 *   <li>An action of a log service on the thread that writes a log entry to it.
 *   <li>The delivery of an event that such an action posts or sends.
 * </ul>
 *
 * <p>The factory does not find the cause of an action on a different thread. An endless loop can
 * occur if each log entry causes such an action, and that action causes a new log entry. For
 * example, a log listener can post an event to a handler that fails. An endless loop can also occur
 * if a log service gets the records of {@code java.util.logging}.
 *
 * <p>While a log service blocks, the other log services get no entries. If {@value
 * #MAX_LOG_ENTRIES} entries wait, the factory discards each new entry.
 */
public class EventAdminServiceFactory implements ServiceFactory {
    private static final String CLASS_NAME = EventAdminServiceFactory.class.getName();
    private static final Logger LOGGER = Logger.getLogger(CLASS_NAME);

    /** The maximum number of log entries that wait for the log services. */
    static final int MAX_LOG_ENTRIES = 1000;

    private static final String LOG_EVENT_PREFIX = "org/osgi/service/log/LogEntry/";

    /** True while the current thread does work that a log entry caused, in any factory. */
    private static final ThreadLocal<Boolean> CAUSED_BY_LOG = ThreadLocal.withInitial(() -> false);

    private static final Filter DEFAULT_FILTER =
            new Filter() {
                public boolean match(ServiceReference serviceReference) {
                    return true;
                }

                @SuppressWarnings("rawtypes")
                public boolean match(Dictionary dictionary) {
                    return true;
                }

                @SuppressWarnings("rawtypes")
                public boolean matchCase(Dictionary dictionary) {
                    return true;
                }
            };
    private final FrameworkEventMapper frameworkEventMapper = new FrameworkEventMapper(this);
    private final BundleEventMapper bundleEventMapper = new BundleEventMapper(this);
    private final ServiceEventMapper serviceEventMapper = new ServiceEventMapper(this);
    private final Listeners listeners = new Listeners();
    private final Semaphore semaphore = new Semaphore(1);
    private final BundleContext context;
    private final HandlerTracker tracker;
    private final ExecutorService executor;
    private final ScheduledExecutorService scheduledExecutor;
    private final LogServiceTracker loggers;
    private final ThreadPoolExecutor logExecutor = createLogExecutor();

    private volatile int timeout = 60;
    private volatile TimeUnit timeUnit = TimeUnit.SECONDS;

    /**
     * Creates a factory. Call {@link #start()} before the factory delivers events.
     *
     * @param context the bundle context that tracks handlers and registers listeners
     * @param executor the executor that calls the event handlers
     * @param scheduledExecutor the executor that runs the handler timeouts
     * @throws IllegalArgumentException if an argument is {@code null}
     */
    public EventAdminServiceFactory(
            BundleContext context,
            ExecutorService executor,
            ScheduledExecutorService scheduledExecutor) {
        if (context == null) {
            throw new IllegalArgumentException("Bundle context is null");
        }
        if (executor == null) {
            throw new IllegalArgumentException("Executor service is null");
        }
        if (scheduledExecutor == null) {
            throw new IllegalArgumentException("Scheduled executor service is null");
        }

        this.context = context;
        this.tracker = new HandlerTracker();
        this.executor = executor;
        this.scheduledExecutor = scheduledExecutor;
        this.loggers = new LogServiceTracker(context);
    }

    /**
     * Returns the time that a handler can use for one event, in units of {@link #getTimeUnit()}.
     * The default is 60.
     *
     * @return the handler timeout
     */
    public int getTimeout() {
        return timeout;
    }

    /**
     * Sets the time that a handler can use for one event. A value less than 1 has no effect.
     *
     * @param timeout the timeout, in units of {@link #getTimeUnit()}
     */
    public void setTimeout(int timeout) {
        if (timeout < 1) {
            return;
        }
        this.timeout = timeout;
    }

    /**
     * Returns the unit of the handler timeout. The default is {@link TimeUnit#SECONDS}.
     *
     * @return the unit of the handler timeout
     */
    public TimeUnit getTimeUnit() {
        return timeUnit;
    }

    /**
     * Sets the unit of the handler timeout. A {@code null} value has no effect.
     *
     * @param timeUnit the unit of the handler timeout
     */
    public void setTimeUnit(TimeUnit timeUnit) {
        if (timeUnit == null) {
            return;
        }
        this.timeUnit = timeUnit;
    }

    /**
     * Starts to track event handlers and log services. Adds the listeners that post framework,
     * bundle and service events.
     */
    public void start() {
        // The handler tracker can write log entries while it opens.
        loggers.open();
        tracker.open();

        context.addFrameworkListener(frameworkEventMapper);
        context.addBundleListener(bundleEventMapper);
        context.addServiceListener(serviceEventMapper);
    }

    /**
     * Removes the framework, bundle and service listeners. Closes the trackers of event handlers
     * and log services.
     *
     * <p>If a step of the stop throws an exception, this method still does the other steps. It then
     * throws the first exception. The later exceptions are suppressed exceptions of the first one.
     * The release of each event handler is a step. After the stop, the factory delivers no new
     * events to the event handlers.
     *
     * <p>The last statement does not apply to a handler that a different thread adds during the
     * stop. That handler can get events for a short time after the stop. If the framework also
     * keeps the service listener of the handler tracker, that handler can stay active.
     *
     * <p>The stop discards the log entries that wait. A log service can still get the entry that
     * the log thread writes during the stop. If a log service blocks during the stop and a new
     * start, the later log services can get that old entry after the new start. A new start can
     * also write an entry that a different thread adds during the stop.
     */
    public void stop() {
        Throwable failure =
                StopSteps.run(() -> context.removeServiceListener(serviceEventMapper), null);
        failure = StopSteps.run(() -> context.removeBundleListener(bundleEventMapper), failure);
        failure =
                StopSteps.run(() -> context.removeFrameworkListener(frameworkEventMapper), failure);

        failure = tracker.close(failure);
        failure = StopSteps.run(() -> loggers.close(), failure);
        logExecutor.getQueue().clear();

        StopSteps.throwFailure(failure);
    }

    @Override
    public Object getService(Bundle bundle, ServiceRegistration registration) {
        return new EventAdmin() {
            public void postEvent(Event event) {
                EventAdminServiceFactory.this.postEvent(event);
            }

            public void sendEvent(Event event) {
                EventAdminServiceFactory.this.sendEvent(event);
            }
        };
    }

    @Override
    public void ungetService(Bundle bundle, ServiceRegistration registration, Object service) {}

    /**
     * Posts an event to each handler. If the executor rejects a delivery, the other handlers still
     * get the event. This method then throws the first exception. The later exceptions are
     * suppressed exceptions of the first one.
     *
     * @param event the event
     */
    void postEvent(final Event event) {
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(new TopicPermission(event.getTopic(), TopicPermission.PUBLISH));
        }

        semaphore.acquireUninterruptibly();
        try {
            Set<EventListener> set = collectListeners(event);
            Throwable failure = null;
            for (final EventListener listener : set) {
                TimeoutRunnable delivery = new TimeoutRunnable(listener, event);
                failure = StopSteps.run(() -> listener.executor.execute(delivery), failure);
            }

            StopSteps.throwFailure(failure);
        } finally {
            semaphore.release();
        }
    }

    /**
     * Sends an event to each handler and waits for the end of each delivery.
     *
     * <p>If the executor rejects a delivery, the other handlers still get the event. This method
     * then throws the first exception and does not wait for the deliveries. The later exceptions
     * are suppressed exceptions of the first one.
     *
     * @param event the event
     */
    void sendEvent(final Event event) {
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(new TopicPermission(event.getTopic(), TopicPermission.PUBLISH));
        }

        Throwable failure = null;
        try {
            semaphore.acquire();

            Set<EventListener> set;
            CountDownLatch latch;
            try {
                set = collectListeners(event);
                latch = new CountDownLatch(set.size());
                if (!set.isEmpty()) {
                    for (final EventListener listener : set) {
                        TimeoutRunnable delivery = new TimeoutRunnable(latch, listener, event);
                        failure = StopSteps.run(() -> execute(delivery), failure);
                    }
                }
            } finally {
                semaphore.release();
            }

            if (!set.isEmpty() && failure == null) {
                latch.await();
            }
        } catch (InterruptedException ie) {
            LOGGER.log(Level.WARNING, "Wait interrupted", ie);
            Thread.currentThread().interrupt();
        }

        StopSteps.throwFailure(failure);
    }

    /**
     * Gives a delivery of a sent event to the executor. If the handler is on the blacklist, this
     * method discards the delivery.
     */
    private void execute(TimeoutRunnable delivery) {
        TrackedHandler tracked = delivery.listener.tracked;
        if (!tracked.addWaiting(delivery)) {
            delivery.countDown();

            return;
        }

        try {
            executor.execute(delivery);
        } catch (RuntimeException | Error e) {
            tracked.removeWaiting(delivery);

            throw e;
        }
    }

    private static ThreadPoolExecutor createLogExecutor() {
        ThreadPoolExecutor logExecutor =
                new ThreadPoolExecutor(
                        1,
                        1,
                        1,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(MAX_LOG_ENTRIES),
                        EventAdminServiceFactory::createLogThread,
                        (task, pool) -> LOGGER.warning("Too many log entries, entry discarded"));
        logExecutor.allowCoreThreadTimeOut(true);

        return logExecutor;
    }

    /**
     * Creates the thread for log entries. A new thread inherits the access control context of the
     * code that creates it. This method removes the callers from that context.
     */
    private static Thread createLogThread(Runnable task) {
        PrivilegedAction<Thread> creation =
                () -> {
                    Thread thread = new Thread(task, "Event Admin log");
                    thread.setDaemon(true);

                    return thread;
                };

        return AccessController.doPrivileged(creation);
    }

    /**
     * Writes a warning to the log services on the thread for log entries. If a log entry caused the
     * work of the current thread, or if there is no log service, this method does nothing.
     *
     * <p>A log service can wait for the delivery of an event. The threads that deliver events and
     * the threads that run timeouts must not call a log service.
     *
     * @param reference the reference of the handler service that the entry is about
     * @param message the message
     * @param exception the exception, or {@code null}
     */
    private void writeLogEntry(ServiceReference reference, String message, Throwable exception) {
        if (CAUSED_BY_LOG.get() || loggers.size() == 0) {
            return;
        }

        Runnable entry = () -> loggers.log(reference, LogService.LOG_WARNING, message, exception);
        try {
            logExecutor.execute(() -> runWithCause(true, entry));
        } catch (RuntimeException | Error e) {
            // The JVM or the security manager can refuse a new thread.
            LOGGER.log(Level.WARNING, "Unable to write to the log services", e);
        }
    }

    /**
     * Runs a task on the current thread with a given value of {@link #CAUSED_BY_LOG}.
     *
     * @param log true if a log entry caused the task
     * @param task the task
     */
    private void runWithCause(boolean log, Runnable task) {
        boolean previous = CAUSED_BY_LOG.get();
        CAUSED_BY_LOG.set(log);
        try {
            task.run();
        } finally {
            CAUSED_BY_LOG.set(previous);
        }
    }

    /**
     * Reads the event topics of a handler service.
     *
     * @param reference the reference of the handler service
     * @return the topics, or {@code null} if the service has no correct topic property
     */
    private static String[] readTopics(ServiceReference reference) {
        Object test = reference.getProperty(EventConstants.EVENT_TOPIC);
        if (test == null) {
            LOGGER.finest("Reference does not contain event topic, ignoring");

            return null;
        }

        if (test instanceof String) {
            return new String[] {(String) test};
        } else if (test instanceof String[]) {
            return (String[]) test;
        } else {
            LOGGER.finest(
                    "Reference contains event topic that is not a String or String[], ignoring");

            return null;
        }
    }

    /**
     * Creates a listener for a handler service. If the topics or the filter are incorrect, or the
     * handler has no permission for a topic, this method creates no listener.
     *
     * @param tracked the tracked handler of the service
     * @param service the handler service
     * @param topics the topics of the handler
     * @return the new listener, or {@code null}
     */
    private EventListener createListener(
            TrackedHandler tracked, EventHandler service, String[] topics) {
        ServiceReference reference = tracked.reference;
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            for (String topic : topics) {
                if (!service.getClass()
                        .getProtectionDomain()
                        .implies(new TopicPermission(topic, TopicPermission.SUBSCRIBE))) {
                    LOGGER.finest(
                            "Service does not have permission to subscribe for topic "
                                    + topic
                                    + ", ignoring");

                    return null;
                }
            }
        }

        String[][] paths = new String[topics.length][];

        for (int i = 0; i < topics.length; i++) {
            paths[i] = topics[i].split("/");

            for (int j = 0; j < paths[i].length - 1; j++) {
                if ("*".equals(paths[i][j])) {
                    String message =
                            "Service has an ill formatted topic " + topics[i] + ", ignoring";
                    writeLogEntry(reference, message, null);
                    LOGGER.finest(message);

                    return null;
                }
                paths[i][j] = paths[i][j].intern();
            }
            paths[i][paths[i].length - 1] = paths[i][paths[i].length - 1].intern();
        }

        String filter = (String) reference.getProperty(EventConstants.EVENT_FILTER);
        try {
            return new EventListener(paths, tracked, service, filter);
        } catch (InvalidSyntaxException e) {
            String message = "Service had an invalid filter " + filter + ", ignoring";
            writeLogEntry(reference, message, e);
            LOGGER.finest(message);
            return null;
        }
    }

    private void add(EventListener listener) {
        for (String[] tokens : listener.paths) {
            Listeners lPtr = listeners;

            for (int i = 0; i < tokens.length - 1; i++) {
                lPtr = lPtr.children.computeIfAbsent(tokens[i], key -> new Listeners());
            }

            String token = tokens[tokens.length - 1];
            if ("*".equals(token)) {
                lPtr.wildcards.add(listener);
            } else {
                Listeners child = lPtr.children.computeIfAbsent(token, key -> new Listeners());

                child.handlers.add(listener);
            }
        }
    }

    private void removeFromListeners(EventListener listener) {
        for (String[] tokens : listener.paths) {
            Listeners lPtr = listeners;

            for (int i = 0; i < tokens.length - 1; i++) {
                lPtr = lPtr.children.get(tokens[i]);
                if (lPtr == null) {
                    return;
                }
            }

            String token = tokens[tokens.length - 1];
            if ("*".equals(token)) {
                lPtr.wildcards.remove(listener);
            } else {
                Listeners child = lPtr.children.get(token);
                if (child != null) {
                    child.handlers.remove(listener);
                }
            }
        }
    }

    private Set<EventListener> collectListeners(Event event) {
        Listeners lPtr = listeners;
        Set<EventListener> set = new HashSet<>();

        String[] tokens = event.getTopic().split("/");
        for (int i = 0; i < tokens.length - 1; i++) {
            addListeners(set, lPtr.wildcards, event);

            lPtr = lPtr.children.get(tokens[i]);
            if (lPtr == null) {
                break;
            }
        }

        if (lPtr != null) {
            addListeners(set, lPtr.wildcards, event);

            lPtr = lPtr.children.get(tokens[tokens.length - 1]);
            if (lPtr != null) {
                addListeners(set, lPtr.wildcards, event);
                addListeners(set, lPtr.handlers, event);
            }
        }

        return set;
    }

    /**
     * Check to make sure that the listener has permission to subscribe to the topic of the event.
     * The default implementation always returns <code>true</code>.
     *
     * <p>This method is overridden by {@link SecureEventAdminServiceFactory}.
     *
     * @param listener the listener whose permission is to be checked
     * @param event the event that is to be protected
     * @return <code>true</code> if the listener has permission to access the event, <code>false
     *     </code> otherwise.
     */
    protected boolean permissionCheck(EventListener listener, Event event) {
        return true;
    }

    private void addListeners(Set<EventListener> to, Set<EventListener> from, Event event) {
        if (from != null) {
            for (EventListener eventListener : from) {
                if (permissionCheck(eventListener, event) && event.matches(eventListener.filter)) {
                    to.add(eventListener);
                }
            }
        }
    }

    private class TimeoutRunnable implements Runnable {
        private final CountDownLatch latch;
        private final EventListener listener;
        private final Event event;

        /** True if the event is a log event, or if a log entry caused the event. */
        private final boolean fromLog;

        /**
         * True after the delivery ends or the timeout occurs. The first of the two sets the value.
         */
        private final AtomicBoolean ended = new AtomicBoolean();

        TimeoutRunnable(EventListener listener, Event event) {
            this(null, listener, event);
        }

        TimeoutRunnable(CountDownLatch latch, EventListener listener, Event event) {
            assert listener != null;
            assert event != null;

            this.latch = latch;
            this.listener = listener;
            this.event = event;
            this.fromLog = event.getTopic().startsWith(LOG_EVENT_PREFIX) || CAUSED_BY_LOG.get();
        }

        public void run() {
            runWithCause(fromLog, this::deliver);
        }

        private void deliver() {
            if (!listener.tracked.removeWaiting(this)) {
                return;
            }

            ScheduledFuture<?> future = null;
            boolean timedOut = false;
            try {
                try {
                    // The timeout can occur even if schedule() throws an exception.
                    future =
                            scheduledExecutor.schedule(
                                    () -> runWithCause(fromLog, this::removeSlowListener),
                                    timeout,
                                    timeUnit);

                    listener.handleEvent(event);
                } finally {
                    timedOut = !ended.compareAndSet(false, true);
                }
            } catch (RejectedExecutionException ree) {
                String message = "Unable to schedule timeout for listener call, call skipped";
                writeLogEntry(listener.reference, message, ree);
                LOGGER.log(Level.WARNING, message, ree);
            } catch (Throwable t) {
                writeLogEntry(listener.reference, "Listener threw exception", t);
                LOGGER.log(Level.WARNING, "Listener threw exception", t);
            } finally {
                if (future != null) {
                    future.cancel(false);
                }
                if (!timedOut) {
                    countDown();
                }
            }
        }

        private void countDown() {
            if (latch != null) {
                latch.countDown();
            }
        }

        /**
         * Puts the handler on the blacklist, ends the wait of the sender, writes the log entries,
         * and then releases the handler service. If the delivery ended before the timeout, this
         * method does nothing.
         *
         * <p>The log entry can cause a log event. The handler must not get that event.
         */
        private void removeSlowListener() {
            if (!ended.compareAndSet(false, true)) {
                return;
            }

            listener.tracked.blacklist();
            countDown();

            writeLogEntry(listener.reference, "Listener timeout, will be blacklisted", null);
            LOGGER.warning("Listener timeout, " + listener.reference + " will be blacklisted");

            listener.tracked.release();
        }

        @Override
        public String toString() {
            return getClass().getName() + " [listener=" + listener + " event=" + event + "]";
        }
    }

    /**
     * Tracks the event handler services. The tracked object of a service is a {@link
     * TrackedHandler}.
     */
    private class HandlerTracker extends ServiceTracker {
        private final Set<TrackedHandler> handlers = ConcurrentHashMap.newKeySet();

        /** The handlers to release after the close that runs on this thread, or no value. */
        private final ThreadLocal<List<TrackedHandler>> closing = new ThreadLocal<>();

        HandlerTracker() {
            super(EventAdminServiceFactory.this.context, EventHandler.class.getName(), null);
        }

        @Override
        public Object addingService(ServiceReference reference) {
            String[] topics = readTopics(reference);
            if (topics == null) {
                return null;
            }

            TrackedHandler handler = new TrackedHandler(reference);
            handlers.add(handler);

            boolean accepted;
            try {
                accepted = handler.attach(topics, 0);
            } catch (RuntimeException | Error e) {
                StopSteps.run(() -> release(handler), e);

                throw e;
            }

            if (!accepted) {
                releaseRejected(handler);

                return null;
            }

            return handler;
        }

        /**
         * Releases a handler that the factory does not accept. If the release throws an exception,
         * this method logs the exception.
         */
        private void releaseRejected(TrackedHandler handler) {
            try {
                release(handler);
            } catch (RuntimeException | Error e) {
                String message = "Unable to release a handler that is not accepted";
                writeLogEntry(handler.reference, message, e);
                LOGGER.log(Level.WARNING, message, e);
            }
        }

        @Override
        public void modifiedService(ServiceReference reference, Object service) {
            ((TrackedHandler) service).modify();
        }

        @Override
        public void removedService(ServiceReference reference, Object service) {
            TrackedHandler handler = (TrackedHandler) service;
            List<TrackedHandler> closed = closing.get();

            if (closed == null) {
                release(handler);
            } else {
                closed.add(handler);
            }
        }

        /**
         * Closes this tracker and releases each handler, even if a step throws an exception. If the
         * framework keeps the service listener, this method does not release a handler that a
         * different thread adds during the close.
         *
         * @param failure the first exception of the earlier steps, or {@code null}
         * @return the first exception of all steps until now, or {@code null}
         */
        Throwable close(Throwable failure) {
            // If the framework keeps the service listener, close() can end before it removes the
            // handlers.
            List<TrackedHandler> closed = new ArrayList<>(handlers);

            closing.set(closed);
            Throwable first = StopSteps.run(() -> close(), failure);
            closing.remove();

            for (TrackedHandler handler : closed) {
                first = StopSteps.run(() -> release(handler), first);
            }

            return first;
        }

        private void release(TrackedHandler handler) {
            try {
                handler.release();
            } finally {
                handlers.remove(handler);
            }
        }
    }

    /**
     * An event handler service and its current listener. The methods of this object change {@code
     * listeners} only while the thread holds the monitor of this object. The methods do not hold
     * the monitor while they call the framework.
     */
    private class TrackedHandler {
        private final ServiceReference reference;

        /** The current listener, or {@code null}. */
        private EventListener current;

        /** True if this object must release the service later. */
        private boolean used;

        private int modifications;

        /** The number of the last modification that set the current listener. */
        private int applied;

        /** True after a release or a timeout. This object then adds no new listener. */
        private boolean released;

        /** True after a timeout. The value does not change back to false. */
        private boolean blacklisted;

        /** The deliveries of sent events that did not start. */
        private final Set<TimeoutRunnable> waiting = new HashSet<>();

        TrackedHandler(ServiceReference reference) {
            this.reference = reference;
        }

        /**
         * Replaces the current listener. If the release of the service throws an exception, this
         * method still adds the new listener, and then throws the exception. If modifications
         * overlap, the result of the last one that does not fail stays. After a timeout or a
         * release of the handler, this method does nothing.
         *
         * <p>The old listener gets events until the release of the service ends. A different
         * modification, a stop, or a timeout can remove the old listener earlier.
         */
        void modify() {
            EventListener old;
            boolean wasUsed;
            int modification;
            synchronized (this) {
                if (released) {
                    return;
                }

                modifications++;
                modification = modifications;
                old = current;
                wasUsed = used;
                used = false;
            }

            Throwable failure = null;
            if (wasUsed) {
                failure = StopSteps.run(() -> context.ungetService(reference), null);
            }

            synchronized (this) {
                if (current == old) {
                    setCurrent(null);
                }
            }

            failure = StopSteps.run(() -> replace(modification), failure);

            StopSteps.throwFailure(failure);
        }

        private void replace(int modification) {
            String[] topics = readTopics(reference);
            if (topics == null) {
                apply(null, false, modification);
            } else {
                attach(topics, modification);
            }
        }

        /**
         * Gets the service and adds a listener for it. After the release of the handler, after a
         * timeout, or after the end of a later modification, this method adds no listener. It then
         * releases the service.
         *
         * <p>If only the topics, the filter or the permissions are incorrect, this object keeps the
         * service. A later modification or {@link #release()} releases it.
         *
         * @param topics the topics of the handler
         * @param modification the number of the modification, or 0 for a new handler
         * @return {@code false} if the framework gives no service, or if the topics, the filter or
         *     the permissions are incorrect
         */
        boolean attach(String[] topics, int modification) {
            Object service = context.getService(reference);
            if (service == null) {
                // The framework can increase the use count before it returns null.
                context.ungetService(reference);

                return false;
            }

            EventListener listener;
            try {
                listener = createListener(this, (EventHandler) service, topics);
            } catch (RuntimeException | Error e) {
                StopSteps.run(() -> context.ungetService(reference), e);

                throw e;
            }

            apply(listener, true, modification);

            return listener != null;
        }

        private void apply(EventListener listener, boolean uses, int modification) {
            boolean mustRelease;
            synchronized (this) {
                if (released || modification < applied) {
                    mustRelease = uses;
                } else {
                    mustRelease = used;
                    applied = modification;
                    used = uses;
                    setCurrent(listener);
                }
            }

            if (mustRelease) {
                context.ungetService(reference);
            }
        }

        /** Replaces the current listener in {@code listeners}. The caller must hold the monitor. */
        private void setCurrent(EventListener listener) {
            if (current != null) {
                removeFromListeners(current);
            }

            current = listener;

            if (listener != null) {
                add(listener);
            }
        }

        /** Removes the current listener and releases the service. A second call has no effect. */
        void release() {
            boolean wasUsed;
            synchronized (this) {
                released = true;
                wasUsed = used;
                used = false;
                setCurrent(null);
            }

            if (wasUsed) {
                context.ungetService(reference);
            }
        }

        /**
         * Puts the handler on the blacklist, removes the current listener, and discards each
         * delivery that waits. This method does not release the service. The caller must call
         * {@link #release()} after it.
         */
        synchronized void blacklist() {
            blacklisted = true;
            released = true;
            setCurrent(null);

            waiting.forEach(TimeoutRunnable::countDown);
            waiting.clear();
        }

        /**
         * Adds a delivery that {@link #blacklist()} must discard if the delivery did not start.
         *
         * @param delivery the delivery of a sent event
         * @return false if the handler is on the blacklist
         */
        synchronized boolean addWaiting(TimeoutRunnable delivery) {
            if (blacklisted) {
                return false;
            }

            waiting.add(delivery);

            return true;
        }

        /**
         * Removes a delivery before it starts. A delivery that does not wait has no effect.
         *
         * @param delivery the delivery of a sent event or of a posted event
         * @return false if the handler is on the blacklist
         */
        synchronized boolean removeWaiting(TimeoutRunnable delivery) {
            waiting.remove(delivery);

            return !blacklisted;
        }
    }

    private static class Listeners {
        private final Map<String, Listeners> children = new ConcurrentHashMap<>();
        private final Set<EventListener> handlers = ConcurrentHashMap.newKeySet();
        private final Set<EventListener> wildcards = ConcurrentHashMap.newKeySet();
    }

    /**
     * An event handler that the factory tracks, with its topics, its service reference and its
     * event filter.
     */
    protected class EventListener implements EventHandler {
        private final Executor executor;
        private final String[][] paths;
        private final TrackedHandler tracked;
        private final ServiceReference reference;
        private final EventHandler handler;
        private final Filter filter;

        private EventListener(
                String[][] paths, TrackedHandler tracked, EventHandler handler, String filter)
                throws InvalidSyntaxException {
            assert paths != null;
            assert tracked != null;
            assert handler != null;

            this.executor = new SerialExecutor(EventAdminServiceFactory.this.executor);
            this.paths = paths;
            this.tracked = tracked;
            this.reference = tracked.reference;
            this.handler = handler;
            this.filter = (filter == null ? DEFAULT_FILTER : context.createFilter(filter));
        }

        /**
         * Returns the service reference of the event handler.
         *
         * @return the service reference of the event handler
         */
        public ServiceReference getReference() {
            return reference;
        }

        @Override
        public void handleEvent(Event event) {
            handler.handleEvent(event);
        }

        @Override
        public String toString() {
            StringBuilder builder = new StringBuilder("(");
            for (String[] path : paths) {
                if (builder.length() > 1) {
                    builder.append(", ");
                }
                builder.append(path[0]);
                for (int i = 1; i < path.length; i++) {
                    builder.append("/").append(path[i]);
                }
            }
            builder.append(")");

            return getClass().getName()
                    + " [paths="
                    + builder
                    + " reference="
                    + reference
                    + " filter="
                    + filter
                    + "]";
        }
    }
}
