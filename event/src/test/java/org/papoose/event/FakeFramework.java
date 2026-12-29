// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleListener;
import org.osgi.framework.Constants;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkListener;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.Version;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Creates framework objects for tests that run without a framework. */
class FakeFramework {
    private final Map<ServiceReference, EventHandler> handlers = new LinkedHashMap<>();
    private final List<FrameworkListener> frameworkListeners = new CopyOnWriteArrayList<>();
    private final List<BundleListener> bundleListeners = new CopyOnWriteArrayList<>();
    private final List<ServiceListener> serviceListeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> contextAction = name -> {};
    private final BundleContext context =
            proxy(
                    BundleContext.class,
                    (proxy, method, arguments) -> {
                        String name = method.getName();
                        contextAction.accept(name);

                        switch (name) {
                            case "addFrameworkListener":
                                frameworkListeners.add((FrameworkListener) arguments[0]);
                                return null;
                            case "removeFrameworkListener":
                                frameworkListeners.remove(arguments[0]);
                                return null;
                            case "addBundleListener":
                                bundleListeners.add((BundleListener) arguments[0]);
                                return null;
                            case "removeBundleListener":
                                bundleListeners.remove(arguments[0]);
                                return null;
                            case "addServiceListener":
                                serviceListeners.add((ServiceListener) arguments[0]);
                                return null;
                            case "removeServiceListener":
                                serviceListeners.remove(arguments[0]);
                                return null;
                            case "createFilter":
                                return filter();
                            case "getService":
                                return handlers.get(arguments[0]);
                            case "getServiceReferences":
                                return EventHandler.class.getName().equals(arguments[0])
                                        ? handlers.keySet().toArray(new ServiceReference[0])
                                        : null;
                            case "ungetService":
                                return true;
                            default:
                                return null;
                        }
                    });
    private volatile Runnable filterAction = () -> {};

    BundleContext getContext() {
        return context;
    }

    /** Returns the framework listeners that are active. The caller can keep the list. */
    List<FrameworkListener> getFrameworkListeners() {
        return new ArrayList<>(frameworkListeners);
    }

    /** Returns the bundle listeners that are active. The caller can keep the list. */
    List<BundleListener> getBundleListeners() {
        return new ArrayList<>(bundleListeners);
    }

    /** Returns the service listeners that are active. The caller can keep the list. */
    List<ServiceListener> getServiceListeners() {
        return new ArrayList<>(serviceListeners);
    }

    /**
     * Sets the action that each filter of this framework runs before it matches.
     *
     * @param filterAction the action to run
     */
    void setFilterAction(Runnable filterAction) {
        this.filterAction = filterAction;
    }

    /**
     * Sets the action that the bundle context runs before each method call. If the action throws an
     * exception, the call has no other effect.
     *
     * @param contextAction the action to run, with the name of the method as its argument
     */
    void setContextAction(Consumer<String> contextAction) {
        this.contextAction = contextAction;
    }

    /**
     * Adds an event handler service with an event filter. A service tracker finds the handler only
     * if the tracker opens after this call.
     *
     * @param topic the event topic of the handler
     * @param handler the event handler
     */
    void addHandler(String topic, EventHandler handler) {
        Map<String, Object> properties = new HashMap<>();
        properties.put(Constants.OBJECTCLASS, new String[] {EventHandler.class.getName()});
        properties.put(EventConstants.EVENT_TOPIC, topic);
        properties.put(EventConstants.EVENT_FILTER, "(a=b)");

        handlers.put(reference(properties), handler);
    }

    private Filter filter() {
        return proxy(
                Filter.class,
                (proxy, method, arguments) -> {
                    filterAction.run();

                    return true;
                });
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
