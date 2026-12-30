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
import static org.junit.Assume.assumeNoException;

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
import org.osgi.service.event.EventHandler;

import java.security.Permission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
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

    @Test
    public void testStopReleasesEachHandlerIfOneReleaseFails() {
        framework.addHandler("a/b", events::add);
        framework.addHandler("a/*", events::add);
        framework.addHandler("a/b", events::add);
        factory.start();
        AtomicInteger releases = new AtomicInteger();
        Error failure = new StackOverflowError();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService") && releases.incrementAndGet() == 1) {
                        throw failure;
                    }
                });

        Error thrown = assertThrows(Error.class, factory::stop);

        assertSame(failure, thrown);
        assertEquals(0, thrown.getSuppressed().length);
        assertEquals(3, releases.get());
        assertEquals(0, countDeliveries());
    }

    @Test
    public void testStopKeepsExceptionOfEachRelease() {
        framework.addHandler("a/b", events::add);
        framework.addHandler("a/*", events::add);
        framework.addHandler("a/b", events::add);
        factory.start();
        List<Throwable> failures = new ArrayList<>();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService")) {
                        Error failure = new StackOverflowError();
                        failures.add(failure);
                        throw failure;
                    }
                });

        Error thrown = assertThrows(Error.class, factory::stop);

        assertEquals(3, failures.size());
        assertSame(failures.get(0), thrown);
        assertEquals(failures.subList(1, 3), Arrays.asList(thrown.getSuppressed()));
        assertEquals(0, countDeliveries());
    }

    /** The handler tracker removes its service listener before it releases the handlers. */
    @Test
    public void testStopReleasesHandlersIfListenerOfTrackerStays() {
        framework.addHandler("a/b", events::add);
        framework.addHandler("a/*", events::add);
        factory.start();
        AtomicInteger removals = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        RuntimeException failure = new UnsupportedOperationException();
        framework.setContextAction(
                name -> {
                    if (name.equals("removeServiceListener") && removals.incrementAndGet() == 2) {
                        throw failure;
                    }
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                    }
                });

        RuntimeException thrown = assertThrows(RuntimeException.class, factory::stop);

        assertSame(failure, thrown);
        assertEquals(2, releases.get());
        assertEquals(0, countDeliveries());
    }

    @Test
    public void testHandlerGetsEventOnceAfterFailedReleaseAndRestart() {
        framework.addHandler("a/b", events::add);
        framework.addHandler("a/*", events::add);
        factory.start();
        failFirst("ungetService", new StackOverflowError());
        assertThrows(StackOverflowError.class, factory::stop);

        factory.start();

        assertEquals(2, countDeliveries());
    }

    @Test
    public void testHandlerGetsEventOnceAfterFailedReleaseAndNewFactory() throws Exception {
        startWithHandler();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService") || name.equals("removeFrameworkListener")) {
                        throw new StackOverflowError();
                    }
                });
        assertThrows(StackOverflowError.class, factory::stop);
        EventAdminServiceFactory next =
                new EventAdminServiceFactory(framework.getContext(), executor, scheduledExecutor);
        next.start();
        List<FrameworkListener> listeners = framework.getFrameworkListeners();
        assertEquals(2, listeners.size());

        fireFrameworkEvent(listeners);

        assertEquals("org/osgi/framework/FrameworkEvent/STARTED", takeTopic());
        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        assertEquals(0, events.size());
    }

    @Test
    public void testHandlerRemovalWithFailedReleaseStopsDelivery() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        framework.addHandler("a/b", events::add);
        factory.start();
        assertEquals(2, countDeliveries());
        Error failure = new StackOverflowError();
        failFirst("ungetService", failure);

        Error thrown =
                assertThrows(
                        Error.class, () -> fireHandlerEvent(ServiceEvent.UNREGISTERING, reference));

        assertSame(failure, thrown);
        assertEquals(1, countDeliveries());
    }

    @Test
    public void testModifiedHandlerWithFailedReleaseStaysActive() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        factory.start();
        Error failure = new StackOverflowError();
        failFirst("ungetService", failure);

        Error thrown =
                assertThrows(Error.class, () -> fireHandlerEvent(ServiceEvent.MODIFIED, reference));

        assertSame(failure, thrown);
        assertEquals(1, countDeliveries());

        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        assertEquals(0, countDeliveries());
    }

    @Test
    public void testStopReleasesModifiedHandlerIfReleaseFails() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        framework.addHandler("a/b", events::add);
        factory.start();
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
        assertEquals(2, countDeliveries());
        failFirst("ungetService", new StackOverflowError());

        assertThrows(StackOverflowError.class, factory::stop);

        assertEquals(0, countDeliveries());
    }

    /** The handler service leaves the framework while the factory gets it again. */
    @Test
    public void testHandlerRemovalDuringModificationStopsDelivery() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        factory.start();
        AtomicInteger uses = new AtomicInteger(1);
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);
                        uses.incrementAndGet();
                    }
                    if (name.equals("ungetService") && uses.get() > 0) {
                        uses.decrementAndGet();
                    }
                });

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(0, countDeliveries());
        assertEquals(0, uses.get());
    }

    /** The topic of the handler changes again while the factory gets the handler service. */
    @Test
    public void testLastOfOverlappingModificationsWins() {
        ServiceReference reference = framework.addHandler("a/c", events::add);
        factory.start();
        AtomicInteger uses = new AtomicInteger(1);
        AtomicBoolean changed = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        if (changed.compareAndSet(false, true)) {
                            framework.setTopic(reference, "a/b");
                            fireHandlerEvent(ServiceEvent.MODIFIED, reference);
                        }
                        uses.incrementAndGet();
                    }
                    if (name.equals("ungetService") && uses.get() > 0) {
                        uses.decrementAndGet();
                    }
                });
        framework.setTopic(reference, "a/d");

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(1, countDeliveries());
        assertEquals(1, uses.get());

        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        assertEquals(0, countDeliveries());
        assertEquals(0, uses.get());
    }

    /** The last of two overlapping modifications sets an incorrect topic. */
    @Test
    public void testOverlappingModificationsKeepUseCount() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        AtomicInteger gets = new AtomicInteger();
        AtomicInteger ungets = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService") && gets.incrementAndGet() == 2) {
                        framework.setTopic(reference, "*/b");
                        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
                    }
                    if (name.equals("ungetService")) {
                        ungets.incrementAndGet();
                    }
                });
        factory.start();

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(0, countDeliveries());

        factory.stop();

        assertEquals(3, gets.get());
        assertEquals(3, ungets.get());
    }

    /** The first of two overlapping modifications finds no topic and does not get the service. */
    @Test
    public void testModificationWithoutTopicKeepsServiceOfLaterModification() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        factory.start();
        AtomicInteger uses = new AtomicInteger(1);
        AtomicBoolean changed = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        uses.incrementAndGet();
                    }
                    if (name.equals("ungetService")) {
                        if (changed.compareAndSet(false, true)) {
                            fireHandlerEvent(ServiceEvent.MODIFIED, reference);
                            framework.setTopic(reference, null);
                        }
                        uses.decrementAndGet();
                    }
                });

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(1, countDeliveries());
        assertEquals(1, uses.get());

        factory.stop();

        assertEquals(0, uses.get());
    }

    @Test
    public void testEarlierModificationStaysIfLaterOneFails() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        factory.start();
        AtomicInteger gets = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        int get = gets.incrementAndGet();
                        if (get == 1) {
                            assertThrows(
                                    StackOverflowError.class,
                                    () -> fireHandlerEvent(ServiceEvent.MODIFIED, reference));
                        }
                        if (get == 2) {
                            throw new StackOverflowError();
                        }
                    }
                });

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(2, gets.get());
        assertEquals(1, countDeliveries());

        factory.stop();

        assertEquals(0, countDeliveries());
    }

    /** The framework gives no service object to a nested call for the same service. */
    @Test
    public void testEarlierModificationStaysIfLaterOneGetsNoService() {
        EventHandler handler = events::add;
        ServiceReference reference = framework.addHandler("a/b", handler);
        factory.start();
        AtomicBoolean nested = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService") && nested.compareAndSet(false, true)) {
                        framework.setHandler(reference, null);
                        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
                        framework.setHandler(reference, handler);
                    }
                });

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertTrue(nested.get());
        assertEquals(1, countDeliveries());
    }

    /** A framework can increase the use count of a service and then return no service object. */
    @Test
    public void testGetWithoutServiceObjectKeepsUseCount() {
        EventHandler handler = events::add;
        ServiceReference reference = framework.addHandler("a/b", handler);
        AtomicInteger uses = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        uses.incrementAndGet();
                    }
                    if (name.equals("ungetService")) {
                        uses.decrementAndGet();
                    }
                });
        framework.setHandler(reference, null);
        factory.start();
        assertEquals(0, uses.get());
        framework.setHandler(reference, handler);
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
        assertEquals(1, uses.get());
        framework.setHandler(reference, null);
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
        assertEquals(0, uses.get());
        framework.setHandler(reference, handler);

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(1, uses.get());
        assertEquals(1, countDeliveries());
    }

    @Test
    public void testHandlerGetsEventDuringReleaseForModification() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        factory.start();
        List<Integer> deliveries = new ArrayList<>();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService")) {
                        deliveries.add(countDeliveries());
                    }
                });

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(Collections.singletonList(1), deliveries);
        assertEquals(1, countDeliveries());
    }

    @Test
    public void testStartDuringFailedStopKeepsHandlersOfNewStart() {
        framework.addHandler("a/b", events::add);
        framework.addHandler("a/*", events::add);
        factory.start();
        AtomicBoolean started = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService") && started.compareAndSet(false, true)) {
                        factory.start();
                        throw new StackOverflowError();
                    }
                });

        assertThrows(StackOverflowError.class, factory::stop);

        assertEquals(2, countDeliveries());

        factory.stop();

        assertEquals(0, countDeliveries());
    }

    /** The log tracker opens first. The stop finds a handler tracker that is not open. */
    @Test
    public void testStopAfterOverlappingStartReleasesHandler() {
        framework.addHandler("a/b", events::add);
        AtomicBoolean stopped = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals("addServiceListener")
                            && framework.getServiceListeners().size() == 1
                            && stopped.compareAndSet(false, true)) {
                        factory.stop();
                    }
                });
        factory.start();
        assertTrue(stopped.get());
        assertEquals(1, countDeliveries());

        factory.stop();

        assertEquals(0, countDeliveries());
        assertEquals(0, framework.getServiceListeners().size());
    }

    @Test
    public void testStopAfterFailedOverlappingStartReleasesHandler() {
        framework.addHandler("a/b", events::add);
        framework.addHandler("a/b", events::add);
        AtomicBoolean stopped = new AtomicBoolean();
        AtomicInteger gets = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("addServiceListener")
                            && framework.getServiceListeners().size() == 1
                            && stopped.compareAndSet(false, true)) {
                        factory.stop();
                    }
                    if (name.equals("getService") && gets.incrementAndGet() == 2) {
                        throw new StackOverflowError();
                    }
                });
        assertThrows(StackOverflowError.class, factory::start);

        factory.stop();

        assertEquals(0, countDeliveries());
        assertEquals(0, framework.getServiceListeners().size());
    }

    @Test(timeout = 10000)
    public void testStopDuringReleaseOfModifiedHandlerStopsDelivery() throws Exception {
        assertStopDuringModificationStopsDelivery("ungetService");
    }

    @Test(timeout = 10000)
    public void testStopDuringGetOfModifiedHandlerStopsDelivery() throws Exception {
        assertStopDuringModificationStopsDelivery("getService");
    }

    @Test
    public void testStopWhileHandlerIsAddedReleasesHandlerOnce() {
        framework.addHandler("a/b", events::add);
        AtomicInteger releases = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        factory.stop();
                    }
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                    }
                });

        factory.start();

        assertEquals(1, releases.get());
        assertEquals(0, countDeliveries());
    }

    @Test
    public void testHandlerWithIncorrectTopicIsReleasedOnce() {
        framework.addHandler("*/b", events::add);

        assertStartReleasesHandlerOnce();
    }

    @Test
    public void testHandlerWithInvalidFilterIsReleasedOnce() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        framework.setFilter(reference, FakeFramework.INVALID_FILTER);

        assertStartReleasesHandlerOnce();
    }

    /**
     * The security manager permits each action of the test. The protection domain of the handler
     * has no permission for the topic.
     */
    @Test
    public void testHandlerWithoutPermissionIsReleasedOnce() {
        framework.addHandler("a/b", events::add);
        SecurityManager previous = System.getSecurityManager();
        SecurityManager permissive =
                new SecurityManager() {
                    @Override
                    public void checkPermission(Permission permission) {}
                };
        try {
            System.setSecurityManager(permissive);
        } catch (UnsupportedOperationException e) {
            assumeNoException("The JDK does not permit a security manager", e);
        }
        try {
            assertStartReleasesHandlerOnce();
        } finally {
            System.setSecurityManager(previous);
        }
    }

    @Test
    public void testStopWhileIncorrectHandlerIsAddedReleasesHandlerOnce() {
        framework.addHandler("*/b", events::add);
        AtomicInteger releases = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        factory.stop();
                    }
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                    }
                });

        factory.start();

        assertEquals(1, releases.get());
    }

    @Test
    public void testStartContinuesIfReleaseOfIncorrectHandlerFails() {
        framework.addHandler("*/b", events::add);
        framework.addHandler("a/b", events::add);
        AtomicInteger releases = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService") && releases.incrementAndGet() == 1) {
                        throw new StackOverflowError();
                    }
                });

        factory.start();

        assertEquals(1, releases.get());
        assertEquals(1, countDeliveries());
        assertEquals(1, framework.getFrameworkListeners().size());

        factory.stop();

        assertEquals(2, releases.get());
    }

    @Test
    public void testExceptionAfterGetStaysIfReleaseFails() {
        framework.addHandler("a/b", events::add);
        AtomicInteger releases = new AtomicInteger();
        Error failure = new StackOverflowError();
        RuntimeException releaseFailure = new IllegalStateException();
        framework.setContextAction(
                name -> {
                    if (name.equals("createFilter")) {
                        throw failure;
                    }
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                        throw releaseFailure;
                    }
                });

        Error thrown = assertThrows(Error.class, factory::start);

        assertSame(failure, thrown);
        assertEquals(
                Collections.singletonList(releaseFailure), Arrays.asList(thrown.getSuppressed()));

        factory.stop();

        assertEquals(1, releases.get());
    }

    @Test
    public void testHandlerOfDifferentTypeIsReleasedOnce() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        framework.setHandler(reference, new Object());
        AtomicInteger releases = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                    }
                });

        assertThrows(ClassCastException.class, factory::start);

        assertEquals(1, releases.get());

        factory.stop();

        assertEquals(1, releases.get());
    }

    @Test
    public void testCorrectionOfIncorrectHandlerStartsDelivery() {
        ServiceReference reference = framework.addHandler("*/b", events::add);
        AtomicInteger uses = countUses();
        factory.start();
        assertEquals(0, uses.get());
        framework.setTopic(reference, "a/b");

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertEquals(1, uses.get());
        assertEquals(1, countDeliveries());

        factory.stop();

        assertEquals(0, uses.get());
    }

    @Test
    public void testHandlerThatBecomesIncorrectKeepsUseCount() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        AtomicInteger uses = countUses();
        factory.start();
        assertEquals(1, uses.get());
        framework.setTopic(reference, "*/b");
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
        assertEquals(0, countDeliveries());
        framework.setTopic(reference, "a/b");
        framework.setFilter(reference, FakeFramework.INVALID_FILTER);
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);
        assertEquals(0, countDeliveries());

        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        assertEquals(0, uses.get());

        factory.stop();

        assertEquals(0, uses.get());
    }

    @Test
    public void testNormalRemovalAndStopReleaseEachHandlerOnce() {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        framework.addHandler("a/b", events::add);
        factory.start();
        AtomicInteger releases = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                    }
                });

        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        assertEquals(1, releases.get());
        assertEquals(1, countDeliveries());

        factory.stop();

        assertEquals(2, releases.get());
        assertEquals(0, countDeliveries());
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

    /** Stops the factory while a modification on a different thread is in a framework call. */
    private void assertStopDuringModificationStopsDelivery(String method) throws Exception {
        ServiceReference reference = framework.addHandler("a/b", events::add);
        factory.start();
        AtomicInteger uses = new AtomicInteger(1);
        AtomicBoolean blocked = new AtomicBoolean();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        framework.setContextAction(
                name -> {
                    if (name.equals(method) && blocked.compareAndSet(false, true)) {
                        entered.countDown();
                        try {
                            resume.await();
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    if (name.equals("getService")) {
                        uses.incrementAndGet();
                    }
                    if (name.equals("ungetService")) {
                        uses.decrementAndGet();
                    }
                });
        Thread modification = new Thread(() -> fireHandlerEvent(ServiceEvent.MODIFIED, reference));
        modification.start();
        try {
            entered.await();

            factory.stop();

            assertEquals(0, countDeliveries());
        } finally {
            resume.countDown();
            modification.join();
        }

        assertEquals(0, countDeliveries());
        assertEquals(0, uses.get());
    }

    /**
     * Asserts that a start gets and releases the only handler one time, and that the handler gets
     * no event. Also asserts that the subsequent stop does not release the handler again.
     */
    private void assertStartReleasesHandlerOnce() {
        AtomicInteger gets = new AtomicInteger();
        AtomicInteger releases = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        gets.incrementAndGet();
                    }
                    if (name.equals("ungetService")) {
                        releases.incrementAndGet();
                    }
                });

        factory.start();

        assertEquals(1, gets.get());
        assertEquals(1, releases.get());
        assertEquals(0, countDeliveries());

        factory.stop();

        assertEquals(1, gets.get());
        assertEquals(1, releases.get());
    }

    /** Returns the use count of all services. The count can become less than 0. */
    private AtomicInteger countUses() {
        AtomicInteger uses = new AtomicInteger();
        framework.setContextAction(
                name -> {
                    if (name.equals("getService")) {
                        uses.incrementAndGet();
                    }
                    if (name.equals("ungetService")) {
                        uses.decrementAndGet();
                    }
                });

        return uses;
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

    /** Sends an event with the topic {@code a/b} and returns the number of deliveries. */
    private int countDeliveries() {
        events.clear();
        factory.sendEvent(new Event("a/b", Collections.emptyMap()));

        return events.size();
    }

    /** Fires an event for a handler service to each active tracker of handler services. */
    private void fireHandlerEvent(int type, ServiceReference reference) {
        ServiceEvent event = new ServiceEvent(type, reference);
        for (ServiceListener listener : framework.getHandlerListeners()) {
            listener.serviceChanged(event);
        }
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
