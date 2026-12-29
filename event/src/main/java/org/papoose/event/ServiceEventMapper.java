// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.AllServiceListener;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventConstants;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Dictionary;
import java.util.Hashtable;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Posts each service event as an Event Admin event. The event topic is {@code
 * org/osgi/framework/ServiceEvent/} followed by the event type.
 */
class ServiceEventMapper implements AllServiceListener {
    private static final String CLASS_NAME = ServiceEventMapper.class.getName();
    private static final Logger LOGGER = Logger.getLogger(CLASS_NAME);
    private final EventAdminServiceFactory eventAdmin;

    ServiceEventMapper(EventAdminServiceFactory eventAdmin) {
        assert eventAdmin != null;

        this.eventAdmin = eventAdmin;
    }

    public void serviceChanged(ServiceEvent serviceEvent) {
        String topic;
        switch (serviceEvent.getType()) {
            case ServiceEvent.REGISTERED:
                topic = "org/osgi/framework/ServiceEvent/REGISTERED";
                break;
            case ServiceEvent.MODIFIED:
                topic = "org/osgi/framework/ServiceEvent/MODIFIED";
                break;
            case ServiceEvent.UNREGISTERING:
                topic = "org/osgi/framework/ServiceEvent/UNREGISTERING";
                break;
            default:
                return;
        }

        Dictionary<String, Object> properties = new Hashtable<>();

        properties.put(EventConstants.EVENT, serviceEvent);

        ServiceReference reference = serviceEvent.getServiceReference();
        properties.put(EventConstants.SERVICE, reference);
        properties.put(EventConstants.SERVICE_ID, reference.getProperty(Constants.SERVICE_ID));

        Object servicePid = reference.getProperty(Constants.SERVICE_PID);
        if (servicePid instanceof String) {
            properties.put(EventConstants.SERVICE_PID, servicePid);
        } else if (servicePid instanceof String[]) {
            properties.put(EventConstants.SERVICE_PID, Arrays.asList((String[]) servicePid));
        } else if (servicePid instanceof Collection) {
            try {
                Collection<?> pids = (Collection<?>) servicePid;
                properties.put(EventConstants.SERVICE_PID, new ArrayList<>(pids));
            } catch (RuntimeException e) {
                // The service owner can change the collection during the copy.
                LOGGER.log(Level.WARNING, "Unable to copy the service.pid of " + reference, e);
            }
        }

        properties.put(
                EventConstants.SERVICE_OBJECTCLASS, reference.getProperty(Constants.OBJECTCLASS));

        Event event = new Event(topic, properties);

        if (LOGGER.isLoggable(Level.FINEST)) {
            LOGGER.finest("Posting event " + event);
        }

        eventAdmin.postEvent(event);
    }
}
