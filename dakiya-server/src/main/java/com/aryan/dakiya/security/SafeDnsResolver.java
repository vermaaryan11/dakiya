package com.aryan.dakiya.security;

import com.aryan.dakiya.delivery.UrlBlockedException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.apache.hc.client5.http.DnsResolver;

/**
 * The DNS resolver HttpClient uses when it CONNECTS. It refuses unsafe addresses, and the
 * connection then uses exactly the addresses that were checked.
 *
 * <p>Why check here and not only at registration: an attacker could register a host that
 * resolves to a public address, then change its DNS record to 127.0.0.1 (DNS REBINDING).
 * Checking at connect time, on the addresses actually used, closes that gap.
 */
public class SafeDnsResolver implements DnsResolver {

    private final UrlGuard guard;
    private final HostResolver resolver;

    public SafeDnsResolver(UrlGuard guard, HostResolver resolver) {
        this.guard = guard;
        this.resolver = resolver;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        String bare = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        InetAddress[] addresses = resolver.resolve(bare);
        if (guard.isAllowedHost(bare)) {
            return addresses;
        }
        for (InetAddress address : addresses) {
            if (UrlGuard.isUnsafe(address)) {
                throw new UrlBlockedException("Refusing to connect to an unsafe address");
            }
        }
        return addresses;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return resolve(host)[0].getCanonicalHostName();
    }
}
