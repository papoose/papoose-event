// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.BundleListener;
import org.osgi.framework.Constants;
import org.osgi.framework.Filter;
import org.osgi.framework.FrameworkListener;
import org.osgi.framework.InvalidSyntaxException;
import org.osgi.framework.ServiceListener;
import org.osgi.framework.ServiceReference;
import org.osgi.framework.Version;
import org.osgi.service.event.EventConstants;
import org.osgi.service.event.EventHandler;
import org.osgi.service.log.LogService;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Creates framework objects for tests that run without a framework. */
class FakeFramework {
    /** The only filter that this framework does not accept. */
    static final String INVALID_FILTER = "(";

    private static final String HANDLER_FILTER =
            "(" + Constants.OBJECTCLASS + "=" + EventHandler.class.getName() + ")";
    private final Map<ServiceReference, Object> handlers = new LinkedHashMap<>();
    private final Map<ServiceReference, Map<String, Object>> handlerProperties = new HashMap<>();
    private final Map<ServiceReference, Object> logServices = new LinkedHashMap<>();
    private final List<FrameworkListener> frameworkListeners = new CopyOnWriteArrayList<>();
    private final List<BundleListener> bundleListeners = new CopyOnWriteArrayList<>();
    private final List<ServiceListener> serviceListeners = new CopyOnWriteArrayList<>();
    private final List<ServiceListener> handlerListeners = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> contextAction = name -> {};
    private volatile Consumer<ServiceReference> releaseAction = reference -> {};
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
                                if (arguments.length == 2 && HANDLER_FILTER.equals(arguments[1])) {
                                    handlerListeners.add((ServiceListener) arguments[0]);
                                }

                                return null;
                            case "removeServiceListener":
                                serviceListeners.remove(arguments[0]);
                                handlerListeners.remove(arguments[0]);
                                return null;
                            case "createFilter":
                                if (INVALID_FILTER.equals(arguments[0])) {
                                    throw new InvalidSyntaxException("Invalid", INVALID_FILTER);
                                }

                                return filter();
                            case "getService":
                                return logServices.containsKey(arguments[0])
                                        ? logServices.get(arguments[0])
                                        : handlers.get(arguments[0]);
                            case "getServiceReferences":
                                return references((String) arguments[0]);
                            case "ungetService":
                                releaseAction.accept((ServiceReference) arguments[0]);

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

    /** Returns the active service listeners with a filter for event handler services. */
    List<ServiceListener> getHandlerListeners() {
        return new ArrayList<>(handlerListeners);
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
     * Sets the action that the bundle context runs when it releases a service.
     *
     * @param releaseAction the action to run, with the reference of the service as its argument
     */
    void setReleaseAction(Consumer<ServiceReference> releaseAction) {
        this.releaseAction = releaseAction;
    }

    /**
     * Adds a log service. A service tracker finds the log service only if the tracker opens after
     * this call. The tracker keeps the log services in a hash map. The hash value of the reference
     * is the number of the log services before this call. Thus the tracker calls the log services
     * in the order of the {@code addLogService} calls.
     *
     * @param logService the log service, or an object of a different type
     * @return the reference of the log service
     */
    ServiceReference addLogService(Object logService) {
        String[] objectClass = {LogService.class.getName()};
        Map<String, Object> properties =
                Collections.singletonMap(Constants.OBJECTCLASS, objectClass);
        Integer hash = logServices.size();
        ServiceReference reference = reference(properties, hash);
        logServices.put(reference, logService);

        return reference;
    }

    /**
     * Adds an event handler service with an event filter. A service tracker finds the handler only
     * if the tracker opens after this call.
     *
     * @param topic the event topic of the handler
     * @param handler the event handler
     * @return the reference of the event handler service
     */
    ServiceReference addHandler(String topic, EventHandler handler) {
        Map<String, Object> properties = new HashMap<>();
        properties.put(Constants.OBJECTCLASS, new String[] {EventHandler.class.getName()});
        properties.put(EventConstants.EVENT_TOPIC, topic);
        properties.put(EventConstants.EVENT_FILTER, "(a=b)");

        ServiceReference reference = reference(properties);
        handlers.put(reference, handler);
        handlerProperties.put(reference, properties);

        return reference;
    }

    /**
     * Changes the service object of an event handler service. This method fires no service event.
     *
     * @param reference the reference of the event handler service
     * @param handler the new event handler, an object of a different type, or {@code null} for no
     *     service object
     */
    void setHandler(ServiceReference reference, Object handler) {
        handlers.put(reference, handler);
    }

    /**
     * Changes the event topic of an event handler service. This method fires no service event.
     *
     * @param reference the reference of the event handler service
     * @param topic the new event topic of the handler, or {@code null} for no topic
     */
    void setTopic(ServiceReference reference, String topic) {
        handlerProperties.get(reference).put(EventConstants.EVENT_TOPIC, topic);
    }

    /**
     * Changes the event filter of an event handler service. This method fires no service event.
     *
     * @param reference the reference of the event handler service
     * @param filter the new event filter of the handler
     */
    void setFilter(ServiceReference reference, String filter) {
        handlerProperties.get(reference).put(EventConstants.EVENT_FILTER, filter);
    }

    private ServiceReference[] references(String type) {
        if (EventHandler.class.getName().equals(type)) {
            return handlers.keySet().toArray(new ServiceReference[0]);
        }
        if (LogService.class.getName().equals(type)) {
            return logServices.keySet().toArray(new ServiceReference[0]);
        }

        return null;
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
        return reference(properties, null);
    }

    /**
     * Creates a service reference with a given hash value.
     *
     * @param hash the hash value, or {@code null} for the identity hash value
     */
    private static ServiceReference reference(Map<String, Object> properties, Integer hash) {
        return proxy(
                ServiceReference.class,
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "getProperty":
                            return Constants.SERVICE_ID.equals(arguments[0])
                                    ? Long.valueOf(1)
                                    : properties.get(arguments[0]);
                        case "hashCode":
                            return hash == null ? System.identityHashCode(proxy) : hash;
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
