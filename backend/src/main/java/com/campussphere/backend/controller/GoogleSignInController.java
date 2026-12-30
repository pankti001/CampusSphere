package com.campussphere.backend.controller;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.campussphere.backend.service.GoogleSignIn;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/auth/google")
public class GoogleSignInController {
    private final GoogleSignIn google;

    GoogleSignInController(GoogleSignIn google) {
        this.google = google;
    }

    /** Signs in, or answers without a token when this Google email has no account yet. */
    @PostMapping
    GoogleSignIn.Result signIn(@Valid @RequestBody SignInInput input) {
        return google.signIn(input.idToken());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    GoogleSignIn.Result register(@Valid @RequestBody RegisterInput input) {
        return google.register(input.idToken(), input.role(), input.phone(), input.collegeCode());
    }

    record SignInInput(@NotBlank @Size(max = 4096) String idToken) {}

    record RegisterInput(@NotBlank @Size(max = 4096) String idToken, @NotBlank String role,
                         @Pattern(regexp = "[0-9]{10}") String phone,
                         @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{0,29}") String collegeCode) {}
}
