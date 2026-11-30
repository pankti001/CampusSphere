package com.campussphere.backend.controller;

import java.util.List;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.service.StudyAssistant;
import com.campussphere.backend.service.StudyAssistant.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The study assistant (phase 3). Spring Security limits /api/student/** to students; the service takes the student
 * and college from the signed-in account. Changes only happen through confirm, once, within 10 minutes.
 */
@RestController
@RequestMapping("/api/student/study/assistant")
public class StudyAssistantController {
    private final StudyAssistant assistant;

    public StudyAssistantController(StudyAssistant assistant) {
        this.assistant = assistant;
    }

    @GetMapping
    Conversation conversation(@AuthenticationPrincipal Account actor) { return assistant.conversation(actor); }

    /** Sends a message; returns the new messages (the student's and the assistant's reply). */
    @PostMapping("/messages")
    List<Message> ask(@AuthenticationPrincipal Account actor, @RequestBody Ask in) { return assistant.ask(actor, in); }

    @PostMapping("/actions/{token}/confirm")
    List<Message> confirm(@AuthenticationPrincipal Account actor, @PathVariable String token) { return assistant.confirm(actor, token); }

    @PostMapping("/actions/{token}/cancel")
    List<Message> cancel(@AuthenticationPrincipal Account actor, @PathVariable String token) { return assistant.cancel(actor, token); }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear(@AuthenticationPrincipal Account actor) { assistant.clear(actor); }
}
