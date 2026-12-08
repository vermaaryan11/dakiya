package com.aryan.dakiya.delivery;

import com.aryan.dakiya.security.CurrentApp;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Lets a sender see what happened to its messages. */
@Profile("api")
@RestController
@RequestMapping("/v1/deliveries")
public class DeliveryController {

    private final DeliveryQueryService queries;
    private final ReplayService replays;

    public DeliveryController(DeliveryQueryService queries, ReplayService replays) {
        this.queries = queries;
        this.replays = replays;
    }

    public record ReplayResponse(UUID id, String status) {
    }

    /** Gives a DEAD delivery a new cycle of attempts. 409 if it is not DEAD. */
    @PostMapping("/{id}/replay")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReplayResponse replay(@PathVariable UUID id) {
        replays.replay(CurrentApp.id(), id);
        return new ReplayResponse(id, DeliveryStatus.PENDING.name());
    }

    @GetMapping
    public DeliveryQueryService.Page list(@RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String cursor) {
        return queries.list(CurrentApp.id(), status, limit, cursor);
    }

    @GetMapping("/summary")
    public Map<String, Long> summary() {
        return queries.summary(CurrentApp.id());
    }

    @GetMapping("/{id}")
    public DeliveryQueryService.DeliveryDetail get(@PathVariable UUID id) {
        return queries.get(CurrentApp.id(), id);
    }
}
