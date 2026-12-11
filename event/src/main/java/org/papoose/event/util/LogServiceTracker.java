// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event.util;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.log.LogService;
import org.osgi.util.tracker.ServiceTracker;

/**
 * A {@link LogService} that sends each log entry to every tracked log service. If the tracker
 * tracks no log service, a log call does nothing.
 */
public class LogServiceTracker extends ServiceTracker implements LogService {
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
        for (LogService service : getLogServices()) {
            service.log(level, message);
        }
    }

    @Override
    public void log(int level, String message, Throwable exception) {
        for (LogService service : getLogServices()) {
            service.log(level, message, exception);
        }
    }

    @Override
    public void log(ServiceReference sr, int level, String message) {
        for (LogService service : getLogServices()) {
            service.log(sr, level, message);
        }
    }

    @Override
    public void log(ServiceReference sr, int level, String message, Throwable exception) {
        for (LogService service : getLogServices()) {
            service.log(sr, level, message, exception);
        }
    }

    private static final LogService[] EMPTY = new LogService[0];

    private LogService[] getLogServices() {
        LogService[] services = (LogService[]) getServices();

        if (services == null) {
            services = EMPTY;
        }

        return services;
    }
}
