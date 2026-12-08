package com.aryan.dakiya.delivery;

import com.aryan.dakiya.security.CurrentApp;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Lets a sender see what happened to its messages. */
@Profile("api")
@RestController
@RequestMapping("/v1/deliveries")
public class DeliveryController {

    private final DeliveryQueryService queries;

    public DeliveryController(DeliveryQueryService queries) {
        this.queries = queries;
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
