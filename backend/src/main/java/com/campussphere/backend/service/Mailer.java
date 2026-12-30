package com.campussphere.backend.service;

import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends plain-text emails with only the JDK (no mail library). Four ways, chosen by settings:
 * - Script (app.mail.script-url set): to the owner's own Google Apps Script, which sends it from their Gmail. Used by the
 *   online server, because free hosts block the mail ports. The script only accepts requests with its secret key.
 * - SMTP (app.mail.host set): to a real mail server, for example smtp.gmail.com with an app password. The connection is
 *   encrypted (TLS on port 465, or STARTTLS on 587) and the server's certificate and name are checked.
 * - Outbox (app.mail.outbox-dir set, no host): for development only, each email is saved as a .eml file in that folder.
 * - Neither: nothing is sent; this is logged without the message content.
 * Addresses and the subject are checked for line breaks, so nobody can add their own mail headers.
 */
@Component
public class Mailer {
    private static final Logger log = LoggerFactory.getLogger(Mailer.class);

    private final String host;
    private final int port;
    private final String security;
    private final String username;
    private final String password;
    private final String from;
    private final String outbox;
    private final URI script;
    private final String scriptKey;
    private final ObjectMapper json = new ObjectMapper();

    Mailer(@Value("${app.mail.host:}") String host, @Value("${app.mail.port:465}") int port,
           @Value("${app.mail.security:ssl}") String security, @Value("${app.mail.username:}") String username,
           @Value("${app.mail.password:}") String password, @Value("${app.mail.from:}") String from,
           @Value("${app.mail.outbox-dir:}") String outbox,
           @Value("${app.mail.script-url:}") String scriptUrl, @Value("${app.mail.script-key:}") String scriptKey) {
        this.host = host.strip();
        this.port = port;
        this.security = security.strip().toLowerCase(Locale.ROOT);
        this.username = username.strip();
        this.password = password;
        this.from = from.isBlank() ? username.strip() : from.strip();
        this.outbox = outbox.strip();
        this.script = scriptUrl.isBlank() ? null : URI.create(scriptUrl.strip());
        this.scriptKey = scriptKey.strip();
        if (script != null && !scriptUrl.strip().startsWith("https://script.google.com/") && !"127.0.0.1".equals(script.getHost()))
            throw new IllegalArgumentException("app.mail.script-url must start with https://script.google.com/");
        if (script != null && this.scriptKey.length() < 20)
            throw new IllegalArgumentException("app.mail.script-key must have at least 20 characters");
        if (!this.security.equals("ssl") && !this.security.equals("starttls") && !this.security.equals("none"))
            throw new IllegalArgumentException("app.mail.security must be ssl, starttls or none");
        if (this.security.equals("none") && !this.host.isEmpty() && !this.host.equals("127.0.0.1") && !this.host.equals("localhost"))
            throw new IllegalArgumentException("Unencrypted mail is only allowed to this computer");
    }

    /** Whether emails go anywhere (a mail server or the development outbox). */
    public boolean configured() { return script != null || !host.isEmpty() || !outbox.isEmpty(); }

    public void send(String to, String subject, String body) throws IOException {
        if (to == null || !to.matches("[^\\s<>\"\\r\\n]+@[^\\s<>\"\\r\\n]+") || subject.contains("\r") || subject.contains("\n"))
            throw new IllegalArgumentException("Unsafe address or subject");
        if (script != null) throughScript(to, subject, body);
        else if (!host.isEmpty()) smtp(to, subject, body);
        else if (!outbox.isEmpty()) saveToOutbox(to, subject, body);
        else log.info("Email not set up (app.mail.host or app.mail.outbox-dir); a message to one account was not sent");
    }

