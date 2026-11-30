package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.*;
import com.campussphere.backend.service.StudyPlans.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Suggested plans: made from the student's own data, saved only as a suggestion, accepted once, and refused as a
 * whole when anything no longer fits. The fake database only answers for the signed-in student of college A.
 */
class StudyPlansTest {
    static final long A = 10L, ME = 6L, OTHER = 8L, PROGRAM = 21L, SEMESTER = 31L, JAVA = 300L, DB = 301L;
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZONE); // Tuesday
    static final LocalDate WED = LocalDate.of(2026, 12, 2);
    static final String PROPOSAL = "FROM public.study_plan_proposals WHERE";
    static final String ITEMS = "FROM public.study_plan_items i";

    private final ScriptedJdbc db = new ScriptedJdbc();
    private final StudyPlanner planner = mock(StudyPlanner.class);
    private final StudyGoals goals = mock(StudyGoals.class);
    private final Assignments assignments = mock(Assignments.class);
    private StudyPlans plans;

    static Account student(long id) { return new Account(id, true, false, Set.of("STUDENT"), new CollegeScope(A, true)); }
    static long n(Object v) { return ((Number) v).longValue(); }
    static Preferences prefs() {
        return new Preferences(List.of(1, 2, 3, 4, 5), LocalTime.parse("16:00"), LocalTime.parse("21:00"), 90, 450, 45, 10, 2,
                "ANY", "SHORT", List.of(), "", true, 1);
    }
    static Session session(long id, String status, int version) {
        return new Session(id, JAVA, "JAVA101", "Java", "Streams", "", "", WED, LocalTime.parse("18:00"), LocalTime.parse("18:45"),
                45, status, "MANUAL", false, null, null, null, version);
    }
    static PlanItem item(int no, String start, Long replaces) {
        LocalTime s = LocalTime.parse(start);
        return new PlanItem(no, JAVA, "JAVA101", "Java", "", WED, s, s.plusMinutes(45), 45, "Balanced study time", replaces, null, List.of());
    }

    @BeforeEach void setUp() {
        when(planner.db()).thenReturn(db);
        when(planner.zone()).thenReturn(ZONE);
        when(planner.now()).thenReturn(NOW);
        plans = new StudyPlans(planner, goals, assignments);
    }

    private void proposal(String kind, String status, boolean expired, List<PlanItem> items) {
        db.answer(PROPOSAL, args -> n(args.get(0)) == A && n(args.get(1)) == ME && n(args.get(2)) == 9
                ? List.of(new StudyPlans.Header(9, kind, status, WED, WED.plusDays(6), null, "", NOW.plusHours(20).toOffsetDateTime(), expired))
                : List.of());
        db.answer(ITEMS, args -> items);
    }

    private boolean accepted() { return db.calls("UPDATE public.study_plan_proposals").stream().anyMatch(c -> c.sql().contains("'ACCEPTED'")); }

    @Test void aSuggestionCanBeUsedOnlyOnce() {
        proposal("WEEK", "ACCEPTED", false, List.of(item(1, "17:00", null)));
        assertCode(ApiError.STUDY_PLAN_USED, () -> plans.accept(student(ME), 9, null));
        assertCode(ApiError.STUDY_PLAN_USED, () -> plans.discard(student(ME), 9));
        verify(planner, never()).create(any(), any(), anyString());
        assertFalse(db.ran("UPDATE public.study_plan_proposals"));
    }

    @Test void anExpiredSuggestionIsRefused() {
        proposal("WEEK", "PENDING", true, List.of(item(1, "17:00", null)));
        assertCode(ApiError.STUDY_PLAN_USED, () -> plans.accept(student(ME), 9, null));
        verify(planner, never()).create(any(), any(), anyString());
    }

    @Test void anotherStudentsSuggestionIsNotFound() {
        proposal("WEEK", "PENDING", false, List.of(item(1, "17:00", null)));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> plans.accept(student(OTHER), 9, null));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> plans.discard(student(OTHER), 9));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> plans.get(student(OTHER), 9));
        assertTrue(db.calls(PROPOSAL).stream().allMatch(c -> n(c.args().get(0)) == A && n(c.args().get(1)) == OTHER));
        verify(planner, never()).create(any(), any(), anyString());
    }

    @Test void acceptingMakesOnlyTheChosenItemsThroughTheNormalChecks() {
        proposal("WEEK", "PENDING", false, List.of(item(1, "16:00", null), item(2, "17:00", null), item(3, "18:00", null)));
        when(planner.create(any(Account.class), any(SessionInput.class), eq("PLAN"))).thenReturn(session(70, "PLANNED", 0));
        var result = plans.accept(student(ME), 9, new AcceptRequest(List.of(1, 3)));
        assertEquals(2, result.sessions().size());
        verify(planner, times(2)).create(any(Account.class), argThat(in -> Boolean.TRUE.equals(in.keepOutsideHours())
                && in.subjectId() == JAVA && in.date().equals(WED)), eq("PLAN"));
        verify(planner).create(any(Account.class), argThat(in -> in.start().equals(LocalTime.parse("16:00"))), eq("PLAN"));
        verify(planner, never()).create(any(Account.class), argThat(in -> in.start().equals(LocalTime.parse("17:00"))), anyString());
        assertEquals(2, db.calls("UPDATE public.study_plan_items SET session_id").size());
        assertTrue(accepted());
    }

    @Test void ifAnyItemNoLongerFitsTheWholeSuggestionIsRefused() {
        proposal("WEEK", "PENDING", false, List.of(item(1, "16:00", null), item(2, "17:00", null)));
        when(planner.create(any(Account.class), any(SessionInput.class), eq("PLAN")))
                .thenReturn(session(70, "PLANNED", 0)).thenThrow(ApiError.STUDY_CONFLICT.exception());
        assertCode(ApiError.STUDY_PLAN_CHANGED, () -> plans.accept(student(ME), 9, null));
        assertFalse(accepted(), "not marked as used: the transaction rolls back the first session too");
    }

    @Test void reschedulingMovesTheMissedSessionInsteadOfAddingOne() {
        proposal("RESCHEDULE", "PENDING", false, List.of(item(1, "19:00", 50L)));
        when(planner.find(A, ME, 50, true)).thenReturn(session(50, "MISSED", 3));
        when(planner.update(any(Account.class), eq(50L), any(SessionInput.class))).thenReturn(session(50, "PLANNED", 4));
        plans.accept(student(ME), 9, null);
        verify(planner).update(any(Account.class), eq(50L), argThat(in -> in.version() == 3 && in.start().equals(LocalTime.parse("19:00"))
                && "Streams".equals(in.topic())));
        verify(planner, never()).create(any(), any(), anyString());
        assertTrue(accepted());

        // The student already moved or finished it by hand: the suggestion is out of date.
        db.answerFirst(PROPOSAL, args -> List.of(new StudyPlans.Header(9, "RESCHEDULE", "PENDING", WED, WED, null, "",
                NOW.plusHours(1).toOffsetDateTime(), false)));
        when(planner.find(A, ME, 50, true)).thenReturn(session(50, "PLANNED", 4));
        assertCode(ApiError.STUDY_PLAN_CHANGED, () -> plans.accept(student(ME), 9, null));
    }

    @Test void itemNumbersMustBeFromThisSuggestion() {
        proposal("WEEK", "PENDING", false, List.of(item(1, "16:00", null)));
        assertCode(ApiError.STUDY_INVALID, () -> plans.accept(student(ME), 9, new AcceptRequest(List.of(7))));
        assertCode(ApiError.STUDY_INVALID, () -> plans.accept(student(ME), 9, new AcceptRequest(List.of())));
        assertCode(ApiError.STUDY_INVALID, () -> plans.accept(student(ME), 9, new AcceptRequest(List.of(1, 1))));
        verify(planner, never()).create(any(), any(), anyString());
    }

    @Test void aWeekSuggestionUsesTheStudentsOwnDataAndSavesNoSessions() {
        when(planner.readyPreferences(A, ME, true)).thenReturn(prefs());
        when(planner.readyEnrollment(A, ME)).thenReturn(new Enrollment(PROGRAM, SEMESTER, "C", "D", "P", "Y", "S", "Class A", null));
        when(planner.subjects(eq(A), any())).thenReturn(List.of(new Subject(JAVA, "JAVA101", "Java"), new Subject(DB, "DB101", "DB")));
        // Wednesday: a class 16:00-17:00.
        when(planner.lessons(any())).thenReturn(Map.of(3, List.of(new Lesson(LocalTime.parse("16:00"), LocalTime.parse("17:00"), "LESSON", "Class"))));
        when(planner.sessions(anyLong(), anyLong(), any(), any())).thenReturn(List.of());
        when(goals.openTopics(any(), anyLong(), any())).thenReturn(Map.of(JAVA, List.of("Streams")));
        when(goals.subjects(any())).thenReturn(List.of());
        when(goals.exams(any())).thenReturn(List.of());
        when(assignments.studentList(any(), any(), anyInt())).thenReturn(List.of());
        db.on("INSERT INTO public.study_plan_proposals", 9L);
        proposal("WEEK", "PENDING", false, List.of());

        plans.generate(student(ME), new PlanRequest("WEEK", null, WED));

        var discard = db.calls("UPDATE public.study_plan_proposals").getFirst();
        assertTrue(discard.sql().contains("'DISCARDED'") && discard.sql().contains("status = 'PENDING'"), "older suggestions are replaced");
        assertEquals(List.of(A, ME), discard.args().subList(0, 2).stream().map(StudyPlansTest::n).toList());
        var insert = db.calls("INSERT INTO public.study_plan_proposals").getFirst();
        assertEquals(List.of(A, ME), insert.args().subList(0, 2).stream().map(StudyPlansTest::n).toList());
        var items = db.calls("INSERT INTO public.study_plan_items");
        assertFalse(items.isEmpty());
        for (var c : items) {
            assertEquals(A, n(c.args().get(0)));
            assertEquals(List.of(PROGRAM, SEMESTER), c.args().subList(3, 5).stream().map(StudyPlansTest::n).toList());
            var starts = ((OffsetDateTime) c.args().get(7)).atZoneSameInstant(ZONE);
            var ends = ((OffsetDateTime) c.args().get(8)).atZoneSameInstant(ZONE);
            if (starts.toLocalDate().equals(WED))
                assertFalse(starts.toLocalTime().isBefore(LocalTime.parse("17:10")), "after the class and a 10-minute gap: " + starts);
            assertFalse(starts.toLocalTime().isBefore(LocalTime.parse("16:00")) || ends.toLocalTime().isAfter(LocalTime.parse("21:00")));
            assertNotEquals("", c.args().get(9), "every suggested session says why");
        }
        verify(planner, never()).create(any(), any(), anyString());
        assertFalse(db.ran("INSERT INTO public.study_sessions"), "a suggestion saves no sessions");
    }

    @Test void requestsAreChecked() {
        assertCode(ApiError.STUDY_INVALID, () -> plans.generate(student(ME), new PlanRequest("EVERYTHING", null, null)));
        assertCode(ApiError.STUDY_INVALID, () -> plans.generate(student(ME), new PlanRequest("WEEK", 5L, null)));
        var faculty = new Account(4L, true, false, Set.of("FACULTY"), new CollegeScope(A, true));
        assertCode(ApiError.ACCESS_DENIED, () -> plans.generate(faculty, new PlanRequest("WEEK", null, null)));
        assertCode(ApiError.ACCESS_DENIED, () -> plans.accept(faculty, 9, null));
        assertTrue(db.calls.isEmpty());
    }

    static void assertCode(ApiError expected, Runnable action) {
        var failure = assertThrows(ApiError.Failure.class, action::run);
        assertEquals(expected, failure.error());
    }
}
