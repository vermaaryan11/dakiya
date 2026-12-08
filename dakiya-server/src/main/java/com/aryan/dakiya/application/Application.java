package com.aryan.dakiya.application;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.SourceType;

/**
 * A sender of webhooks, such as PayApp.
 *
 * <p>We store only the SHA-256 hash of its API key, never the key itself, so a database
 * leak does not let anyone call the API as this sender.
 */
@Entity
@Table(name = "applications")
public class Application {

    @Id
    private UUID id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(name = "api_key_hash", nullable = false, length = 64, unique = true)
    private String apiKeyHash;

    @CreationTimestamp(source = SourceType.DB)
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Application() {
        // for JPA
    }

    public Application(UUID id, String name, String apiKeyHash) {
        this.id = id;
        this.name = name;
        this.apiKeyHash = apiKeyHash;
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getApiKeyHash() {
        return apiKeyHash;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
