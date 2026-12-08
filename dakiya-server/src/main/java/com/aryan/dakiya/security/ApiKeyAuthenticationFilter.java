package com.aryan.dakiya.security;

import com.aryan.dakiya.application.Application;
import com.aryan.dakiya.application.ApplicationRepository;
import com.aryan.dakiya.common.ProblemWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Logs a sender in from "Authorization: Bearer dak_...".
 *
 * <p>It hashes the key, looks the hash up, and stores the application's ID as the logged-in
 * user. If the key is missing or unknown it does nothing; Spring Security then replies 401.
 *
 * <p>If the database cannot be reached it replies 503 itself. Filters run before Spring MVC,
 * so ApiExceptionHandler never sees this error; without the catch the sender would get 500
 * (found by failure test 4, see DECISIONS.md "Bugs found by failure testing").
 *
 * <p>Deliberately NOT a Spring bean: Spring Boot registers every Filter bean as a normal
 * servlet filter as well, so it would run twice. It is created inside SecurityConfig instead.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyAuthenticationFilter.class);
    private static final String BEARER = "Bearer ";

    private final ApplicationRepository applications;
    private final ApiKeyService apiKeyService;
    private final ProblemWriter problems;

    public ApiKeyAuthenticationFilter(ApplicationRepository applications, ApiKeyService apiKeyService,
            ProblemWriter problems) {
        this.applications = applications;
        this.apiKeyService = apiKeyService;
        this.problems = problems;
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
            Optional<Application> found;
            try {
                found = applications.findByApiKeyHash(apiKeyService.hash(apiKey));
            } catch (DataAccessResourceFailureException | CannotCreateTransactionException e) {
                // DataAccessResourceFailureException also covers CannotGetJdbcConnectionException.
                log.warn("Database unavailable while checking an API key: {}", e.getClass().getSimpleName());
                problems.write(response, HttpStatus.SERVICE_UNAVAILABLE, "Storage is temporarily unavailable; please retry");
                return;
            }
            found.ifPresent(app -> {
                var auth = UsernamePasswordAuthenticationToken.authenticated(
                        new AppPrincipal(app.getId()), null, List.of(new SimpleGrantedAuthority("ROLE_APP")));
                SecurityContextHolder.getContext().setAuthentication(auth);
            });
        }
        chain.doFilter(request, response);
    }
}
