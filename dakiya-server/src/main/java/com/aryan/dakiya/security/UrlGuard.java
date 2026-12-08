package com.aryan.dakiya.security;

import com.aryan.dakiya.common.BadRequestException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Stops SSRF (Server-Side Request Forgery): someone registers a URL such as
 * http://localhost/admin or http://169.254.169.254/ (where cloud servers expose their
 * credentials) and tricks Dakiya into calling its own private network.
 *
 * <p>Refused: schemes other than http/https (plain http only if allowed, for development),
 * usernames or passwords in the URL, and any host for which ANY resolved address is loopback,
 * private, link-local, "any" (0.0.0.0), multicast, carrier NAT (100.64.0.0/10), IPv6 local
 * (fc00::/7) or an IPv4 address hidden inside an IPv6 one.
 *
 * <p>We check at registration AND again when connecting (see SafeDnsResolver), because a DNS
 * record can change after registration (DNS REBINDING).
 *
 * <p>allowedHosts are development exceptions (receiver-sim, localhost); EMPTY in production.
 */
public class UrlGuard {

    private final boolean allowHttp;
    private final Set<String> allowedHosts;
    private final HostResolver resolver;

    public UrlGuard(boolean allowHttp, Set<String> allowedHosts, HostResolver resolver) {
        this.allowHttp = allowHttp;
        this.allowedHosts = allowedHosts.stream().map(h -> h.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
        this.resolver = resolver;
    }

    /** Full check for a URL being registered. Throws BadRequestException (400) if unsafe. */
    public URI checkForRegistration(String url) {
        URI uri = checkShape(url);
        String host = bareHost(uri);
        if (isAllowedHost(host)) {
            return uri;
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new BadRequestException("url host cannot be resolved");
        }
        if (Arrays.stream(addresses).anyMatch(UrlGuard::isUnsafe)) {
            throw new BadRequestException("url points to a private or reserved network address");
        }
        return uri;
    }

    /**
     * Quick check just before sending: scheme allowed and, if the host is an IP address
     * typed into the URL, that address is safe. Host NAMES are checked by SafeDnsResolver
     * when connecting, on the exact addresses used.
     */
    public boolean isSafeToSend(String url) {
        try {
            URI uri = checkShape(url);
            String host = bareHost(uri);
            if (isAllowedHost(host) || !isIpLiteral(host)) {
                return true;
            }
            return !isUnsafe(InetAddress.getByName(host)); // a literal: parsed, no DNS lookup
        } catch (BadRequestException | UnknownHostException e) {
            return false;
        }
    }

    static boolean isIpLiteral(String host) {
        return host.contains(":") || host.matches("[0-9.]+");
    }

    /** Scheme, credentials and host present. */
    URI checkShape(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new BadRequestException("url is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(scheme.equals("http") && allowHttp)) {
            throw new BadRequestException(allowHttp ? "url must start with http:// or https://"
                    : "url must start with https://");
        }
        if (uri.getRawUserInfo() != null) {
            throw new BadRequestException("url must not contain a username or password");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BadRequestException("url must contain a host name");
        }
        return uri;
    }

    public boolean isAllowedHost(String host) {
        return allowedHosts.contains(host.toLowerCase(Locale.ROOT));
    }

    /** "[::1]" becomes "::1". */
    static String bareHost(URI uri) {
        String host = uri.getHost();
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    /** True for any address a webhook must never be sent to. */
    public static boolean isUnsafe(InetAddress address) {
        if (address.isLoopbackAddress() || address.isAnyLocalAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address) {
            return isUnsafeIpv4(b);
        }
        if (address instanceof Inet6Address) {
            // IPv6 unique local addresses: fc00::/7
            if ((b[0] & 0xFE) == 0xFC) {
                return true;
            }
            // IPv4 hidden inside IPv6: ::a.b.c.d, ::ffff:a.b.c.d, 64:ff9b::a.b.c.d (NAT64)
            boolean firstTenZero = allZero(b, 0, 10);
            boolean mapped = firstTenZero && (b[10] & 0xFF) == 0xFF && (b[11] & 0xFF) == 0xFF;
            boolean compatible = allZero(b, 0, 12);
            boolean nat64 = (b[0] & 0xFF) == 0x00 && (b[1] & 0xFF) == 0x64 && (b[2] & 0xFF) == 0xFF
                    && (b[3] & 0xFF) == 0x9B && allZero(b, 4, 12);
            if (mapped || compatible || nat64) {
                return isUnsafeIpv4(Arrays.copyOfRange(b, 12, 16)) || compatible;
            }
            // 6to4 (2002::/16) also wraps an IPv4 address; refuse it outright.
            return (b[0] & 0xFF) == 0x20 && (b[1] & 0xFF) == 0x02;
        }
        return true;
    }

    private static boolean isUnsafeIpv4(byte[] b) {
        int first = b[0] & 0xFF;
        int second = b[1] & 0xFF;
        return first == 0                                   // 0.0.0.0/8 "this network"
                || first == 10                              // private
                || first == 127                             // loopback
                || (first == 100 && second >= 64 && second <= 127) // carrier NAT 100.64.0.0/10
                || (first == 169 && second == 254)          // link-local, cloud metadata
                || (first == 172 && second >= 16 && second <= 31)  // private
                || (first == 192 && second == 168)          // private
                || (first == 192 && second == 0 && (b[2] & 0xFF) == 0) // IETF protocol assignments
                || (first == 198 && (second == 18 || second == 19))    // benchmarking
                || first >= 224;                            // multicast and reserved, broadcast
    }

    private static boolean allZero(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }
}
