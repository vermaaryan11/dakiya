package com.aryan.dakiya.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs the administrator in from the "X-Admin-Token" header, for /admin/** only.
 *
 * <p>The comparison is CONSTANT TIME (MessageDigest.isEqual on the two hashes): a normal
 * string comparison stops at the first wrong character, so an attacker could measure the
 * reply time and guess the token one character at a time. Hashing first also hides the
 * token's length. Not a Spring bean, for the same reason as ApiKeyAuthenticationFilter.
 */
public class AdminTokenFilter extends OncePerRequestFilter {

    private final byte[] expectedHash;

    public AdminTokenFilter(String adminToken) {
        this.expectedHash = hash(adminToken);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/admin/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = request.getHeader("X-Admin-Token");
        if (token != null && MessageDigest.isEqual(expectedHash, hash(token))) {
            var auth = UsernamePasswordAuthenticationToken.authenticated(
                    "admin", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
            SecurityContextHolder.getContext().setAuthentication(auth);
        }
        chain.doFilter(request, response);
    }

    private static byte[] hash(String text) {
        return ApiKeyService.sha256Hex(text).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    }
}
