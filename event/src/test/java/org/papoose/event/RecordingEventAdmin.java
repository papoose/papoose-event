// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.BundleContext;
import org.osgi.service.event.Event;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

/** An event admin factory that keeps each posted event and delivers none. */
class RecordingEventAdmin extends EventAdminServiceFactory {
    private final List<Event> events = new ArrayList<>();

    RecordingEventAdmin(BundleContext context) {
        super(context, Executors.newCachedThreadPool(), Executors.newScheduledThreadPool(0));
    }

    @Override
    void postEvent(Event event) {
        events.add(event);
    }

    List<Event> getEvents() {
        return events;
    }
}
