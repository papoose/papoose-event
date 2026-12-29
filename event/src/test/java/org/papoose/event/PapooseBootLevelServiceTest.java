// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.papoose.core.Papoose;
import org.papoose.core.spi.BundleStore;
import org.papoose.core.spi.Store;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Dictionary;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Tests the thread pools and the stop of {@link PapooseBootLevelService}. */
public class PapooseBootLevelServiceTest {
    private static final long JOIN_MILLIS = 10000;

    private final ThreadPoolExecutor frameworkExecutor =
            new ThreadPoolExecutor(2, 2, 1, TimeUnit.HOURS, new LinkedBlockingQueue<>());
    private final Properties properties = new Properties();
    private final PapooseBootLevelService service = new PapooseBootLevelService();
    private Papoose papoose;
    private Set<Thread> threadsBefore;

    @Before
    public void before() {
        frameworkExecutor.prestartAllCoreThreads();
    }

    @After
    public void after() throws Exception {
        papoose.stop();
        frameworkExecutor.shutdown();
        assertTrue(frameworkExecutor.awaitTermination(JOIN_MILLIS, TimeUnit.MILLISECONDS));
    }

    @Test
    public void testStopEndsOwnThreads() throws Exception {
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        assertEquals(2, threads.size());

        service.stop();

        assertEquals(1, events.size());
        assertAllEnd(threads);
    }

    @Test
    public void testStopDeliversEventsThatWait() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(2);
        EventAdmin eventAdmin =
                start(
                        event -> {
                            entered.countDown();
                            await(release);
                            delivered.countDown();
                        });
        eventAdmin.postEvent(event("a/b"));
        eventAdmin.postEvent(event("a/b"));
        await(entered);
        Set<Thread> threads = newThreads();

        service.stop();
        eventAdmin.postEvent(event("a/b"));
        release.countDown();

