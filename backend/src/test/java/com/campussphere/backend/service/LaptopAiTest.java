package com.campussphere.backend.service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** The online server's link to the AI model on the owner's laptop, used through the ordinary TutorModel. */
class LaptopAiTest {
    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final List<TutorModel.Turn> ASK = List.of(new TutorModel.Turn("user", "What is a stack?"));
    private final ObjectMapper json = new ObjectMapper();
    private LaptopAi ai;
    private TutorModel tutor;

    @BeforeEach void start() throws Exception {
        ai = new LaptopAi(KEY, "qwen3.5:4b", 0,
                new LaptopAi.Waits(Duration.ofMillis(300), Duration.ofSeconds(5), Duration.ofSeconds(2)), json);
        tutor = new TutorModel("http://127.0.0.1:" + ai.port(), "qwen3.5:4b", json);
    }

    @AfterEach void stop() { ai.destroy(); }

    private static byte[] line(String text, boolean done) {
        return ("{\"message\":{\"content\":\"" + text + "\"},\"done\":" + done + "}\n").getBytes(StandardCharsets.UTF_8);
    }

    private LaptopAi.Question question() throws Exception {
        for (int i = 0; i < 20; i++) {
            var q = ai.next();
            if (q.isPresent()) return q.get();
        }
        return fail("No question arrived");
    }

    @Test void withoutTheLaptopTheTutorIsNotAvailable() {
        assertFalse(tutor.available());
        assertThrows(TutorModel.Unavailable.class, () -> tutor.stream(ASK, 100, p -> true));
    }

    @Test void theAnswerArrivesPieceByPiece() throws Exception {
        assertTrue(ai.next().isEmpty());
        assertTrue(tutor.available());
        var pieces = new StringBuffer();
        var answer = CompletableFuture.supplyAsync(() -> tutor.stream(ASK, 100, p -> { pieces.append(p).append('|'); return true; }));
        var q = question();
        assertTrue(json.readTree(q.body()).path("messages").get(0).path("content").asString().contains("stack"));
        assertTrue(ai.piece(q.id(), new byte[0], false, false));
        assertTrue(ai.piece(q.id(), line("Last in, ", false), false, false));
        assertTrue(ai.piece(q.id(), line("first out.", true), true, false));
        var result = answer.get(5, TimeUnit.SECONDS);
        assertEquals("Last in, first out.", result.text());
        assertFalse(result.stopped());
        assertEquals("Last in, |first out.|", pieces.toString());
    }

    @Test void whenTheStudentStopsTheLaptopIsToldToStop() throws Exception {
        ai.next();
        var answer = CompletableFuture.supplyAsync(() -> tutor.stream(ASK, 100, p -> false));
        var q = question();
        ai.piece(q.id(), line("One", false), false, false);
        assertTrue(answer.get(5, TimeUnit.SECONDS).stopped());
        boolean goOn = true;
        for (int i = 0; i < 50 && goOn; i++) { goOn = ai.piece(q.id(), line("more", false), false, false); Thread.sleep(50); }
        assertFalse(goOn);
    }

    @Test void aSilentOrFailingLaptopIsNotAvailable() throws Exception {
        ai.next();
        var failing = CompletableFuture.supplyAsync(() -> tutor.stream(ASK, 100, p -> true));
        ai.piece(question().id(), new byte[0], false, true);
        assertInstanceOf(TutorModel.Unavailable.class, assertThrows(Exception.class, () -> failing.get(5, TimeUnit.SECONDS)).getCause());
        var silent = CompletableFuture.supplyAsync(() -> tutor.stream(ASK, 100, p -> true));
        question();
        assertInstanceOf(TutorModel.Unavailable.class, assertThrows(Exception.class, () -> silent.get(8, TimeUnit.SECONDS)).getCause());
    }

    @Test void anAnswerCutOffHalfwayCountsAsStopped() throws Exception {
        ai.next();
        var answer = CompletableFuture.supplyAsync(() -> tutor.stream(ASK, 100, p -> true));
        var q = question();
        ai.piece(q.id(), line("Half", false), false, false);
        ai.piece(q.id(), new byte[0], false, true);
        var result = answer.get(5, TimeUnit.SECONDS);
        assertEquals("Half", result.text());
        assertTrue(result.stopped());
    }

    @Test void onlyTheRightKeyIsAccepted() throws Exception {
        assertTrue(ai.accepts(KEY));
        assertFalse(ai.accepts(null));
        assertFalse(ai.accepts(""));
        assertFalse(ai.accepts(KEY + "0"));
        var off = new LaptopAi("", "qwen3.5:4b", 0, new LaptopAi.Waits(Duration.ofMillis(1), Duration.ofMillis(1), Duration.ofMillis(1)), json);
        assertFalse(off.accepts(""));
        off.destroy();
        assertThrows(IllegalArgumentException.class, () -> new LaptopAi("short", "m", 0,
                new LaptopAi.Waits(Duration.ofMillis(1), Duration.ofMillis(1), Duration.ofMillis(1)), json));
    }
}
