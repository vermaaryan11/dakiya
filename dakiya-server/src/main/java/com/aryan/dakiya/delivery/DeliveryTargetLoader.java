package com.aryan.dakiya.delivery;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Loads what one attempt needs to send: the exact body and the receiver's URL and secret. */
@Component
public class DeliveryTargetLoader {

    private final JdbcClient jdbc;

    public DeliveryTargetLoader(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Target(String url, String secretEncrypted, String body) {
    }

    /** A single read; no transaction stays open afterwards (rule R7). */
    public Target load(UUID eventId, UUID endpointId) {
        return jdbc.sql("""
                SELECT e.url, e.secret_encrypted, ev.body
                FROM endpoints e, events ev
                WHERE e.id = :endpointId AND ev.id = :eventId
                """)
                .param("endpointId", endpointId)
                .param("eventId", eventId)
                .query(Target.class)
                .single();
    }
}
