// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.Constants;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.Version;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.security.cert.X509Certificate;
import java.util.List;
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

    /**
     * Creates a bundle.
     *
     * @param signers the signer certificates of the bundle, with the chain of each
     * @return a bundle with an ID of 1, the symbolic name {@code test} and version 1.0.0
     */
    static Bundle bundle(Map<X509Certificate, List<X509Certificate>> signers) {
        return proxy(
                Bundle.class,
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "getBundleId":
                            return 1L;
                        case "getSymbolicName":
                            return "test";
                        case "getVersion":
                            return new Version(1, 0, 0);
                        case "getSignerCertificates":
                            return signers;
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
