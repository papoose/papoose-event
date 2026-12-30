// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event.util;

import java.util.Deque;
import java.util.LinkedList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A handy wrapper class that conveniently queues runnables for execution.
 *
 * <p>Use this class when you need to have multiple queues feeding a single thread pool.
 *
 * <p>The tasks run one at a time and in their order. This class holds no lock while it calls the
 * shared executor or while a task runs.
 *
 * <p>If the shared executor rejects a task that already waits, no caller gets the exception. This
 * class then logs a warning and keeps the waiting tasks. The next {@link #execute} call sends them
 * to the shared executor again.
 */
public class SerialExecutor implements Executor {
    private static final String CLASS_NAME = SerialExecutor.class.getName();
    private static final Logger LOGGER = Logger.getLogger(CLASS_NAME);
    private final Deque<Task> tasks = new LinkedList<>();
    private final Executor executor;

    /** True while a worker runs, or while a thread sends a worker to the shared executor. */
    private boolean active;

    /**
     * Initialized the serial executor with a shared executor delegate.
     *
     * @param executor the shared executor that is fed by this queue
     */
    public SerialExecutor(Executor executor) {
        if (executor == null) {
            throw new IllegalArgumentException("Executor is null");
        }

        if (LOGGER.isLoggable(Level.CONFIG)) {
            LOGGER.config("executor: " + executor);
        }

        this.executor = executor;
    }

    /**
     * Executes the given command at some time in the future. The command may execute in a new
     * thread, in a pooled thread, or in the calling thread, at the discretion of the {@code
     * Executor} that this class was constructed with.
     *
     * <p>If this method throws the exception of a rejection, the command does not run later. The
     * tasks that already wait stay in the queue.
     *
     * <p>If the shared executor runs tasks in the calling thread, this method also runs the other
     * waiting tasks. It then returns only after the queue is empty. If the command throws an
     * exception, this method throws that exception at the end. If different tasks throw exceptions,
     * this method logs one warning at the end, with the first of these exceptions.
     *
     * @param runnable the runnable task
     * @throws java.util.concurrent.RejectedExecutionException if this task cannot be accepted for
     *     execution.
     * @throws NullPointerException if command is null
     */
    public void execute(final Runnable runnable) {
        Task task = new Task(runnable);
        synchronized (this) {
            tasks.add(task);
            if (active) {
                return;
            }

            active = true;
        }

        sendWorkers(task);
    }

    /**
     * Ends the active task. If more tasks wait, this method sends the next one to the shared
     * executor. Call this method only when no task runs.
     */
    protected void scheduleNext() {
        if (activateNext()) {
            sendWorkers(null);
        }
    }

    private synchronized boolean activateNext() {
        active = !tasks.isEmpty();

        return active;
    }

    private synchronized Task takeNext() {
        return tasks.remove();
    }

    /**
     * Sends a worker for the first waiting task to the shared executor. If the shared executor runs
     * the worker in the calling thread, this method continues with the next waiting task.
     *
     * @param own the task of the caller, or {@code null} if no caller waits for the result
     */
    private void sendWorkers(Task own) {
        Throwable failure = null;
        Throwable otherFailure = null;
        Worker worker;
        do {
            worker = new Worker();
            try {
                executor.execute(worker);
            } catch (Throwable e) {
                if (worker.ranInCall && worker.task == own) {
                    failure = e;
                } else if (worker.ranInCall) {
                    otherFailure = otherFailure == null ? e : otherFailure;
                } else if (!worker.claim()) {
                    warn("The executor accepted a task and then failed", e);
                } else if (withdraw(own, e)) {
                    failure = e;
                }
            } finally {
                worker.sender = null;
            }
        } while (worker.ranInCall && activateNext());

        // A log handler can add a task that fails. A warning in the loop can thus cause an endless
        // loop.
        if (otherFailure != null) {
            warn("A task failed", otherFailure);
        }

        if (failure != null) {
            SerialExecutor.<RuntimeException>throwUnchecked(failure);
        }
    }

    /**
     * Handles a rejection by the shared executor. Removes the task of the caller from the queue. If
     * that task is not the last one in the queue, this method logs a warning.
     *
     * @param own the task of the caller, or {@code null}
     * @param rejection the exception of the shared executor
     * @return {@code true} if the task of the caller was in the queue
     */
    private boolean withdraw(Task own, Throwable rejection) {
        boolean othersWait;
        boolean removed;
        synchronized (this) {
            othersWait = tasks.peekLast() != own;
            removed = tasks.remove(own);
            active = false;
        }

        if (othersWait) {
            warn("The executor rejected a task. The waiting tasks stay in the queue.", rejection);
        }

        return removed;
    }

    private static void warn(String message, Throwable failure) {
        try {
            LOGGER.log(Level.WARNING, message, failure);
        } catch (RuntimeException | Error ignored) {
            // A log handler can throw an exception. The waiting tasks do not depend on the log.
        }
    }

    /**
     * Throws an exception of any type. A task can throw a checked exception without a declaration.
     */
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void throwUnchecked(Throwable failure) throws T {
        throw (T) failure;
    }

    /** A waiting task. Each task is equal only to itself, even if two tasks have one runnable. */
    private static final class Task {
        private final Runnable runnable;

        Task(Runnable runnable) {
            this.runnable = runnable;
        }
    }

    /** Runs the first waiting task. A worker whose claim fails does nothing. */
    private final class Worker implements Runnable {
        private final AtomicBoolean claimed = new AtomicBoolean();

        /** The thread that sends this worker, or {@code null} after the shared executor returns. */
        private volatile Thread sender = Thread.currentThread();

        /** True after the sender itself runs this worker during its call to the shared executor. */
        private volatile boolean ranInCall;

        /** The task that this worker runs, or {@code null} before the run. */
        private volatile Task task;

        /**
         * Claims this worker, either to run it or to cancel it.
         *
         * @return {@code true} for the first call only
         */
        boolean claim() {
            return claimed.compareAndSet(false, true);
        }

        @Override
        public void run() {
            if (!claim()) {
                return;
            }

            task = takeNext();
            try {
                task.runnable.run();
            } finally {
                if (sender == Thread.currentThread()) {
                    ranInCall = true;
                } else {
                    scheduleNext();
                }
            }
        }
    }
}
