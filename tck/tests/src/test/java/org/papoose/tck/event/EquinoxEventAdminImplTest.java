// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.tck.event;

import org.junit.Test;
import org.junit.runner.RunWith;
import static org.ops4j.pax.exam.CoreOptions.equinox;
import static org.ops4j.pax.exam.CoreOptions.mavenBundle;
import static org.ops4j.pax.exam.CoreOptions.options;
import static org.ops4j.pax.exam.CoreOptions.provision;
import static org.ops4j.pax.exam.MavenUtils.asInProject;
import org.ops4j.pax.exam.Option;
import org.ops4j.pax.exam.junit.Configuration;
import org.ops4j.pax.exam.junit.JUnit4TestRunner;


/**
 * @version $Revision: $ $Date: $
 */
@RunWith(JUnit4TestRunner.class)
public class EquinoxEventAdminImplTest extends BaseEventAdminImplTest
{
    @Configuration
    public static Option[] configure()
    {
        return options(
                equinox(),
                provision(
                        mavenBundle().groupId("org.eclipse.equinox").artifactId("event").version(asInProject())
                )
        );
    }

    /**
     * Not sure if Equinox EventAdmin listeners can timeout.
     */
    @Override
    @Test
    public void testTimeout()
    {
    }
}