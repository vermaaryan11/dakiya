package com.aryan.dakiya.endpoint;

import com.aryan.dakiya.common.BadRequestException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Basic shape checks for a receiver URL: http or https, a host, no username or password.
 *
 * <p>Passwords in URLs end up in logs, so we refuse them.
 */
public final class EndpointUrlRules {

    private EndpointUrlRules() {
    }

    public static URI parse(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new BadRequestException("url is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new BadRequestException("url must start with http:// or https://");
        }
        if (uri.getRawUserInfo() != null) {
            throw new BadRequestException("url must not contain a username or password");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new BadRequestException("url must contain a host name");
        }
        return uri;
    }
}
