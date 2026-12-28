// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.After;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventAdmin;
import org.osgi.service.event.TopicPermission;

import java.security.Permission;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/** Tests the publish permission check of {@link SecureEventAdminServiceFactory}. */
public class SecureEventAdminServiceFactoryTest {
    private static final Event ALLOWED = new Event("a/b", Collections.emptyMap());
    private static final Event DENIED = new Event("a/c", Collections.emptyMap());

    private final FakeFramework framework = new FakeFramework();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduledExecutor = Executors.newScheduledThreadPool(1);
    private final RecordingFactory factory = new RecordingFactory();

    @After
    public void after() {
        executor.shutdownNow();
        scheduledExecutor.shutdownNow();
    }

    @Test
    public void testPostWithoutPermission() {
        EventAdmin eventAdmin = eventAdmin();

        assertThrows(SecurityException.class, () -> eventAdmin.postEvent(DENIED));

        assertEquals(0, factory.posted);
    }

    @Test
    public void testSendWithoutPermission() {
        EventAdmin eventAdmin = eventAdmin();

        assertThrows(SecurityException.class, () -> eventAdmin.sendEvent(DENIED));

        assertEquals(0, factory.sent);
    }

    @Test
    public void testPostWithPermission() {
        EventAdmin eventAdmin = eventAdmin();

        eventAdmin.postEvent(ALLOWED);

        assertEquals(1, factory.posted);
    }

    @Test
    public void testSendWithPermission() {
        EventAdmin eventAdmin = eventAdmin();

        eventAdmin.sendEvent(ALLOWED);

        assertEquals(1, factory.sent);
    }

    /** Returns the service of a bundle that has permission to publish only the topic a/b. */
    private EventAdmin eventAdmin() {
        Permission granted = new TopicPermission("a/b", TopicPermission.PUBLISH);
        Bundle bundle =
                FakeFramework.proxy(
                        Bundle.class,
                        (proxy, method, arguments) ->
                                "hasPermission".equals(method.getName())
                                        ? (Object) granted.implies((Permission) arguments[0])
                                        : "test");

        return (EventAdmin) factory.getService(bundle, null);
    }

    /** Counts the events that pass the permission check. */
    private class RecordingFactory extends SecureEventAdminServiceFactory {
        private int posted;
        private int sent;

        RecordingFactory() {
            super(framework.getContext(), executor, scheduledExecutor);
        }

        @Override
        void postEvent(Event event) {
            posted++;
        }

        @Override
        void sendEvent(Event event) {
            sent++;
        }
    }
}
