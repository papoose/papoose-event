// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event.util;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.log.LogService;
import org.osgi.util.tracker.ServiceTracker;


/**
 * @version $Revision: $ $Date: $
 */
public class LogServiceTracker extends ServiceTracker implements LogService
{
    public LogServiceTracker(BundleContext context)
    {
        super(context, LogService.class.getName(), null);
    }

    public void log(int level, String message)
    {
        for (LogService service : getLogServices())
        {
            service.log(level, message);
        }
    }

    public void log(int level, String message, Throwable exception)
    {
        for (LogService service : getLogServices())
        {
            service.log(level, message, exception);
        }
    }

    public void log(ServiceReference sr, int level, String message)
    {
        for (LogService service : getLogServices())
        {
            service.log(sr, level, message);
        }
    }

    public void log(ServiceReference sr, int level, String message, Throwable exception)
    {
        for (LogService service : getLogServices())
        {
            service.log(sr, level, message, exception);
        }
    }

    private final static LogService[] EMPTY = new LogService[0];

    private LogService[] getLogServices()
    {
        LogService[] services = (LogService[]) getServices();

        if (services == null) services = EMPTY;

        return services;
    }
}
