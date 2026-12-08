package com.aryan.dakiya.endpoint;

import com.aryan.dakiya.security.CurrentApp;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receiver URLs of the logged-in sender.
 *
 * <p>Another sender's endpoint answers 404, not 403: 403 would admit that the ID exists.
 */
@Profile("api")
@RestController
@RequestMapping("/v1/endpoints")
public class EndpointController {

    static final String EVENT_TYPE_PATTERN = "[a-z0-9_]+(\\.[a-z0-9_]+)*";

    private final EndpointService service;

    public EndpointController(EndpointService service) {
        this.service = service;
    }

    public record CreateEndpointRequest(
            @NotBlank @Size(max = 2048) String url,
            @NotNull @Size(min = 1, max = 20)
            List<@NotNull @Size(max = 100) @Pattern(regexp = EVENT_TYPE_PATTERN) String> eventTypes) {
    }

    public record EndpointResponse(UUID id, String url, Set<String> eventTypes, Instant createdAt) {
        static EndpointResponse of(Endpoint e) {
            return new EndpointResponse(e.getId(), e.getUrl(), e.getEventTypes(), e.getCreatedAt());
        }
    }

    public record CreatedEndpointResponse(UUID id, String url, Set<String> eventTypes, String secret) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedEndpointResponse create(@Valid @RequestBody CreateEndpointRequest request) {
        var created = service.create(CurrentApp.id(), request.url().strip(), new LinkedHashSet<>(request.eventTypes()));
        Endpoint e = created.endpoint();
        return new CreatedEndpointResponse(e.getId(), e.getUrl(), e.getEventTypes(), created.secret());
    }

    @GetMapping
    public List<EndpointResponse> list() {
        return service.list(CurrentApp.id()).stream().map(EndpointResponse::of).toList();
    }

    @GetMapping("/{id}")
    public EndpointResponse get(@PathVariable UUID id) {
        return EndpointResponse.of(service.get(CurrentApp.id(), id));
    }
}
