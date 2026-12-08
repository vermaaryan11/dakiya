package com.aryan.dakiya;

import org.springframework.test.context.ActiveProfiles;

/**
 * The API without background jobs. Deliveries stay exactly where the test puts them, so
 * database rules (claims, fencing, sweeping) can be tested step by step.
 */
@ActiveProfiles({"api", "test"})
public abstract class ApiOnlyTestBase extends IntegrationTestBase {
}
