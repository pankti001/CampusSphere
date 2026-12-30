package com.campussphere.backend.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** The online host asks this to see that the server is up. It doesn't touch the database, so the database can sleep. */
@RestController
class HealthController {
    @GetMapping("/api/health")
    String health() { return "ok"; }
}
