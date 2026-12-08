package com.aryan.dakiya.security;

import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Reads the logged-in sender's application ID. */
public final class CurrentApp {

    private CurrentApp() {
    }

    public static UUID id() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AppPrincipal principal) {
            return principal.applicationId();
        }
        throw new IllegalStateException("No application is logged in");
    }
}
