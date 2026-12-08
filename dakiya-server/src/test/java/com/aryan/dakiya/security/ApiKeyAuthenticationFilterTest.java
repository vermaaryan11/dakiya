package com.aryan.dakiya.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.aryan.dakiya.application.ApplicationRepository;
import com.aryan.dakiya.common.ProblemWriter;
import jakarta.servlet.FilterChain;
import java.sql.SQLException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bug found by failure test 4 (PostgreSQL stopped): the API-key lookup runs in a security
 * filter, before Spring MVC's error handling, so a database outage gave 500 instead of 503.
 */
class ApiKeyAuthenticationFilterTest {

    final ApplicationRepository applications = mock(ApplicationRepository.class);
    final FilterChain chain = mock(FilterChain.class);
    final ApiKeyAuthenticationFilter filter = new ApiKeyAuthenticationFilter(
            applications, new ApiKeyService(), new ProblemWriter(JsonMapper.builder().build()));

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletResponse call() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/v1/events");
        request.addHeader("Authorization", "Bearer dak_some-key");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    @Test
    void databaseDownWhileCheckingTheKeyGives503NotA500() throws Exception {
        when(applications.findByApiKeyHash(anyString()))
                .thenThrow(new DataAccessResourceFailureException("Unable to acquire JDBC Connection"));

        MockHttpServletResponse response = call();

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        assertThat(response.getContentAsString()).contains("\"status\":503").doesNotContain("JDBC");
        verifyNoInteractions(chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void noConnectionFromThePoolAlsoGives503() throws Exception {
        when(applications.findByApiKeyHash(anyString()))
                .thenThrow(new CannotGetJdbcConnectionException("Connection is not available"));

        assertThat(call().getStatus()).isEqualTo(503);
        verifyNoInteractions(chain);
    }

    @Test
    void postgresEndingTheConnectionDuringShutdownAlsoGives503() throws Exception {
        // The rounds after the first fix still showed some 500s: Hibernate reports SQL state 57P01
        // ("terminating connection due to administrator command") as a generic JpaSystemException.
        SQLException shutdown = new SQLException("FATAL: terminating connection due to administrator command", "57P01");
        when(applications.findByApiKeyHash(anyString()))
                .thenThrow(new JpaSystemException(new RuntimeException("JDBC exception executing SQL", shutdown)));

        assertThat(call().getStatus()).isEqualTo(503);
        verifyNoInteractions(chain);
    }

    @Test
    void otherErrorsAreNotHiddenAs503() {
        when(applications.findByApiKeyHash(anyString())).thenThrow(new IllegalStateException("a real bug"));

        assertThatThrownBy(this::call).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(chain);
    }
}
