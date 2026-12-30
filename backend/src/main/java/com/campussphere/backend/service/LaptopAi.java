package com.campussphere.backend.service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Lets the online server use the AI model on the owner's laptop. The free host is too small for the model, and nothing
 * on the laptop is opened to the internet: the laptop calls this server, waits for a question, and sends the answer back
 * piece by piece.
 *
 * To the rest of the server this looks like Ollama running on the same computer (127.0.0.1:11434, reachable only from
 * inside), so TutorModel and StudyLocalModel are the same online and on the laptop. When the laptop isn't connected it
 * answers "not available". The laptop must send the secret key (app.ai.link-key); without a key this is switched off.
 */
@Component
@Profile("online")
public class LaptopAi implements DisposableBean {
    private static final Logger log = LoggerFactory.getLogger(LaptopAi.class);
    static final int MAX_QUESTION = 200_000, MAX_PIECE = 100_000, MAX_WAITING = 10;

    /** A question for the laptop: the exact text Ollama's /api/chat expects. */
    public record Question(String id, String body) {}
    /** How long to wait: for the next question, for a free laptop, and for any word from the laptop about a question. */
    record Waits(Duration poll, Duration queue, Duration quiet) {}
    private record Piece(byte[] data, boolean last, boolean failed) {}

    private static final class Job {
        final String id = UUID.randomUUID().toString();
        final String body;
        final BlockingQueue<Piece> pieces = new LinkedBlockingQueue<>();
        volatile boolean taken, over;
        Job(String body) { this.body = body; }
    }

    private final byte[] key;
    private final Waits waits;
    private final byte[] tags;
    private final BlockingQueue<Job> waiting = new LinkedBlockingQueue<>(MAX_WAITING);
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();
    private final HttpServer inside;
    private volatile long lastSeen = System.nanoTime() - Duration.ofHours(1).toNanos();

    @Autowired
    LaptopAi(@Value("${app.ai.link-key:}") String key, @Value("${app.tutor.model.name:qwen3.5:4b}") String model,
             @Value("${app.ai.link-port:11434}") int port, ObjectMapper json) throws IOException {
        this(key, model, port, new Waits(Duration.ofSeconds(25), Duration.ofSeconds(200), Duration.ofSeconds(30)), json);
    }

    LaptopAi(String key, String model, int port, Waits waits, ObjectMapper json) throws IOException {
        this.key = key.strip().getBytes(StandardCharsets.UTF_8);
        this.waits = waits;
        this.tags = json.writeValueAsBytes(Map.of("models", List.of(Map.of("name", model))));
        if (this.key.length == 0) { inside = null; return; }
        if (this.key.length < 32) throw new IllegalArgumentException("app.ai.link-key must have at least 32 characters");
        inside = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 0);
        inside.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        inside.createContext("/api/tags", x -> reply(x, connected() ? 200 : 503, connected() ? tags : new byte[0]));
        inside.createContext("/api/chat", this::chat);
        inside.start();
    }

    int port() { return inside.getAddress().getPort(); }

    /** Whether this is the laptop's key. Always false when no key is set. */
    public boolean accepts(String given) {
        return key.length > 0 && given != null && MessageDigest.isEqual(key, given.getBytes(StandardCharsets.UTF_8));
    }

    /** The laptop asks for work: waits a while and returns the next question, or nothing. */
    public Optional<Question> next() throws InterruptedException {
        boolean wasAway = !connected();
        lastSeen = System.nanoTime();
        if (wasAway) log.info("The laptop's AI model is connected");
        try {
            long end = System.nanoTime() + waits.poll().toNanos();
            for (long left; (left = end - System.nanoTime()) > 0; ) {
                Job job = waiting.poll(left, TimeUnit.NANOSECONDS);
                if (job == null) break;
                if (job.over) continue;
                job.taken = true;
                return Optional.of(new Question(job.id, job.body));
            }
            return Optional.empty();
        } finally {
            lastSeen = System.nanoTime();
        }
    }

    /** The laptop sends more of an answer (empty = "still working"). False tells it to stop: nobody is reading. */
    public boolean piece(String id, byte[] data, boolean last, boolean failed) {
        lastSeen = System.nanoTime();
        Job job = jobs.get(id);
        if (job == null || job.over || data.length > MAX_PIECE) return false;
        job.pieces.add(new Piece(data, last, failed));
        return true;
    }

    /** The laptop is waiting for work or was heard a moment ago. */
    boolean connected() {
        return System.nanoTime() - lastSeen < waits.poll().plusSeconds(10).toNanos();
    }

    private void chat(HttpExchange x) throws IOException {
        byte[] body = x.getRequestBody().readNBytes(MAX_QUESTION + 1);
        if (body.length > MAX_QUESTION) { reply(x, 413, new byte[0]); return; }
        Job job = new Job(new String(body, StandardCharsets.UTF_8));
        jobs.put(job.id, job);
        boolean started = false;
        try {
            if (!connected() || !waiting.offer(job)) { reply(x, 503, new byte[0]); return; }
            long queued = System.nanoTime(), heard = queued;
            while (true) {
                Piece piece = job.pieces.poll(500, TimeUnit.MILLISECONDS);
                long now = System.nanoTime();
                if (piece == null) {
                    if (!job.taken) heard = now;
                    boolean tooLong = job.taken ? now - heard > waits.quiet().toNanos()
                            : !connected() || now - queued > waits.queue().toNanos();
                    if (!tooLong) continue;
                }
                if (piece == null || piece.failed()) {
                    // Before the answer began: a clear "not available". After: an unreadable last line, so the half
                    // answer counts as stopped and not as complete.
                    if (!started) reply(x, 503, new byte[0]);
                    else x.getResponseBody().write("{cut off\n".getBytes(StandardCharsets.UTF_8));
                    return;
                }
                heard = now;
                if (piece.data().length > 0) {
                    if (!started) { x.sendResponseHeaders(200, 0); started = true; }
                    x.getResponseBody().write(piece.data());
                    x.getResponseBody().flush();
                }
                if (piece.last()) {
                    if (started) x.getResponseBody().close(); else reply(x, 503, new byte[0]);
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException e) {
            // The student stopped the answer or left.
        } finally {
            job.over = true;
            jobs.remove(job.id);
            waiting.remove(job);
            x.close();
        }
    }

    private static void reply(HttpExchange x, int status, byte[] body) throws IOException {
        x.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) x.getResponseBody().write(body);
        x.close();
    }

    @Override public void destroy() { if (inside != null) inside.stop(0); }
}
