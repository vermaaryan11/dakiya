package com.aryan.dakiya;

import org.springframework.test.context.ActiveProfiles;

/** The whole system in one JVM: API plus publisher, worker and sweeper. */
@ActiveProfiles({"api", "worker", "test"})
public abstract class FullSystemTestBase extends IntegrationTestBase {
}
