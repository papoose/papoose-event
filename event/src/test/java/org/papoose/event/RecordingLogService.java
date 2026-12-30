// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.ServiceReference;
import org.osgi.service.log.LogService;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/** Records each log entry in a queue, and then runs an action. */
class RecordingLogService implements LogService {
    private final BlockingQueue<Entry> entries = new LinkedBlockingQueue<>();
    private final Runnable action;

    RecordingLogService() {
        this(() -> {});
    }

    /**
     * Creates a log service.
     *
     * @param action the action that each log call runs after it records the entry
     */
    RecordingLogService(Runnable action) {
        this.action = action;
    }

    /** Returns the entries that this log service got. The queue is live. */
    BlockingQueue<Entry> getEntries() {
        return entries;
    }

    @Override
    public void log(int level, String message) {
        log(null, level, message, null);
    }

    @Override
    public void log(int level, String message, Throwable exception) {
        log(null, level, message, exception);
    }

    @Override
    public void log(ServiceReference reference, int level, String message) {
        log(reference, level, message, null);
    }

    @Override
    public void log(ServiceReference reference, int level, String message, Throwable exception) {
        entries.add(new Entry(reference, level, exception));

        action.run();
    }

    /** A log entry. */
    static class Entry {
        final ServiceReference reference;
        final int level;
        final Throwable exception;

        Entry(ServiceReference reference, int level, Throwable exception) {
            this.reference = reference;
            this.level = level;
            this.exception = exception;
        }
    }
}