    private void throughScript(String to, String subject, String body) throws IOException {
        // Google answers with a redirect to a one-time address that holds the script's reply.
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NORMAL).build()) {
            var request = HttpRequest.newBuilder(script).timeout(Duration.ofSeconds(40)).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                            Map.of("key", scriptKey, "to", to, "subject", subject, "body", body)))).build();
            var reply = http.send(request, HttpResponse.BodyHandlers.ofString());
            boolean sent = false;
            try { sent = reply.statusCode() == 200 && json.readTree(reply.body()).path("ok").asBoolean(false); }
            catch (RuntimeException notJson) { /* an error page instead of the script's reply */ }
            if (!sent) throw new IOException("Mail script did not send it (HTTP " + reply.statusCode() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while sending");
        }
    }

    static String message(String from, String to, String subject, String body) {
        String encoded = Base64.getMimeEncoder(76, "\r\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(body.replace("\r\n", "\n").replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8));
        return "From: CampusSphere <" + from + ">\r\n"
                + "To: <" + to + ">\r\n"
                + "Subject: " + subject + "\r\n"
                + "Date: " + ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME) + "\r\n"
                + "Message-ID: <" + UUID.randomUUID() + "@campussphere>\r\n"
                + "MIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\n"
                + "Content-Transfer-Encoding: base64\r\n"
                + "\r\n" + encoded + "\r\n";
    }

    private void saveToOutbox(String to, String subject, String body) throws IOException {
        Path dir = Path.of(outbox);
        Files.createDirectories(dir);
        String name = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").format(ZonedDateTime.now()) + "-"
                + to.replaceAll("[^A-Za-z0-9@._-]", "_") + ".eml";
        Files.writeString(dir.resolve(name), message(from.isEmpty() ? "no-reply@campussphere.local" : from, to, subject, body),
                StandardCharsets.UTF_8);
    }

    // ---- SMTP ----

    private static final class Conversation implements Closeable {
        Socket socket;
        BufferedReader in;
        Writer out;

        void attach(Socket s) throws IOException {
            socket = s;
            socket.setSoTimeout(20_000);
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
            out = new OutputStreamWriter(s.getOutputStream(), StandardCharsets.US_ASCII);
        }

        /** Reads a (possibly multi-line) reply and checks its code. */
        String expect(int... codes) throws IOException {
            String line;
            var all = new StringBuilder();
            do {
                line = in.readLine();
                if (line == null) throw new IOException("Mail server closed the connection");
                all.append(line).append('\n');
            } while (line.length() > 3 && line.charAt(3) == '-');
            int code = Integer.parseInt(line.substring(0, 3));
            for (int c : codes) if (c == code) return all.toString();
            throw new IOException("Mail server answered " + code);
        }

        String command(String text, int... codes) throws IOException {
            out.write(text + "\r\n");
            out.flush();
            return expect(codes);
        }

        @Override public void close() throws IOException { if (socket != null) socket.close(); }
    }

    private static SSLSocket tls(Socket plain, String host, int port) throws IOException {
        var factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        var socket = (SSLSocket) (plain == null ? factory.createSocket() : factory.createSocket(plain, host, port, true));
        var params = socket.getSSLParameters();
        params.setEndpointIdentificationAlgorithm("HTTPS"); // the certificate must belong to this host
        socket.setSSLParameters(params);
        return socket;
    }

    private void smtp(String to, String subject, String body) throws IOException {
        try (var c = new Conversation()) {
            if (security.equals("ssl")) {
                var s = tls(null, host, port);
                s.connect(new InetSocketAddress(host, port), 10_000);
                s.startHandshake();
                c.attach(s);
            } else {
                var s = new Socket();
                s.connect(new InetSocketAddress(host, port), 10_000);
                c.attach(s);
            }
            c.expect(220);
            String ehlo = c.command("EHLO campussphere", 250);
            if (security.equals("starttls")) {
                if (!ehlo.toUpperCase(Locale.ROOT).contains("STARTTLS")) throw new IOException("Mail server doesn't offer STARTTLS");
                c.command("STARTTLS", 220);
                var s = tls(c.socket, host, port);
                s.startHandshake();
                c.attach(s);
                c.command("EHLO campussphere", 250);
            }
            if (!username.isEmpty()) {
                String token = Base64.getEncoder().encodeToString(("\0" + username + "\0" + password).getBytes(StandardCharsets.UTF_8));
                c.command("AUTH PLAIN " + token, 235);
            }
            c.command("MAIL FROM:<" + from + ">", 250);
            c.command("RCPT TO:<" + to + ">", 250, 251);
            c.command("DATA", 354);
            // Lines starting with "." are doubled (SMTP's end-of-message marker is a line with a single ".").
            String data = message(from, to, subject, body).replace("\r\n.", "\r\n..");
            c.out.write(data);
            c.command(".", 250);
            try { c.command("QUIT", 221); } catch (IOException ignored) { }
        }
    }
}
