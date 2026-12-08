package com.aryan.dakiya.event;

import com.aryan.dakiya.common.BadRequestException;
import com.aryan.dakiya.security.CurrentApp;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/** POST /v1/events: a sender hands Dakiya a message. */
@Profile("api")
@RestController
public class EventController {

    private final EventService eventService;
    private final DirectDeliveryService directDelivery;

    public EventController(EventService eventService, DirectDeliveryService directDelivery) {
        this.eventService = eventService;
        this.directDelivery = directDelivery;
    }

    public record EventRequest(
            @NotBlank @Size(max = 100) @Pattern(regexp = "[a-z0-9_]+(\\.[a-z0-9_]+)*") String type,
            JsonNode data) {
    }

    public record EventResponse(UUID eventId, boolean duplicate) {
    }

    @PostMapping("/v1/events")
    public ResponseEntity<EventResponse> create(@RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody EventRequest request) {
        if (idempotencyKey.isEmpty() || idempotencyKey.length() > 200) {
            throw new BadRequestException("Idempotency-Key must be 1 to 200 characters");
        }
        if (request.data() == null || !request.data().isObject()) {
            throw new BadRequestException("data must be a JSON object");
        }
        UUID applicationId = CurrentApp.id();
        EventService.AcceptResult result =
                eventService.accept(applicationId, idempotencyKey, request.type(), request.data());

        // The transaction above is closed: no database connection is held during HTTP calls.
        if (!result.duplicate()) {
            directDelivery.deliver(applicationId, result.eventId(), request.type(), result.body());
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new EventResponse(result.eventId(), result.duplicate()));
    }
}