        assertTrue(delivered.await(JOIN_MILLIS, TimeUnit.MILLISECONDS));
        assertAllEnd(threads);
    }

    @Test
    public void testStopKeepsFrameworkThreadPool() throws Exception {
        properties.setProperty(
                PapooseBootLevelService.EVENT_ADMIN_SERVICE_USE_PAPOOSE_THREAD_POOL, "true");
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        assertEquals(1, threads.size());

        service.stop();

        assertEquals(1, events.size());
        assertAllEnd(threads);
        assertFalse(frameworkExecutor.isShutdown());
        assertFalse(frameworkExecutor.allowsCoreThreadTimeOut());
        assertEquals(2, frameworkExecutor.getPoolSize());
    }

    @Test
    public void testFailedUnregisterEndsOwnThreads() throws Exception {
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        assertEquals(2, threads.size());
        unregisterEventAdmin();

        assertThrows(IllegalStateException.class, service::stop);

        assertAllEnd(threads);
        assertRestarts(events);
    }

    @Test
    public void testFailedUnregisterKeepsFrameworkThreadPool() throws Exception {
        properties.setProperty(
                PapooseBootLevelService.EVENT_ADMIN_SERVICE_USE_PAPOOSE_THREAD_POOL, "true");
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        assertEquals(1, threads.size());
        unregisterEventAdmin();

        assertThrows(IllegalStateException.class, service::stop);

        assertAllEnd(threads);
        assertFalse(frameworkExecutor.isShutdown());
        assertFalse(frameworkExecutor.allowsCoreThreadTimeOut());
        assertEquals(2, frameworkExecutor.getPoolSize());
        assertRestarts(events);
    }

    @Test
    public void testFailedServiceStopEndsOwnThreads() throws Exception {
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        RuntimeException stopFailure = new UnsupportedOperationException();
        failServiceStop(stopFailure);

        RuntimeException thrown = assertThrows(RuntimeException.class, service::stop);

        assertSame(stopFailure, thrown);
        assertAllEnd(threads);
        assertRestarts(events);
    }

    @Test
    public void testStopKeepsEachException() throws Exception {
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        RuntimeException stopFailure = new UnsupportedOperationException();
        failServiceStop(stopFailure);
        unregisterEventAdmin();

        IllegalStateException thrown = assertThrows(IllegalStateException.class, service::stop);

        assertEquals(1, thrown.getSuppressed().length);
        assertSame(stopFailure, thrown.getSuppressed()[0]);
        assertAllEnd(threads);
        assertRestarts(events);
    }

    @Test
    public void testStopEndsOwnThreadsIfStepsThrowSameError() throws Exception {
        List<Event> events = new CopyOnWriteArrayList<>();
        EventAdmin eventAdmin = start(events::add);
        eventAdmin.sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        Error error = new Error();
        failServiceStop(error);
        unregisterEventAdmin();
        ServiceRegistration failing =
                FakeFramework.proxy(
                        ServiceRegistration.class,
                        (proxy, method, arguments) -> {
                            throw error;
                        });
        field("registration").set(service, failing);

        Error thrown = assertThrows(Error.class, service::stop);

        assertSame(error, thrown);
        assertAllEnd(threads);
        assertRestarts(events);
    }

    @Test
    public void testStartDuringStopDoesNothing() throws Exception {
        start(event -> {});
        BundleContext context = papoose.getSystemBundleContext();
        CountDownLatch unregistering = new CountDownLatch(1);
        context.addServiceListener(
                event -> {
                    if (event.getType() == ServiceEvent.UNREGISTERING) {
                        service.start(papoose);
                        unregistering.countDown();
                    }
                });

        service.stop();

        assertEquals(0, unregistering.getCount());
        assertNull(context.getServiceReference(EventAdmin.class.getName()));
    }

    @Test
    public void testRestartDuringStopDoesNothing() throws Exception {
        start(event -> {});
        CountDownLatch unregistering = new CountDownLatch(1);
        papoose.getSystemBundleContext()
                .addServiceListener(
                        event -> {
                            if (event.getType() == ServiceEvent.UNREGISTERING) {
                                service.stop();
                                service.start(papoose);
                                unregistering.countDown();
                            }
                        });

        service.stop();

        assertEquals(0, unregistering.getCount());
        assertUnregistered();
    }

    @Test
    public void testStopDuringStartDoesNothing() throws Exception {
        start(event -> {});
        service.stop();
        CountDownLatch registered = new CountDownLatch(1);
        BundleContext context = papoose.getSystemBundleContext();
        context.addServiceListener(
                event -> {
                    if (event.getType() == ServiceEvent.REGISTERED) {
                        service.stop();
                        registered.countDown();
                    }
                });

        service.start(papoose);

        assertEquals(0, registered.getCount());
        assertNotNull(context.getServiceReference(EventAdmin.class.getName()));

        service.stop();

        assertUnregistered();
    }

    private void assertUnregistered() {
        BundleContext context = papoose.getSystemBundleContext();
        assertNull(context.getServiceReference(EventAdmin.class.getName()));
    }

    /** Starts the framework and the service, and registers a handler for the topic a/b. */
    private EventAdmin start(EventHandler handler) throws Exception {
        Store store = FakeFramework.proxy(Store.class, (proxy, method, arguments) -> empty(method));
        papoose = new Papoose(store, frameworkExecutor, properties);
        papoose.start();
        BundleContext context = papoose.getSystemBundleContext();
        Dictionary<String, Object> handlerProperties = new Hashtable<>();
        handlerProperties.put(EventConstants.EVENT_TOPIC, "a/b");
        context.registerService(EventHandler.class.getName(), handler, handlerProperties);
        threadsBefore = Thread.getAllStackTraces().keySet();

        service.start(papoose);

        return eventAdmin();
    }

    private EventAdmin eventAdmin() {
        BundleContext context = papoose.getSystemBundleContext();
        ServiceReference reference = context.getServiceReference(EventAdmin.class.getName());

        return (EventAdmin) context.getService(reference);
    }

    /** Unregisters the Event Admin service. The next unregistration throws an exception. */
    private void unregisterEventAdmin() throws Exception {
        ServiceRegistration registration = (ServiceRegistration) field("registration").get(service);
        registration.unregister();
    }

    /**
     * Replaces the Event Admin service. The replacement stops the original service, and then throws
     * an exception.
     */
    private void failServiceStop(Throwable failure) throws Exception {
        Field field = field("eventAdminService");
        EventAdminServiceFactory original = (EventAdminServiceFactory) field.get(service);
        BundleContext context = papoose.getSystemBundleContext();
        ScheduledThreadPoolExecutor unused = new ScheduledThreadPoolExecutor(0);
        EventAdminServiceFactory failing =
                new EventAdminServiceFactory(context, frameworkExecutor, unused) {
                    @Override
                    public void stop() {
                        original.stop();

                        if (failure instanceof Error) {
                            throw (Error) failure;
                        }

                        throw (RuntimeException) failure;
                    }
                };
        field.set(service, failing);
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field field = PapooseBootLevelService.class.getDeclaredField(name);
        field.setAccessible(true);

        return field;
    }

    /** Asserts that the stopped service starts, delivers one event and stops. */
    private void assertRestarts(List<Event> events) throws Exception {
        events.clear();
        threadsBefore = Thread.getAllStackTraces().keySet();

        service.start(papoose);
        eventAdmin().sendEvent(event("a/b"));
        Set<Thread> threads = newThreads();
        service.stop();

        assertEquals(1, events.size());
        assertAllEnd(threads);
    }

    /** Returns the result of a store without bundles for a method of the store interfaces. */
    private static Object empty(Method method) {
        Class<?> type = method.getReturnType();
        if (type == List.class) {
            return Collections.emptyList();
        }
        if (type == BundleStore.class) {
            return FakeFramework.proxy(
                    BundleStore.class, (proxy, storeMethod, arguments) -> empty(storeMethod));
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }

        return null;
    }

    private Set<Thread> newThreads() {
        Set<Thread> threads = new HashSet<>(Thread.getAllStackTraces().keySet());
        threads.removeAll(threadsBefore);

        return threads;
    }

    private static void assertAllEnd(Set<Thread> threads) throws InterruptedException {
        for (Thread thread : threads) {
            thread.join(JOIN_MILLIS);
            assertFalse(thread + " is alive", thread.isAlive());
        }
    }

    private static Event event(String topic) {
        return new Event(topic, Collections.emptyMap());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(JOIN_MILLIS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
