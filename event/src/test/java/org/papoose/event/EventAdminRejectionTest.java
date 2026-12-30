// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.osgi.service.event.Event;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;

/**
 * Tests {@link EventAdminServiceFactory} with a pool that rejects one delivery. Each test has two
 * handlers for the event.
 */
public class EventAdminRejectionTest {
    private final FakeFramework framework = new FakeFramework();
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    /** Has one permit for each delivery that ended. */
    private final Semaphore deliveries = new Semaphore(0);

    /** The handlers wait for this latch. */
    private final CountDownLatch resume = new CountDownLatch(1);

    /** The number of tasks that the pool accepts before it rejects one. */
    private int accepts;

    /** The exception of the next rejection, or {@code null} if the pool accepts each task. */
    private volatile Throwable rejection;

    private final EventAdminServiceFactory factory =
            new EventAdminServiceFactory(framework.getContext(), createPool(), scheduler);

    @Before
    public void before() {
        framework.addHandler("a/b", event -> handle());
        framework.addHandler("a/b", event -> handle());
        factory.start();
    }

    @After
    public void after() {
        threads.shutdownNow();
        scheduler.shutdownNow();
    }

    @Test(timeout = 10000)
    public void testRejectionOfPostedEventDoesNotStopOtherDelivery() throws Exception {
        assertOtherDelivery(this::post);
    }

    @Test(timeout = 10000)
    public void testRejectionOfSentEventDoesNotStopOtherDelivery() throws Exception {
        assertOtherDelivery(this::send);
    }

    @Test(timeout = 10000)
    public void testSendDoesNotWaitAfterRejection() throws Exception {
        accepts = 1;

        assertOtherDelivery(this::send);
    }

    /**
     * Runs an action that delivers an event while the pool rejects one delivery. The other handler
     * does not return before the action ends.
     */
    private void assertOtherDelivery(Runnable delivery) throws Exception {
        RejectedExecutionException failure = new RejectedExecutionException();
        rejection = failure;

        Throwable thrown = assertThrows(Throwable.class, delivery::run);

        assertSame(failure, thrown);
        resume.countDown();
        deliveries.acquire();
        delivery.run();
        deliveries.acquire(2);
        assertEquals(0, deliveries.availablePermits());
    }

    private void handle() {
        try {
            resume.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        deliveries.release();
    }

    private void post() {
        factory.postEvent(new Event("a/b", Collections.emptyMap()));
    }

    private void send() {
        factory.sendEvent(new Event("a/b", Collections.emptyMap()));
    }

    /** Creates a pool that runs its tasks on other threads. */
    private ExecutorService createPool() {
        return FakeFramework.proxy(
                ExecutorService.class,
                (proxy, method, arguments) -> {
                    Runnable task = (Runnable) arguments[0];
                    Throwable failure = rejection;
                    if (failure != null && accepts-- == 0) {
                        rejection = null;

                        throw failure;
                    }

                    threads.execute(task);

                    return null;
                });
    }
}
