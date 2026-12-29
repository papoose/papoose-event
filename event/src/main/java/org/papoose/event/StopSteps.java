// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

/**
 * Runs a sequence of steps, for example the steps of a stop. Each step runs, even if an earlier
 * step throws an exception. Call {@link #run} for each step, and then call {@link #throwFailure}.
 */
class StopSteps {
    /**
     * Runs a step and catches its exception.
     *
     * @param step the step
     * @param failure the first exception of the earlier steps, or {@code null}
     * @return the first exception of all steps until now, or {@code null}. A later exception is a
     *     suppressed exception of the first one.
     */
    static Throwable run(Runnable step, Throwable failure) {
        try {
            step.run();
        } catch (RuntimeException | Error e) {
            if (failure == null) {
                return e;
            }

            // A Throwable cannot suppress itself.
            if (e != failure) {
                failure.addSuppressed(e);
            }
        }

        return failure;
    }

    /**
     * Throws the first exception of the steps. If no step threw an exception, this method does
     * nothing.
     *
     * @param failure the result of the last {@link #run} call
     */
    static void throwFailure(Throwable failure) {
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    private StopSteps() {}
}
