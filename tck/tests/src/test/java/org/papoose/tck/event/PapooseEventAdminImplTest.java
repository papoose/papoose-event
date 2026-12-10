// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.tck.event;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.After;
import org.junit.Before;
import org.junit.runner.RunWith;
import static org.ops4j.pax.exam.CoreOptions.equinox;
import static org.ops4j.pax.exam.CoreOptions.felix;
import static org.ops4j.pax.exam.CoreOptions.knopflerfish;
import static org.ops4j.pax.exam.CoreOptions.mavenBundle;
import static org.ops4j.pax.exam.CoreOptions.options;
import static org.ops4j.pax.exam.CoreOptions.provision;
import static org.ops4j.pax.exam.MavenUtils.asInProject;
import org.ops4j.pax.exam.Option;
import org.ops4j.pax.exam.junit.Configuration;
import org.ops4j.pax.exam.junit.JUnit4TestRunner;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.event.EventAdmin;

import org.papoose.event.EventAdminServiceFactory;


/**
 * @version $Revision: $ $Date: $
 */
@RunWith(JUnit4TestRunner.class)
public class PapooseEventAdminImplTest extends BaseEventAdminImplTest
{
    private ExecutorService executor;
    private ScheduledExecutorService scheduledExecutor;
    private EventAdminServiceFactory eventAdmin;
    private ServiceRegistration sr;

    @Configuration
    public static Option[] configure()
    {
        return options(
                equinox(),
                felix(),
                knopflerfish(),
                // papoose(),
                provision(
                        mavenBundle().groupId("org.papoose.cmpn").artifactId("papoose-event").version(asInProject())
                )
        );
    }

    @Override
    protected void lowerTimeout()
    {
        eventAdmin.setTimeout(100);
        eventAdmin.setTimeUnit(TimeUnit.MILLISECONDS);
    }

    @Before
    public void before()
    {
        executor = Executors.newFixedThreadPool(5);
        scheduledExecutor = Executors.newScheduledThreadPool(2);
        eventAdmin = new EventAdminServiceFactory(bundleContext, executor, scheduledExecutor);

        eventAdmin.start();

        sr = bundleContext.registerService(EventAdmin.class.getName(), eventAdmin, null);
    }

    @After
    public void after()
    {
        sr.unregister();

        eventAdmin.stop();

        executor.shutdown();
        scheduledExecutor.shutdown();
    }
}
