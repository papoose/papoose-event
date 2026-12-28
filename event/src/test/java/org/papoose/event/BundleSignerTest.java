// SPDX-FileCopyrightText: the original author or authors
// SPDX-License-Identifier: Apache-2.0

package org.papoose.event;

import static org.junit.Assert.assertEquals;

import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleEvent;
import org.osgi.framework.FrameworkEvent;
import org.osgi.service.event.EventConstants;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Tests the signer property of the events that the bundle and framework event mappers post. */
public class BundleSignerTest {
    private static final String CERTIFICATE_ONE =
            "-----BEGIN CERTIFICATE-----\n"
                    + "MIIBQzCB6qADAgECAgkA4TtXneR9lpUwCgYIKoZIzj0EAwIwFTETMBEGA1UEAxMK\n"
                    + "U2lnbmVyIE9uZTAgFw0yNjEyMjgwMTAwNTZaGA8yMTI2MTIwNDAxMDA1NlowFTET\n"
                    + "MBEGA1UEAxMKU2lnbmVyIE9uZTBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABI3W\n"
                    + "vC/yJq2e0HWouzJF15wFtmsKyDDME/ldun5KyD5jeooQODSBErMiP4Ykktmh3Zar\n"
                    + "tgiOYhRj7bwh5iyMZzqjITAfMB0GA1UdDgQWBBSXpPnMWkQW+yOb3NvXnK6Dx1iM\n"
                    + "RjAKBggqhkjOPQQDAgNIADBFAiBpf9jjP7XcFgfsFx0NOhCMZiN2lFEU40HD9NeY\n"
                    + "HicE5gIhAP39DIXh3s76FK8o8dOiravQkSwLiHT0ak4w+ASP2hBc\n"
                    + "-----END CERTIFICATE-----\n";
    private static final String CERTIFICATE_TWO =
            "-----BEGIN CERTIFICATE-----\n"
                    + "MIIBRDCB6qADAgECAgkA+Zsfg+lEpGAwCgYIKoZIzj0EAwIwFTETMBEGA1UEAxMK\n"
                    + "U2lnbmVyIFR3bzAgFw0yNjEyMjgwMTAwNTdaGA8yMTI2MTIwNDAxMDA1N1owFTET\n"
                    + "MBEGA1UEAxMKU2lnbmVyIFR3bzBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABG6m\n"
                    + "Vsxni4aNDIQL1+OUdsttaDMXghUBJ6h9Z4VaHIsePsQiAhuiM6agWKtd/lGlvgKK\n"
                    + "dGEUFLpnYwVpDFsXCkCjITAfMB0GA1UdDgQWBBTemM9XTLCoMBRQv869KgI36mv6\n"
                    + "JTAKBggqhkjOPQQDAgNJADBGAiEAlOD4L3THGPUEkNYsBV8LUfQ3+ZeiPNop31PJ\n"
                    + "hYI0SpoCIQDNhrOb0OMq3G2ETxe65C61WzDV0CFZ7WddHM2+9lLbvA==\n"
                    + "-----END CERTIFICATE-----\n";

    private final RecordingEventAdmin eventAdmin =
            new RecordingEventAdmin(new FakeFramework().getContext());

    @Test
    public void testBundleEventWithOneSigner() throws Exception {
        postBundleEvent(bundle(CERTIFICATE_ONE));

        assertEquals("CN=Signer One", getSigner());
    }

    @Test
    public void testBundleEventWithTwoSigners() throws Exception {
        postBundleEvent(bundle(CERTIFICATE_ONE, CERTIFICATE_TWO));

        assertEquals(new HashSet<>(Arrays.asList("CN=Signer One", "CN=Signer Two")), getSigner());
    }

    @Test
    public void testFrameworkEventWithOneSigner() throws Exception {
        postFrameworkEvent(bundle(CERTIFICATE_ONE));

        assertEquals("CN=Signer One", getSigner());
    }

    @Test
    public void testFrameworkEventWithTwoSigners() throws Exception {
        postFrameworkEvent(bundle(CERTIFICATE_ONE, CERTIFICATE_TWO));

        assertEquals(new HashSet<>(Arrays.asList("CN=Signer One", "CN=Signer Two")), getSigner());
    }

    private void postBundleEvent(Bundle bundle) {
        new BundleEventMapper(eventAdmin)
                .bundleChanged(new BundleEvent(BundleEvent.STARTED, bundle));
    }

    private void postFrameworkEvent(Bundle bundle) {
        new FrameworkEventMapper(eventAdmin)
                .frameworkEvent(new FrameworkEvent(FrameworkEvent.STARTED, bundle, null));
    }

    private Object getSigner() {
        assertEquals(1, eventAdmin.getEvents().size());

        return eventAdmin.getEvents().get(0).getProperty(EventConstants.BUNDLE_SIGNER);
    }

    private static Bundle bundle(String... certificates) throws CertificateException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        Map<X509Certificate, List<X509Certificate>> signers = new HashMap<>();
        for (String certificate : certificates) {
            byte[] bytes = certificate.getBytes(StandardCharsets.US_ASCII);
            InputStream stream = new ByteArrayInputStream(bytes);
            X509Certificate signer = (X509Certificate) factory.generateCertificate(stream);
            signers.put(signer, Collections.singletonList(signer));
        }

        return FakeFramework.bundle(signers);
    }
}
