package com.campussphere.backend.service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.campussphere.backend.dto.RegisterRequest;
import com.campussphere.backend.security.ApiError;

/**
 * "Continue with Google". Someone who already has an account with that email is signed in to it. Someone new first
 * chooses Student or Faculty, and then gets a normal account: the College Admin's approval stays exactly the same.
 */
@Service
public class GoogleSignIn {
    /** [token] is null when no account uses this Google email yet. */
    public record Result(String token, String fullName, String email) {}

    private final GoogleIdentity google;
    private final AuthService auth;
    private final SecureRandom random = new SecureRandom();

    GoogleSignIn(GoogleIdentity google, AuthService auth) {
        this.google = google;
        this.auth = auth;
    }

    public Result signIn(String idToken) {
        var person = google.verify(idToken);
        Optional<String> token = auth.signInByEmail(person.email());
        return new Result(token.orElse(null), person.name(), person.email());
    }

    public Result register(String idToken, String role, String phone, String collegeCode) {
        var person = google.verify(idToken);
        var request = new RegisterRequest();
        request.setFullName(person.name());
        request.setEmail(person.email());
        request.setPhone(phone);
        request.setRole(role);
        request.setCollegeCode(collegeCode);
        // Nobody knows this password. "Forgot password" can set a real one later.
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        request.setPassword(Base64.getUrlEncoder().withoutPadding().encodeToString(secret));
        auth.register(request);
        String token = auth.signInByEmail(person.email()).orElseThrow(ApiError.INVALID_AUTHENTICATION::exception);
        return new Result(token, person.name(), person.email());
    }
}
