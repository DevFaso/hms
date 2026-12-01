package com.example.hms.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The audit trail records where a request came from: the address the proxies report, not the proxy's own, and
 * nothing that is not an address. One rule for every row: no class reads the connection's address on its own.
 */
class ClientAddressTest {

    private static MockHttpServletRequest from(String peer, String forwardedFor) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        if (forwardedFor != null) {
            request.addHeader("X-Forwarded-For", forwardedFor);
        }
        return request;
    }

    @org.junit.jupiter.api.AfterEach
    void noExtraHops() {
        ClientAddress.trustAlso(List.of());
        ClientAddress.readPlatformHeader(null);
    }

    @Test
    @DisplayName("QA D4800: an edge configured as a CIDR block is skipped, so the client it forwarded is the answer")
    void aConfiguredEdgeBlock() {
        // Our hop appended the edge's address after the client's: the edge's is the right-most public entry.
        MockHttpServletRequest request = from("fd12:a9af::1", "203.0.113.7, 41.203.10.7, 198.51.101.65");
        assertThat(ClientAddress.of(request)).isEqualTo("198.51.101.65");

        ClientAddress.trustAlso(List.of("198.51.100.0/23"));
        assertThat(ClientAddress.of(request)).isEqualTo("41.203.10.7");
        assertThat(ClientAddress.isOurOwn("198.51.100.1")).isTrue();
        assertThat(ClientAddress.isOurOwn("198.51.102.1")).isFalse();
        assertThat(ClientAddress.isConfigured()).isTrue();
    }

    @Test
    @DisplayName("CIDR blocks: IPv4 and IPv6, any prefix length; a malformed block trusts nothing and looks up no name")
    void cidrBlocks() {
        ClientAddress.trustAlso(List.of("2001:db8:ab00::/40", "203.0.113.128/25", "dead/8", "10.0.0.0/33",
            "not-an-address/8", "198.51.100.7/32"));
        assertThat(ClientAddress.isOurOwn("2001:db8:abff::1")).isTrue();
        assertThat(ClientAddress.isOurOwn("2001:db8:ac00::1")).isFalse();
        assertThat(ClientAddress.isOurOwn("203.0.113.200")).isTrue();
        assertThat(ClientAddress.isOurOwn("203.0.113.127")).isFalse();
        assertThat(ClientAddress.isOurOwn("198.51.100.7")).isTrue();
        assertThat(ClientAddress.isOurOwn("198.51.100.8")).isFalse();
        assertThat(ClientAddress.literalBytes("dead")).isNull();
    }

    @Test
    @DisplayName("QA D4800: the edge's own client header is read only behind our hops, and only for an address not ours")
    void thePlatformHeader() {
        MockHttpServletRequest behindEdge = from("fd12:a9af::1", "198.51.101.65");
        behindEdge.addHeader("X-Real-IP", "41.203.10.7");
        // Not configured: the header is not read.
        assertThat(ClientAddress.of(behindEdge)).isEqualTo("198.51.101.65");
        assertThat(ClientAddress.isConfigured()).isFalse();

        ClientAddress.readPlatformHeader(" X-Real-IP ");
        assertThat(ClientAddress.of(behindEdge)).isEqualTo("41.203.10.7");

        // A direct connection: its own address, whatever the header says.
        MockHttpServletRequest direct = from("41.203.10.9", null);
        direct.addHeader("X-Real-IP", "203.0.113.7");
        assertThat(ClientAddress.of(direct)).isEqualTo("41.203.10.9");

        // Our own address, or not an address, in the header: the forwarded rule decides.
        MockHttpServletRequest ownInHeader = from("10.0.0.5", "41.203.10.8, 10.0.0.3");
        ownInHeader.addHeader("X-Real-IP", "10.0.0.3");
        assertThat(ClientAddress.of(ownInHeader)).isEqualTo("41.203.10.8");
        MockHttpServletRequest junk = from("10.0.0.5", "41.203.10.8");
        junk.addHeader("X-Real-IP", "<b>");
        assertThat(ClientAddress.of(junk)).isEqualTo("41.203.10.8");

        // A header holding a configured edge is not the client either.
        ClientAddress.trustAlso(List.of("198.51.100.0/23"));
        MockHttpServletRequest edgeInHeader = from("fd12:a9af::1", "41.203.10.7, 198.51.101.65");
        edgeInHeader.addHeader("X-Real-IP", "198.51.101.65");
        assertThat(ClientAddress.of(edgeInHeader)).isEqualTo("41.203.10.7");
    }

    @Test
    @DisplayName("behind our own hops: the address the outermost of them recorded")
    void theAddressOurOwnHopRecorded() {
        assertThat(ClientAddress.of(from("10.0.0.5", "41.203.10.7, 10.0.0.3"))).isEqualTo("41.203.10.7");
        assertThat(ClientAddress.of(from("fd12:a9af::1", "2001:db8::7, fd12:a9af::9"))).isEqualTo("2001:db8::7");
        assertThat(ClientAddress.of(from("127.0.0.1", " 41.203.10.7 "))).isEqualTo("41.203.10.7");
    }

    @Test
    @DisplayName("an entry the caller put in front is never the answer")
    void whatTheCallerSentIsNotBelieved() {
        // Each hop appends what it saw: the caller's own entries are to the left of it.
        assertThat(ClientAddress.of(from("10.0.0.5", "203.0.113.7, 41.203.10.7, 10.0.0.5")))
            .isEqualTo("41.203.10.7");
        assertThat(ClientAddress.of(from("10.0.0.5", "203.0.113.7, 198.51.100.9, 41.203.10.7")))
            .isEqualTo("41.203.10.7");
    }

    @Test
    @DisplayName("a connection from outside our network: its own address, whatever the headers say")
    void aDirectConnectionIsItsOwnAddress() {
        MockHttpServletRequest direct = from("41.203.10.7", "203.0.113.7");
        direct.addHeader("X-Real-IP", "198.51.100.9");

        assertThat(ClientAddress.of(direct)).isEqualTo("41.203.10.7");
    }

    @Test
    @DisplayName("nothing forwarded, or only our own hops: the connection's address; X-Real-IP is not read")
    void fallsBackToTheConnection() {
        MockHttpServletRequest real = from("10.0.0.3", null);
        real.addHeader("X-Real-IP", "203.0.113.7");

        assertThat(ClientAddress.of(real)).isEqualTo("10.0.0.3");
        assertThat(ClientAddress.of(from("10.0.0.3", "192.168.1.4, 10.0.0.9"))).isEqualTo("10.0.0.3");
        assertThat(ClientAddress.of(null)).isNull();
    }

    @Test
    @DisplayName("a header that is not an address puts nothing in the row, and hides nothing to its left")
    void onlyAnAddressIsKept() {
        assertThat(ClientAddress.of(from("10.0.0.3", "<script>alert(1)</script>, 10.0.0.9"))).isEqualTo("10.0.0.3");
        assertThat(ClientAddress.of(from("10.0.0.3", "203.0.113.7, not-an-address, 10.0.0.9"))).isEqualTo("10.0.0.3");
    }

    @Test
    @DisplayName("an edge on a public address is one of ours once it is configured")
    void aConfiguredEdgeIsSkipped() {
        MockHttpServletRequest request = from("10.0.0.5", "203.0.113.7, 41.203.10.7, 162.220.232.9");
        assertThat(ClientAddress.of(request)).isEqualTo("162.220.232.9");

        ClientAddress.trustAlso(List.of(" 162.220.232. "));
        assertThat(ClientAddress.of(request)).isEqualTo("41.203.10.7");
    }

    @Test
    @DisplayName("our own ranges, and only those, are skipped: loopback in both spellings, private, link-local, carrier-grade, unique-local")
    void ourOwnRanges() {
        for (String own : List.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1", "10.1.2.3", "172.16.0.1", "172.31.255.255",
                "192.168.0.1", "169.254.1.1", "100.64.0.1", "100.127.255.255", "fd00::1", "fc00::1", "fe80::1",
                "::ffff:10.0.0.1")) {
            assertThat(ClientAddress.isOurOwn(own)).as(own).isTrue();
        }
        for (String outside : List.of("41.203.10.7", "172.15.0.1", "172.32.0.1", "192.169.0.1", "169.253.1.1",
                "100.63.0.1", "100.128.0.1", "2001:db8::7", "::ffff:41.203.10.7", "11.0.0.1")) {
            assertThat(ClientAddress.isOurOwn(outside)).as(outside).isFalse();
        }
    }

    @Test
    @DisplayName("the container's spelling of the IPv6 loopback is a hop of ours: the forwarded address is read")
    void tomcatsIpv6Loopback() {
        assertThat(ClientAddress.of(from("0:0:0:0:0:0:0:1", "41.203.10.7"))).isEqualTo("41.203.10.7");
    }

    @Test
    @DisplayName("a configured edge is matched as a whole address or as a prefix ending in '.' or ':', never as a bare start")
    void configuredEdges() {
        ClientAddress.trustAlso(java.util.Arrays.asList("162.220.232.9", "2606:4700:", null, " "));
        assertThat(ClientAddress.isOurOwn("162.220.232.9")).isTrue();
        assertThat(ClientAddress.isOurOwn("2606:4700::1")).isTrue();
        assertThat(ClientAddress.isOurOwn("162.220.232.90")).isFalse();

        ClientAddress.trustAlso(null);
        assertThat(ClientAddress.isOurOwn("162.220.232.9")).isFalse();
    }

    @Test
    @DisplayName("outside a request there is no address")
    void outsideARequest() {
        org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        assertThat(ClientAddress.current()).isNull();

        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(from("10.0.0.5", "41.203.10.7")));
        try {
            assertThat(ClientAddress.current()).isEqualTo("41.203.10.7");
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }

    private static final Set<String> MAY_READ_THE_CONNECTION = Set.of(
        "ClientAddress.java",
        // Its own, documented rule: the proxy headers only when app.rate-limit.trust-proxy says so.
        "RateLimitFilter.java");

    @Test
    @DisplayName("no other class reads the connection's address on its own")
    void oneRuleForEveryRow() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src", "main", "java"))) {
            List<String> own = files
                .filter(file -> file.toString().endsWith(".java"))
                .filter(file -> !MAY_READ_THE_CONNECTION.contains(file.getFileName().toString()))
                .filter(file -> read(file).contains(".getRemoteAddr()"))
                .map(file -> file.getFileName().toString())
                .toList();
            assertThat(own).as("use ClientAddress.of(request) or ClientAddress.current()").isEmpty();
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("the device name comes from fixed lists, never from the header's own text")
    void deviceNames() {
        assertThat(ClientDevice.label(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130.0 Safari/537.36"))
            .isEqualTo("Chrome, Windows");
        assertThat(ClientDevice.label(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Version/18.0 Safari/604.1"))
            .isEqualTo("Safari, iPhone");
        assertThat(ClientDevice.label("okhttp/4.12.0")).isEqualTo("Android app");
        assertThat(ClientDevice.label("eKeneya/12 CFNetwork/1490 Darwin/23.2.0")).isEqualTo("iOS app");
        assertThat(ClientDevice.label("<script>alert(1)</script>")).isNull();
        assertThat(ClientDevice.label(" ")).isNull();
    }
}
