package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The study planner service. The fake database answers only for the signed-in student of college A (as the real
 * WHERE clauses would): another student or college gets nothing. The negative tests show nothing is written when a
 * request is refused.
 */
class StudyPlannerTest {
    static final long A = 10L, ME = 6L, OTHER = 8L, PROGRAM = 21L, SEMESTER = 31L;
    static final long JAVA = 300L, PYTHON = 301L, OTHER_SEMESTER_SUBJECT = 999L;
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZONE); // a Tuesday
    static final LocalDate TOMORROW = LocalDate.of(2026, 12, 2); // Wednesday
    static final String PREFS = "FROM public.study_preferences WHERE";
    static final String SESSIONS = "FROM public.study_sessions s";

    private final ScriptedJdbc db = new ScriptedJdbc();
    private final Timetables timetables = mock(Timetables.class);
    private StudyPlanner planner;

    static Account student(long id) { return new Account(id, true, false, Set.of("STUDENT"), new CollegeScope(A, true)); }
    static long n(Object v) { return ((Number) v).longValue(); }

    static Preferences prefs(boolean done, int version) {
        return new Preferences(List.of(1, 2, 3, 4, 5), LocalTime.parse("16:00"), LocalTime.parse("21:00"), 90, 450, 45, 10, 2,
                "EVENING", "SHORT", List.of(), "", done, version);
    }

    static Session session(long id, String status, LocalDate date, String from, String to, int version) {
        return new Session(id, JAVA, "JAVA101", "Java Programming", "Streams", "", "", date, LocalTime.parse(from),
                LocalTime.parse(to), (int) Duration.between(LocalTime.parse(from), LocalTime.parse(to)).toMinutes(), status,
                "MANUAL", false, null, null, null, version);
    }

    static SessionInput input(Long subject, LocalDate date, String from, String to, Boolean keep, Integer version) {
        return new SessionInput(subject, "Streams", "Finish exercises", "", date, LocalTime.parse(from), LocalTime.parse(to), keep, version);
    }

    @BeforeEach void setUp() {
        planner = new StudyPlanner(db, timetables, Clock.fixed(NOW.toInstant(), ZONE), ZONE);
        // Only the signed-in student of college A has an enrollment, subjects and a planner.
        db.answer("FROM public.student_enrollments e", args -> n(args.get(0)) == A && n(args.get(1)) == ME
                ? List.of(new StudyPlanner.Enrollment(PROGRAM, SEMESTER, "Demo College", "CS", "BSc CS", "2026-27", "Semester 1",
                        "Class A", LocalDate.of(2027, 4, 30))) : List.of());
        db.answer("SELECT id, code, name FROM public.academic_subjects", args -> n(args.get(1)) == PROGRAM && n(args.get(2)) == SEMESTER
                ? List.of(new Subject(JAVA, "JAVA101", "Java Programming"), new Subject(PYTHON, "PY101", "Python Programming")) : List.of());
        db.answer("SELECT subject_id FROM public.study_focus_subjects", args -> List.of());
        // Wednesday: a Java lesson 16:00–17:00 in the student's own published timetable.
        when(timetables.studentWeek(any())).thenReturn(new Timetables.Schedule(true, "Class A", 1, null, List.of(
                new Timetables.Slot(1, "LESSON", 3, LocalTime.parse("16:00"), LocalTime.parse("17:00"), "JAVA101", "Java Programming",
                        "Krishna", "R101", "Room 101", null, "Class A", "BSc CS", "Semester 1", 1, null),
                new Timetables.Slot(2, "BREAK", 3, LocalTime.parse("17:00"), LocalTime.parse("17:15"), null, null,
                        null, null, null, "Break", "Class A", "BSc CS", "Semester 1", 1, null))));
    }

    /** The student's planner and sessions; a later call replaces an earlier one. Lookups by id return only that session. */
    private void readyPlanner(int version, List<Session> sessions) {
        db.answerFirst(PREFS, args -> n(args.get(0)) == A && n(args.get(1)) == ME ? List.of(prefs(true, version)) : List.of());
        db.answerFirst(SESSIONS, args -> {
            if (n(args.get(0)) != A || n(args.get(1)) != ME) return List.of();
            if (args.size() == 3) return sessions.stream().filter(s -> s.id() == n(args.get(2))).toList();
            return sessions;
        });
    }

    /** A new session gets id 77 and can then be read back. */
    private void insertsGetId77() {
        db.on("INSERT INTO public.study_sessions", 77L);
        db.answerFirst(" AND s.id = ?", args -> n(args.get(2)) == 77 ? List.of(session(77, "PLANNED", TOMORROW, "20:00", "21:00", 0)) : List.of());
    }

    private boolean wrote() { return db.ran("INSERT INTO") || db.ran("UPDATE public") || db.ran("DELETE FROM"); }

    // ---- Profile and preferences ----

    @Test void profileComesFromTheStudentsOwnEnrollment() {
        var profile = planner.profile(student(ME));
        assertTrue(profile.academic().enrolled());
        assertEquals("Class A", profile.academic().division());
        assertEquals(List.of("JAVA101", "PY101"), profile.academic().subjects().stream().map(Subject::code).toList());
        assertEquals(1, profile.academic().lessonsPerWeek(), "only lessons count, not breaks");
        assertNull(profile.preferences(), "first visit: no study profile yet");
        var enrollment = db.calls("FROM public.student_enrollments e").getFirst();
        assertEquals(List.of(A, ME), enrollment.args().stream().map(StudyPlannerTest::n).toList());

        var notEnrolled = planner.profile(student(OTHER)).academic();
        assertFalse(notEnrolled.enrolled());
        assertTrue(notEnrolled.subjects().isEmpty());
    }

    @Test void preferencesAreCheckedAndFocusSubjectsMustBeTheStudentsOwn() {
        var good = new PreferencesInput(List.of(1, 2, 3, 4, 5), LocalTime.parse("16:00"), LocalTime.parse("21:00"), 90, 450, 45, 10, 2,
                "EVENING", "SHORT", List.of(JAVA), "Pass Java", true, null);
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.savePreferences(student(ME), new PreferencesInput(List.of(8), good.from(),
                good.to(), 90, 450, 45, 10, 2, "EVENING", "SHORT", List.of(), "", true, null)));
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.savePreferences(student(ME), new PreferencesInput(good.days(),
                LocalTime.parse("21:00"), LocalTime.parse("16:00"), 90, 450, 45, 10, 2, "EVENING", "SHORT", List.of(), "", true, null)));
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.savePreferences(student(ME), new PreferencesInput(good.days(),
                good.from(), good.to(), 90, 60, 45, 10, 2, "EVENING", "SHORT", List.of(), "", true, null)), "weekly below daily");
        assertThrowsCode(ApiError.STUDY_NOT_FOUND, () -> planner.savePreferences(student(ME), new PreferencesInput(good.days(),
                good.from(), good.to(), 90, 450, 45, 10, 2, "EVENING", "SHORT", List.of(OTHER_SEMESTER_SUBJECT), "", true, null)));
        assertThrowsCode(ApiError.STUDY_NOT_ENROLLED, () -> planner.savePreferences(student(OTHER), good));
        assertFalse(wrote(), "nothing is saved when a request is refused");

        planner.savePreferences(student(ME), good);
        var insert = db.calls("INSERT INTO public.study_preferences").getFirst();
        assertEquals(List.of(A, ME), insert.args().subList(0, 2).stream().map(StudyPlannerTest::n).toList());
        assertEquals(0b0011111, n(insert.args().get(2)), "Mon–Fri as a bit set");
        var focus = db.calls("INSERT INTO public.study_focus_subjects").getFirst();
        assertEquals(List.of(A, ME, PROGRAM, SEMESTER, JAVA), focus.args().stream().map(StudyPlannerTest::n).toList());
    }

    @Test void editingPreferencesNeedsTheCurrentVersion() {
        readyPlanner(3, List.of());
        var stale = new PreferencesInput(List.of(1), LocalTime.parse("16:00"), LocalTime.parse("21:00"), 90, 450, 45, 10, 2,
                "ANY", "LONG", List.of(), "", false, 2);
        assertThrowsCode(ApiError.STUDY_STALE, () -> planner.savePreferences(student(ME), stale));
        assertFalse(db.ran("UPDATE public.study_preferences"));
        assertTrue(db.calls(PREFS).getLast().sql().contains("FOR UPDATE"));
    }

    // ---- Sessions ----

    @Test void sessionsNeedSetupFirst() {
        db.answer(PREFS, args -> List.of(prefs(false, 0)));
        assertThrowsCode(ApiError.STUDY_SETUP_REQUIRED, () -> planner.create(student(ME), input(JAVA, TOMORROW, "18:00", "19:00", false, null)));
        assertThrowsCode(ApiError.STUDY_SETUP_REQUIRED, () -> planner.day(student(ME), TOMORROW));
        assertFalse(wrote());
    }

    @Test void aSessionMustUseOneOfTheStudentsSubjectsAndAValidTime() {
        readyPlanner(0, List.of());
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.create(student(ME), input(OTHER_SEMESTER_SUBJECT, TOMORROW, "18:00", "19:00", false, null)));
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.create(student(ME), input(JAVA, TOMORROW, "19:00", "18:00", false, null)));
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.create(student(ME), input(JAVA, NOW.toLocalDate(), "08:00", "09:00", false, null)));
        assertFalse(wrote());
        var check = planner.preview(student(ME), input(OTHER_SEMESTER_SUBJECT, TOMORROW, "18:00", "19:00", false, null), null);
        assertFalse(check.canSave());
        assertEquals("Choose one of your own subjects.", check.problems().getFirst());
    }

    @Test void clashesWithAClassOrAnotherSessionAreRefused() {
        readyPlanner(0, List.of(session(50, "PLANNED", TOMORROW, "19:00", "20:00", 0), session(51, "CANCELLED", TOMORROW, "20:00", "21:00", 0)));
        var lesson = planner.preview(student(ME), input(JAVA, TOMORROW, "16:30", "17:30", false, null), null);
        assertFalse(lesson.canSave());
        assertEquals(List.of("LESSON"), lesson.clashes().stream().map(StudyRules.Clash::kind).toList(), "a break is not a clash");
        assertThrowsCode(ApiError.STUDY_CONFLICT, () -> planner.create(student(ME), input(JAVA, TOMORROW, "18:30", "19:30", false, null)));
        assertFalse(wrote());
        // A cancelled session frees its time.
        insertsGetId77();
        planner.create(student(ME), input(PYTHON, TOMORROW, "20:00", "21:00", false, null));
        assertTrue(db.ran("INSERT INTO public.study_sessions"));
    }

    @Test void outsideStudyHoursNeedsTheStudentsOk() {
        readyPlanner(0, List.of());
        var preview = planner.preview(student(ME), input(JAVA, TOMORROW, "21:00", "22:00", false, null), null);
        assertTrue(preview.canSave());
        assertFalse(preview.warnings().isEmpty());
        assertThrowsCode(ApiError.STUDY_OUTSIDE_HOURS, () -> planner.create(student(ME), input(JAVA, TOMORROW, "21:00", "22:00", false, null)));
        assertFalse(wrote());
        insertsGetId77();
        planner.create(student(ME), input(JAVA, TOMORROW, "21:00", "22:00", true, null));
        var insert = db.calls("INSERT INTO public.study_sessions").getFirst();
        assertEquals(List.of(A, ME, PROGRAM, SEMESTER, JAVA), insert.args().subList(0, 5).stream().map(StudyPlannerTest::n).toList(),
                "college, student, program and semester come from the account and enrollment");
        assertEquals("MANUAL", insert.args().get(10));
        assertEquals(true, insert.args().get(11), "kept outside study hours");
        assertEquals(OffsetDateTime.of(2026, 12, 2, 21, 0, 0, 0, ZoneOffset.ofHoursMinutes(5, 30)), insert.args().get(8));
        assertTrue(db.calls(PREFS).stream().anyMatch(c -> c.sql().contains("FOR UPDATE")), "writes lock the student's planner");
    }

    @Test void afterTheSemesterNeedsTheStudentsOkButIsNotOutsideHours() {
        readyPlanner(0, List.of());
        var afterSemester = LocalDate.of(2027, 5, 3); // a Monday, semester ended 30 April
        var preview = planner.preview(student(ME), input(JAVA, afterSemester, "18:00", "19:00", false, null), null);
        assertTrue(preview.canSave());
        assertEquals(List.of("This is after your semester ends (2027-04-30)."), preview.warnings());
        assertThrowsCode(ApiError.STUDY_OUTSIDE_HOURS, () -> planner.create(student(ME), input(JAVA, afterSemester, "18:00", "19:00", false, null)));
        assertFalse(wrote());
        insertsGetId77();
        planner.create(student(ME), input(JAVA, afterSemester, "18:00", "19:00", true, null));
        assertEquals(false, db.calls("INSERT INTO public.study_sessions").getFirst().args().get(11),
                "inside study hours, so not marked outside them");
    }

    @Test void anotherStudentsSessionIsNotFound() {
        readyPlanner(0, List.of());
        db.answerFirst(PREFS, args -> List.of(prefs(true, 0))); // the other student has a planner too
        assertThrowsCode(ApiError.STUDY_NOT_FOUND, () -> planner.update(student(OTHER), 50, input(JAVA, TOMORROW, "18:00", "19:00", false, 0)));
        assertThrowsCode(ApiError.STUDY_NOT_FOUND, () -> planner.delete(student(OTHER), 50));
        assertThrowsCode(ApiError.STUDY_NOT_FOUND, () -> planner.changeStatus(student(OTHER), 50, new StatusChange("CANCEL", null)));
        assertFalse(wrote());
        assertTrue(db.calls(SESSIONS).stream().allMatch(c -> n(c.args().get(0)) == A && n(c.args().get(1)) == OTHER),
                "every session lookup is limited to the signed-in student");
    }

    @Test void editsNeedTheCurrentVersionAndAnEditableStatus() {
        readyPlanner(0, List.of(session(50, "PLANNED", TOMORROW, "18:00", "19:00", 4)));
        assertThrowsCode(ApiError.STUDY_STALE, () -> planner.update(student(ME), 50, input(JAVA, TOMORROW, "18:00", "19:00", false, 3)));
        readyPlanner(0, List.of(session(50, "COMPLETED", TOMORROW, "18:00", "19:00", 4)));
        assertThrowsCode(ApiError.STUDY_STATE_CONFLICT, () -> planner.update(student(ME), 50, input(JAVA, TOMORROW, "18:00", "19:00", false, 4)));
        assertFalse(wrote());
        // Moving the session ignores its own old time when looking for clashes.
        readyPlanner(0, List.of(session(50, "MISSED", TOMORROW, "18:00", "19:00", 4)));
        planner.update(student(ME), 50, input(JAVA, TOMORROW, "18:30", "19:30", false, 4));
        assertTrue(db.calls("UPDATE public.study_sessions").getFirst().sql().contains("status = 'PLANNED'"), "a missed session is rescheduled");
    }

    @Test void completingNeedsTheRealMinutesAndMissingNeedsAStartedSession() {
        readyPlanner(0, List.of(session(50, "PLANNED", TOMORROW, "18:00", "19:00", 0)));
        assertThrowsCode(ApiError.STUDY_INVALID, () -> planner.changeStatus(student(ME), 50, new StatusChange("COMPLETE", null)));
        assertThrowsCode(ApiError.STUDY_STATE_CONFLICT, () -> planner.changeStatus(student(ME), 50, new StatusChange("MISS", null)));
        assertFalse(wrote());
        planner.changeStatus(student(ME), 50, new StatusChange("COMPLETE", 40));
        var update = db.calls("UPDATE public.study_sessions").getFirst();
        assertEquals(40, n(update.args().getFirst()));
    }

    @Test void theDayViewUsesRealSessionsLessonsAndStudyHours() {
        var done = session(50, "COMPLETED", TOMORROW, "18:00", "19:00", 0);
        done = new Session(done.id(), done.subjectId(), done.subjectCode(), done.subject(), done.topic(), done.goal(), done.notes(),
                done.date(), done.start(), done.end(), done.minutes(), done.status(), done.source(), done.outsideHours(), 50,
                null, null, done.version());
        readyPlanner(0, List.of(done, session(51, "PLANNED", TOMORROW, "19:30", "20:15", 0)));
        var day = planner.day(student(ME), TOMORROW);
        assertTrue(day.studyDay());
        assertEquals(90, day.targetMinutes());
        assertEquals(105, day.plannedMinutes());
        assertEquals(50, day.completedMinutes());
        // Window 16:00–21:00 (300) minus lesson 16:00–17:00 (60) and sessions (60 + 45).
        assertEquals(135, day.freeMinutes());
        assertEquals(1, day.lessons().size());
    }

    @Test void theWrongRoleIsRefusedBeforeAnyQuery() {
        var faculty = new Account(4L, true, false, Set.of("FACULTY"), new CollegeScope(A, true));
        assertThrowsCode(ApiError.ACCESS_DENIED, () -> planner.profile(faculty));
        assertThrowsCode(ApiError.ACCESS_DENIED, () -> planner.create(faculty, input(JAVA, TOMORROW, "18:00", "19:00", false, null)));
        assertTrue(db.calls.isEmpty());
    }

    static void assertThrowsCode(ApiError expected, Runnable action) { assertThrowsCode(expected, action, null); }

    static void assertThrowsCode(ApiError expected, Runnable action, String message) {
        var failure = assertThrows(ApiError.Failure.class, action::run, message);
        assertEquals(expected, failure.error(), message);
    }
}
