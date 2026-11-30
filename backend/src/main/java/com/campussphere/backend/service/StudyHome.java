package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.service.StudyPlanner.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The planner home (study planner, phase 2): today, the next exams (the student's dates) and assignment deadlines,
 * subject progress, open goals, waiting suggestions and unread notices, plus suggestions worked out by fixed rules
 * from that same data. Nothing here is made up: an empty list means there is nothing to show.
 */
@Service
@Transactional(readOnly = true)
public class StudyHome {
    public record Deadline(long assignmentId, long subjectId, String subjectCode, String title, OffsetDateTime dueAt) {}
    public record SubjectProgress(long subjectId, String code, String name, int topicsDone, int topicsTotal,
                                  int plannedMinutes, int completedMinutes) {}
    /** A suggestion and what it offers to do: WEEK, RESCHEDULE or REVISION (with the exam), or nothing. */
    public record Suggestion(String text, String action, Long examId) {}
    public record Home(DayPlan today, Session next, List<StudyGoals.Exam> exams, List<Deadline> deadlines,
                       List<SubjectProgress> subjects, List<StudyGoals.Goal> goals, int missedRecently,
                       List<StudyPlans.Plan> waitingPlans, int unreadNotices, int weekPlannedMinutes,
                       int weekCompletedMinutes, int weeklyTargetMinutes, List<Suggestion> suggestions) {}

    private final StudyPlanner planner;
    private final StudyGoals goals;
    private final StudyPlans plans;
    private final StudyNotices notices;
    private final Assignments assignments;

    public StudyHome(StudyPlanner planner, StudyGoals goals, StudyPlans plans, StudyNotices notices, Assignments assignments) {
        this.planner = planner;
        this.goals = goals;
        this.plans = plans;
        this.notices = notices;
        this.assignments = assignments;
    }

    public Home home(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Preferences prefs = planner.readyPreferences(college, actor.id(), false);
        ZonedDateTime now = planner.now();
        LocalDate today = now.toLocalDate();
        DayPlan day = planner.day(actor, today);
        WeekPlan week = planner.week(actor, today);
        var upcoming = planner.sessions(college, actor.id(), today, today.plusDays(8)).stream()
                .filter(s -> s.status().equals("PLANNED") || s.status().equals("IN_PROGRESS"))
                .filter(s -> s.date().atTime(s.end()).atZone(planner.zone()).isAfter(now)).findFirst().orElse(null);
        var exams = goals.exams(actor).stream().filter(x -> x.daysLeft() >= 0).limit(3).toList();
        var deadlines = assignments.studentList(actor, Assignments.StudentTab.PENDING, 0).stream()
                .filter(a -> a.dueAt() != null && a.dueAt().isAfter(now.toOffsetDateTime())).limit(3)
                .map(a -> new Deadline(a.id(), a.subjectId(), a.subjectCode(), a.title(), a.dueAt())).toList();
        var topics = goals.subjects(actor);
        var subjects = topics.stream().map(t -> {
            var m = week.bySubject().stream().filter(x -> x.subjectId() == t.subject().id()).findFirst();
            return new SubjectProgress(t.subject().id(), t.subject().code(), t.subject().name(), t.done(), t.total(),
                    m.map(SubjectMinutes::plannedMinutes).orElse(0), m.map(SubjectMinutes::completedMinutes).orElse(0));
        }).toList();
        var openGoals = goals.goals(actor).stream().filter(g -> g.status().equals("OPEN")).limit(5).toList();
        int missed = (int) planner.sessions(college, actor.id(), today.minusDays(StudyPlans.MISSED_LOOKBACK_DAYS), today.plusDays(1))
                .stream().filter(s -> s.status().equals("MISSED")).count();
        var waiting = plans.pending(actor);
        var suggestions = suggestions(prefs, day, exams, topics, deadlines, openGoals, missed, today, planner.zone());
        return new Home(day, upcoming, exams, deadlines, subjects, openGoals, missed, waiting, notices.unread(actor),
                week.plannedMinutes(), week.completedMinutes(), week.weeklyTargetMinutes(), suggestions);
    }

    /** Suggestions from fixed rules over the student's own data, most urgent first. */
    static List<Suggestion> suggestions(Preferences prefs, DayPlan day, List<StudyGoals.Exam> exams,
                                        List<StudyGoals.SubjectTopics> topics, List<Deadline> deadlines,
                                        List<StudyGoals.Goal> openGoals, int missed, LocalDate today, ZoneId zone) {
        var out = new ArrayList<Suggestion>();
        for (var x : exams) {
            if (x.daysLeft() < 1 || x.daysLeft() > 14) continue;
            var t = topics.stream().filter(s -> s.subject().id() == x.subjectId()).findFirst();
            int left = t.map(s -> s.total() - s.done()).orElse(0);
            out.add(new Suggestion(x.subjectCode() + " " + x.title() + " in " + x.daysLeft() + (x.daysLeft() == 1 ? " day" : " days")
                    + (left > 0 ? ", " + left + (left == 1 ? " topic" : " topics") + " left" : "")
                    + ". Make a revision plan.", "REVISION", x.id()));
        }
        if (missed > 0)
            out.add(new Suggestion("You have " + missed + (missed == 1 ? " missed session" : " missed sessions")
                    + " from the last two weeks. Move " + (missed == 1 ? "it" : "them") + " to new times.", "RESCHEDULE", null));
        for (var d : deadlines) {
            long days = Duration.between(today.atStartOfDay(), d.dueAt().atZoneSameInstant(zone).toLocalDate().atStartOfDay()).toDays();
            if (days <= 3) out.add(new Suggestion("“" + d.title() + "” (" + d.subjectCode() + ") is due "
                    + (days <= 0 ? "today" : days == 1 ? "tomorrow" : "in " + days + " days") + ". Plan time for it.", "WEEK", null));
        }
        int shortBy = day.targetMinutes() - day.sessions().stream()
                .filter(s -> !s.status().equals("CANCELLED") && !s.status().equals("MISSED")).mapToInt(Session::minutes).sum();
        if (day.studyDay() && shortBy >= 15)
            out.add(new Suggestion("Today's plan is " + shortBy + " min short of your " + prefs.dailyTargetMinutes()
                    + " min target. Make a plan to fill it.", "WEEK", null));
        for (var g : openGoals)
            if (g.overdue()) out.add(new Suggestion("Goal “" + g.title() + "” is past its target date.", null, null));
        if (out.isEmpty()) out.add(new Suggestion("You're on track. Nothing needs your attention right now.", null, null));
        return out;
    }
}
