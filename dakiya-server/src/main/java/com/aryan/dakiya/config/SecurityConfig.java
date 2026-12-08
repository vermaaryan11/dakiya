package com.aryan.dakiya.config;

import com.aryan.dakiya.application.ApplicationRepository;
import com.aryan.dakiya.common.ProblemWriter;
import com.aryan.dakiya.security.AdminTokenFilter;
import com.aryan.dakiya.security.ApiKeyAuthenticationFilter;
import com.aryan.dakiya.security.ApiKeyService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * Who may call which URL.
 *
 * <ul>
 *   <li>/actuator/health: open, so Docker can check the app is alive</li>
 *   <li>/admin/**: needs X-Admin-Token</li>
 *   <li>/v1/**: needs a valid API key</li>
 *   <li>everything else: denied</li>
 * </ul>
 * Stateless with CSRF off: CSRF attacks ride on browser cookies, and we use no cookies or
 * sessions; every request carries its own key.
 */
@Configuration
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, DakiyaProperties properties,
            ApplicationRepository applications, ApiKeyService apiKeyService, ProblemWriter problems) throws Exception {
        http.csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new AdminTokenFilter(properties.security().adminToken()),
                        AnonymousAuthenticationFilter.class)
                .addFilterBefore(new ApiKeyAuthenticationFilter(applications, apiKeyService, problems),
                        AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .requestMatchers("/v1/**").hasRole("APP")
                        .anyRequest().denyAll())
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, e) -> problems.write(response,
                                HttpStatus.UNAUTHORIZED, "Missing or invalid credentials"))
                        .accessDeniedHandler((request, response, e) -> problems.write(response,
                                HttpStatus.FORBIDDEN, "Access denied")));
        return http.build();
    }
}
