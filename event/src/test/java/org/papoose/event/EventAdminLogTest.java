// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventHandler;
import org.osgi.service.log.LogService;

import java.security.AccessControlContext;
import java.security.AccessControlException;
import java.security.AccessController;
import java.security.Permission;
import java.security.PrivilegedAction;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.Collections;
import java.util.PropertyPermission;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Tests the log entries that {@link EventAdminServiceFactory} writes to the log services. */
public class EventAdminLogTest {
    private static final String END_TOPIC = "test/end";
    private static final String LOG_TOPIC = "org/osgi/service/log/LogEntry/LOG_WARNING";

    /** The number of log events after which a log service of this test sends no more events. */
    private static final int LOOP_LIMIT = 50;

    private final FakeFramework framework = new FakeFramework();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduledExecutor = Executors.newScheduledThreadPool(1);
    private final ExecutorService logExecutor = Executors.newSingleThreadExecutor();
    private final EventAdminServiceFactory factory =
            new EventAdminServiceFactory(framework.getContext(), executor, scheduledExecutor);
    private final RecordingLogService log = new RecordingLogService();
    private final AtomicInteger logEvents = new AtomicInteger();
    private final Semaphore logDeliveries = new Semaphore(0);
    private final CountDownLatch resume = new CountDownLatch(1);
    private ServiceReference endHandler;

    @Before
    public void before() {
        endHandler = addFailingHandler(END_TOPIC, new IllegalStateException());
    }

    @After
    public void after() {
        resume.countDown();
        executor.shutdownNow();
        scheduledExecutor.shutdownNow();
        logExecutor.shutdownNow();
    }

    @Test(timeout = 10000)
    public void testHandlerFailureGoesToEachLogService() throws Exception {
        RuntimeException failure = new IllegalStateException();
        ServiceReference handler = addFailingHandler("a/b", failure);
        RecordingLogService other = new RecordingLogService();
        framework.addLogService(log);
        framework.addLogService(other);
        factory.start();

        send("a/b");

        for (RecordingLogService service : Arrays.asList(log, other)) {
            RecordingLogService.Entry entry = take(service);
            assertSame(handler, entry.reference);
            assertEquals(LogService.LOG_WARNING, entry.level);
            assertSame(failure, entry.exception);
        }
    }

    @Test(timeout = 10000)
    public void testIncorrectTopicAtStartGoesToLogService() throws Exception {
        ServiceReference handler = framework.addHandler("*/b", event -> {});
        framework.addLogService(log);

        factory.start();

        RecordingLogService.Entry entry = take(log);
        assertSame(handler, entry.reference);
        assertNull(entry.exception);
    }

    @Test(timeout = 10000)
    public void testInvalidFilterGoesToLogService() throws Exception {
        ServiceReference handler = framework.addHandler("a/b", event -> {});
        framework.addLogService(log);
        factory.start();
        framework.setFilter(handler, FakeFramework.INVALID_FILTER);

        fireModified(handler);

        RecordingLogService.Entry entry = take(log);
        assertSame(handler, entry.reference);
        assertEquals(InvalidSyntaxException.class, entry.exception.getClass());
    }

    @Test(timeout = 10000)
    public void testRejectedTimeoutGoesToLogService() throws Exception {
        ServiceReference handler = framework.addHandler("a/b", event -> {});
        framework.addLogService(log);
        factory.start();
        scheduledExecutor.shutdown();

        send("a/b");

        RecordingLogService.Entry entry = take(log);
        assertSame(handler, entry.reference);
        assertEquals(RejectedExecutionException.class, entry.exception.getClass());
    }

    @Test(timeout = 10000)
    public void testLogServiceFailureKeepsOtherLogServices() throws Exception {
        framework.addHandler("*/b", event -> {});
        addFailingHandler("a/b", new IllegalStateException());
        AtomicInteger deliveries = new AtomicInteger();
        framework.addHandler("a/b", event -> deliveries.incrementAndGet());
        RecordingLogService failing = failingLogService();
        framework.addLogService(failing);
        framework.addLogService(log);

        factory.start();
        take(failing);
        take(log);
        send("a/b");
        send("a/b");

        assertEquals(2, deliveries.get());
        for (int i = 0; i < 2; i++) {
            take(failing);
            take(log);
        }
    }

