package com.campussphere.backend.controller;

import java.util.List;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.service.Tutor;
import com.campussphere.backend.service.Tutor.*;
import com.campussphere.backend.service.TutorStreams;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The AI Personal Tutor. Spring Security limits /api/student/** to students; the service takes the student and
 * college from the signed-in account, so a student only ever reaches their own chats and notes. Asking (and writing
 * an answer again) returns the answer as a live stream.
 */
@RestController
@RequestMapping("/api/student/tutor")
public class TutorController {
    private final Tutor tutor;
    private final TutorStreams streams;

    public TutorController(Tutor tutor, TutorStreams streams) {
        this.tutor = tutor;
        this.streams = streams;
    }

    @GetMapping("/status")
    Status status(@AuthenticationPrincipal Account actor) { return tutor.status(actor); }

    @GetMapping("/conversations")
    List<Conversation> conversations(@AuthenticationPrincipal Account actor) { return tutor.conversations(actor); }

    @PostMapping("/conversations")
    @ResponseStatus(HttpStatus.CREATED)
    ConversationDetail create(@AuthenticationPrincipal Account actor, @RequestBody(required = false) NewConversation in) {
        return tutor.create(actor, in);
    }

    @GetMapping("/conversations/{id}")
    ConversationDetail conversation(@AuthenticationPrincipal Account actor, @PathVariable long id) { return tutor.conversation(actor, id); }

    @PutMapping("/conversations/{id}")
    Conversation rename(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody Rename in) {
        return tutor.rename(actor, id, in);
    }

    @DeleteMapping("/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Account actor, @PathVariable long id) { tutor.delete(actor, id); }

    /** Saves the question and streams the answer: events start, piece, then done or error. */
    @PostMapping(value = "/conversations/{id}/messages", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter ask(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody Ask in) {
        streams.reserve();
        try {
            return streams.stream(tutor.ask(actor, id, in));
        } catch (RuntimeException e) {
            streams.release();
            throw e;
        }
    }

    /** Writes the last answer again, streamed the same way. */
    @PostMapping(value = "/conversations/{id}/regenerate", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter regenerate(@AuthenticationPrincipal Account actor, @PathVariable long id) {
        streams.reserve();
        try {
            return streams.stream(tutor.regenerate(actor, id));
        } catch (RuntimeException e) {
            streams.release();
            throw e;
        }
    }

    @GetMapping("/notes")
    List<Note> notes(@AuthenticationPrincipal Account actor) { return tutor.notes(actor); }

    @PostMapping("/notes")
    @ResponseStatus(HttpStatus.CREATED)
    Note saveNote(@AuthenticationPrincipal Account actor, @RequestBody SaveNote in) { return tutor.saveNote(actor, in); }

    @GetMapping("/notes/{id}")
    Note note(@AuthenticationPrincipal Account actor, @PathVariable long id) { return tutor.note(actor, id); }

    @PutMapping("/notes/{id}")
    Note renameNote(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody Rename in) {
        return tutor.renameNote(actor, id, in);
    }

    @DeleteMapping("/notes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteNote(@AuthenticationPrincipal Account actor, @PathVariable long id) { tutor.deleteNote(actor, id); }
}
