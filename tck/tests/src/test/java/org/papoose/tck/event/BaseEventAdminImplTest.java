// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.tck.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.ops4j.pax.exam.CoreOptions.composite;
import static org.ops4j.pax.exam.CoreOptions.junitBundles;
import static org.ops4j.pax.exam.CoreOptions.mavenBundle;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.ops4j.pax.exam.Option;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.papoose.test.bundles.share.Share;
import org.papoose.test.bundles.share.ShareListener;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Dictionary;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import javax.inject.Inject;

/** */
public abstract class BaseEventAdminImplTest {
    @Inject protected BundleContext bundleContext;
    private ExecutorService hammer;
    protected ServiceReference<Share> shareReference;
    protected Share share;

    /**
     * Bundles every implementation test needs: the OSGi compendium API, the shared state bundle and
     * the test bundle, which is installed but not started.
     */
    protected static Option baseOptions() {
        return composite(
                junitBundles(),
                mavenBundle()
                        .groupId("org.osgi")
                        .artifactId("org.osgi.compendium")
                        .versionAsInProject(),
                mavenBundle()
                        .groupId("org.papoose.test.bundles")
                        .artifactId("test-share")
                        .versionAsInProject(),
                mavenBundle()
                        .groupId("org.papoose.cmpn.tck.bundles.event")
                        .artifactId("bundle")
                        .versionAsInProject()
                        .noStart());
    }

    @Test(timeout = 300000)
    public void testSingleEvent() throws Exception {
        assertNotNull(bundleContext);

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "a/b/c/d");

        final CountDownLatch first = new CountDownLatch(1);
        final CountDownLatch second = new CountDownLatch(5);
        final AtomicInteger count = new AtomicInteger();
        ServiceRegistration<?> sr =
                bundleContext.registerService(
                        EventHandler.class.getName(),
                        new EventHandler() {
                            public void handleEvent(Event event) {
                                try {
                                    Thread.sleep(100);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    count.incrementAndGet();
                                    first.countDown();
                                    second.countDown();
                                }
                            }
                        },
                        properties);