    @Test(timeout = 10000)
    public void testSlowHandlerIsRemovedIfLogServiceFails() throws Exception {
        framework.addLogService(failingLogService());

        assertSlowHandlerIsRemoved();
    }

    @Test(timeout = 10000)
    public void testSlowHandlerIsRemovedIfLogServiceBlocks() throws Exception {
        framework.addLogService(new RecordingLogService(() -> await(resume)));

        assertSlowHandlerIsRemoved();
    }

    @Test(timeout = 10000)
    public void testBlockedLogServiceKeepsDelivery() throws Exception {
        addFailingHandler("a/b", new IllegalStateException());
        framework.addLogService(new RecordingLogService(() -> await(resume)));
        factory.start();
        send("a/b");

        send("a/b");

        factory.stop();
    }

    @Test(timeout = 10000)
    public void testFailedDeliveryOfSentLogEventIsNotLogged() throws Exception {
        assertFailedDeliveryOfLogEventIsNotLogged(() -> send(LOG_TOPIC));
    }

    @Test(timeout = 10000)
    public void testFailedDeliveryOfPostedLogEventIsNotLogged() throws Exception {
        assertFailedDeliveryOfLogEventIsNotLogged(() -> post(LOG_TOPIC));
    }

    @Test(timeout = 10000)
    public void testFailedDeliveryOfLogEventFromOtherThreadIsNotLogged() throws Exception {
        assertFailedDeliveryOfLogEventIsNotLogged(() -> logExecutor.execute(() -> post(LOG_TOPIC)));
    }

    /** The queue of the handler contains the log event while the handler fails. */
    @Test(timeout = 10000)
    public void testHandlerOfAllTopicsGetsItsOwnLogEvent() throws Exception {
        framework.addHandler(
                "*",
                event -> {
                    String topic = event.getTopic();
                    if (topic.equals(END_TOPIC)) {
                        return;
                    }
                    if (topic.equals(LOG_TOPIC)) {
                        logDeliveries.release();
                    }

                    throw new IllegalStateException();
                });
        framework.addLogService(new RecordingLogService(limited(() -> send(LOG_TOPIC))));
        framework.addLogService(log);
        factory.start();

        send("a/b");

        logDeliveries.acquire();
        assertEntriesBeforeEnd(1);
    }

    @Test(timeout = 10000)
    public void testSlowDeliveryOfLogEventIsNotLogged() throws Exception {
        framework.addLogService(log);
        ServiceReference handler = framework.addHandler(LOG_TOPIC, event -> await(resume));
        CountDownLatch removed = new CountDownLatch(1);
        framework.setReleaseAction(
                reference -> {
                    if (reference == handler) {
                        removed.countDown();
                    }
                });
        lowerTimeout();
        factory.start();

        post(LOG_TOPIC);

        removed.await();
        resume.countDown();
        assertEntriesBeforeEnd(0);
    }

    @Test(timeout = 10000)
    public void testRejectedTimeoutOfLogEventIsNotLogged() throws Exception {
        framework.addHandler(LOG_TOPIC, event -> {});
        framework.addHandler("a/b", event -> {});
        framework.addLogService(log);
        factory.start();
        scheduledExecutor.shutdown();

        send(LOG_TOPIC);

        assertEntriesBeforeEnd(0);
    }

    /** The handler of the log events posts an event that a different handler cannot handle. */
    @Test(timeout = 10000)
    public void testFailureThatLogEventCausesIsNotLogged() throws Exception {
        framework.addHandler(LOG_TOPIC, event -> post("a/c"));
        framework.addHandler(
                "a/c",
                event -> {
                    logDeliveries.release();

                    throw new IllegalStateException();
                });
        addFailingHandler("a/b", new IllegalStateException());
        framework.addLogService(new RecordingLogService(limited(() -> post(LOG_TOPIC))));
        framework.addLogService(log);
        factory.start();

        send("a/b");

        logDeliveries.acquire();
        assertEntriesBeforeEnd(1);
    }

