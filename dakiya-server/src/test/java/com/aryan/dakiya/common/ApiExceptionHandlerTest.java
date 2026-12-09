package com.aryan.dakiya.common;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Database errors thrown inside a controller: "storage unavailable" must become 503 (retry later),
 * other database errors stay 500. Found by failure test 4 (PostgreSQL stopped): a shutdown arrives
 * as a generic JpaSystemException with SQL state 57P01, which used to give 500.
 */
class ApiExceptionHandlerTest {

    @RestController
    static class FailingController {

        @GetMapping("/resource-failure")
        String resourceFailure() {
            throw new DataAccessResourceFailureException("Unable to acquire JDBC Connection");
        }

        @GetMapping("/shutdown")
        String shutdown() {
            throw new JpaSystemException(new RuntimeException("JDBC exception executing SQL",
                    new SQLException("FATAL: terminating connection due to administrator command", "57P01")));
        }

        @GetMapping("/bad-sql")
        String badSql() {
            throw new BadSqlGrammarException("query", "SELEC 1", new SQLException("syntax error", "42601"));
        }
    }

    final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(new ApiExceptionHandler())
            .build();

    @Test
    void unreachableDatabaseGives503() throws Exception {
        mvc.perform(get("/resource-failure"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("JDBC"))));
    }

    @Test
    void postgresShuttingDownGives503() throws Exception {
        mvc.perform(get("/shutdown")).andExpect(status().isServiceUnavailable());
    }

    @Test
    void aProgrammingErrorStays500() throws Exception {
        mvc.perform(get("/bad-sql")).andExpect(status().isInternalServerError());
    }
}
