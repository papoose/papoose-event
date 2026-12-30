// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;

import java.util.Collections;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Tests the handler timeouts of {@link EventAdminServiceFactory}. Each test runs the timeout tasks
 * itself, at a known point.
 */
public class EventAdminTimeoutTest {
    private final FakeFramework framework = new FakeFramework();
    private final RecordingPool executor = new RecordingPool();
    private final ManualScheduler scheduler = new ManualScheduler();
    private final EventAdminServiceFactory factory =
            new EventAdminServiceFactory(framework.getContext(), executor, scheduler);
    private final CountDownLatch resume = new CountDownLatch(1);
    private final AtomicInteger deliveries = new AtomicInteger();
    private final AtomicInteger gets = new AtomicInteger();
    private final AtomicInteger releases = new AtomicInteger();

    @Before
    public void before() {
        framework.setContextAction(this::count);
    }

    @After
    public void after() {
        resume.countDown();
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    @Test(timeout = 10000)
    public void testSendEndsAfterTimeoutIfHandlerDoesNotReturn() throws Exception {
        addSlowHandler();
        factory.start();
        CountDownLatch sent = sendOnNewThread();

        scheduler.takeTimeout().run();

        assertEnds(sent);
    }

    @Test(timeout = 10000)
    public void testSendEndsAfterTimeoutOfEachSlowHandler() throws Exception {
        addSlowHandler();
        addSlowHandler();
        factory.start();
        CountDownLatch sent = sendOnNewThread();

        scheduler.takeTimeout().run();
        scheduler.takeTimeout().run();

        assertEnds(sent);
    }

    /** The slow handler returns after its timeout, while the other handler runs. */
    @Test(timeout = 10000)
    public void testSendWaitsForHandlerThatIsNotSlow() throws Exception {
        BlockingQueue<Runnable> slowTimeout = new LinkedBlockingQueue<>();
        framework.addHandler(
                "a/b",
                event -> {
                    slowTimeout.add(scheduler.getTimeoutOfThread());
                    await(resume);
                });
        CountDownLatch otherResume = new CountDownLatch(1);
        AtomicBoolean otherEnded = new AtomicBoolean();
        framework.addHandler(
                "a/b",
                event -> {
                    await(otherResume);
                    otherEnded.set(true);
                });
        factory.start();
        AtomicBoolean waited = new AtomicBoolean();
        Thread sender =
                new Thread(
                        () -> {
                            send();
                            waited.set(otherEnded.get());
                        });
        sender.start();

        slowTimeout.take().run();
        resume.countDown();
        executor.ended.acquire();
        otherResume.countDown();
        sender.join();

        assertTrue("The send does not wait", waited.get());
    }

    /** The timeout task starts, but the handler returns before the task has an effect. */
    @Test(timeout = 10000)
    public void testTimeoutAfterReturnKeepsHandler() throws Exception {
        framework.addHandler("a/b", event -> startDelivery());
        factory.start();
        send();

        scheduler.takeTimeout().run();

        assertEquals(0, releases.get());
        send();
        assertEquals(2, deliveries.get());
    }

    @Test(timeout = 10000)
    public void testSendEndsBeforeReleaseOfSlowHandler() throws Exception {
        addSlowHandler();
        factory.start();
        CountDownLatch sent = sendOnNewThread();
        Runnable timeout = scheduler.takeTimeout();
        AtomicBoolean ended = new AtomicBoolean();
        framework.setReleaseAction(
                reference -> {
                    try {
                        ended.set(sent.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });

        timeout.run();

        assertTrue("The send waits for the release", ended.get());
    }

    @Test(timeout = 10000)
    public void testStopAfterTimeoutReleasesHandlerOnce() throws Exception {
        addSlowHandler();
        factory.start();
        post();
        scheduler.takeTimeout().run();
        assertEquals(1, releases.get());

        factory.stop();

        assertUses(1);
    }

    @Test(timeout = 10000)
    public void testUnregistrationAfterTimeoutReleasesHandlerOnce() throws Exception {
        ServiceReference reference = addSlowHandler();
        factory.start();
        post();
        scheduler.takeTimeout().run();

        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        assertUses(1);
        factory.stop();
        assertUses(1);
    }

    @Test(timeout = 10000)
    public void testTimeoutAfterStopReleasesHandlerOnce() throws Exception {
        addSlowHandler();
        factory.start();
        CountDownLatch sent = sendOnNewThread();
        Runnable timeout = scheduler.takeTimeout();
        factory.stop();

        timeout.run();

        assertEnds(sent);
        assertUses(1);
    }

    @Test(timeout = 10000)
    public void testTimeoutAfterUnregistrationReleasesHandlerOnce() throws Exception {
        ServiceReference reference = addSlowHandler();
        factory.start();
        CountDownLatch sent = sendOnNewThread();
        Runnable timeout = scheduler.takeTimeout();
        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        timeout.run();

        assertEnds(sent);
        assertUses(1);
    }

    @Test(timeout = 10000)
    public void testModificationAfterTimeoutKeepsHandlerOnBlacklist() throws Exception {
        ServiceReference reference = addSlowHandler();
        factory.start();
        post();
        scheduler.takeTimeout().run();

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertUses(1);
        assertNoDelivery();
        factory.stop();
        assertUses(1);
    }

    /** The timeout is for an event that the listener before the modification got. */
    @Test(timeout = 10000)
    public void testTimeoutAfterModificationPutsHandlerOnBlacklist() throws Exception {
        ServiceReference reference = addSlowHandler();
        factory.start();
        post();
        Runnable timeout = scheduler.takeTimeout();
        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        timeout.run();

        assertUses(2);
        assertNoDelivery();
        factory.stop();
        assertUses(2);
    }

    @Test(timeout = 10000)
    public void testTimeoutDuringReleaseForModification() throws Exception {
        assertTimeoutDuringModification("ungetService");
    }

    @Test(timeout = 10000)
    public void testTimeoutDuringGetForModification() throws Exception {
        assertTimeoutDuringModification("getService");
    }

    @Test(timeout = 10000)
    public void testTwoTimeoutsReleaseHandlerOnce() throws Exception {
        addSlowHandler();
        factory.start();
        CountDownLatch firstSent = sendOnNewThread();
        CountDownLatch secondSent = sendOnNewThread();
        Runnable first = scheduler.takeTimeout();
        Runnable second = scheduler.takeTimeout();
        AtomicInteger records = new AtomicInteger();

        runWithLogAction(
                records::incrementAndGet,
                () -> {
                    CountDownLatch firstEnded = runOnNewThread(first);
                    second.run();
                    await(firstEnded);
                });

        assertEnds(firstSent);
        assertEnds(secondSent);
        assertUses(1);
        assertEquals(2, records.get());
        factory.stop();
        assertUses(1);
    }

    @Test(timeout = 10000)
    public void testPostedEventInQueueIsDiscardedAfterTimeout() throws Exception {
        addSlowHandler();
        factory.start();
        post();
        post();
        scheduler.takeTimeout().run();

        resume.countDown();

        executor.ended.acquire(2);
        assertEquals(1, deliveries.get());
    }

    /**
     * The only thread of the pool runs the handler. The sent event waits for that thread. The
     * handler does not return before the send ends.
     */
    @Test(timeout = 10000)
    public void testSentEventInQueueIsDiscardedAfterTimeout() throws Exception {
        CountDownLatch queued = new CountDownLatch(2);
        ThreadPoolExecutor single =
                new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()) {
                    @Override
                    public void execute(Runnable task) {
                        super.execute(task);
                        queued.countDown();
                    }
                };
        EventAdminServiceFactory source =
                new EventAdminServiceFactory(framework.getContext(), single, scheduler);
        try {
            addSlowHandler();
            source.start();
            source.postEvent(new Event("a/b", Collections.emptyMap()));
            CountDownLatch sent =
                    runOnNewThread(
                            () -> source.sendEvent(new Event("a/b", Collections.emptyMap())));
            queued.await();

            scheduler.takeTimeout().run();

            assertEnds(sent);
            resume.countDown();
            single.shutdown();
            assertTrue(single.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(1, deliveries.get());
        } finally {
            single.shutdownNow();
        }
    }

    /** The timeout occurs after the send starts to look for the handlers of the event. */
    @Test(timeout = 10000)
    public void testSendEndsIfTimeoutOccursBeforeDelivery() throws Exception {
        addSlowHandler();
        factory.start();
        post();
        Runnable timeout = scheduler.takeTimeout();
        framework.setFilterAction(timeout);

        send();

        assertEquals(1, deliveries.get());
        assertUses(1);
    }

    /** The timeout occurs while the factory writes the log entry about the exception. */
    @Test(timeout = 10000)
    public void testTimeoutAfterExceptionKeepsHandler() throws Exception {
        framework.addHandler(
                "a/b",
                event -> {
                    deliveries.incrementAndGet();

                    throw new IllegalStateException();
                });
        factory.start();
        AtomicBoolean ran = new AtomicBoolean();
        runWithLogAction(
                () -> {
                    if (ran.compareAndSet(false, true)) {
                        scheduler.getTimeoutOfThread().run();
                    }
                },
                this::send);

        send();

        assertTrue(ran.get());
        assertEquals(2, deliveries.get());
        assertEquals(0, releases.get());
    }

    /** A scheduler can keep a task and then throw an error if the JVM refuses a new thread. */
    @Test(timeout = 10000)
    public void testTimeoutAfterFailedScheduleKeepsHandler() throws Exception {
        framework.addHandler("a/b", event -> startDelivery());
        factory.start();
        scheduler.failure = new OutOfMemoryError();
        BlockingQueue<Runnable> timeout = new LinkedBlockingQueue<>();
        runWithLogAction(() -> timeout.add(scheduler.getTimeoutOfThread()), this::send);
        assertEquals(0, deliveries.get());
        scheduler.failure = null;

        timeout.take().run();

        assertEquals(0, releases.get());
        send();
        assertEquals(1, deliveries.get());
    }

    @Test(timeout = 10000)
    public void testStopReleasesHandlerIfLogOfTimeoutFails() throws Exception {
        addSlowHandler();
        factory.start();
        post();
        Runnable timeout = scheduler.takeTimeout();
        Runnable failure =
                () -> {
                    throw new IllegalStateException();
                };
        runWithLogAction(failure, () -> assertThrows(IllegalStateException.class, timeout::run));

        factory.stop();

        assertUses(1);
    }

    @Test(timeout = 10000)
    public void testStopDuringLogOfTimeoutReleasesHandlerOnce() throws Exception {
        addSlowHandler();
        factory.start();
        post();
        Runnable timeout = scheduler.takeTimeout();

        runWithLogAction(
                () -> {
                    factory.stop();
                    assertUses(1);
                },
                timeout);

        assertUses(1);
    }

    /** An unregistration does not discard the events that wait. */
    @Test(timeout = 10000)
    public void testPostedEventInQueueIsDeliveredAfterUnregistration() throws Exception {
        ServiceReference reference = addSlowHandler();
        factory.start();
        post();
        post();
        fireHandlerEvent(ServiceEvent.UNREGISTERING, reference);

        resume.countDown();

        executor.ended.acquire(2);
        assertEquals(2, deliveries.get());
    }

    @Test(timeout = 10000)
    public void testNewStartRemovesHandlerFromBlacklist() throws Exception {
        addSlowHandler();
        factory.start();
        post();
        scheduler.takeTimeout().run();
        resume.countDown();
        factory.stop();

        factory.start();

        send();
        assertEquals(2, deliveries.get());
        factory.stop();
        assertUses(2);
    }

    /** Runs the timeout task while a modification is in a framework call. */
    private void assertTimeoutDuringModification(String method) throws Exception {
        ServiceReference reference = addSlowHandler();
        factory.start();
        post();
        Runnable timeout = scheduler.takeTimeout();
        AtomicBoolean ran = new AtomicBoolean();
        framework.setContextAction(
                name -> {
                    if (name.equals(method) && ran.compareAndSet(false, true)) {
                        timeout.run();
                    }
                    count(name);
                });

        fireHandlerEvent(ServiceEvent.MODIFIED, reference);

        assertTrue(ran.get());
        assertUses(2);
        assertNoDelivery();
        factory.stop();
        assertUses(2);
    }

    /** Asserts the number of the gets, and that each get has one release. */
    private void assertUses(int expected) {
        assertEquals(expected, gets.get());
        assertEquals(expected, releases.get());
    }

    /** Lets the slow handler return, then sends an event. The handler must not get the event. */
    private void assertNoDelivery() {
        resume.countDown();
        int previous = deliveries.get();
        send();
        assertEquals(previous, deliveries.get());
    }

    private static void assertEnds(CountDownLatch latch) throws InterruptedException {
        assertTrue("The send does not end", latch.await(5, TimeUnit.SECONDS));
    }

    private void count(String name) {
        if (name.equals("getService")) {
            gets.incrementAndGet();
        }
        if (name.equals("ungetService")) {
            releases.incrementAndGet();
        }
    }

    /** Adds a handler that does not return before {@link #resume} opens. */
    private ServiceReference addSlowHandler() {
        return framework.addHandler(
                "a/b",
                event -> {
                    startDelivery();
                    await(resume);
                });
    }

    /** Counts a delivery, and then makes its timeout task available to the test. */
    private void startDelivery() {
        deliveries.incrementAndGet();
        scheduler.offerTimeoutOfThread();
    }

    private void fireHandlerEvent(int type, ServiceReference reference) {
        ServiceEvent event = new ServiceEvent(type, reference);
        for (ServiceListener listener : framework.getHandlerListeners()) {
            listener.serviceChanged(event);
        }
    }

    private void post() {
        factory.postEvent(new Event("a/b", Collections.emptyMap()));
    }

    private void send() {
        factory.sendEvent(new Event("a/b", Collections.emptyMap()));
    }

    /** Sends an event on a new thread. The latch opens after the send ends. */
    private CountDownLatch sendOnNewThread() {
        return runOnNewThread(this::send);
    }

    private static CountDownLatch runOnNewThread(Runnable task) {
        CountDownLatch ended = new CountDownLatch(1);
        Thread thread =
                new Thread(
                        () -> {
                            task.run();
                            ended.countDown();
                        });
        thread.setDaemon(true);
        thread.start();

        return ended;
    }

    /** Runs a task. The factory runs the action for each record that it logs during the task. */
    private static void runWithLogAction(Runnable action, Runnable task) {
        Handler handler =
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        action.run();
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                };
        Logger logger = Logger.getLogger(EventAdminServiceFactory.class.getName());
        logger.addHandler(handler);
        try {
            task.run();
        } finally {
            logger.removeHandler(handler);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A pool without a thread limit. It gives one permit for each task that ended. */
    private static class RecordingPool extends ThreadPoolExecutor {
        private final Semaphore ended = new Semaphore(0);

        RecordingPool() {
            super(0, Integer.MAX_VALUE, 1, TimeUnit.SECONDS, new SynchronousQueue<>());
        }

        @Override
        protected void afterExecute(Runnable task, Throwable failure) {
            ended.release();
        }
    }

    /** Keeps the timeout tasks and does not run them. */
    private static class ManualScheduler extends ScheduledThreadPoolExecutor {
        private final BlockingQueue<Runnable> timeouts = new LinkedBlockingQueue<>();
        private final ThreadLocal<Runnable> timeoutOfThread = new ThreadLocal<>();

        /** The error that the scheduler throws after it keeps a task, or {@code null}. */
        private volatile Error failure;

        ManualScheduler() {
            super(1);
        }

        @Override
        public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            timeoutOfThread.set(command);
            if (failure != null) {
                throw failure;
            }

            return super.schedule(() -> {}, 1, TimeUnit.DAYS);
        }

        /** Makes the timeout task of the current thread available to {@link #takeTimeout()}. */
        void offerTimeoutOfThread() {
            timeouts.add(timeoutOfThread.get());
        }

        /** Returns the timeout task of the next delivery. Waits until the delivery starts. */
        Runnable takeTimeout() throws InterruptedException {
            Runnable timeout = timeouts.poll(5, TimeUnit.SECONDS);
            assertNotNull("No delivery started", timeout);

            return timeout;
        }

        /** Returns the timeout task of the delivery that runs on the current thread. */
        Runnable getTimeoutOfThread() {
            return timeoutOfThread.get();
        }
    }
}
