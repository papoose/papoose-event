// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Test;
import org.osgi.framework.AllServiceListener;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.BundleListener;
import org.osgi.framework.Constants;
import org.osgi.framework.FrameworkEvent;
import org.osgi.framework.FrameworkListener;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Tests the lifecycle of {@link EventAdminServiceFactory} and the events that it delivers. */
public class EventAdminServiceFactoryTest {
    private final FakeFramework framework = new FakeFramework();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduledExecutor = Executors.newScheduledThreadPool(1);
    private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
    private final EventAdminServiceFactory factory =
            new EventAdminServiceFactory(framework.getContext(), executor, scheduledExecutor);

    @After
    public void after() {
        executor.shutdownNow();
        scheduledExecutor.shutdownNow();
    }

    @Test
    public void testStopDuringPost() {
        AtomicBoolean stopped = new AtomicBoolean();
        framework.setFilterAction(
                () -> {
                    if (stopped.compareAndSet(false, true)) {
                        factory.stop();
                    }
                });
        framework.addHandler("a/b", event -> {});
        framework.addHandler("a/b", event -> {});
        framework.addHandler("a/*", event -> {});
        framework.addHandler("a/*", event -> {});
        factory.start();

        factory.postEvent(new Event("a/b", Collections.emptyMap()));

        assertTrue(stopped.get());
    }

    @Test
    public void testFrameworkEventIsPosted() throws Exception {
        startWithHandler();

        fireFrameworkEvent(framework.getFrameworkListeners());

        assertEquals("org/osgi/framework/FrameworkEvent/STARTED", takeTopic());
    }

    @Test
    public void testBundleEventIsPosted() throws Exception {
        startWithHandler();

        fireBundleEvent(framework.getBundleListeners());

        assertEquals("org/osgi/framework/BundleEvent/STARTED", takeTopic());
    }

    @Test
    public void testServiceEventIsPosted() throws Exception {
        startWithHandler();

        fireServiceEvent(framework.getServiceListeners());

        assertEquals("org/osgi/framework/ServiceEvent/REGISTERED", takeTopic());
    }

    /**
     * The framework gives an event only to an {@link AllServiceListener} if the bundle of the
     * listener has a different source for the package of the service.
     */
    @Test
    public void testServiceEventFromOtherPackageSourceIsPosted() throws Exception {
        startWithHandler();
        List<ServiceListener> listeners = framework.getServiceListeners();
        listeners.removeIf(listener -> !(listener instanceof AllServiceListener));

        fireServiceEvent(listeners);

        assertEquals("org/osgi/framework/ServiceEvent/REGISTERED", takeTopic());
    }

    @Test
    public void testServiceEventOnInterruptedThreadIsPosted() throws Exception {
        startWithHandler();

        Thread.currentThread().interrupt();
        fireServiceEvent(framework.getServiceListeners());

        assertTrue("The interrupt status is lost", Thread.interrupted());
        assertEquals("org/osgi/framework/ServiceEvent/REGISTERED", takeTopic());
    }

    @Test(timeout = 10000)
    public void testPostAfterFailedPost() throws Exception {
        failFirstFilter();
        try {
            factory.postEvent(new Event("org/osgi/framework/A", Collections.emptyMap()));
            fail("The filter must fail");
        } catch (IllegalStateException expected) {
            // The filter throws this exception.
        }

        fireServiceEvent(framework.getServiceListeners());

        assertEquals("org/osgi/framework/ServiceEvent/REGISTERED", takeTopic());
    }

    @Test(timeout = 10000)
    public void testPostAfterFailedSend() throws Exception {
        failFirstFilter();
        try {
            factory.sendEvent(new Event("org/osgi/framework/A", Collections.emptyMap()));
            fail("The filter must fail");
        } catch (IllegalStateException expected) {
            // The filter throws this exception.
        }

        fireServiceEvent(framework.getServiceListeners());

        assertEquals("org/osgi/framework/ServiceEvent/REGISTERED", takeTopic());
    }

    @Test
    public void testStopRemovesListeners() {
        factory.start();
        assertEquals(1, framework.getFrameworkListeners().size());
        assertEquals(1, framework.getBundleListeners().size());
        assertFalse(framework.getServiceListeners().isEmpty());

        factory.stop();

        assertEquals(0, framework.getFrameworkListeners().size());
        assertEquals(0, framework.getBundleListeners().size());
        assertEquals(0, framework.getServiceListeners().size());
    }

    @Test
    public void testStopRemovesOtherListenersIfServiceListenerStays() {
        startWithHandler();
        RuntimeException failure = new IllegalStateException();
        failFirst("removeServiceListener", failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, factory::stop);

        assertSame(failure, thrown);
        assertEquals(0, framework.getFrameworkListeners().size());
        assertEquals(0, framework.getBundleListeners().size());
        assertEquals(1, framework.getServiceListeners().size());
    }

    @Test
    public void testStopRemovesOtherListenersIfBundleListenerStays() {
        startWithHandler();
        RuntimeException failure = new IllegalStateException();
        failFirst("removeBundleListener", failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, factory::stop);

        assertSame(failure, thrown);
        assertEquals(0, framework.getFrameworkListeners().size());
        assertEquals(1, framework.getBundleListeners().size());
        assertEquals(0, framework.getServiceListeners().size());
    }

    @Test
    public void testStopClosesTrackersIfFrameworkListenerStays() {
        startWithHandler();
        RuntimeException failure = new IllegalStateException();
        failFirst("removeFrameworkListener", failure);

        RuntimeException thrown = assertThrows(RuntimeException.class, factory::stop);

        assertSame(failure, thrown);
        assertEquals(1, framework.getFrameworkListeners().size());
        assertEquals(0, framework.getBundleListeners().size());
        assertEquals(0, framework.getServiceListeners().size());
    }

