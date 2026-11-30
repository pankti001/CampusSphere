package com.campussphere.backend.service;

import java.time.*;
import java.util.List;

import com.campussphere.backend.service.StudyAssistantParser.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The assistant's fixed rules read the spec's example sentences correctly, and nothing else is guessed. */
class StudyAssistantParserTest {
    static final LocalDate TUE = LocalDate.of(2026, 12, 1);
    static final List<StudyPlanner.Subject> SUBJECTS = List.of(new StudyPlanner.Subject(1, "JAVA101", "Java Programming"),
            new StudyPlanner.Subject(2, "DB101", "Database Systems"), new StudyPlanner.Subject(3, "PY101", "Python Programming"));
    static final Context C = new Context(TUE, LocalTime.parse("10:00"), LocalTime.parse("16:00"), LocalTime.parse("21:00"), SUBJECTS);
    static Parsed p(String text) { return StudyAssistantParser.parse(text, C); }
    static LocalTime t(String s) { return LocalTime.parse(s); }

    @Test void create() {
        var x = p("Add Java study tomorrow at 6 PM for one hour.");
        assertEquals(Intent.CREATE, x.intent());
        assertEquals(1L, x.subjectId());
        assertEquals(TUE.plusDays(1), x.date());
        assertEquals(t("18:00"), x.time());
        assertEquals(60, x.minutes());
        var y = p("Schedule DBMS on Friday 7-8:30pm");
        assertEquals(2L, y.subjectId());
        assertEquals(LocalDate.of(2026, 12, 4), y.date());
        assertEquals(t("19:00"), y.time());
        assertEquals(t("20:30"), y.endTime());
        assertEquals(t("18:00"), p("add python at 6").time(), "a bare 6 inside study hours 16-21 means 18:00");
        assertEquals(45, p("add python tomorrow 17:15 for 45 min").minutes());
        assertEquals(90, p("study java for an hour and a half at 5pm").minutes());
        assertEquals(30, p("add java today at 7pm for half an hour").minutes());
    }

    @Test void moveSplitsWhereItIsFromWhereItGoes() {
        var x = p("Move my Python session from 5 PM to 7 PM.");
        assertEquals(Intent.MOVE, x.intent());
        assertEquals(3L, x.subjectId());
        assertEquals(t("17:00"), x.time());
        assertEquals(t("19:00"), x.toTime());
        assertNull(x.toDate());
        var y = p("move java from tomorrow to friday at 19:30");
        assertEquals(TUE.plusDays(1), y.date());
        assertEquals(LocalDate.of(2026, 12, 4), y.toDate());
        assertEquals(t("19:30"), y.toTime());
        var z = p("move session 123 to 2026-12-04 at 19:00");
        assertEquals(123L, z.sessionId());
        assertEquals(LocalDate.of(2026, 12, 4), z.toDate());
        assertEquals(t("19:00"), z.toTime());
        assertNull(z.time());
        assertEquals(Intent.MOVE, p("Reschedule my Java session to 7 pm").intent(), "reschedule with a time is a move");
    }

    @Test void deleteAndCancel() {
        var x = p("Delete my DBMS session tomorrow");
        assertEquals(Intent.DELETE, x.intent());
        assertEquals(2L, x.subjectId());
        assertEquals(TUE.plusDays(1), x.date());
        assertEquals(Intent.CANCEL, p("cancel my database session today").intent());
        assertEquals(2L, p("cancel my database session today").subjectId());
    }

    @Test void theSuggestedPrompts() {
        assertEquals(Intent.PLAN_WEEK, p("Create my weekly study plan.").intent());
        assertEquals(Intent.TODAY_ADVICE, p("What should I study today?").intent());
        assertEquals(Intent.MORE_TIME, p("Give me more time for Java.").intent());
        assertEquals(1L, p("Give me more time for Java.").subjectId());
        assertEquals(Intent.RESCHEDULE, p("Reschedule my missed sessions.").intent());
        assertEquals(Intent.NEXT_EXAM, p("Prepare me for my next exam.").intent());
        assertEquals(Intent.PROGRESS, p("Show my subject-wise progress.").intent());
        assertEquals(Intent.GOAL, p("Add a new study goal.").intent());
        assertNull(p("Add a new study goal.").title(), "no title given: the assistant asks for one");
        assertEquals(Intent.SHOW_WEEK, p("Show my weekly study plan.").intent());
        assertEquals(Intent.RESCHEDULE, p("I missed yesterday's Java study. Adjust my schedule.").intent());
        assertEquals(Intent.HELP, p("hi").intent());
    }

    @Test void examsAndGoals() {
        var x = p("My Java exam is in 10 days. Make a revision plan.");
        assertEquals(Intent.EXAM, x.intent());
        assertEquals(1L, x.subjectId());
        assertEquals(TUE.plusDays(10), x.date());
        assertEquals(LocalDate.of(2026, 12, 12), p("my DB exam is on 12 Dec").date());
        assertEquals(LocalDate.of(2026, 12, 12), p("python test on dec 12th").date());
        assertEquals(Intent.CREATE, p("add java revision tomorrow at 6pm").intent(), "revising is studying, not an exam");
        assertEquals(Intent.EXAM, p("make a revision plan for java").intent());
        var g = p("Add a new study goal: Finish Unit 2 notes by Friday");
        assertEquals("Finish Unit 2 notes", g.title(), "the student's own words, without the date");
        assertEquals(LocalDate.of(2026, 12, 4), g.date());
    }

    @Test void subjectsAreOnlyTheStudentsOwnAndAFullCodeWins() {
        assertEquals(List.of(), p("add maths tomorrow at 6pm").subjectIds(), "not one of the student's subjects");
        assertTrue(p("add programming tomorrow at 6pm").subjectIds().isEmpty(), "\"programming\" is in two names, so it names neither");
        assertEquals(List.of(1L, 2L), p("move java and database to friday").subjectIds(), "two subjects: the assistant asks which");
        assertEquals(List.of(2L), p("add java tomorrow at 6 pm DB101").subjectIds(), "a full code settles it");
        assertEquals(Intent.UNKNOWN, p("what's the weather like").intent());
        assertNull(p("study java in 10 days").time(), "\"in 10 days\" is not a time");
    }
}
