package com.aryan.dakiya.endpoint;

import com.aryan.dakiya.common.NotFoundException;
import com.aryan.dakiya.security.SecretCipher;
import com.aryan.dakiya.security.UrlGuard;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registers receiver URLs for a sender and lists them. Always scoped to one application. */
@Service
public class EndpointService {

    private final EndpointRepository repository;
    private final SecretCipher cipher;
    private final UrlGuard urlGuard;
    private final SecureRandom random = new SecureRandom();

    public EndpointService(EndpointRepository repository, SecretCipher cipher, UrlGuard urlGuard) {
        this.repository = repository;
        this.cipher = cipher;
        this.urlGuard = urlGuard;
    }

    /** The plain secret is returned to the caller once and stored only encrypted. */
    public record CreatedEndpoint(Endpoint endpoint, String secret) {
    }

    @Transactional
    public CreatedEndpoint create(UUID applicationId, String url, Set<String> eventTypes) {
        urlGuard.checkForRegistration(url); // SSRF check; unsafe gives 400
        String secret = newSecret();
        Endpoint endpoint = new Endpoint(UUID.randomUUID(), applicationId, url, cipher.encrypt(secret), eventTypes);
        repository.save(endpoint);
        return new CreatedEndpoint(endpoint, secret);
    }

    @Transactional(readOnly = true)
    public List<Endpoint> list(UUID applicationId) {
        return repository.findAllByApplicationIdOrderByCreatedAtAsc(applicationId);
    }

    @Transactional(readOnly = true)
    public Endpoint get(UUID applicationId, UUID endpointId) {
        return repository.findByIdAndApplicationId(endpointId, applicationId)
                .orElseThrow(() -> new NotFoundException("Endpoint not found"));
    }

    private String newSecret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return "whsec_" + Base64.getEncoder().encodeToString(bytes);
    }
}
