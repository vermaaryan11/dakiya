package com.aryan.dakiya.application;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only: register a new sender. Protected by the X-Admin-Token header. */
@Profile("api")
@RestController
@RequestMapping("/admin/applications")
public class AdminApplicationController {

    private final ApplicationService service;

    public AdminApplicationController(ApplicationService service) {
        this.service = service;
    }

    public record CreateApplicationRequest(@NotBlank @Size(max = 100) String name) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApplicationService.CreatedApplication create(@Valid @RequestBody CreateApplicationRequest request) {
        return service.create(request.name().strip());
    }
}
