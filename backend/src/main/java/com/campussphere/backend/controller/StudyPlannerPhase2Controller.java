package com.campussphere.backend.controller;

import java.util.List;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.service.StudyGoals;
import com.campussphere.backend.service.StudyGoals.*;
import com.campussphere.backend.service.StudyHome;
import com.campussphere.backend.service.StudyNotices;
import com.campussphere.backend.service.StudyPlans;
import com.campussphere.backend.service.StudyPlans.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The study planner's home, suggested plans, topics, goals, exam dates and notices (phase 2). Spring Security limits
 * /api/student/** to students; every service call takes the student and college from the signed-in account.
 */
@RestController
@RequestMapping("/api/student/study")
public class StudyPlannerPhase2Controller {
    private final StudyHome home;
    private final StudyPlans plans;
    private final StudyGoals goals;
    private final StudyNotices notices;

    public StudyPlannerPhase2Controller(StudyHome home, StudyPlans plans, StudyGoals goals, StudyNotices notices) {
        this.home = home;
        this.plans = plans;
        this.goals = goals;
        this.notices = notices;
    }

    @GetMapping("/home")
    StudyHome.Home home(@AuthenticationPrincipal Account actor) { return home.home(actor); }

    // ---- Suggested plans ----

    /** Makes a suggestion (WEEK, RESCHEDULE or REVISION). Nothing becomes a session until it is accepted. */
    @PostMapping("/plans")
    @ResponseStatus(HttpStatus.CREATED)
    Plan generate(@AuthenticationPrincipal Account actor, @RequestBody PlanRequest in) { return plans.generate(actor, in); }

    @GetMapping("/plans")
    List<Plan> waiting(@AuthenticationPrincipal Account actor) { return plans.pending(actor); }

    @GetMapping("/plans/{id}")
    Plan plan(@AuthenticationPrincipal Account actor, @PathVariable long id) { return plans.get(actor, id); }

    @PostMapping("/plans/{id}/accept")
    Accepted accept(@AuthenticationPrincipal Account actor, @PathVariable long id,
                    @RequestBody(required = false) AcceptRequest in) { return plans.accept(actor, id, in); }

    @PostMapping("/plans/{id}/discard")
    Plan discard(@AuthenticationPrincipal Account actor, @PathVariable long id) { return plans.discard(actor, id); }

    // ---- Subjects and topics ----

    @GetMapping("/subjects")
    List<SubjectTopics> subjects(@AuthenticationPrincipal Account actor) { return goals.subjects(actor); }

    @GetMapping("/subjects/{id}")
    SubjectTopics subject(@AuthenticationPrincipal Account actor, @PathVariable long id) { return goals.subject(actor, id); }

    @PostMapping("/topics")
    @ResponseStatus(HttpStatus.CREATED)
    SubjectTopics addTopic(@AuthenticationPrincipal Account actor, @RequestBody TopicInput in) { return goals.addTopic(actor, in); }

    @PutMapping("/topics/{id}")
    SubjectTopics renameTopic(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody TopicInput in) {
        return goals.renameTopic(actor, id, in);
    }

    @DeleteMapping("/topics/{id}")
    SubjectTopics deleteTopic(@AuthenticationPrincipal Account actor, @PathVariable long id) { return goals.deleteTopic(actor, id); }

    @PostMapping("/topics/{id}/done")
    SubjectTopics markTopic(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody Done in) {
        return goals.markTopic(actor, id, in);
    }

    /** Marks a unit of the published syllabus done or not done. */
    @PostMapping("/syllabus/{versionId}/units/{unit}/done")
    SubjectTopics markUnit(@AuthenticationPrincipal Account actor, @PathVariable long versionId, @PathVariable int unit,
                           @RequestBody Done in) { return goals.markUnit(actor, versionId, unit, in); }

    // ---- Goals ----

    @GetMapping("/goals")
    List<Goal> goals(@AuthenticationPrincipal Account actor) { return goals.goals(actor); }

    @PostMapping("/goals")
    @ResponseStatus(HttpStatus.CREATED)
    Goal createGoal(@AuthenticationPrincipal Account actor, @RequestBody GoalInput in) { return goals.createGoal(actor, in); }

    @PutMapping("/goals/{id}")
    Goal updateGoal(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody GoalInput in) {
        return goals.updateGoal(actor, id, in);
    }

    @PostMapping("/goals/{id}/done")
    Goal markGoal(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody Done in) {
        return goals.markGoal(actor, id, in);
    }

    @DeleteMapping("/goals/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteGoal(@AuthenticationPrincipal Account actor, @PathVariable long id) { goals.deleteGoal(actor, id); }

    // ---- Exam dates (the student's own) ----

    @GetMapping("/exams")
    List<Exam> exams(@AuthenticationPrincipal Account actor) { return goals.exams(actor); }

    @PostMapping("/exams")
    @ResponseStatus(HttpStatus.CREATED)
    Exam createExam(@AuthenticationPrincipal Account actor, @RequestBody ExamInput in) { return goals.createExam(actor, in); }

    @PutMapping("/exams/{id}")
    Exam updateExam(@AuthenticationPrincipal Account actor, @PathVariable long id, @RequestBody ExamInput in) {
        return goals.updateExam(actor, id, in);
    }

    @DeleteMapping("/exams/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteExam(@AuthenticationPrincipal Account actor, @PathVariable long id) { goals.deleteExam(actor, id); }

    // ---- Notices (in-app only) ----

    @GetMapping("/notifications")
    List<StudyNotices.Notice> notices(@AuthenticationPrincipal Account actor) { return notices.list(actor); }

    @PostMapping("/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void read(@AuthenticationPrincipal Account actor, @PathVariable long id) { notices.markRead(actor, id); }

    @PostMapping("/notifications/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void readAll(@AuthenticationPrincipal Account actor) { notices.markAllRead(actor); }
}
