package com.campussphere.backend.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.Key;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.campussphere.backend.security.ApiError;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Jwk;
import io.jsonwebtoken.security.Jwks;

/**
 * Checks the ID token the app gets from "Continue with Google". The token is trusted only when Google signed it, it
 * was made for this app (the web client ID), it has not expired, and Google itself vouches for the email address.
 * Google's public signing keys are downloaded when needed and kept for an hour.
 */
@Component
public class GoogleIdentity {
    /** The person Google confirmed. The email is in lower case, like every stored email. */
    public record Person(String email, String name) {}

    /** Downloads Google's public keys as JSON. */
    interface KeySource {
        String read() throws IOException, InterruptedException;
    }

    private static final Logger LOG = LoggerFactory.getLogger(GoogleIdentity.class);
    private static final URI KEYS = URI.create("https://www.googleapis.com/oauth2/v3/certs");
    private static final Set<String> ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");
    private static final long KEEP_KEYS_MILLIS = Duration.ofHours(1).toMillis();
    /** An unknown key asks Google again, but not more than once a minute, so made-up tokens can't flood Google. */
    private static final long RETRY_MILLIS = Duration.ofMinutes(1).toMillis();

    private final String clientId;
    private final KeySource source;
    private Map<String, Key> keys = Map.of();
    private long loadedAt;

    @Autowired
    GoogleIdentity(@Value("${app.google.client-id:}") String clientId) {
        this(clientId, GoogleIdentity::download);
    }

    GoogleIdentity(String clientId, KeySource source) {
        this.clientId = clientId.trim();
        this.source = source;
    }

    public Person verify(String idToken) {
        if (clientId.isEmpty()) throw ApiError.GOOGLE_SIGN_IN_UNAVAILABLE.exception();
        Claims claims;
        try {
            claims = Jwts.parser()
                    .keyLocator(header -> key(String.valueOf(header.get("kid"))))
                    .requireAudience(clientId)
                    .clockSkewSeconds(60)
                    .build().parseSignedClaims(idToken).getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            throw ApiError.INVALID_AUTHENTICATION.exception();
        }
        if (!ISSUERS.contains(String.valueOf(claims.getIssuer())) || claims.getExpiration() == null) {
            throw ApiError.INVALID_AUTHENTICATION.exception();
        }
        Object email = claims.get("email");
        if (!(email instanceof String address) || address.isBlank()) throw ApiError.INVALID_AUTHENTICATION.exception();
        String normal = address.trim().toLowerCase(Locale.ROOT);
        // Google is only the owner of Gmail addresses and of Workspace (college or company) addresses, which carry
        // "hd". For any other address the person may no longer own the mailbox, so it can't open an account here.
        boolean googleOwnsIt = normal.endsWith("@gmail.com")
                || claims.get("hd") instanceof String domain && !domain.isBlank();
        if (!Boolean.TRUE.equals(claims.get("email_verified")) || !googleOwnsIt) {
            throw ApiError.GOOGLE_EMAIL_NOT_SUPPORTED.exception();
        }
        String name = claims.get("name") instanceof String given && !given.isBlank()
                ? given.trim() : normal.substring(0, normal.indexOf('@'));
        return new Person(normal, name.length() > 100 ? name.substring(0, 100).trim() : name);
    }

    private synchronized Key key(String id) {
        long age = System.currentTimeMillis() - loadedAt;
        if (age > KEEP_KEYS_MILLIS || (!keys.containsKey(id) && age > RETRY_MILLIS)) load();
        Key key = keys.get(id);
        if (key == null) throw new IllegalArgumentException("Unknown Google signing key");
        return key;
    }

    private void load() {
        try {
            var fresh = new HashMap<String, Key>();
            for (Jwk<?> jwk : Jwks.setParser().build().parse(source.read()).getKeys()) {
                fresh.put(jwk.getId(), jwk.toKey());
            }
            keys = Map.copyOf(fresh);
            loadedAt = System.currentTimeMillis();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ApiError.GOOGLE_SIGN_IN_UNAVAILABLE.exception();
        } catch (IOException | JwtException e) {
            LOG.warn("Google's sign-in keys could not be read: {}", e.toString());
            throw ApiError.GOOGLE_SIGN_IN_UNAVAILABLE.exception();
        }
    }

    private static String download() throws IOException, InterruptedException {
        try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var response = http.send(HttpRequest.newBuilder(KEYS).timeout(Duration.ofSeconds(8)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw new IOException("status " + response.statusCode());
            return response.body();
        }
    }
}
