package com.campussphere.backend.service;

import java.io.IOException;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Date;
import java.util.Map;
import java.util.function.Consumer;

import com.campussphere.backend.security.ApiError;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Google ID tokens signed with a key made here, checked the same way as real ones. */
class GoogleIdentityTest {
    private static final String CLIENT = "campus-web.apps.googleusercontent.com";
    private static final KeyPair GOOGLE = Jwts.SIG.RS256.keyPair().build();
    private static final KeyPair STRANGER = Jwts.SIG.RS256.keyPair().build();
    private int downloads;

    private static String b64(java.math.BigInteger n) {
        byte[] b = n.toByteArray();
        if (b[0] == 0) b = java.util.Arrays.copyOfRange(b, 1, b.length);
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private final GoogleIdentity google = new GoogleIdentity(CLIENT, () -> {
        downloads++;
        var key = (RSAPublicKey) GOOGLE.getPublic();
        return "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"k1\",\"n\":\"" + b64(key.getModulus())
                + "\",\"e\":\"" + b64(key.getPublicExponent()) + "\"}]}";
    });

    private static String token(KeyPair signer, String kid, Consumer<JwtBuilder> change) {
        var b = Jwts.builder().header().keyId(kid).and().issuer("https://accounts.google.com").subject("1234")
                .audience().add(CLIENT).and().expiration(new Date(System.currentTimeMillis() + 600_000))
                .claims(Map.of("email", "Riya.Shah@gmail.com", "email_verified", true, "name", "Riya Shah"));
        change.accept(b);
        return b.signWith(signer.getPrivate(), Jwts.SIG.RS256).compact();
    }

    private void refused(ApiError why, String token) {
        var expected = why.exception();
        var actual = assertThrows(expected.getClass(), () -> google.verify(token));
        assertEquals(expected.getMessage(), actual.getMessage());
    }

    @Test void aRealGmailTokenGivesTheNameAndLowerCaseEmail() {
        assertEquals(new GoogleIdentity.Person("riya.shah@gmail.com", "Riya Shah"), google.verify(token(GOOGLE, "k1", b -> {})));
        google.verify(token(GOOGLE, "k1", b -> b.issuer("accounts.google.com")));
        assertEquals(1, downloads, "Google's keys are kept, not downloaded for every sign-in");
    }

    @Test void aCollegeWorkspaceAccountIsAccepted() {
        assertEquals("a@ks.example", google.verify(token(GOOGLE, "k1", b -> b.claim("email", "a@ks.example").claim("hd", "ks.example"))).email());
    }

    @Test void aTokenNotSignedByGoogleOrChangedIsRefused() {
        refused(ApiError.INVALID_AUTHENTICATION, token(STRANGER, "k1", b -> {}));
        refused(ApiError.INVALID_AUTHENTICATION, token(STRANGER, "k2", b -> {}));
        refused(ApiError.INVALID_AUTHENTICATION, "not-a-token");
        refused(ApiError.INVALID_AUTHENTICATION, Jwts.builder().audience().add(CLIENT).and().claim("email", "a@gmail.com").compact());
        assertEquals(1, downloads, "Unknown keys must not make the server ask Google again and again");
    }

    @Test void aTokenForAnotherAppIssuerOrAnOldOneIsRefused() {
        refused(ApiError.INVALID_AUTHENTICATION, token(GOOGLE, "k1", b -> b.audience().clear().add("other-app").and()));
        refused(ApiError.INVALID_AUTHENTICATION, token(GOOGLE, "k1", b -> b.issuer("https://evil.example")));
        refused(ApiError.INVALID_AUTHENTICATION, token(GOOGLE, "k1", b -> b.expiration(new Date(System.currentTimeMillis() - 120_000))));
        refused(ApiError.INVALID_AUTHENTICATION, token(GOOGLE, "k1", b -> b.expiration(null)));
    }

    @Test void anEmailGoogleDoesNotVouchForIsRefused() {
        refused(ApiError.GOOGLE_EMAIL_NOT_SUPPORTED, token(GOOGLE, "k1", b -> b.claim("email_verified", false)));
        refused(ApiError.GOOGLE_EMAIL_NOT_SUPPORTED, token(GOOGLE, "k1", b -> b.claim("email", "a@yahoo.com")));
    }

    @Test void withoutAClientIdOrWithoutGoogleItSaysUnavailable() {
        var off = new GoogleIdentity(" ", () -> fail("must not download"));
        assertEquals(ApiError.GOOGLE_SIGN_IN_UNAVAILABLE.exception().getMessage(),
                assertThrows(RuntimeException.class, () -> off.verify("x")).getMessage());
        var offline = new GoogleIdentity(CLIENT, () -> { throw new IOException("no internet"); });
        assertEquals(ApiError.GOOGLE_SIGN_IN_UNAVAILABLE.exception().getMessage(),
                assertThrows(RuntimeException.class, () -> offline.verify(token(GOOGLE, "k1", b -> {}))).getMessage());
    }
}
