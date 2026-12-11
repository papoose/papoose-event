// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.tck.bundles.bundle;

import org.osgi.framework.BundleActivator;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;
import org.osgi.service.event.Event;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.papoose.test.bundles.share.Share;

import java.util.Dictionary;
import java.util.Hashtable;

/**
 * The activator of a test bundle. On start, it registers an {@link EventHandler} for the topic
 * {@code test/*}. The handler puts each event into the {@link Share} service with the key {@code
 * EVENT}.
 */
public class Activator implements BundleActivator {
    @Override
    public void start(final BundleContext context) throws Exception {
        ServiceReference shareReference = context.getServiceReference(Share.class.getName());
        final Share share = (Share) context.getService(shareReference);

        Dictionary<String, Object> properties = new Hashtable<>();
        properties.put(EventConstants.EVENT_TOPIC, "test/*");

        context.registerService(
                EventHandler.class.getName(),
                new EventHandler() {
                    public void handleEvent(Event event) {
                        share.put("EVENT", event);
                    }
                },
                properties);
    }

    @Override
    public void stop(BundleContext context) throws Exception {
        // normally one would be symmetric and unregister service but,
        // we are testing the service's ability to catch this
    }
}
