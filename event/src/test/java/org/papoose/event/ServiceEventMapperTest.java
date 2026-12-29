// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceEvent;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventConstants;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Tests the topic and the properties of the events that {@link ServiceEventMapper} posts. */
public class ServiceEventMapperTest {
    private static final String[] OBJECT_CLASS = {"a.First", "a.Second"};

    private final RecordingEventAdmin eventAdmin =
            new RecordingEventAdmin(new FakeFramework().getContext());
    private final ServiceEventMapper mapper = new ServiceEventMapper(eventAdmin);

    @Test
    public void testObjectClassWithoutPid() {
        Event event = post(ServiceEvent.REGISTERED, null);

        assertObjectClass(event);
        assertNull(event.getProperty(EventConstants.SERVICE_PID));
    }

    @Test
    public void testObjectClassWithStringPid() {
        Event event = post(ServiceEvent.REGISTERED, "pid");

        assertObjectClass(event);
        assertEquals("pid", event.getProperty(EventConstants.SERVICE_PID));
    }

    @Test
    public void testObjectClassWithArrayPid() {
        Event event = post(ServiceEvent.REGISTERED, new String[] {"pid.1", "pid.2"});

        assertObjectClass(event);
    }

    @Test
    public void testObjectClassWithCollectionPid() {
        List<String> pids = Arrays.asList("pid.1", "pid.2");

        Event event = post(ServiceEvent.REGISTERED, pids);

        assertObjectClass(event);
        assertEquals(pids, event.getProperty(EventConstants.SERVICE_PID));
    }

    @Test
    public void testCollectionPidIsCopied() {
        List<String> pids = new ArrayList<>(Arrays.asList("pid.1", "pid.2"));

        Event event = post(ServiceEvent.REGISTERED, pids);
        pids.clear();

        List<String> expected = Arrays.asList("pid.1", "pid.2");
        assertEquals(expected, event.getProperty(EventConstants.SERVICE_PID));
    }

    @Test
    public void testEventIsPostedIfCollectionPidCannotBeCopied() {
        List<String> pids =
                new ArrayList<String>() {
                    @Override
                    public Object[] toArray() {
                        throw new ConcurrentModificationException();
                    }
                };

        Event event = post(ServiceEvent.REGISTERED, pids);

        assertObjectClass(event);
        assertNull(event.getProperty(EventConstants.SERVICE_PID));
    }

    @Test
    public void testTopics() {
        String prefix = "org/osgi/framework/ServiceEvent/";

        assertEquals(prefix + "REGISTERED", post(ServiceEvent.REGISTERED, null).getTopic());
        assertEquals(prefix + "MODIFIED", post(ServiceEvent.MODIFIED, null).getTopic());
        assertEquals(prefix + "UNREGISTERING", post(ServiceEvent.UNREGISTERING, null).getTopic());
    }

    @Test
    public void testUnknownTypeIsIgnored() {
        ServiceReference reference = FakeFramework.reference(new HashMap<>());

        mapper.serviceChanged(new ServiceEvent(ServiceEvent.MODIFIED_ENDMATCH, reference));

        assertEquals(0, eventAdmin.getEvents().size());
    }

    private Event post(int type, Object pid) {
        Map<String, Object> properties = new HashMap<>();
        properties.put(Constants.OBJECTCLASS, OBJECT_CLASS);
        properties.put(Constants.SERVICE_PID, pid);

        ServiceReference reference = FakeFramework.reference(properties);
        ServiceEvent serviceEvent = new ServiceEvent(type, reference);
        eventAdmin.getEvents().clear();

        mapper.serviceChanged(serviceEvent);

        assertEquals(1, eventAdmin.getEvents().size());
        Event event = eventAdmin.getEvents().get(0);
        assertSame(serviceEvent, event.getProperty(EventConstants.EVENT));
        assertSame(reference, event.getProperty(EventConstants.SERVICE));
        assertEquals(1L, event.getProperty(EventConstants.SERVICE_ID));

        return event;
    }

    private static void assertObjectClass(Event event) {
        Object objectClass = event.getProperty(EventConstants.SERVICE_OBJECTCLASS);

        assertEquals(String[].class, objectClass == null ? null : objectClass.getClass());
        assertArrayEquals(OBJECT_CLASS, (String[]) objectClass);
    }
}
