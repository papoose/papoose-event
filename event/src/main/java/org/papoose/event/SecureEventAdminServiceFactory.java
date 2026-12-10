// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.logging.Logger;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.TopicPermission;


/**
 * @version $Revision: $ $Date: $
 */
public class SecureEventAdminServiceFactory extends EventAdminServiceFactory
{
    private final static String CLASS_NAME = SecureEventAdminServiceFactory.class.getName();
    private final static Logger LOGGER = Logger.getLogger(CLASS_NAME);

    public SecureEventAdminServiceFactory(BundleContext context, ExecutorService executor, ScheduledExecutorService scheduledExecutor)
    {
        super(context, executor, scheduledExecutor);
    }

    @Override
    public Object getService(final Bundle bundle, ServiceRegistration registration)
    {
        LOGGER.entering(CLASS_NAME, "getService", new Object[]{ bundle, registration });

        EventAdmin proxy = new EventAdmin()
        {
            public void postEvent(Event event)
            {
                bundle.hasPermission(new TopicPermission(event.getTopic(), TopicPermission.PUBLISH));
                SecureEventAdminServiceFactory.this.postEvent(event);
            }

            public void sendEvent(Event event)
            {
                bundle.hasPermission(new TopicPermission(event.getTopic(), TopicPermission.PUBLISH));
                SecureEventAdminServiceFactory.this.sendEvent(event);
            }
        };

        LOGGER.exiting(CLASS_NAME, "getService", proxy);

        return proxy;
    }

    @Override
    public void ungetService(Bundle bundle, ServiceRegistration registration, Object service)
    {
    }

    @Override
    protected boolean permissionCheck(EventListener listener, Event event)
    {
        LOGGER.entering(CLASS_NAME, "", new Object[]{ listener.getReference(), event });

        boolean result = listener.getReference().getBundle().hasPermission(new TopicPermission(event.getTopic(), TopicPermission.SUBSCRIBE));

        LOGGER.exiting(CLASS_NAME, "", result);

        return result;
    }
}
