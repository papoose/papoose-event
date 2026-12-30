// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** Tests {@link SerialExecutor} with pools that reject tasks and pools that run them directly. */
public class SerialExecutorTest {
    private static final long TIMEOUT = 20_000;

    private final List<String> runs = Collections.synchronizedList(new ArrayList<>());
    private final TestPool pool = new TestPool();
    private final SerialExecutor queued = new SerialExecutor(pool);
    private final SerialExecutor direct = new SerialExecutor(pool::runDirectly);

    @Test
    public void testExecuteWorksAfterRejectedTask() {
        for (Throwable failure :
                Arrays.asList(new RejectedExecutionException(), new OutOfMemoryError())) {
            runs.clear();
            pool.failure = failure;

            Throwable thrown = assertThrows(Throwable.class, () -> queued.execute(task("a")));

            assertSame(failure, thrown);
            pool.failure = null;
            queued.execute(task("b"));
            queued.execute(task("c"));
            pool.runAll();
            assertEquals(Arrays.asList("b", "c"), runs);
        }
    }

    @Test
    public void testWaitingTasksStayAfterRejectionWithoutCaller() {
        queued.execute(task("a"));
        queued.execute(task("b"));
        queued.execute(task("c"));

        pool.failure = new RejectedExecutionException();
        pool.runAll();

        assertEquals(Collections.singletonList("a"), runs);

        pool.failure = null;
        queued.execute(task("d"));
        pool.runAll();

        assertEquals(Arrays.asList("a", "b", "c", "d"), runs);
    }

    @Test
    public void testRejectedTaskDoesNotRunWithWaitingTasks() {
        queued.execute(task("a"));
        queued.execute(task("b"));
        pool.failure = new RejectedExecutionException();
        pool.runAll();

        assertThrows(RejectedExecutionException.class, () -> queued.execute(task("c")));

        pool.failure = null;
        queued.execute(task("d"));
        pool.runAll();
        assertEquals(Arrays.asList("a", "b", "d"), runs);
    }

    @Test
    public void testTaskAddedDuringRejectionStays() {
        pool.duringExecute =
                () -> {
                    pool.duringExecute = () -> {};
                    queued.execute(task("b"));
                };
        pool.failure = new RejectedExecutionException();

        assertThrows(RejectedExecutionException.class, () -> queued.execute(task("a")));

        pool.failure = null;
        queued.execute(task("c"));
        pool.runAll();
        assertEquals(Arrays.asList("b", "c"), runs);
    }

    @Test
    public void testRejectedTaskDoesNotRunIfPoolKeepsIt() {
        pool.failure = new OutOfMemoryError();
        pool.keepsRejectedTasks = true;

        assertThrows(OutOfMemoryError.class, () -> queued.execute(task("a")));

        pool.failure = null;
        queued.execute(task("b"));
        pool.runAll();
        assertEquals(Collections.singletonList("b"), runs);
    }

    @Test
    public void testRejectionWithoutCallerDoesNotReachCallerOfEarlierTask() {
        direct.execute(
                () -> {
                    direct.execute(task("b"));
                    runs.add("a");
                    pool.failure = new RejectedExecutionException();
                });

        assertEquals(Collections.singletonList("a"), runs);

        pool.failure = null;
        direct.execute(task("c"));

        assertEquals(Arrays.asList("a", "b", "c"), runs);
    }

    @Test
    public void testRejectionAfterWaitingTaskReachesCaller() {
        direct.execute(
                () -> {
                    direct.execute(
                            () -> {
                                runs.add("a");
                                pool.failure = new RejectedExecutionException();
                            });
                    pool.failure = new RejectedExecutionException();
                });
        pool.failure = null;

        assertThrows(RejectedExecutionException.class, () -> direct.execute(task("b")));

        pool.failure = null;
        direct.execute(task("c"));
        assertEquals(Arrays.asList("a", "c"), runs);
    }

    @Test
    public void testTaskAddedByTaskRunsAfterIt() {
        direct.execute(
                () -> {
                    direct.execute(task("b"));
                    direct.execute(task("c"));
                    runs.add("a");
                });

        assertEquals(Arrays.asList("a", "b", "c"), runs);
    }

    @Test
    public void testManyWaitingTasksDoNotOverflowStack() {
        int count = 100_000;
        List<Integer> expected = new ArrayList<>();
        List<Integer> actual = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            expected.add(i);
        }

