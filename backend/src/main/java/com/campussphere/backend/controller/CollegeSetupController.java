package com.campussphere.backend.controller;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.service.CollegeSetupService;
import com.campussphere.backend.service.CollegeSetupService.Created;
import com.campussphere.backend.service.CollegeSetupService.NewCollege;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Super Admin only (covered by the /api/platform/colleges/** rule): add a college with its first College Admin. */
@RestController
@RequestMapping("/api/platform/colleges/with-admin")
public class CollegeSetupController {
    private final CollegeSetupService setup;

    public CollegeSetupController(CollegeSetupService setup) {
        this.setup = setup;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Created create(@AuthenticationPrincipal Account actor, @RequestBody NewCollege input) {
        return setup.create(actor, input);
    }
}