    /** The log service sends an event with a topic that is not the topic of a log event. */
    @Test(timeout = 10000)
    public void testFailureThatLogServiceCausesIsNotLogged() throws Exception {
        framework.addHandler(
                "a/c",
                event -> {
                    logDeliveries.release();

                    throw new IllegalStateException();
                });
        addFailingHandler("a/b", new IllegalStateException());
        framework.addLogService(new RecordingLogService(limited(() -> send("a/c"))));
        framework.addLogService(log);
        factory.start();

        send("a/b");

        logDeliveries.acquire();
        assertEntriesBeforeEnd(1);
    }

    /** The handler of the log events uses a different factory than the log service. */
    @Test(timeout = 10000)
    public void testFailureInOtherFactoryThatLogEventCausesIsNotLogged() throws Exception {
        EventAdminServiceFactory other =
                new EventAdminServiceFactory(framework.getContext(), executor, scheduledExecutor);
        framework.addHandler(
                LOG_TOPIC, event -> other.postEvent(new Event("a/c", Collections.emptyMap())));
        ServiceReference failing =
                framework.addHandler(
                        "a/c",
                        event -> {
                            logDeliveries.release();

                            throw new IllegalStateException();
                        });
        addFailingHandler("a/b", new IllegalStateException());
        framework.addLogService(new RecordingLogService(limited(() -> post(LOG_TOPIC))));
        framework.addLogService(log);
        other.start();
        factory.start();

        send("a/b");

        logDeliveries.acquire();
        other.sendEvent(new Event(END_TOPIC, Collections.emptyMap()));
        assertNotSame(failing, take(log).reference);
        assertNotSame(failing, take(log).reference);
    }

    /** All code has the permission to read this property. JDK 24 and later refuse each check. */
    @Test(timeout = 10000)
    public void testLogServiceKeepsPermissionsIfStartHasNone() throws Exception {
        CountDownLatch permitted = new CountDownLatch(1);
        PropertyPermission permission = new PropertyPermission("java.version", "read");
        assumeTrue(isPermitted(permission));
        framework.addHandler("*/b", event -> {});
        framework.addLogService(
                new RecordingLogService(
                        () -> {
                            AccessController.checkPermission(permission);
                            permitted.countDown();
                        }));
        ProtectionDomain[] domains = {new ProtectionDomain(null, null)};
        AccessControlContext noPermissions = new AccessControlContext(domains);
        PrivilegedAction<Void> start =
                () -> {
                    factory.start();

                    return null;
                };

        AccessController.doPrivileged(start, noPermissions);

        assertTrue(permitted.await(5, TimeUnit.SECONDS));
    }

    @Test(timeout = 10000)
    public void testIncorrectTopicThatLogEventCausesIsNotLogged() throws Exception {
        ServiceReference modified = framework.addHandler("a/b", event -> {});
        framework.addHandler(
                LOG_TOPIC,
                event -> {
                    fireModified(modified);
                    logDeliveries.release();
                });
        framework.addLogService(new RecordingLogService(limited(() -> post(LOG_TOPIC))));
        framework.addLogService(log);
        factory.start();
        framework.setTopic(modified, "*/b");

        fireModified(modified);

        logDeliveries.acquire();
        assertEntriesBeforeEnd(1);
    }

    /** The thread that delivered a log event changes a handler service later. */
    @Test(timeout = 10000)
    public void testIncorrectTopicAfterDeliveryOfLogEventIsLogged() throws Exception {
        framework.addHandler(LOG_TOPIC, event -> {});
        ServiceReference modified = framework.addHandler("a/b", event -> {});
        framework.addLogService(log);
        factory.start();
        send(LOG_TOPIC);
        framework.setTopic(modified, "*/b");

        executor.submit(() -> fireModified(modified)).get();

        assertSame(modified, take(log).reference);
    }

    @Test(timeout = 10000)
    public void testStopReleasesEachLogServiceIfOneReleaseFails() {
        ServiceReference failing = framework.addLogService(new RecordingLogService());
        ServiceReference other = framework.addLogService(new RecordingLogService());
        Set<ServiceReference> released = ConcurrentHashMap.newKeySet();
        framework.setReleaseAction(
                reference -> {
                    released.add(reference);
                    if (reference == failing) {
                        throw new StackOverflowError();
                    }
                });
        factory.start();

        factory.stop();

        assertTrue(released.contains(failing));
        assertTrue(released.contains(other));
    }

