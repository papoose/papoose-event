// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event.util;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.log.LogService;
import org.osgi.util.tracker.ServiceTracker;

import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A {@link LogService} that sends each log entry to every tracked log service. If the tracker
 * tracks no log service, a log call does nothing.
 *
 * <p>If a log service throws an exception, the tracker writes a warning to {@code
 * java.util.logging}. It then continues with the next log service.
 */
public class LogServiceTracker extends ServiceTracker implements LogService {
    private static final String CLASS_NAME = LogServiceTracker.class.getName();
    private static final Logger LOGGER = Logger.getLogger(CLASS_NAME);

    /**
     * Creates a tracker for log services. Call {@code open()} before the tracker sends log entries.
     *
     * @param context the bundle context that tracks the log services
     */
    public LogServiceTracker(BundleContext context) {
        super(context, LogService.class.getName(), null);
    }

    @Override
    public void log(int level, String message) {
        forEachLogService(service -> service.log(level, message));
    }

    @Override
    public void log(int level, String message, Throwable exception) {
        forEachLogService(service -> service.log(level, message, exception));
    }

    @Override
    public void log(ServiceReference sr, int level, String message) {
        forEachLogService(service -> service.log(sr, level, message));
    }

    @Override
    public void log(ServiceReference sr, int level, String message, Throwable exception) {
        forEachLogService(service -> service.log(sr, level, message, exception));
    }

    /**
     * Releases a log service. If the release throws an exception, this method logs a warning to
     * {@code java.util.logging}.
     *
     * @param reference the reference of the log service
     * @param service the log service
     */
    @Override
    public void removedService(ServiceReference reference, Object service) {
        try {
            super.removedService(reference, service);
        } catch (RuntimeException | Error e) {
            LOGGER.log(Level.WARNING, "Unable to release log service " + reference, e);
        }
    }

    private void forEachLogService(Consumer<LogService> call) {
        ServiceReference[] references = getServiceReferences();
        if (references == null) {
            return;
        }

        for (ServiceReference reference : references) {
            // The tracker can release a log service while an earlier one runs.
            Object service = getService(reference);
            if (service == null) {
                continue;
            }

            try {
                // The object can have a LogService class from a different class loader.
                call.accept((LogService) service);
            } catch (Throwable t) {
                LOGGER.log(Level.WARNING, "Log service threw exception", t);
            }
        }
    }
}