        try {
            eventAdmin.postEvent(new Event("a/b/c/d", (Dictionary) null));

            first.await();

            assertEquals(1, count.get());

            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d/e", (Dictionary) null));
            eventAdmin.sendEvent(new Event("z/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c", (Dictionary) null));

            first.await();

            assertEquals(2, count.get());
        } finally {
            sr.unregister();
        }
    }

    @Test(timeout = 300000)
    public void testWildcard() throws Exception {
        assertNotNull(bundleContext);

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "a/b/c/*");

        final CountDownLatch first = new CountDownLatch(1);
        final CountDownLatch second = new CountDownLatch(3);
        final AtomicInteger count = new AtomicInteger();
        ServiceRegistration<?> sr =
                bundleContext.registerService(
                        EventHandler.class.getName(),
                        new EventHandler() {
                            public void handleEvent(Event event) {
                                try {
                                    Thread.sleep(100);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    count.incrementAndGet();
                                    first.countDown();
                                    second.countDown();
                                }
                            }
                        },
                        properties);

        try {
            eventAdmin.postEvent(new Event("a/b/c/d", (Dictionary) null));

            first.await();

            assertEquals(1, count.get());

            eventAdmin.sendEvent(new Event("a/b", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d/e", (Dictionary) null));

            second.await();

            assertEquals(4, count.get());
        } finally {
            sr.unregister();
        }
    }

    @Test(timeout = 300000)
    public void testRootWildcard() throws Exception {
        assertNotNull(bundleContext);

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "a/*");

        final CountDownLatch first = new CountDownLatch(1);
        final CountDownLatch second = new CountDownLatch(3);
        final AtomicInteger count = new AtomicInteger();
        ServiceRegistration<?> sr =
                bundleContext.registerService(
                        EventHandler.class.getName(),
                        new EventHandler() {
                            public void handleEvent(Event event) {
                                try {
                                    Thread.sleep(100);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    count.incrementAndGet();
                                    first.countDown();
                                    second.countDown();
                                }
                            }
                        },
                        properties);

        try {
            eventAdmin.postEvent(new Event("a/b/c/d", (Dictionary) null));

            first.await();

            assertEquals(1, count.get());

            eventAdmin.sendEvent(new Event("a/b/c", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("z/b/c/d", (Dictionary) null));

            second.await();

            assertEquals(3, count.get());
        } finally {
            sr.unregister();
        }
    }

    @Test(timeout = 300000)
    public void testTimeout() throws Exception {
        lowerTimeout();

        assertNotNull(bundleContext);

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "a/b/c/d");

        final CountDownLatch first = new CountDownLatch(1);
        final AtomicInteger count = new AtomicInteger();
        ServiceRegistration<?> faulty =
                bundleContext.registerService(
                        EventHandler.class.getName(),
                        new EventHandler() {
                            public void handleEvent(Event event) {
                                try {
                                    Thread.sleep(1000);
                                } catch (InterruptedException ie) {
                                    Thread.currentThread().interrupt();
                                } finally {
                                    count.incrementAndGet();
                                    first.countDown();
                                }
                            }
                        },
                        properties);

        final CountDownLatch second = new CountDownLatch(5);
        ServiceRegistration<?> srLatch =
                bundleContext.registerService(
                        EventHandler.class.getName(),
                        new EventHandler() {
                            public void handleEvent(Event event) {
                                second.countDown();
                            }
                        },
                        properties);

        try {
            eventAdmin.postEvent(new Event("a/b/c/d", (Dictionary) null));

            first.await();

            assertEquals(1, count.get());

            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));
            eventAdmin.sendEvent(new Event("a/b/c/d", (Dictionary) null));

            second.await();

            assertEquals(1, count.get());
        } finally {
            faulty.unregister();
            srLatch.unregister();
        }
    }

    @Test(timeout = 300000)
    public void testMessageOrdering() throws Exception {
        assertNotNull(bundleContext);

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        final EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "a/*");

        final int MAX_LISTENERS = 128;
        final int MAX_MESSENGERS = 1024;
        final CountDownLatch latch = new CountDownLatch(4 * MAX_LISTENERS * MAX_MESSENGERS);
        ServiceRegistration<?>[] registrations = new ServiceRegistration<?>[MAX_LISTENERS];
        @SuppressWarnings({"rawtypes", "unchecked"})
        final List<Event>[] events = new List[MAX_LISTENERS];
        final Set<Thread> rthreads = Collections.synchronizedSet(new HashSet<>());
        @SuppressWarnings({"rawtypes", "unchecked"})
        final Set<Thread>[] rthread = new Set[MAX_LISTENERS];
        final Set<Thread> sthreads = new HashSet<>();

        for (int listener = 0; listener < MAX_LISTENERS; listener++) {
            final int myIndex = listener;
            events[listener] = Collections.synchronizedList(new ArrayList<>());
            rthread[listener] = Collections.synchronizedSet(new HashSet<>());
            registrations[listener] =
                    bundleContext.registerService(
                            EventHandler.class.getName(),
                            new EventHandler() {
                                public synchronized void handleEvent(Event event) {
                                    try {
                                        events[myIndex].add(event);
                                        rthreads.add(Thread.currentThread());
                                        rthread[myIndex].add(Thread.currentThread());
                                    } finally {
                                        latch.countDown();
                                    }
                                }
                            },
                            properties);
        }

        try {

            for (int messenger = 0; messenger < MAX_MESSENGERS; messenger++) {
                eventAdmin.postEvent(new Event("a/b/" + messenger, (Dictionary) null));
                eventAdmin.postEvent(new Event("a/b/c/" + messenger, (Dictionary) null));
                eventAdmin.postEvent(new Event("a/b/c/d/" + messenger, (Dictionary) null));
                eventAdmin.postEvent(new Event("z/b/c/d/" + messenger, (Dictionary) null));
                eventAdmin.postEvent(new Event("a/b/c/d/e/" + messenger, (Dictionary) null));
            }

            latch.await();

            for (int listener = 0; listener < MAX_LISTENERS; listener++) {
                Map<Integer, List<Event>> sorted = new HashMap<>();
                for (int message = 0; message < MAX_MESSENGERS * 4; message++) {
                    Event event = events[listener].get(message);
                    String[] tokens = event.getTopic().split("/");

                    Integer messengerId = Integer.parseInt(tokens[tokens.length - 1]);

                    List<Event> list = sorted.get(messengerId);
                    if (list == null) {
                        sorted.put(messengerId, list = new ArrayList<>());
                    }
                    list.add(event);
                }

                for (int messengerId = 0; messengerId < MAX_MESSENGERS; messengerId++) {
                    List<Event> list = sorted.get(messengerId);

                    assertEquals(
                            "All listeners should have the same number of events for "
                                    + messengerId,
                            4,
                            list.size());

                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/" + messengerId, (Dictionary) null),
                            list.get(0));
                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/c/" + messengerId, (Dictionary) null),
                            list.get(1));
                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/c/d/" + messengerId, (Dictionary) null),
                            list.get(2));
                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/c/d/e/" + messengerId, (Dictionary) null),
                            list.get(3));
                }
            }

            for (int message = 0; message < MAX_MESSENGERS * 4; message++) {
                Event event = events[0].get(message);

                for (int listener = 0; listener < MAX_LISTENERS; listener++) {
                    assertEquals(
                            "Event["
                                    + message
                                    + "] should match and be in the same order for "
                                    + listener,
                            event,
                            events[listener].get(message));
                }
            }
        } finally {
            for (int i = 0; i < MAX_LISTENERS; i++) {
                registrations[i].unregister();
            }
        }
    }

    @Test(timeout = 300000)
    public void testHammerEvent() throws Exception {
        assertNotNull(bundleContext);

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        final EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "a/*");

        final int MAX_LISTENERS = 128;
        final int MAX_MESSENGERS = 1024;
        final CountDownLatch latch = new CountDownLatch(4 * MAX_LISTENERS * MAX_MESSENGERS);
        ServiceRegistration<?>[] registrations = new ServiceRegistration<?>[MAX_LISTENERS];
        @SuppressWarnings({"rawtypes", "unchecked"})
        final List<Event>[] events = new List[MAX_LISTENERS];
        final Set<Thread> rthreads = Collections.synchronizedSet(new HashSet<>());
        @SuppressWarnings({"rawtypes", "unchecked"})
        final Set<Thread>[] rthread = new Set[MAX_LISTENERS];
        final Set<Thread> sthreads = new HashSet<>();

        for (int listener = 0; listener < MAX_LISTENERS; listener++) {
            final int myIndex = listener;
            events[listener] = Collections.synchronizedList(new ArrayList<>());
            rthread[listener] = Collections.synchronizedSet(new HashSet<>());
            registrations[listener] =
                    bundleContext.registerService(
                            EventHandler.class.getName(),
                            new EventHandler() {
                                public void handleEvent(Event event) {
                                    try {
                                        events[myIndex].add(event);
                                        rthreads.add(Thread.currentThread());
                                        rthread[myIndex].add(Thread.currentThread());
                                    } finally {
                                        latch.countDown();
                                    }
                                }
                            },
                            properties);
        }

        try {

            for (int messenger = 0; messenger < MAX_MESSENGERS; messenger++) {
                final int messengerId = messenger;
                hammer.execute(
                        () -> {
                            eventAdmin.postEvent(
                                    new Event("a/b/" + messengerId, (Dictionary) null));
                            eventAdmin.postEvent(
                                    new Event("a/b/c/" + messengerId, (Dictionary) null));
                            eventAdmin.postEvent(
                                    new Event("a/b/c/d/" + messengerId, (Dictionary) null));
                            eventAdmin.postEvent(
                                    new Event("z/b/c/d/" + messengerId, (Dictionary) null));
                            eventAdmin.postEvent(
                                    new Event("a/b/c/d/e/" + messengerId, (Dictionary) null));

                            sthreads.add(Thread.currentThread());
                        });
            }

            latch.await();

            for (int listener = 0; listener < MAX_LISTENERS; listener++) {
                Map<Integer, List<Event>> sorted = new HashMap<>();
                for (int message = 0; message < MAX_MESSENGERS * 4; message++) {
                    Event event = events[listener].get(message);
                    String[] tokens = event.getTopic().split("/");

                    Integer messengerId = Integer.parseInt(tokens[tokens.length - 1]);

                    List<Event> list = sorted.get(messengerId);
                    if (list == null) {
                        sorted.put(messengerId, list = new ArrayList<>());
                    }
                    list.add(event);
                }

                for (int messengerId = 0; messengerId < MAX_MESSENGERS; messengerId++) {
                    List<Event> list = sorted.get(messengerId);

                    assertEquals(
                            "All listeners should have the same number of events for "
                                    + messengerId,
                            4,
                            list.size());

                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/" + messengerId, (Dictionary) null),
                            list.get(0));
                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/c/" + messengerId, (Dictionary) null),
                            list.get(1));
                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/c/d/" + messengerId, (Dictionary) null),
                            list.get(2));
                    assertEquals(
                            "Events from the same source should be in the same order for "
                                    + listener,
                            new Event("a/b/c/d/e/" + messengerId, (Dictionary) null),
                            list.get(3));
                }
            }
        } finally {
            for (int i = 0; i < MAX_LISTENERS; i++) {
                registrations[i].unregister();
            }
        }
    }

    @Test
    public void testBundleUnregsiter() throws Exception {
        final Map<String, Object> state = new HashMap<>();
        share.addListener(
                new ShareListener() {
                    public void get(String key, Object value) {}

                    public void put(String key, Object value) {
                        state.put(key, value);
                    }

                    public void clear() {}
                });
        Bundle test = null;
        for (Bundle b : bundleContext.getBundles()) {
            if ("org.papoose.cmpn.tck.bundle".equals(b.getSymbolicName())) {
                test = b;
                break;
            }
        }

        assertNotNull(test);

        test.start();

        ServiceReference<EventAdmin> easr = bundleContext.getServiceReference(EventAdmin.class);
        final EventAdmin eventAdmin = bundleContext.getService(easr);
        assertNotNull(eventAdmin);

        eventAdmin.sendEvent(new Event("test/event", (Dictionary) null));

        Event event = (Event) state.get("EVENT");
        assertNotNull(event);
        Assert.assertEquals("test/event", event.getTopic());

        state.clear();
        test.stop();
        test.uninstall();

        eventAdmin.sendEvent(new Event("test/event", (Dictionary) null));

        assertNull(state.get("EVENT"));
    }

    /**
     * Override this method to lower the timeout of the tested implementation of the event admin
     * service.
     */
    protected void lowerTimeout() {}

    @Before
    public void baseBefore() {
        hammer = Executors.newFixedThreadPool(16);
        shareReference = bundleContext.getServiceReference(Share.class);
        share = bundleContext.getService(shareReference);
    }

    @After
    public void baseAfter() {
        hammer.shutdown();
        bundleContext.ungetService(shareReference);
        shareReference = null;
        share = null;
    }
}
