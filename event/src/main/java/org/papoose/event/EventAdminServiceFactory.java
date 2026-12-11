// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleListener;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkListener;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceFactory;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.osgi.service.event.TopicPermission;
import org.osgi.service.log.LogService;
import org.osgi.util.tracker.ServiceTracker;
import org.osgi.util.tracker.ServiceTrackerCustomizer;
import org.papoose.event.util.LogServiceTracker;
import org.papoose.event.util.SerialExecutor;

import java.util.Dictionary;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A service factory that gives each bundle an OSGi {@link EventAdmin} service.
 *
 * <p>The factory tracks {@link EventHandler} services. It delivers each event to each handler that
 * has a topic and a filter that match the event. The factory removes a handler that does not return
 * within the timeout. That handler gets no more events.
 *
 * <p>After {@link #start()}, the factory also posts each framework, bundle and service event as an
 * Event Admin event.
 */
public class EventAdminServiceFactory implements ServiceFactory {
    private static final String CLASS_NAME = EventAdminServiceFactory.class.getName();
    private static final Logger LOGGER = Logger.getLogger(CLASS_NAME);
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
    private volatile ServiceRegistration frameworkServiceRegistration;
    private final BundleEventMapper bundleEventMapper = new BundleEventMapper(this);
    private volatile ServiceRegistration bundleServiceRegistration;
    private final ServiceEventMapper serviceEventMapper = new ServiceEventMapper(this);
    private volatile ServiceRegistration serviceServiceRegistration;
    private final Listeners listeners = new Listeners();
    private final Semaphore semaphore = new Semaphore(1);
    private final BundleContext context;
    private final ServiceTracker tracker;
    private final ExecutorService executor;
    private final ScheduledExecutorService scheduledExecutor;
    private final LogServiceTracker loggers;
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
        this.tracker =
                new ServiceTracker(
                        context,
                        EventHandler.class.getName(),
                        new ServiceTrackerCustomizer() {
                            public Object addingService(ServiceReference reference) {
                                return EventAdminServiceFactory.this.addingService(reference);
                            }

                            public void modifiedService(
                                    ServiceReference reference, Object service) {
                                EventAdminServiceFactory.this.modifiedService(reference, service);
                            }

                            public void removedService(ServiceReference reference, Object service) {
                                EventAdminServiceFactory.this.removedService(reference, service);
                            }
                        });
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
     * Starts to track event handlers and log services. Registers the listeners that post framework,
     * bundle and service events.
     */
    public void start() {
        tracker.open();
        loggers.open();

        frameworkServiceRegistration =
                context.registerService(
                        FrameworkListener.class.getName(), frameworkEventMapper, null);
        bundleServiceRegistration =
                context.registerService(BundleListener.class.getName(), bundleEventMapper, null);
        serviceServiceRegistration =
                context.registerService(ServiceListener.class.getName(), serviceEventMapper, null);
    }

    /**
     * Unregisters the framework, bundle and service listeners. Closes the trackers of event
     * handlers and log services.
     */
    public void stop() {
        serviceServiceRegistration.unregister();
        serviceServiceRegistration = null;
        bundleServiceRegistration.unregister();
        bundleServiceRegistration = null;
        frameworkServiceRegistration.unregister();
        frameworkServiceRegistration = null;

        tracker.close();
        loggers.close();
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

    void postEvent(final Event event) {
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(new TopicPermission(event.getTopic(), TopicPermission.PUBLISH));
        }

        try {
            semaphore.acquire();

            Set<EventListener> set = collectListeners(event);
            try {
                for (final EventListener listener : set) {
                    listener.executor.execute(new TimeoutRunnable(listener, event));
                }
            } finally {
                semaphore.release();
            }
        } catch (InterruptedException ie) {
            LOGGER.log(Level.WARNING, "Wait interrupted", ie);
            Thread.currentThread().interrupt();
        }
    }

    void sendEvent(final Event event) {
        SecurityManager sm = System.getSecurityManager();
        if (sm != null) {
            sm.checkPermission(new TopicPermission(event.getTopic(), TopicPermission.PUBLISH));
        }

        try {
            semaphore.acquire();

            Set<EventListener> set = collectListeners(event);
            final CountDownLatch latch = new CountDownLatch(set.size());
            try {
                if (!set.isEmpty()) {
                    for (final EventListener listener : set) {
                        executor.execute(new TimeoutRunnable(latch, listener, event));
                    }
                }
            } finally {
                semaphore.release();
            }

            if (!set.isEmpty()) {
                latch.await();
            }
        } catch (InterruptedException ie) {
            LOGGER.log(Level.WARNING, "Wait interrupted", ie);
            Thread.currentThread().interrupt();
        }
    }

    /**
     * This service tracker customizer culls services that do not have an event topic or do not have
     * the proper topic subscription permissions.
     *
     * @param reference The reference to the service being added to the <code>ServiceTracker</code>.
     * @return The service object to be tracked for the specified referenced service or <code>null
     *     </code> if the specified referenced service should not be tracked.
     */
    private Object addingService(ServiceReference reference) {
        Object test = reference.getProperty(EventConstants.EVENT_TOPIC);
        if (test == null) {
            LOGGER.finest("Reference does not contain event topic, ignoring");

            return null;
        }

        String[] topics;
        if (test instanceof String) {
            topics = new String[] {(String) test};
        } else if (test instanceof String[]) {
            topics = (String[]) test;
        } else {
            LOGGER.finest(
                    "Reference contains event topic that is not a String or String[], ignoring");

            return null;
        }

        EventHandler service = (EventHandler) context.getService(reference);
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
                    loggers.log(
                            reference,
                            LogService.LOG_WARNING,
                            "Service has an ill formatted topic " + topics[i] + ", ignoring");
                    LOGGER.finest("Service has an ill formatted topic " + topics[i] + ", ignoring");

                    return null;
                }
                paths[i][j] = paths[i][j].intern();
            }
            paths[i][paths[i].length - 1] = paths[i][paths[i].length - 1].intern();
        }

        String filter = (String) reference.getProperty(EventConstants.EVENT_FILTER);
        try {
            EventListener listener = new EventListener(paths, reference, service, filter);

            add(listener);

            return listener;
        } catch (InvalidSyntaxException e) {
            loggers.log(
                    reference,
                    LogService.LOG_WARNING,
                    "Service had an invalid filter " + filter + ", ignoring",
                    e);
            LOGGER.finest("Service had an invalid filter " + filter + ", ignoring");
            return null;
        }
    }

    private void modifiedService(ServiceReference reference, Object service) {
        removedService(reference, service);
        addingService(reference);
    }

    private void removedService(ServiceReference reference, Object service) {
        remove((EventListener) service);
    }

    private void add(EventListener listener) {
        for (String[] tokens : listener.paths) {
            Listeners lPtr = listeners;

            for (int i = 0; i < tokens.length - 1; i++) {
                synchronized (lPtr.children) {
                    Listeners check = lPtr.children.get(tokens[i]);
                    if (check == null) {
                        lPtr.children.put(tokens[i], check = new Listeners());
                    }
                    lPtr = check;
                }
            }

            String token = tokens[tokens.length - 1];
            if ("*".equals(token)) {
                synchronized (lPtr.handlers) {
                    lPtr.wildcards.add(listener);
                }
            } else {
                synchronized (lPtr.handlers) {
                    Listeners check = lPtr.children.get(token);
                    if (check == null) {
                        lPtr.children.put(token, check = new Listeners());
                    }

                    check.handlers.add(listener);
                }
            }
        }
    }

    private void remove(EventListener listener) {
        context.ungetService(listener.reference);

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
                synchronized (lPtr.handlers) {
                    lPtr.wildcards.remove(listener);
                }
            } else {
                synchronized (lPtr.handlers) {
                    Listeners check = lPtr.children.get(token);
                    if (check == null) {
                        lPtr.children.put(token, check = new Listeners());
                    }

                    check.handlers.remove(listener);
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

        TimeoutRunnable(EventListener listener, Event event) {
            this(null, listener, event);
        }

        TimeoutRunnable(CountDownLatch latch, EventListener listener, Event event) {
            assert listener != null;
            assert event != null;

            this.latch = latch;
            this.listener = listener;
            this.event = event;
        }

        public void run() {
            ScheduledFuture<?> future = null;
            try {
                future =
                        scheduledExecutor.schedule(
                                () -> {
                                    loggers.log(
                                            listener.reference,
                                            LogService.LOG_WARNING,
                                            "Listener timeout, will be blacklisted");
                                    LOGGER.warning(
                                            "Listener timeout, "
                                                    + listener.reference
                                                    + " will be blacklisted");

                                    remove(listener);
                                },
                                timeout,
                                timeUnit);

                listener.handleEvent(event);
            } catch (RejectedExecutionException ree) {
                loggers.log(
                        listener.reference,
                        LogService.LOG_WARNING,
                        "Unable to schedule timeout for listener call, call skipped",
                        ree);
                LOGGER.log(
                        Level.WARNING,
                        "Unable to schedule timeout for listener call, call skipped",
                        ree);
            } catch (Throwable t) {
                loggers.log(
                        listener.reference, LogService.LOG_WARNING, "Listener threw exception", t);
                LOGGER.log(Level.WARNING, "Listener threw exception", t);
            } finally {
                if (future != null) {
                    future.cancel(false);
                }
                if (latch != null) {
                    latch.countDown();
                }
            }
        }

        @Override
        public String toString() {
            return getClass().getName() + " [listener=" + listener + " event=" + event + "]";
        }
    }

    private static class Listeners {
        private final Map<String, Listeners> children = new ConcurrentHashMap<>();
        private final Set<EventListener> handlers = new HashSet<>();
        private final Set<EventListener> wildcards = new HashSet<>();
    }

    /**
     * An event handler that the factory tracks, with its topics, its service reference and its
     * event filter.
     */
    protected class EventListener implements EventHandler {
        private final Executor executor;
        private final String[][] paths;
        private final ServiceReference reference;
        private final EventHandler handler;
        private final Filter filter;

        private EventListener(
                String[][] paths, ServiceReference reference, EventHandler handler, String filter)
                throws InvalidSyntaxException {
            assert paths != null;
            assert reference != null;
            assert handler != null;

            this.executor = new SerialExecutor(EventAdminServiceFactory.this.executor);
            this.paths = paths;
            this.reference = reference;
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