        direct.execute(
                () -> {
                    for (Integer number : expected) {
                        direct.execute(() -> actual.add(number));
                    }
                });

        assertEquals(expected, actual);
    }

    @Test
    public void testExceptionOfTaskDoesNotStopLaterTasks() {
        IllegalStateException failure = new IllegalStateException();

        IllegalStateException thrown =
                assertThrows(
                        IllegalStateException.class,
                        () ->
                                direct.execute(
                                        () -> {
                                            direct.execute(task("a"));
                                            throw failure;
                                        }));

        assertSame(failure, thrown);
        direct.execute(task("b"));
        assertEquals(Arrays.asList("a", "b"), runs);
    }

    @Test
    public void testExceptionOfOtherTaskDoesNotReachCaller() {
        withLogHandler(
                () -> {
                    throw new OutOfMemoryError();
                },
                () -> direct.execute(this::addFailingTask));

        direct.execute(task("b"));
        assertEquals(Arrays.asList("a", "b"), runs);
    }

    @Test(timeout = TIMEOUT)
    public void testLogHandlerCanAddFailingTask() {
        withLogHandler(this::addFailingTask, () -> direct.execute(this::addFailingTask));

        assertEquals(Arrays.asList("a", "a"), runs);
    }

    @Test(timeout = TIMEOUT)
    public void testOtherThreadCanAddTaskWhileTaskRuns() {
        direct.execute(
                () -> {
                    runInOtherThread(() -> direct.execute(task("b")));
                    runs.add("a");
                });

        assertEquals(Arrays.asList("a", "b"), runs);
    }

    @Test(timeout = TIMEOUT)
    public void testOtherThreadCanAddTaskDuringCallToPool() {
        pool.duringExecute =
                () -> {
                    pool.duringExecute = () -> {};
                    runInOtherThread(() -> queued.execute(task("b")));
                };

        queued.execute(task("a"));
        pool.runAll();

        assertEquals(Arrays.asList("a", "b"), runs);
    }

    @Test(timeout = TIMEOUT)
    public void testTasksOfManyThreadsRunOneAtATimeInOrder() throws InterruptedException {
        int producers = 4;
        int count = 5_000;
        ExecutorService threads = Executors.newFixedThreadPool(4);
        SerialExecutor executor = new SerialExecutor(threads);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        CountDownLatch done = new CountDownLatch(producers * count);
        int[] next = new int[producers];

        for (int i = 0; i < producers; i++) {
            int producer = i;
            Runnable produce =
                    () -> {
                        for (int j = 0; j < count; j++) {
                            int number = j;
                            executor.execute(
                                    () -> {
                                        boolean alone = running.incrementAndGet() == 1;
                                        if (!alone || next[producer]++ != number) {
                                            errors.incrementAndGet();
                                        }
                                        running.decrementAndGet();
                                        done.countDown();
                                    });
                        }
                    };
            new Thread(produce).start();
        }
        done.await();
        threads.shutdown();

        assertEquals(0, errors.get());
    }

    private Runnable task(String name) {
        return () -> runs.add(name);
    }

    private void addFailingTask() {
        runs.add("a");
        direct.execute(
                () -> {
                    throw new IllegalStateException();
                });
    }

    /**
     * Runs an action. During the action, each log record of the class under test runs a handler.
     */
    private static void withLogHandler(Runnable onRecord, Runnable action) {
        Handler handler =
                new Handler() {
                    @Override
                    public void publish(LogRecord record) {
                        onRecord.run();
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                };
        Logger logger = Logger.getLogger(SerialExecutor.class.getName());
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
    }

    /** Runs an action in a different thread and waits for its end. */
    private static void runInOtherThread(Runnable action) {
        Thread thread = new Thread(action);
        thread.setDaemon(true);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A pool that keeps its tasks until the test runs them, or runs each task directly. */
    private static class TestPool implements Executor {
        private final Queue<Runnable> tasks = new ArrayDeque<>();
        private Runnable duringExecute = () -> {};
        private Throwable failure;
        private boolean keepsRejectedTasks;

        @Override
        public void execute(Runnable task) {
            duringExecute.run();
            if (failure == null || keepsRejectedTasks) {
                tasks.add(task);
            }

            throwFailure();
        }

        void runDirectly(Runnable task) {
            throwFailure();
            task.run();
        }

        void runAll() {
            for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) {
                task.run();
            }
        }

        private void throwFailure() {
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            if (failure != null) {
                throw (RuntimeException) failure;
            }
        }
    }
}
