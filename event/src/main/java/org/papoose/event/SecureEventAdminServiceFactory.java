// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.TopicPermission;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;

/**
 * An {@link EventAdminServiceFactory} that delivers an event to a handler only if the bundle of the
 * handler has {@link TopicPermission#SUBSCRIBE} permission for the event topic. The service throws
 * a {@link SecurityException} if the bundle that got it does not have {@link
 * TopicPermission#PUBLISH} permission for the event topic.
 */
public class SecureEventAdminServiceFactory extends EventAdminServiceFactory {
    /**
     * Creates a factory. Call {@link #start()} before the factory delivers events.
     *
     * @param context the bundle context that tracks handlers and registers listeners
     * @param executor the executor that calls the event handlers
     * @param scheduledExecutor the executor that runs the handler timeouts
     * @throws IllegalArgumentException if an argument is {@code null}
     */
    public SecureEventAdminServiceFactory(
            BundleContext context,
            ExecutorService executor,
            ScheduledExecutorService scheduledExecutor) {
        super(context, executor, scheduledExecutor);
    }

    @Override
    public Object getService(final Bundle bundle, ServiceRegistration registration) {
        EventAdmin proxy =
                new EventAdmin() {
                    public void postEvent(Event event) {
                        checkPublish(bundle, event);
                        SecureEventAdminServiceFactory.this.postEvent(event);
                    }

                    public void sendEvent(Event event) {
                        checkPublish(bundle, event);
                        SecureEventAdminServiceFactory.this.sendEvent(event);
                    }
                };

        return proxy;
    }

    @Override
    public void ungetService(Bundle bundle, ServiceRegistration registration, Object service) {}

    @Override
    protected boolean permissionCheck(EventListener listener, Event event) {
        boolean result =
                listener.getReference()
                        .getBundle()
                        .hasPermission(
                                new TopicPermission(event.getTopic(), TopicPermission.SUBSCRIBE));

        return result;
    }

    private static void checkPublish(Bundle bundle, Event event) {
        String topic = event.getTopic();
        TopicPermission permission = new TopicPermission(topic, TopicPermission.PUBLISH);

        if (!bundle.hasPermission(permission)) {
            throw new SecurityException("Bundle " + bundle + " cannot publish to topic " + topic);
        }
    }
}
