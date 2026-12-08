package com.aryan.dakiya.endpoint;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Every finder takes the application ID, so one sender never sees another's data (R10). */
public interface EndpointRepository extends JpaRepository<Endpoint, UUID> {

    Optional<Endpoint> findByIdAndApplicationId(UUID id, UUID applicationId);

    List<Endpoint> findAllByApplicationIdOrderByCreatedAtAsc(UUID applicationId);
}
