package com.aryan.dakiya.security;

import com.aryan.dakiya.application.ApplicationRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs a sender in from "Authorization: Bearer dak_...".
 *
 * <p>It hashes the key, looks the hash up, and stores the application's ID as the logged-in
 * user. If the key is missing or unknown it does nothing; Spring Security then replies 401.
 *
 * <p>Deliberately NOT a Spring bean: Spring Boot registers every Filter bean as a normal
 * servlet filter as well, so it would run twice. It is created inside SecurityConfig instead.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final ApplicationRepository applications;
    private final ApiKeyService apiKeyService;

    public ApiKeyAuthenticationFilter(ApplicationRepository applications, ApiKeyService apiKeyService) {
        this.applications = applications;
        this.apiKeyService = apiKeyService;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith(BEARER)) {
            String apiKey = header.substring(BEARER.length()).strip();
            applications.findByApiKeyHash(apiKeyService.hash(apiKey)).ifPresent(app -> {
                var auth = UsernamePasswordAuthenticationToken.authenticated(
                        new AppPrincipal(app.getId()), null, List.of(new SimpleGrantedAuthority("ROLE_APP")));
                SecurityContextHolder.getContext().setAuthentication(auth);
            });
        }
        chain.doFilter(request, response);
    }
}
