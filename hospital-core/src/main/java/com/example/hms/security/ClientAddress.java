package com.example.hms.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.regex.Pattern;

/**
 * The address a request came from, for the audit trail.
 *
 * <p>Only what one of our own hops recorded is believed. When the connection
 * itself comes from outside the platform's network, its address is the
 * answer and no header is read. When it comes from inside (the portal's
 * proxy, the platform's edge), {@code X-Forwarded-For} is read from the
 * right: each hop appends the address it saw, so the first entry from the
 * right that is not one of our own is the one our outermost hop recorded.
 * Entries further left were sent by the caller and are never used. With no
 * such entry, the connection's address stands.
 *
 * <p>"Our own" is the loopback, private, link-local, unique-local and
 * carrier-grade ranges, plus the entries of {@code app.audit.trusted-proxies}
 * (an address, a CIDR block such as {@code 198.51.100.0/23}, or a leading part
 * ending in '.' or ':') for an edge that reaches us from a public address.
 *
 * <p>A platform whose edge writes the client's address into a header of its
 * own, replacing any copy the caller sent, may name that header in
 * {@code app.audit.client-address-header} (Railway documents {@code X-Real-IP}).
 * It is read only when the connection comes from one of our own hops, and its
 * value is taken only when it is an address that is not one of ours; otherwise
 * the {@code X-Forwarded-For} rule above applies. Empty by default: no header
 * but {@code X-Forwarded-For} is read unless the deployment says so.
 *
 * <p>Only a value shaped like an IPv4 or IPv6 address is ever returned.
 */
public final class ClientAddress {

    /** The audit column's width. */
    private static final int MAX_LENGTH = 45;

    private static final Pattern ADDRESS = Pattern.compile("[0-9A-Fa-f:.]{2," + MAX_LENGTH + "}");
    private static final Pattern IPV4 = Pattern.compile(
        "(?:::ffff:)?(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}", Pattern.CASE_INSENSITIVE);

    private static final Pattern DOTTED_QUAD = Pattern.compile("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}");

    /** Extra address prefixes of our own hops ({@code app.audit.trusted-proxies}), lower case. */
    private static final java.util.concurrent.atomic.AtomicReference<java.util.List<String>> EXTRA_TRUSTED =
        new java.util.concurrent.atomic.AtomicReference<>(java.util.List.of());

    /** The configured CIDR blocks of our own hops. */
    private static final java.util.concurrent.atomic.AtomicReference<java.util.List<Cidr>> TRUSTED_BLOCKS =
        new java.util.concurrent.atomic.AtomicReference<>(java.util.List.of());

    /** The edge's own client-address header ({@code app.audit.client-address-header}), or {@code null}. */
    private static final java.util.concurrent.atomic.AtomicReference<String> PLATFORM_HEADER =
        new java.util.concurrent.atomic.AtomicReference<>();

    /** The loopback in the spellings a servlet container reports it. */
    private static final java.util.Set<String> IPV6_LOOPBACK = java.util.Set.of("::1", "0:0:0:0:0:0:0:1");

    private ClientAddress() {
    }

    /**
     * Sets the extra trusted hops: an address, a CIDR block ({@code 198.51.100.0/23},
     * {@code 2001:db8::/32}), or a leading part ending in '.' or ':'. A block that
     * does not parse is ignored.
     */
    public static void trustAlso(java.util.Collection<String> entries) {
        java.util.List<String> prefixes = new java.util.ArrayList<>();
        java.util.List<Cidr> blocks = new java.util.ArrayList<>();
        if (entries != null) {
            for (String entry : entries) {
                String e = entry == null ? "" : entry.trim().toLowerCase(java.util.Locale.ROOT);
                if (e.isEmpty()) {
                    continue;
                }
                if (e.indexOf('/') >= 0) {
                    Cidr block = Cidr.parse(e);
                    if (block != null) {
                        blocks.add(block);
                    }
                } else {
                    prefixes.add(e);
                }
            }
        }
        EXTRA_TRUSTED.set(java.util.List.copyOf(prefixes));
        TRUSTED_BLOCKS.set(java.util.List.copyOf(blocks));
    }

    /** Sets the edge's own client-address header; blank turns it off. */
    public static void readPlatformHeader(String headerName) {
        String name = headerName == null ? "" : headerName.trim();
        PLATFORM_HEADER.set(name.isEmpty() ? null : name);
    }

    /**
     * Whether this deployment said how its edge reports the client (a platform
     * header, or trusted hops beyond the private ranges). Without either, an
     * address read behind a public edge may be the edge's own, shared by every
     * caller that came through it.
     */
    public static boolean isConfigured() {
        return PLATFORM_HEADER.get() != null || !EXTRA_TRUSTED.get().isEmpty() || !TRUSTED_BLOCKS.get().isEmpty();
    }

