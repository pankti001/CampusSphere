package com.campussphere.backend.controller;

import java.time.LocalDate;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.service.StudyPlanner;
import com.campussphere.backend.service.StudyPlanner.*;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The student's study planner. Spring Security limits /api/student/** to students; the service takes the student and
 * college from the signed-in account and only ever reads or changes that student's own planner.
 */
@RestController
@RequestMapping("/api/student/study")
public class StudyPlannerController {
    private final StudyPlanner planner;

    public StudyPlannerController(StudyPlanner planner) {
        this.planner = planner;
    }

    @GetMapping("/profile")
    Profile profile(@AuthenticationPrincipal Account actor) {
        return planner.profile(actor);
    }

    @PutMapping("/preferences")
    Profile preferences(@AuthenticationPrincipal Account actor, @RequestBody PreferencesInput input) {
        return planner.savePreferences(actor, input);
    }

    @GetMapping("/day")
    DayPlan day(@AuthenticationPrincipal Account actor,
                @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return planner.day(actor, date);
    }

    @GetMapping("/week")
    WeekPlan week(@AuthenticationPrincipal Account actor,
                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return planner.week(actor, date);
    }

    @GetMapping("/progress")
    Progress progress(@AuthenticationPrincipal Account actor) {
        return planner.progress(actor);
    }

    /** The preview shown before saving: problems, clashes and study-hour warnings. Changes nothing. */
    @PostMapping("/sessions/check")
    Check check(@AuthenticationPrincipal Account actor, @RequestParam(required = false) Long editing,
                @RequestBody SessionInput input) {
        return planner.preview(actor, input, editing);
    }

    @GetMapping("/sessions/{id}")
    Session one(@AuthenticationPrincipal Account actor, @PathVariable long id) {
        return planner.one(actor, id);
    }

    @PostMapping("/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    Session create(@AuthenticationPrincipal Account actor, @RequestBody SessionInput input) {
        return planner.create(actor, input);
    }

    @PutMapping("/sessions/{id}")
    Session update(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody SessionInput input) {
        return planner.update(actor, id, input);
    }

    @DeleteMapping("/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Account actor, @PathVariable long id) {
        planner.delete(actor, id);
    }

    @PostMapping("/sessions/{id}/status")
    Session status(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody StatusChange change) {
        return planner.changeStatus(actor, id, change);
    }
}
