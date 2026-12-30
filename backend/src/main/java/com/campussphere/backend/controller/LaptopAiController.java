package com.campussphere.backend.controller;

import java.io.IOException;

import com.campussphere.backend.service.LaptopAi;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Where the owner's laptop collects AI questions and sends the answers (online server only). It isn't for the app: every
 * request needs the secret key, and a wrong or missing key gets the same answer as a page that doesn't exist.
 */
@RestController
@Profile("online")
@RequestMapping("/api/ai-link")
class LaptopAiController {
    private final LaptopAi ai;

    LaptopAiController(LaptopAi ai) { this.ai = ai; }

    /** Waits up to 25 seconds for a question. 204 means none yet: ask again. */
    @PostMapping("/next")
    ResponseEntity<LaptopAi.Question> next(@RequestHeader(value = "X-Ai-Key", required = false) String key)
            throws InterruptedException {
        if (!ai.accepts(key)) return ResponseEntity.notFound().build();
        return ai.next().map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** One piece of an answer. X-State is more, done or failed. 410 means nobody is reading it any more: stop. */
    @PostMapping("/answers/{id}")
    ResponseEntity<Void> piece(@PathVariable String id, @RequestHeader(value = "X-Ai-Key", required = false) String key,
                               @RequestHeader(value = "X-State", defaultValue = "more") String state,
                               HttpServletRequest request) throws IOException {
        if (!ai.accepts(key)) return ResponseEntity.notFound().build();
        byte[] data = request.getInputStream().readNBytes(100_001);
        return ai.piece(id, data, state.equals("done"), state.equals("failed"))
                ? ResponseEntity.noContent().build() : ResponseEntity.status(410).build();
    }
}
