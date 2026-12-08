package com.aryan.dakiya.application;

import com.aryan.dakiya.security.ApiKeyService;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Creates senders and hands out their API key exactly once. */
@Service
public class ApplicationService {

    private final ApplicationRepository repository;
    private final ApiKeyService apiKeyService;

    public ApplicationService(ApplicationRepository repository, ApiKeyService apiKeyService) {
        this.repository = repository;
        this.apiKeyService = apiKeyService;
    }

    /** The plain API key is returned to the caller and then forgotten. */
    public record CreatedApplication(UUID id, String name, String apiKey) {
    }

    @Transactional
    public CreatedApplication create(String name) {
        String apiKey = apiKeyService.generate();
        Application app = new Application(UUID.randomUUID(), name, apiKeyService.hash(apiKey));
        repository.save(app);
        return new CreatedApplication(app.getId(), app.getName(), apiKey);
    }
}
