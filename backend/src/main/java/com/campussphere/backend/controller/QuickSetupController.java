package com.campussphere.backend.controller;

import com.campussphere.backend.dto.QuickSetupInput;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.service.QuickSetupService;
import com.campussphere.backend.service.QuickSetupService.Result;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** College Admin only: add a department, course, year, semester, classes and subjects from one form. */
@RestController
@RequestMapping("/api/college/quick-setup")
public class QuickSetupController {
    private final QuickSetupService setup;

    public QuickSetupController(QuickSetupService setup) {
        this.setup = setup;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Result create(@AuthenticationPrincipal Account account, @RequestBody QuickSetupInput input) {
        return setup.create(account, input);
    }
}
