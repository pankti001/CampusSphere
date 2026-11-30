package com.campussphere.backend.controller;

import com.campussphere.backend.service.PasswordResets;
import com.campussphere.backend.service.PasswordResets.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * Forgot password, open without signing in (see SecurityConfig). Asking for a code always answers the same way, so it
 * can't reveal who has an account; using a code changes the password and ends earlier sign-ins.
 */
@RestController
@RequestMapping("/api/auth/password")
public class PasswordResetController {
    private final PasswordResets resets;

    public PasswordResetController(PasswordResets resets) {
        this.resets = resets;
    }

    @PostMapping("/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Sent forgot(@RequestBody Forgot in) { return resets.forgot(in); }

    @PostMapping("/reset")
    Changed reset(@RequestBody Reset in) { return resets.reset(in); }
}
