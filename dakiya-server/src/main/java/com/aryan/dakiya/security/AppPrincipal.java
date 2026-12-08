package com.aryan.dakiya.security;

import java.util.UUID;

/** The logged-in sender. Every query for a sender is filtered by this ID (rule R10). */
public record AppPrincipal(UUID applicationId) {
}
