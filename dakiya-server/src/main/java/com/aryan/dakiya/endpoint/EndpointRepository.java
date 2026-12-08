package com.aryan.dakiya.endpoint;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/** Every finder takes the application ID, so one sender never sees another's data (R10). */
public interface EndpointRepository extends JpaRepository<Endpoint, UUID> {

    Optional<Endpoint> findByIdAndApplicationId(UUID id, UUID applicationId);

    List<Endpoint> findAllByApplicationIdOrderByCreatedAtAsc(UUID applicationId);

    /** This sender's endpoints that want this event type. */
    @Query("SELECT e FROM Endpoint e JOIN e.eventTypes t WHERE e.applicationId = :applicationId AND t = :eventType")
    List<Endpoint> findSubscribed(UUID applicationId, String eventType);
}
