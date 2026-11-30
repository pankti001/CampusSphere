package com.campussphere.backend.service;

import java.time.*;
import java.util.List;

import com.campussphere.backend.service.StudyRules.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The planner's fixed rules: no database, no AI. */
class StudyRulesTest {
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZONE); // a Tuesday
    static final LocalDate TODAY = NOW.toLocalDate();
    static Span span(String from, String to) { return new Span(LocalTime.parse(from), LocalTime.parse(to)); }

    @Test void touchingTimesDoNotClashButOverlappingOnesDo() {
        var busy = List.of(new Clash("LESSON", "Class: JAVA101", LocalTime.parse("09:00"), LocalTime.parse("10:00")),
                new Clash("SESSION", "Study: PY101", LocalTime.parse("18:00"), LocalTime.parse("19:00")));
        assertTrue(StudyRules.clashes(span("10:00", "11:00"), busy).isEmpty());
        assertTrue(StudyRules.clashes(span("17:00", "18:00"), busy).isEmpty());
        assertEquals("LESSON", StudyRules.clashes(span("09:30", "10:30"), busy).getFirst().kind());
        assertEquals(1, StudyRules.clashes(span("18:30", "20:00"), busy).size());
        assertEquals(2, StudyRules.clashes(span("08:00", "20:00"), busy).size());
    }

    @Test void badTimesAreRefusedWithAReason() {
        assertTrue(StudyRules.timeProblems(TODAY, span("11:00", "12:00"), NOW).isEmpty());
        assertFalse(StudyRules.timeProblems(TODAY, span("12:00", "11:00"), NOW).isEmpty());
        assertFalse(StudyRules.timeProblems(TODAY, span("11:00", "11:05"), NOW).isEmpty());
        assertFalse(StudyRules.timeProblems(TODAY, span("08:00", "15:00"), NOW).isEmpty(), "more than 6 hours");
        assertFalse(StudyRules.timeProblems(TODAY, span("09:00", "09:45"), NOW).isEmpty(), "already passed");
        assertFalse(StudyRules.timeProblems(TODAY.plusDays(181), span("11:00", "12:00"), NOW).isEmpty());
    }

    @Test void afterTheSemesterOnlyWarns() {
        assertTrue(StudyRules.semesterWarnings(TODAY.plusDays(5), TODAY.plusDays(5)).isEmpty(), "the last day itself is fine");
        assertEquals(1, StudyRules.semesterWarnings(TODAY.plusDays(6), TODAY.plusDays(5)).size());
        assertTrue(StudyRules.semesterWarnings(TODAY.plusDays(60), null).isEmpty(), "no end date set");
        assertTrue(StudyRules.timeProblems(TODAY.plusDays(10), span("11:00", "12:00"), NOW).isEmpty(), "not a problem, only a warning");
    }

    @Test void studyHoursOnlyWarn() {
        var weekdaysEvening = new Availability(0b0011111, LocalTime.parse("18:00"), LocalTime.parse("21:00")); // Mon–Fri
        assertTrue(StudyRules.availabilityWarnings(weekdaysEvening, TODAY, span("18:30", "19:30")).isEmpty());
        assertEquals(1, StudyRules.availabilityWarnings(weekdaysEvening, TODAY, span("17:30", "18:30")).size());
        assertEquals(1, StudyRules.availabilityWarnings(weekdaysEvening, LocalDate.of(2026, 12, 5), span("18:30", "19:30")).size(),
                "Saturday is not a study day");
        assertEquals(2, StudyRules.availabilityWarnings(weekdaysEvening, LocalDate.of(2026, 12, 6), span("07:00", "08:00")).size());
    }

    @Test void freeTimeRemovesOverlappingBusyTimeOnce() {
        var window = new Availability(0b1111111, LocalTime.parse("16:00"), LocalTime.parse("20:00")); // 240 minutes
        assertEquals(240, StudyRules.freeMinutes(window, TODAY, List.of()));
        // 15:30–16:30 counts 30, 17:00–18:00 and 17:30–18:30 overlap (90 together), 19:00–19:30 counts 30.
        assertEquals(240 - 30 - 90 - 30, StudyRules.freeMinutes(window, TODAY,
                List.of(span("15:30", "16:30"), span("17:00", "18:00"), span("17:30", "18:30"), span("19:00", "19:30"))));
        var weekdays = new Availability(0b0011111, LocalTime.parse("16:00"), LocalTime.parse("20:00"));
        assertEquals(0, StudyRules.freeMinutes(weekdays, LocalDate.of(2026, 12, 6), List.of()), "Sunday is not a study day");
    }

    @Test void plannedAndCompletedTimeAreNeverMixed() {
        var sessions = List.of(new SessionTime("PLANNED", 60, null), new SessionTime("COMPLETED", 60, 45),
                new SessionTime("MISSED", 30, null), new SessionTime("CANCELLED", 90, null));
        assertEquals(150, StudyRules.plannedMinutes(sessions), "cancelled sessions are not planned time");
        assertEquals(45, StudyRules.completedMinutes(sessions), "only what the student marked done, in actual minutes");
    }

    @Test void statusChangesFollowTheRules() {
        Instant starts = NOW.plusHours(2).toInstant();
        assertNull(StudyRules.next("START", "PLANNED", starts, NOW.toInstant()), "too early to start");
        assertEquals("IN_PROGRESS", StudyRules.next("START", "PLANNED", starts, starts.minusSeconds(600)));
        assertNull(StudyRules.next("MISS", "PLANNED", starts, NOW.toInstant()), "can't miss what hasn't started");
        assertEquals("MISSED", StudyRules.next("MISS", "IN_PROGRESS", starts, starts.plusSeconds(60)));
        assertEquals("COMPLETED", StudyRules.next("COMPLETE", "IN_PROGRESS", starts, NOW.toInstant()));
        assertNull(StudyRules.next("COMPLETE", "CANCELLED", starts, NOW.toInstant()));
        assertEquals("CANCELLED", StudyRules.next("CANCEL", "PLANNED", starts, NOW.toInstant()));
        assertNull(StudyRules.next("DELETE", "PLANNED", starts, NOW.toInstant()));
        assertEquals(LocalDate.of(2026, 11, 30), StudyRules.weekStart(LocalDate.of(2026, 12, 6)));
    }
}
