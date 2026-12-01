package com.example.hms.service.integration;

import com.example.hms.model.integration.Dhis2AuthMode;
import org.apache.hc.client5.http.DnsResolver;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The DHIS2 push connects only to an address that passed the outbound rule in the
 * lookup the connection itself uses: a name that answers with an internal address
 * at push time is never connected to, whatever it answered when it was checked.
 */
@DisplayName("DHIS2 push: the connection's own lookup is checked")
class DhisHttpClientPinnedLookupTest {

    /** A name that answers with an internal address, and counts how often it is asked. */
    private static final class InternalAnswer implements DnsResolver {
        final AtomicInteger lookups = new AtomicInteger();

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            lookups.incrementAndGet();
            return new InetAddress[] {InetAddress.getByAddress(host, new byte[] {10, 0, 0, 5})};
        }

        @Override
        public String resolveCanonicalHostname(String host) {
            return host;
        }
    }

    @Test
    @DisplayName("a base URL whose name now answers with an internal address is not connected to")
    void aNameAnsweringWithAnInternalAddressIsNeverConnectedTo() {
        InternalAnswer dns = new InternalAnswer();
        DhisHttpClient client = new DhisHttpClient(DhisHttpClient.buildHttpClient(1, 1, dns), name -> "token");

        DhisHttpResponse response = client.postDataValueSet("https://dhis2.example.org", Dhis2AuthMode.PAT,
            "DHIS2_TOKEN", "<adx/>", UUID.randomUUID());

        assertThat(dns.lookups.get()).isPositive();
        assertThat(response.httpStatus()).isZero();
        assertThat(response.body()).contains("non-public address");
    }
}
