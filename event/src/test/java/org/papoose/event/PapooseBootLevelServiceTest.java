// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.papoose.core.Papoose;
import org.papoose.core.spi.BundleStore;
import org.papoose.core.spi.Store;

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
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Tests the thread pools of {@link PapooseBootLevelService}. */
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

        ServiceReference reference = context.getServiceReference(EventAdmin.class.getName());

        return (EventAdmin) context.getService(reference);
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