    /** The address of {@code request}, or {@code null} when there is none to read. */
    public static String of(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String peer = addressOrNull(request.getRemoteAddr());
        if (peer != null && !isOurOwn(peer)) {
            return peer;
        }
        String header = PLATFORM_HEADER.get();
        if (header != null) {
            String platform = addressOrNull(request.getHeader(header));
            if (platform != null && !isOurOwn(platform)) {
                return platform;
            }
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null) {
            String[] hops = forwarded.split(",");
            for (int i = hops.length - 1; i >= 0; i--) {
                String hop = addressOrNull(hops[i]);
                if (hop == null) {
                    break; // not an address: nothing left of it is trusted either
                }
                if (!isOurOwn(hop)) {
                    return hop;
                }
            }
        }
        return peer;
    }

    /** The address of the request this thread is serving, or {@code null} outside one. */
    public static String current() {
        return of(currentRequest());
    }

    static HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
            ? attributes.getRequest()
            : null;
    }

    /** Whether {@code address} is one of the platform's own hops. */
    static boolean isOurOwn(String address) {
        String a = address.toLowerCase(java.util.Locale.ROOT);
        return isConfiguredHop(a) || inTrustedBlock(a) || isOwnIpv6(a) || isOwnIpv4(a);
    }

    private static boolean inTrustedBlock(String a) {
        java.util.List<Cidr> blocks = TRUSTED_BLOCKS.get();
        if (blocks.isEmpty()) {
            return false;
        }
        byte[] bytes = literalBytes(a);
        if (bytes == null) {
            return false;
        }
        for (Cidr block : blocks) {
            if (block.contains(bytes)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The bytes of an IP literal (an IPv4-mapped IPv6 address as its IPv4
     * bytes), or {@code null}. Only a value shaped like an address (digits,
     * hex letters, '.' and ':') reaches the parser, so no name is ever looked up.
     */
    static byte[] literalBytes(String literal) {
        if (literal == null || !ADDRESS.matcher(literal).matches()) {
            return null;
        }
        // An IPv6 literal has a ':'; anything else must be four decimal parts
        // ("dead" is all hex letters, and would otherwise be a host name to look up).
        if (literal.indexOf(':') < 0 && !DOTTED_QUAD.matcher(literal).matches()) {
            return null;
        }
        try {
            return java.net.InetAddress.getByName(literal).getAddress();
        } catch (java.net.UnknownHostException | RuntimeException notAnAddress) {
            return null;
        }
    }

    /** One CIDR block of {@code app.audit.trusted-proxies}. */
    static final class Cidr {
        private final byte[] network;
        private final int prefixLength;

        private Cidr(byte[] network, int prefixLength) {
            this.network = network;
            this.prefixLength = prefixLength;
        }

        static Cidr parse(String text) {
            int slash = text.indexOf('/');
            byte[] network = literalBytes(text.substring(0, slash).trim());
            if (network == null) {
                return null;
            }
            int length;
            try {
                length = Integer.parseInt(text.substring(slash + 1).trim());
            } catch (NumberFormatException e) {
                return null;
            }
            if (length < 0 || length > network.length * 8) {
                return null;
            }
            return new Cidr(network, length);
        }

        boolean contains(byte[] address) {
            if (address.length != network.length) {
                return false;
            }
            int full = prefixLength / 8;
            for (int i = 0; i < full; i++) {
                if (address[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefixLength % 8;
            if (rest == 0) {
                return true;
            }
            int mask = (0xFF << (8 - rest)) & 0xFF;
            return (address[full] & mask) == (network[full] & mask);
        }
    }

    /** One of the {@code app.audit.trusted-proxies} entries: the address itself, or a prefix ending in '.' or ':'. */
    private static boolean isConfiguredHop(String a) {
        for (String prefix : EXTRA_TRUSTED.get()) {
            boolean isPrefix = prefix.endsWith(".") || prefix.endsWith(":");
            if (a.equals(prefix) || (isPrefix && a.startsWith(prefix))) {
                return true;
            }
        }
        return false;
    }

    /** The IPv6 loopback, unique-local (fc00::/7) or link-local (fe80::/10) ranges. */
    private static boolean isOwnIpv6(String a) {
        return IPV6_LOOPBACK.contains(a) || a.startsWith("fc") || a.startsWith("fd") || a.startsWith("fe80:");
    }

    /** The IPv4 loopback, private, link-local and carrier-grade ranges (also as an IPv4-mapped IPv6 address). */
    private static boolean isOwnIpv4(String a) {
        java.util.regex.Matcher v4 = IPV4.matcher(a);
        if (!v4.matches()) {
            return false;
        }
        int first = Integer.parseInt(v4.group(1));
        int second = Integer.parseInt(v4.group(2));
        return switch (first) {
            case 10, 127 -> true;
            case 172 -> second >= 16 && second <= 31;
            case 192 -> second == 168;
            case 169 -> second == 254;
            case 100 -> second >= 64 && second <= 127;
            default -> false;
        };
    }

    private static String addressOrNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return ADDRESS.matcher(trimmed).matches() ? trimmed : null;
    }
}
