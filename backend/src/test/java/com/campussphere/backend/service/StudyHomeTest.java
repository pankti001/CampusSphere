package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Home suggestions come only from the student's own data, by fixed rules; notices are limited to the student. */
class StudyHomeTest {
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 1);
    static final Preferences PREFS = new Preferences(List.of(1, 2, 3, 4, 5), LocalTime.parse("16:00"), LocalTime.parse("21:00"),
            90, 450, 45, 10, 2, "ANY", "SHORT", List.of(), "", true, 0);

    static DayPlan day(int plannedMinutes) {
        var sessions = plannedMinutes == 0 ? List.<Session>of() : List.of(new Session(1, 300, "JAVA101", "Java", "", "", "", TODAY,
                LocalTime.parse("18:00"), LocalTime.parse("18:00").plusMinutes(plannedMinutes), plannedMinutes, "PLANNED", "MANUAL",
                false, null, null, null, 0));
        return new DayPlan(TODAY, true, PREFS.from(), PREFS.to(), 90, plannedMinutes, 0, 300 - plannedMinutes, List.of(), sessions);
    }

    @Test void nothingToSuggestMeansOnTrack() {
        var s = StudyHome.suggestions(PREFS, day(90), List.of(), List.of(), List.of(), List.of(), 0, TODAY, ZONE);
        assertEquals(1, s.size());
        assertNull(s.getFirst().action());
        assertTrue(s.getFirst().text().startsWith("You're on track"));
    }

    @Test void suggestionsComeFromRealExamsMissedSessionsDeadlinesAndTargets() {
        var exam = new StudyGoals.Exam(40, 300, "JAVA101", "Java", "Mid-sem", TODAY.plusDays(5), 5, null, "", "STUDENT",
                StudyGoals.EXAM_LABEL, 1, 4, 0, 0, 0);
        var farExam = new StudyGoals.Exam(41, 300, "JAVA101", "Java", "Finals", TODAY.plusDays(40), 40, null, "", "STUDENT",
                StudyGoals.EXAM_LABEL, 1, 4, 0, 0, 0);
        var topics = List.of(new StudyGoals.SubjectTopics(new Subject(300, "JAVA101", "Java"), null, List.of(), 1, 4));
        var due = new StudyHome.Deadline(7, 300, "JAVA101", "Lab 3", TODAY.plusDays(1).atTime(23, 0).atZone(ZONE).toOffsetDateTime());
        var later = new StudyHome.Deadline(8, 300, "JAVA101", "Lab 4", TODAY.plusDays(6).atTime(23, 0).atZone(ZONE).toOffsetDateTime());
        var overdue = new StudyGoals.Goal(9, null, null, null, "Finish notes", "", TODAY.minusDays(1), null, "OPEN", null, true, 0);
        var s = StudyHome.suggestions(PREFS, day(45), List.of(exam, farExam), topics, List.of(due, later), List.of(overdue), 2, TODAY, ZONE);
        var texts = s.stream().map(StudyHome.Suggestion::text).toList();
        assertEquals("JAVA101 Mid-sem in 5 days, 3 topics left. Make a revision plan.", texts.get(0));
        assertEquals(40L, s.get(0).examId());
        assertEquals("REVISION", s.get(0).action());
        assertTrue(texts.stream().noneMatch(t -> t.contains("Finals")), "only exams within two weeks");
        assertTrue(texts.contains("You have 2 missed sessions from the last two weeks. Move them to new times."));
        assertTrue(texts.contains("“Lab 3” (JAVA101) is due tomorrow. Plan time for it."));
        assertTrue(texts.stream().noneMatch(t -> t.contains("Lab 4")), "only deadlines within three days");
        assertTrue(texts.contains("Today's plan is 45 min short of your 90 min target. Make a plan to fill it."));
        assertTrue(texts.contains("Goal “Finish notes” is past its target date."));
    }

    @Test void noticesBelongToTheSignedInStudent() {
        var db = new ScriptedJdbc();
        var planner = mock(StudyPlanner.class);
        when(planner.db()).thenReturn(db);
        db.on("UPDATE public.study_notifications", 0);
        var notices = new StudyNotices(planner);
        var other = new Account(8L, true, false, Set.of("STUDENT"), new CollegeScope(10L, true));
        var failure = assertThrows(ApiError.Failure.class, () -> notices.markRead(other, 77));
        assertEquals(ApiError.STUDY_NOT_FOUND, failure.error());
        var update = db.calls("UPDATE public.study_notifications").getFirst();
        assertEquals(List.of(10L, 8L, 77L), update.args().stream().map(a -> ((Number) a).longValue()).toList());
        assertTrue(update.sql().contains("college_id = ? AND student_id = ? AND id = ?"));
    }
}
