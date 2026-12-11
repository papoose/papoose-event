// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.tck.event;

import static org.ops4j.pax.exam.CoreOptions.mavenBundle;
import static org.ops4j.pax.exam.CoreOptions.options;
import static org.ops4j.pax.exam.CoreOptions.systemProperty;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.ops4j.pax.exam.Configuration;
import org.ops4j.pax.exam.Option;
import org.ops4j.pax.exam.junit.PaxExam;

/** */
@RunWith(PaxExam.class)
public class FelixEventAdminImplTest extends BaseEventAdminImplTest {
    /**
     * Felix reads its handler timeout once at startup, so the lower timeout that testTimeout needs
     * applies to the whole class. Every other handler here returns within 100ms.
     */
    @Configuration
    public Option[] configure() {
        return options(
                baseOptions(),
                systemProperty("org.apache.felix.eventadmin.Timeout").value("200"),
                mavenBundle()
                        .groupId("org.apache.felix")
                        .artifactId("org.apache.felix.eventadmin")
                        .versionAsInProject());
    }

    @Test
    public void testWildcard() {
        // https://issues.apache.org/jira/browse/FELIX-2422
    }
}
