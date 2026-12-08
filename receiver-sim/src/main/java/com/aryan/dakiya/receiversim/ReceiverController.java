package com.aryan.dakiya.receiversim;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The fake FoodApp.
 *
 * <ul>
 *   <li>POST /hook: receive a webhook</li>
 *   <li>PUT /control: change mode, delay and (optionally) the secret for signature checks</li>
 *   <li>GET /stats, GET /received-ids, GET /hits: what arrived</li>
 *   <li>POST /reset: forget everything</li>
 * </ul>
 * Requests run on virtual threads (see application.yml), so thousands of slow requests can
 * wait at once without running out of threads.
 */
@RestController
public class ReceiverController {

    private final ReceiverState state;
    private final long loseReplyHangMs;

    public ReceiverController(ReceiverState state,
            @Value("${receiver.lose-reply-hang-ms:15000}") long loseReplyHangMs) {
        this.state = state;
        this.loseReplyHangMs = loseReplyHangMs;
    }

    @PostMapping("/hook")
    public ResponseEntity<Void> hook(@RequestHeader(name = "webhook-id", required = false) String webhookId,
            @RequestHeader(name = "webhook-timestamp", required = false) String timestamp,
            @RequestHeader(name = "webhook-signature", required = false) String signature,
            @RequestBody(required = false) String body) throws InterruptedException {
        if (webhookId == null || webhookId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        ReceiverState.Control control = state.control();
        if (control.secret() != null && !SignatureVerifier.verify(control.secret(), webhookId, timestamp, signature,
                body == null ? "" : body, System.currentTimeMillis() / 1000)) {
            state.recordRejected();
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        switch (control.mode()) {
            case DOWN -> {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
            }
            case LOSE_REPLY -> {
                boolean firstTime = state.recordAccepted(webhookId) == 1;
                if (firstTime) {
                    Thread.sleep(loseReplyHangMs);
                }
                return ResponseEntity.ok().build();
            }
            default -> {
                state.recordAccepted(webhookId);
                if (control.delayMs() > 0) {
                    Thread.sleep(control.delayMs());
                }
                return ResponseEntity.ok().build();
            }
        }
    }

    /** secret: "whsec_..." to start checking signatures, "" to stop, absent to keep as is. */
    public record ControlRequest(Mode mode, Long delayMs, String secret) {
    }

    /** What /control shows. The secret itself is never shown. */
    public record ControlView(Mode mode, long delayMs, boolean verifySignatures) {
        static ControlView of(ReceiverState.Control c) {
            return new ControlView(c.mode(), c.delayMs(), c.secret() != null);
        }
    }

    @PutMapping("/control")
    public ControlView control(@RequestBody ControlRequest request) {
        ReceiverState.Control current = state.control();
        Mode mode = request.mode() == null ? current.mode() : request.mode();
        long delay = request.delayMs() == null ? current.delayMs() : Math.max(0, request.delayMs());
        String secret = request.secret() == null ? current.secret() : (request.secret().isBlank() ? null : request.secret());
        ReceiverState.Control updated = new ReceiverState.Control(mode, delay, secret);
        state.setControl(updated);
        return ControlView.of(updated);
    }

    @GetMapping("/control")
    public ControlView currentControl() {
        return ControlView.of(state.control());
    }

    @GetMapping("/stats")
    public ReceiverState.Stats stats() {
        return state.stats();
    }

    @GetMapping("/received-ids")
    public List<String> receivedIds() {
        return state.receivedIds();
    }

    /** How many times each ID was accepted (the failure tests check repeats per ID). */
    @GetMapping("/hits")
    public Map<String, Long> hits() {
        return state.hits();
    }

    @PostMapping("/reset")
    public ResponseEntity<Void> reset() {
        state.reset();
        return ResponseEntity.noContent().build();
    }
}
