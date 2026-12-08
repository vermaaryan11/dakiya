package com.aryan.dakiya.endpoint;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.SourceType;

/**
 * A receiver URL (such as FoodApp's) and the event types it wants.
 *
 * <p>The signing secret is stored ENCRYPTED (see SecretCipher), never in plain text.
 */
@Entity
@Table(name = "endpoints")
public class Endpoint {

    @Id
    private UUID id;

    @Column(name = "application_id", nullable = false)
    private UUID applicationId;

    @Column(nullable = false, length = 2048)
    private String url;

    @Column(name = "secret_encrypted", nullable = false)
    private String secretEncrypted;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "endpoint_subscriptions", joinColumns = @JoinColumn(name = "endpoint_id"))
    @Column(name = "event_type", length = 100)
    private Set<String> eventTypes = new TreeSet<>();

    @CreationTimestamp(source = SourceType.DB)
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Endpoint() {
        // for JPA
    }

    public Endpoint(UUID id, UUID applicationId, String url, String secretEncrypted, Set<String> eventTypes) {
        this.id = id;
        this.applicationId = applicationId;
        this.url = url;
        this.secretEncrypted = secretEncrypted;
        this.eventTypes = new TreeSet<>(eventTypes);
    }

    public UUID getId() {
        return id;
    }

    public UUID getApplicationId() {
        return applicationId;
    }

    public String getUrl() {
        return url;
    }

    public String getSecretEncrypted() {
        return secretEncrypted;
    }

    public Set<String> getEventTypes() {
        return eventTypes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
