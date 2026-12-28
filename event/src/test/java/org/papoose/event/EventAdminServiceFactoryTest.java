// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;
import org.osgi.service.event.Event;

import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/** Tests the lifecycle of {@link EventAdminServiceFactory} and the events that it delivers. */
public class EventAdminServiceFactoryTest {
    private final FakeFramework framework = new FakeFramework();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService scheduledExecutor = Executors.newScheduledThreadPool(1);
    private final EventAdminServiceFactory factory =
            new EventAdminServiceFactory(framework.getContext(), executor, scheduledExecutor);

    @After
    public void after() {
        executor.shutdownNow();
        scheduledExecutor.shutdownNow();
    }

    @Test
    public void testStopDuringPost() {
        AtomicBoolean stopped = new AtomicBoolean();
        framework.setFilterAction(
                () -> {
                    if (stopped.compareAndSet(false, true)) {
                        factory.stop();
                    }
                });
        framework.addHandler("a/b", event -> {});
        framework.addHandler("a/b", event -> {});
        framework.addHandler("a/*", event -> {});
        framework.addHandler("a/*", event -> {});
        factory.start();

        factory.postEvent(new Event("a/b", Collections.emptyMap()));

        assertTrue(stopped.get());
    }
}
