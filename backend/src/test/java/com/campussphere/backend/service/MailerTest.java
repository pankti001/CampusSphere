package com.campussphere.backend.service;

import java.io.*;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/** The JDK-only mailer: a safe message, the development outbox, and the SMTP conversation (against a fake local server). */
class MailerTest {
    private static Mailer mailer(String host, int port, String security, String user, String outbox) {
        return new Mailer(host, port, security, user, user.isEmpty() ? "" : "app-pass", "", outbox, "", "");
    }

    @Test void theMessageIsPlainTextUtf8WithTheBodyEncoded() {
        String m = Mailer.message("from@example.test", "to@example.test", "Hello", "Line one\nCode: 123456\n.");
        assertTrue(m.startsWith("From: CampusSphere <from@example.test>\r\nTo: <to@example.test>\r\nSubject: Hello\r\n"), m);
        assertTrue(m.contains("Content-Type: text/plain; charset=UTF-8\r\n"));
        String encoded = m.substring(m.indexOf("\r\n\r\n") + 4).replace("\r\n", "");
        assertEquals("Line one\r\nCode: 123456\r\n.", new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));
    }

    @Test void addressesAndSubjectsCantCarryExtraHeaders(@TempDir Path dir) {
        var m = mailer("", 465, "ssl", "", dir.toString());
        assertThrows(IllegalArgumentException.class, () -> m.send("a@example.test\r\nBcc: x@example.test", "Hi", "body"));
        assertThrows(IllegalArgumentException.class, () -> m.send("a@example.test", "Hi\r\nBcc: x@example.test", "body"));
        assertThrows(IllegalArgumentException.class, () -> m.send("<a@example.test>", "Hi", "body"));
        assertThrows(IllegalArgumentException.class, () -> m.send(null, "Hi", "body"));
    }

    @Test void unencryptedMailOnlyToThisComputerAndOnlyKnownModes() {
        assertThrows(IllegalArgumentException.class, () -> mailer("smtp.example.test", 25, "none", "", ""));
        assertThrows(IllegalArgumentException.class, () -> mailer("127.0.0.1", 25, "tls?", "", ""));
        assertDoesNotThrow(() -> mailer("127.0.0.1", 25, "none", "", ""));
    }

    @Test void theOutboxSavesEachEmailAsAFile(@TempDir Path dir) throws Exception {
        var m = mailer("", 465, "ssl", "", dir.resolve("outbox").toString());
        assertTrue(m.configured());
        m.send("asha@campussphere-demo.test", "Your code", "Your code is: 654321");
        try (var files = Files.list(dir.resolve("outbox"))) {
            var all = files.toList();
            assertEquals(1, all.size());
            assertTrue(all.getFirst().getFileName().toString().endsWith("-asha@campussphere-demo.test.eml"));
            String text = Files.readString(all.getFirst());
            assertTrue(text.contains("To: <asha@campussphere-demo.test>\r\n"));
        }
    }

    @Test void withNothingSetUpNothingIsSent() throws Exception {
        var m = mailer("", 465, "ssl", "", "");
        assertFalse(m.configured());
        assertDoesNotThrow(() -> m.send("a@example.test", "Hi", "body"));
    }

    /** A tiny SMTP server on this computer that records what it is told. */
    @Test void speaksSmtpToTheServer() throws Exception {
        try (var server = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            List<String> heard = new ArrayList<>();
            var done = CompletableFuture.runAsync(() -> {
                try (var s = server.accept();
                     var in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
                     var out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.US_ASCII), true)) {
                    out.print("220 fake ready\r\n"); out.flush();
                    String line;
                    boolean data = false;
                    while ((line = in.readLine()) != null) {
                        heard.add(line);
                        if (data) {
                            if (line.equals(".")) { data = false; out.print("250 queued\r\n"); out.flush(); }
                            continue;
                        }
                        if (line.startsWith("EHLO")) { out.print("250-fake\r\n250 AUTH PLAIN\r\n"); }
                        else if (line.startsWith("AUTH PLAIN")) out.print("235 ok\r\n");
                        else if (line.startsWith("MAIL FROM") || line.startsWith("RCPT TO")) out.print("250 ok\r\n");
                        else if (line.equals("DATA")) { data = true; out.print("354 go\r\n"); }
                        else if (line.equals("QUIT")) { out.print("221 bye\r\n"); out.flush(); break; }
                        else out.print("500 what\r\n");
                        out.flush();
                    }
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            var m = mailer("127.0.0.1", server.getLocalPort(), "none", "sender@example.test", "");
            m.send("asha@campussphere-demo.test", "Your code", "Your code is: 654321");
            done.get(10, TimeUnit.SECONDS);
            assertEquals("EHLO campussphere", heard.get(0));
            String auth = new String(Base64.getDecoder().decode(heard.get(1).substring("AUTH PLAIN ".length())), StandardCharsets.UTF_8);
            assertEquals("\0sender@example.test\0app-pass", auth);
            assertEquals("MAIL FROM:<sender@example.test>", heard.get(2));
            assertEquals("RCPT TO:<asha@campussphere-demo.test>", heard.get(3));
            assertEquals("DATA", heard.get(4));
            assertTrue(heard.contains("Subject: Your code"));
            assertEquals("QUIT", heard.getLast());
            assertEquals(".", heard.get(heard.size() - 2));
        }
    }

    @Test void aRefusingServerIsAnError() throws Exception {
        try (var server = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            var done = CompletableFuture.runAsync(() -> {
                try (var s = server.accept(); var out = s.getOutputStream()) {
                    out.write("554 no thanks\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            var m = mailer("127.0.0.1", server.getLocalPort(), "none", "", "");
            assertThrows(IOException.class, () -> m.send("a@example.test", "Hi", "body"));
            done.get(10, TimeUnit.SECONDS);
        }
    }
}
