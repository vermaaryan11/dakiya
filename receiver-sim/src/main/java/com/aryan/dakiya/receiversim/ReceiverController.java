package com.aryan.dakiya.receiversim;

import java.util.List;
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
 *   <li>PUT /control: change mode and delay</li>
 *   <li>GET /stats, GET /received-ids: what arrived</li>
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
            @RequestBody(required = false) String body) throws InterruptedException {
        if (webhookId == null || webhookId.isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        ReceiverState.Control control = state.control();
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

    public record ControlRequest(Mode mode, Long delayMs) {
    }

    @PutMapping("/control")
    public ReceiverState.Control control(@RequestBody ControlRequest request) {
        ReceiverState.Control current = state.control();
        Mode mode = request.mode() == null ? current.mode() : request.mode();
        long delay = request.delayMs() == null ? current.delayMs() : Math.max(0, request.delayMs());
        ReceiverState.Control updated = new ReceiverState.Control(mode, delay);
        state.setControl(updated);
        return updated;
    }

    @GetMapping("/control")
    public ReceiverState.Control currentControl() {
        return state.control();
    }

    @GetMapping("/stats")
    public ReceiverState.Stats stats() {
        return state.stats();
    }

    @GetMapping("/received-ids")
    public List<String> receivedIds() {
        return state.receivedIds();
    }

    @PostMapping("/reset")
    public ResponseEntity<Void> reset() {
        state.reset();
        return ResponseEntity.noContent().build();
    }
}
