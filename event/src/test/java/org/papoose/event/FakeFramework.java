// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Map;

/** Creates framework objects for tests that run without a framework. */
class FakeFramework {
    private final BundleContext context =
            proxy(BundleContext.class, (proxy, method, arguments) -> null);

    BundleContext getContext() {
        return context;
    }

    /**
     * Creates a service reference.
     *
     * @param properties the service properties, without the service ID
     * @return a service reference with the given properties and a service ID of 1
     */
    static ServiceReference reference(Map<String, Object> properties) {
        return proxy(
                ServiceReference.class,
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "getProperty":
                            return Constants.SERVICE_ID.equals(arguments[0])
                                    ? Long.valueOf(1)
                                    : properties.get(arguments[0]);
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == arguments[0];
                        default:
                            return null;
                    }
                });
    }

    static <T> T proxy(Class<T> type, InvocationHandler handler) {
        Object proxy =
                Proxy.newProxyInstance(
                        FakeFramework.class.getClassLoader(), new Class<?>[] {type}, handler);

        return type.cast(proxy);
    }
}