    /** The log thread is in a log service during the stop and during the new start. */
    @Test(timeout = 10000)
    public void testStopDiscardsEntriesThatWait() throws Exception {
        addFailingHandler("a/b", new IllegalStateException());
        ServiceReference waiting = addFailingHandler("a/c", new IllegalStateException());
        RecordingLogService blocked = new RecordingLogService(() -> await(resume));
        framework.addLogService(blocked);
        framework.addLogService(log);
        factory.start();
        send("a/b");
        take(blocked);
        send("a/c");

        factory.stop();
        factory.start();
        send(END_TOPIC);
        resume.countDown();

        ServiceReference reference;
        do {
            reference = take(log).reference;
            assertNotSame(waiting, reference);
        } while (reference != endHandler);
    }

    /** The log thread ends when it is idle. */
    @Test(timeout = 10000)
    public void testReleasedLogServiceGetsNoEntry() throws Exception {
        addFailingHandler("a/b", new IllegalStateException());
        BlockingQueue<Thread> threads = new LinkedBlockingQueue<>();
        framework.addLogService(
                new RecordingLogService(
                        () -> {
                            threads.add(Thread.currentThread());
                            await(resume);
                        }));
        framework.addLogService(log);
        factory.start();
        send("a/b");
        Thread logThread = threads.take();

        factory.stop();
        resume.countDown();
        logThread.join();

        assertEquals(0, log.getEntries().size());
    }

    /**
     * A log service sends a log event about the timeout of a handler for all topics. The timeout
     * task continues after the log service finds the receivers of that event.
     */
    @Test(timeout = 10000)
    public void testSlowHandlerDoesNotGetLogEventAboutItsTimeout() throws Exception {
        ExecutorService threads = Executors.newFixedThreadPool(2);
        EventAdminServiceFactory source =
                new EventAdminServiceFactory(framework.getContext(), threads, scheduledExecutor);
        source.setTimeout(100);
        source.setTimeUnit(TimeUnit.MILLISECONDS);
        CountDownLatch receiversFound = new CountDownLatch(1);
        CountDownLatch sent = new CountDownLatch(1);
        ThreadLocal<Boolean> sending = ThreadLocal.withInitial(() -> false);
        framework.setFilterAction(
                () -> {
                    if (sending.get()) {
                        receiversFound.countDown();
                    }
                });
        framework.addHandler("*", event -> await(resume));
        framework.addHandler(LOG_TOPIC, event -> {});
        framework.addLogService(
                new RecordingLogService(
                        () -> {
                            sending.set(true);
                            source.sendEvent(new Event(LOG_TOPIC, Collections.emptyMap()));
                            sent.countDown();
                        }));
        Handler gate = blockingHandler(receiversFound);
        Logger logger = Logger.getLogger(EventAdminServiceFactory.class.getName());
        logger.addHandler(gate);
        try {
            source.start();

            source.postEvent(new Event("a/b", Collections.emptyMap()));

            assertTrue("The log thread waits", sent.await(5, TimeUnit.SECONDS));
        } finally {
            logger.removeHandler(gate);
            resume.countDown();
            threads.shutdownNow();
        }
    }

    @Test(timeout = 10000)
    public void testTimeoutGoesToLogServiceIfReleaseFails() throws Exception {
        ServiceReference handler = framework.addHandler("a/b", event -> await(resume));
        framework.setReleaseAction(
                reference -> {
                    throw new IllegalStateException();
                });
        framework.addLogService(log);
        lowerTimeout();
        factory.start();

        post("a/b");

        assertSame(handler, take(log).reference);
    }

    /** A bundle can register an object that has a different {@link LogService} class. */
    @Test(timeout = 10000)
    public void testLogServiceOfDifferentTypeKeepsOtherLogServices() throws Exception {
        ServiceReference handler = addFailingHandler("a/b", new IllegalStateException());
        framework.addLogService(new Object());
        framework.addLogService(log);
        factory.start();

        send("a/b");

        assertSame(handler, take(log).reference);
    }