    /** An open service tracker has a service listener. */
    @Test
    public void testStopClosesLogTrackerIfHandlerReleaseFails() {
        startWithHandler();
        Error failure = new StackOverflowError();
        failFirst("ungetService", failure);

        Error thrown = assertThrows(Error.class, factory::stop);

        assertSame(failure, thrown);
        assertEquals(0, framework.getServiceListeners().size());
    }

    /** Each of the five steps of the stop removes one listener. */
    @Test
    public void testStopKeepsEachException() {
        factory.start();
        List<Throwable> failures = new ArrayList<>();
        framework.setContextAction(
                name -> {
                    if (name.startsWith("remove")) {
                        RuntimeException failure = new UnsupportedOperationException();
                        failures.add(failure);
                        throw failure;
                    }
                });

        RuntimeException thrown = assertThrows(RuntimeException.class, factory::stop);

        assertEquals(5, failures.size());
        assertSame(failures.get(0), thrown);
        assertEquals(failures.subList(1, 5), Arrays.asList(thrown.getSuppressed()));
    }

    @Test
    public void testStopThrowsErrorThatEachStepThrows() {
        factory.start();
        Error error = new Error();
        AtomicInteger calls = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.startsWith("remove")) {
                        calls.incrementAndGet();
                        throw error;
                    }
                });

        Error thrown = assertThrows(Error.class, factory::stop);

        assertSame(error, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals(5, calls.get());
    }

    @Test
    public void testHandlerGetsEventOnceAfterFailedStopAndNewStart() throws Exception {
        startWithHandler();
        failFirst("removeServiceListener", new IllegalStateException());
        assertThrows(IllegalStateException.class, factory::stop);
        EventAdminServiceFactory next =
                new EventAdminServiceFactory(framework.getContext(), executor, scheduledExecutor);
        next.start();

        fireFrameworkEvent(framework.getFrameworkListeners());

        assertEquals("org/osgi/framework/FrameworkEvent/STARTED", takeTopic());
        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(0, events.size());
    }

    /** The framework can call a listener that it took from its list before the removal. */
    @Test
    public void testLateEventAfterStopIsIgnored() {
        startWithHandler();
        List<FrameworkListener> frameworkListeners = framework.getFrameworkListeners();
        List<BundleListener> bundleListeners = framework.getBundleListeners();
        List<ServiceListener> serviceListeners = framework.getServiceListeners();
        assertEquals(1, frameworkListeners.size());
        assertEquals(1, bundleListeners.size());

        factory.stop();
        executor.shutdown();
        fireFrameworkEvent(frameworkListeners);
        fireBundleEvent(bundleListeners);
        fireServiceEvent(serviceListeners);

        assertEquals(0, events.size());
    }

    /** A handler that registers a service gets the event of that registration. */
    @Test(timeout = 10000)
    public void testServiceEventFromHandler() throws Exception {
        AtomicBoolean fired = new AtomicBoolean();
        framework.addHandler(
                "org/osgi/framework/*",
                event -> {
                    if (fired.compareAndSet(false, true)) {
                        fireServiceEvent(framework.getServiceListeners());
                    }
                    events.add(event);
                });
        factory.start();

        fireBundleEvent(framework.getBundleListeners());

        assertEquals("org/osgi/framework/BundleEvent/STARTED", takeTopic());
        assertEquals("org/osgi/framework/ServiceEvent/REGISTERED", takeTopic());
        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(0, events.size());
    }

    /** Makes the first call of a bundle context method throw a {@code Throwable}. */
    private void failFirst(String method, Throwable failure) {
        AtomicBoolean failed = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals(method) && failed.compareAndSet(false, true)) {
                        if (failure instanceof Error) {
                            throw (Error) failure;
                        }

                        throw (RuntimeException) failure;
                    }
                });
    }

    private void failFirstFilter() {
        AtomicBoolean failed = new AtomicBoolean();
        framework.setFilterAction(
                () -> {
                    if (failed.compareAndSet(false, true)) {
                        throw new IllegalStateException();
                    }
                });
        startWithHandler();
    }

    private void startWithHandler() {
        framework.addHandler("org/osgi/framework/*", events::add);
        factory.start();
    }

    private String takeTopic() throws InterruptedException {
        Event event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull("The handler got no event", event);

        return event.getTopic();
    }

    private static void fireFrameworkEvent(List<FrameworkListener> listeners) {
        Bundle bundle = FakeFramework.bundle(Collections.emptyMap());
        FrameworkEvent event = new FrameworkEvent(FrameworkEvent.STARTED, bundle, null);
        for (FrameworkListener listener : listeners) {
            listener.frameworkEvent(event);
        }
    }

    private static void fireBundleEvent(List<BundleListener> listeners) {
        Bundle bundle = FakeFramework.bundle(Collections.emptyMap());
        BundleEvent event = new BundleEvent(BundleEvent.STARTED, bundle);
        for (BundleListener listener : listeners) {
            listener.bundleChanged(event);
        }
    }

    private static void fireServiceEvent(List<ServiceListener> listeners) {
        Map<String, Object> properties =
                Collections.singletonMap(Constants.OBJECTCLASS, new String[] {"a.Service"});
        ServiceReference reference = FakeFramework.reference(properties);
        ServiceEvent event = new ServiceEvent(ServiceEvent.REGISTERED, reference);
        for (ServiceListener listener : listeners) {
            listener.serviceChanged(event);
        }
    }
}
