// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.TopicPermission;

/**
 */
public class SecureEventAdminServiceFactory extends EventAdminServiceFactory
{
    public SecureEventAdminServiceFactory(BundleContext context, ExecutorService executor, ScheduledExecutorService scheduledExecutor)
    {
        super(context, executor, scheduledExecutor);
    }

    @Override
    public Object getService(final Bundle bundle, ServiceRegistration registration)
    {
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

        return proxy;
    }

    @Override
    public void ungetService(Bundle bundle, ServiceRegistration registration, Object service)
    {
    }

    @Override
    protected boolean permissionCheck(EventListener listener, Event event)
    {
        boolean result = listener.getReference().getBundle().hasPermission(new TopicPermission(event.getTopic(), TopicPermission.SUBSCRIBE));

        return result;
    }
}