    @Test(timeout = 10000)
    public void testNumberOfEntriesThatWaitHasLimit() throws Exception {
        ServiceReference handler = framework.addHandler("*/b", event -> {});
        RecordingLogService blocked = new RecordingLogService(() -> await(resume));
        framework.addLogService(blocked);
        framework.addLogService(log);
        factory.start();
        take(blocked);

        for (int i = 0; i < EventAdminServiceFactory.MAX_LOG_ENTRIES + 5; i++) {
            fireModified(handler);
        }
        resume.countDown();

        for (int i = 0; i < EventAdminServiceFactory.MAX_LOG_ENTRIES + 1; i++) {
            take(log);
        }
        assertEntriesBeforeEnd(0);
    }

    private void assertSlowHandlerIsRemoved() throws Exception {
        AtomicInteger deliveries = new AtomicInteger();
        CountDownLatch removed = new CountDownLatch(1);
        framework.addHandler(
                "a/b",
                event -> {
                    deliveries.incrementAndGet();
                    await(removed);
                });
        framework.setReleaseAction(reference -> removed.countDown());
        lowerTimeout();
        factory.start();

        post("a/b");

        assertTrue("The handler stays", removed.await(5, TimeUnit.SECONDS));
        send("a/b");
        assertEquals(1, deliveries.get());
    }

    /** Lets two handlers of log events fail. */
    private void assertFailedDeliveryOfLogEventIsNotLogged(Runnable sender) throws Exception {
        EventHandler handler =
                event -> {
                    logDeliveries.release();

                    throw new IllegalStateException();
                };
        framework.addHandler(LOG_TOPIC, handler);
        framework.addHandler("org/osgi/service/log/*", handler);
        addFailingHandler("a/b", new IllegalStateException());
        framework.addLogService(new RecordingLogService(limited(sender)));
        framework.addLogService(log);
        factory.start();

        send("a/b");

        logDeliveries.acquire(2);
        assertEntriesBeforeEnd(1);
    }

    /**
     * Causes one more log entry, and checks the number of log entries before it. The executor of
     * this test has one thread, thus the earlier deliveries end first.
     */
    private void assertEntriesBeforeEnd(int expected) throws Exception {
        send(END_TOPIC);

        int entries = 0;
        while (take(log).reference != endHandler) {
            entries++;
        }
        assertEquals(expected, entries);
    }

    private static boolean isPermitted(Permission permission) {
        try {
            AccessController.checkPermission(permission);

            return true;
        } catch (AccessControlException e) {
            return false;
        }
    }

    /** Creates a handler that waits for a latch when it gets a record. */
    private static Handler blockingHandler(CountDownLatch latch) {
        return new Handler() {
            @Override
            public void publish(LogRecord record) {
                await(latch);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
    }

    private Runnable limited(Runnable sender) {
        return () -> {
            if (logEvents.incrementAndGet() <= LOOP_LIMIT) {
                sender.run();
            }
        };
    }

    private ServiceReference addFailingHandler(String topic, RuntimeException failure) {
        return framework.addHandler(
                topic,
                event -> {
                    throw failure;
                });
    }

    private static RecordingLogService failingLogService() {
        return new RecordingLogService(
                () -> {
                    throw new IllegalStateException();
                });
    }

    private void fireModified(ServiceReference reference) {
        ServiceEvent event = new ServiceEvent(ServiceEvent.MODIFIED, reference);
        for (ServiceListener listener : framework.getHandlerListeners()) {
            listener.serviceChanged(event);
        }
    }

    private void lowerTimeout() {
        factory.setTimeout(100);
        factory.setTimeUnit(TimeUnit.MILLISECONDS);
    }

    private void send(String topic) {
        factory.sendEvent(new Event(topic, Collections.emptyMap()));
    }

    private void post(String topic) {
        factory.postEvent(new Event(topic, Collections.emptyMap()));
    }

    private static RecordingLogService.Entry take(RecordingLogService service)
            throws InterruptedException {
        RecordingLogService.Entry entry = service.getEntries().poll(5, TimeUnit.SECONDS);
        assertNotNull("The log service got no entry", entry);

        return entry;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
