package com.campussphere.backend.service;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Predicate;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * The AI Personal Tutor's model: a free AI model running on this computer through Ollama (no account, no key, nothing
 * sent to the internet). It writes an answer piece by piece, so the app can show it as it's written. Each piece goes
 * to [onPiece]; when that returns false (the student stopped the answer or left), reading stops at once.
 * The online server reaches the laptop's model through an encrypted tunnel (app.tutor.model.url) that only opens with
 * a secret key (app.ai.key). When the laptop is off, the tutor says it isn't available.
 */
@Component
public class TutorModel {
    /** One message for the model: role is system, user or assistant. */
    public record Turn(String role, String content) {}
    /** The answer written so far, and whether it was stopped before the model finished. */
    public record Result(String text, boolean stopped) {}
    /** The model isn't running or answered with an error. */
    public static class Unavailable extends RuntimeException {
        public Unavailable(String why) { super(why); }
    }

    private final URI url;
    private final URI tags;
    private final String model;
    private final ObjectMapper json;
    private final HttpClient http;
    private final String key;

    TutorModel(@Value("${app.tutor.model.url:http://127.0.0.1:11434}") String url,
               @Value("${app.tutor.model.name:qwen3.5:4b}") String model, @Value("${app.ai.key:}") String key,
               ObjectMapper json) {
        String base = url.replaceAll("/+$", "");
        this.url = URI.create(base + "/api/chat");
        this.tags = URI.create(base + "/api/tags");
        this.model = model;
        this.key = safeKey(key, base);
        this.json = json;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    }

    /** The key for a model on another computer; never sent over an unencrypted connection. */
    static String safeKey(String key, String url) {
        if (!key.isBlank() && !url.startsWith("https://"))
            throw new IllegalArgumentException("app.ai.key needs an https:// model address");
        return key.strip();
    }

    static HttpRequest.Builder request(URI uri, String key) {
        var request = HttpRequest.newBuilder(uri);
        return key.isEmpty() ? request : request.header("Authorization", "Bearer " + key);
    }

    /** Whether the model answers at all (a quick check, no answer is written). */
    public boolean available() {
        try {
            var r = http.send(request(tags, key).timeout(Duration.ofSeconds(3)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            return r.statusCode() == 200 && r.body().contains(model.split(":")[0]);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    public Result stream(List<Turn> turns, int maxTokens, Predicate<String> onPiece) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("stream", true);
        body.put("think", false);
        body.put("keep_alive", "30m");
        body.put("options", Map.of("temperature", 0.4, "num_predict", maxTokens, "num_ctx", 8192));
        body.put("messages", turns.stream().map(t -> Map.of("role", t.role(), "content", t.content())).toList());
        var text = new StringBuilder();
        HttpResponse<InputStream> response;
        try {
            var request = request(url, key).timeout(Duration.ofMinutes(4)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("interrupted");
        } catch (Exception e) {
            throw new Unavailable(e.getClass().getSimpleName());
        }
        if (response.statusCode() != 200) throw new Unavailable("HTTP " + response.statusCode());
        try (InputStream in = response.body();
             var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                var node = json.readTree(line);
                if (node.has("error")) throw new Unavailable(node.path("error").asString(""));
                String piece = node.path("message").path("content").asString("");
                if (!piece.isEmpty()) {
                    if (text.length() + piece.length() > 19_000) return new Result(text.toString(), true);
                    text.append(piece);
                    if (!onPiece.test(piece)) return new Result(text.toString(), true);
                }
                if (node.path("done").asBoolean(false)) return new Result(text.toString(), false);
            }
            return new Result(text.toString(), false);
        } catch (Unavailable e) {
            throw e;
        } catch (Exception e) {
            if (text.isEmpty()) throw new Unavailable(e.getClass().getSimpleName());
            return new Result(text.toString(), true);
        }
    }
}
