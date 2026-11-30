package com.campussphere.backend.service;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

import com.campussphere.backend.security.ApiError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Sends a tutor answer to the app as it's written (Server-Sent Events, part of Spring MVC; no extra library).
 * Events: "start" (the saved question), "piece" (more answer text), then "done" (the saved answer) or "error".
 * The stream carries only the student's own answer, on their own signed-in request. If the app goes away or the
 * student stops, the model stops and what was written is saved as STOPPED. At most a few answers are written at the
 * same time on this server; more requests are told to try again in a moment.
 */
@Component
public class TutorStreams {
    private static final Logger log = LoggerFactory.getLogger(TutorStreams.class);
    static final long TIMEOUT_MS = 5 * 60 * 1000L;

    private final Tutor tutor;
    private final TutorModel model;
    private final Semaphore slots = new Semaphore(3);
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    public TutorStreams(Tutor tutor, TutorModel model) {
        this.tutor = tutor;
        this.model = model;
    }

    /** Reserves a slot before the question is saved; refused when the tutor is already writing several answers. */
    public void reserve() {
        if (!slots.tryAcquire()) throw ApiError.TUTOR_QUEUE_FULL.exception();
    }

    public void release() { slots.release(); }

    /** Writes the answer for [job] on a worker and streams it; the reserved slot is released when it ends. */
    public SseEmitter stream(Tutor.Job job) {
        var emitter = new SseEmitter(TIMEOUT_MS);
        workers.submit(() -> {
            boolean[] gone = {false};
            var written = new StringBuilder();
            try {
                gone[0] = !send(emitter, "start", Map.of("conversationId", job.conversationId(), "questionId", job.questionId()));
                if (gone[0]) {
                    tutor.finish(job, "", "STOPPED");
                    return;
                }
                var result = model.stream(job.turns(), job.maxTokens(), piece -> {
                    written.append(piece);
                    if (send(emitter, "piece", Map.of("text", piece))) return true;
                    gone[0] = true;
                    return false;
                });
                var saved = tutor.finish(job, result.text(), result.stopped() ? "STOPPED" : "COMPLETE");
                if (!gone[0]) send(emitter, "done", saved);
            } catch (TutorModel.Unavailable e) {
                log.info("Tutor model not available ({})", e.getMessage());
                var saved = tutor.finish(job, written.toString(), written.isEmpty() ? "FAILED" : "STOPPED");
                if (!gone[0]) send(emitter, "error", Map.of("code", "TUTOR_UNAVAILABLE",
                        "message", "The tutor isn't available right now. Try again later.", "answer", saved));
            } catch (RuntimeException e) {
                log.warn("Tutor answer failed", e);
                try { tutor.finish(job, written.toString(), written.isEmpty() ? "FAILED" : "STOPPED"); } catch (RuntimeException ignored) { }
                if (!gone[0]) send(emitter, "error", Map.of("code", "TUTOR_FAILED", "message", "Something went wrong. Try again."));
            } finally {
                slots.release();
                try { emitter.complete(); } catch (RuntimeException ignored) { }
            }
        });
        return emitter;
    }

    private static boolean send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data));
            return true;
        } catch (IOException | IllegalStateException e) {
            return false;
        }
    }
}
