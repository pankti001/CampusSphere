package com.campussphere.backend.service;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;

/** What only the online server uses: email through the owner's Google script, and the key for the laptop's AI model. */
class OnlineServicesTest {
    private static final String KEY = "a-long-enough-test-key-123";
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicReference<String> heard = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private volatile String reply = "{\"ok\":true}";
    private HttpServer server;
    private String address;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        address = "http://127.0.0.1:" + server.getAddress().getPort();
        // Like Google: the script answers with a redirect to the page that holds its reply.
        server.createContext("/exec", x -> {
            heard.set(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            x.getResponseHeaders().add("Location", address + "/reply");
            x.sendResponseHeaders(302, -1);
            x.close();
        });
        server.createContext("/reply", x -> {
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(x.getRequestMethod().equals("GET") ? 200 : 405, bytes.length);
            x.getResponseBody().write(bytes);
            x.close();
        });
        server.createContext("/api/tags", x -> {
            authorization.set(x.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "{\"models\":[{\"name\":\"qwen3.5:4b\"}]}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, bytes.length);
            x.getResponseBody().write(bytes);
            x.close();
        });
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    private static Mailer mailer(String url, String key) { return new Mailer("", 465, "ssl", "", "", "", "", url, key); }

    @Test void theScriptGetsTheEmailAndItsKey() throws Exception {
        var m = mailer(address + "/exec", KEY);
        assertTrue(m.configured());
        m.send("asha@example.test", "Your code", "Code: 123456\n\"quoted\"");
        var sent = json.readTree(heard.get());
        assertEquals(KEY, sent.path("key").asString());
        assertEquals("asha@example.test", sent.path("to").asString());
        assertEquals("Your code", sent.path("subject").asString());
        assertEquals("Code: 123456\n\"quoted\"", sent.path("body").asString());
    }

    @Test void aRefusalOrAnErrorPageIsAFailure() {
        for (String answer : List.of("{\"ok\":false}", "<html>Sign in</html>", "")) {
            reply = answer;
            assertThrows(IOException.class, () -> mailer(address + "/exec", KEY).send("asha@example.test", "Hi", "Body"), answer);
        }
    }

    @Test void onlyGooglesScriptAddressAndALongKeyAreAccepted() {
        assertThrows(IllegalArgumentException.class, () -> mailer("https://example.test/exec", KEY));
        assertThrows(IllegalArgumentException.class, () -> mailer("https://script.google.com/macros/s/x/exec", "short"));
        assertDoesNotThrow(() -> mailer("https://script.google.com/macros/s/x/exec", KEY));
    }

    @Test void theModelKeyIsSentOnlyWhenSetAndOnlyEncrypted() {
        assertTrue(new TutorModel(address, "qwen3.5:4b", "", json).available());
        assertNull(authorization.get());
        assertThrows(IllegalArgumentException.class, () -> new TutorModel(address, "qwen3.5:4b", KEY, json));
        var request = TutorModel.request(java.net.URI.create("https://ai.example.test/api/tags"), KEY).build();
        assertEquals("Bearer " + KEY, request.headers().firstValue("Authorization").orElseThrow());
    }
}
