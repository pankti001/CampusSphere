package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyGoals.*;
import com.campussphere.backend.service.StudyPlanner.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Topics, goals and exam dates. Official topics only come from a syllabus the student may see, for one of their own
 * subjects; exam dates are always the student's own; everything is limited to the signed-in student.
 */
class StudyGoalsTest {
    static final long A = 10L, ME = 6L, OTHER = 8L, PROGRAM = 21L, SEMESTER = 31L, JAVA = 300L, FOREIGN = 999L;
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZONE);
    static final LocalDate TODAY = NOW.toLocalDate();

    private final ScriptedJdbc db = new ScriptedJdbc();
    private final StudyPlanner planner = mock(StudyPlanner.class);
    private final AcademicResources resources = mock(AcademicResources.class);
    private StudyGoals goals;

    static Account student(long id) { return new Account(id, true, false, Set.of("STUDENT"), new CollegeScope(A, true)); }
    static long n(Object v) { return ((Number) v).longValue(); }
    static boolean mine(List<Object> args) { return n(args.get(0)) == A && n(args.get(1)) == ME; }
    static AcademicResources.Entry syllabus(long id, long subjectId) {
        return new AcademicResources.Entry(id, "SYLLABUS", subjectId, "JAVA101", "Java", "BSc", "Sem 1", "2026-27", "Krishna",
                "Java syllabus", "", "v1", null, true, null, null, null, null, "java.pdf", 100, "PUBLISHED", null, null, null,
                false, false, List.of(new AcademicResources.Unit(1, "Basics", "", "Variables, loops", "", "")));
    }

    @BeforeEach void setUp() {
        when(planner.db()).thenReturn(db);
        when(planner.zone()).thenReturn(ZONE);
        when(planner.now()).thenReturn(NOW);
        var enrollment = new Enrollment(PROGRAM, SEMESTER, "C", "D", "P", "Y", "S", "Class A", null);
        when(planner.readyEnrollment(A, ME)).thenReturn(enrollment);
        when(planner.enrollment(A, ME)).thenReturn(enrollment);
        when(planner.subjects(eq(A), any())).thenReturn(List.of(new Subject(JAVA, "JAVA101", "Java")));
        when(resources.list(any(), any(), any(), any())).thenReturn(List.of());
        goals = new StudyGoals(planner, resources);
    }

    private boolean wrote() { return db.ran("INSERT INTO") || db.ran("UPDATE public") || db.ran("DELETE FROM"); }

    @Test void examDatesAreTheStudentsOwnAndChecked() {
        assertCode(ApiError.STUDY_INVALID, () -> goals.createExam(student(ME), new ExamInput(JAVA, "Mid-sem", TODAY.minusDays(1), null, "", null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createExam(student(ME), new ExamInput(JAVA, "Mid-sem", TODAY.plusDays(400), null, "", null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createExam(student(ME), new ExamInput(FOREIGN, "Mid-sem", TODAY.plusDays(9), null, "", null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createExam(student(ME), new ExamInput(JAVA, " ", TODAY.plusDays(9), null, "", null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createExam(student(ME), new ExamInput(JAVA, "Mid-sem", TODAY.plusDays(9), 5, "", null)));
        assertFalse(wrote());

        db.on("SELECT count(*) FROM public.study_exams", 0L);
        db.on("INSERT INTO public.study_exams", 40L);
        db.answer("FROM public.study_exams x", args -> n(args.get(1)) == A && n(args.get(2)) == ME
                ? List.of(new StudyGoals.ExamRow(40, JAVA, "JAVA101", "Java", "Mid-sem", TODAY.plusDays(9), null, "", 0, TODAY)) : List.of());
        Exam exam = goals.createExam(student(ME), new ExamInput(JAVA, "Mid-sem", TODAY.plusDays(9), null, "", null));
        var insert = db.calls("INSERT INTO public.study_exams").getFirst();
        assertEquals(List.of(A, ME, PROGRAM, SEMESTER, JAVA), insert.args().subList(0, 5).stream().map(StudyGoalsTest::n).toList());
        assertEquals("STUDENT", exam.source());
        assertEquals("Your date, not official", exam.label());
        assertEquals(9, exam.daysLeft());
    }

    @Test void anotherStudentsExamOrGoalIsNotFound() {
        db.answer("SELECT id FROM public.study_exams WHERE", args -> mine(args) ? List.of(40L) : List.of());
        db.answer("FROM public.study_goals g", args -> mine(args) ? List.of(new Goal(41, null, null, null, "Read", "", null, null,
                "OPEN", null, false, 0)) : List.of());
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.deleteExam(student(OTHER), 40));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.deleteGoal(student(OTHER), 41));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.markGoal(student(OTHER), 41, new Done(true)));
        assertFalse(wrote());
        goals.deleteExam(student(ME), 40);
        var removed = db.calls("DELETE FROM");
        assertTrue(removed.get(0).sql().contains("study_plan_proposals") && removed.get(1).sql().contains("study_exams"),
                "its revision suggestions go first (a revision plan always belongs to an exam)");
        assertTrue(removed.stream().allMatch(c -> n(c.args().get(0)) == A && n(c.args().get(1)) == ME && n(c.args().get(2)) == 40));
        goals.deleteGoal(student(ME), 41);
        assertEquals(List.of(A, ME, 41L), db.calls("DELETE FROM public.study_goals").getFirst().args().stream().map(StudyGoalsTest::n).toList());
    }

    @Test void goalsAreChecked() {
        assertCode(ApiError.STUDY_INVALID, () -> goals.createGoal(student(ME), new GoalInput(null, "Revise", "", TODAY.minusDays(1), null, null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createGoal(student(ME), new GoalInput(FOREIGN, "Revise", "", null, null, null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createGoal(student(ME), new GoalInput(null, "Revise", "x".repeat(501), null, null, null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.createGoal(student(ME), new GoalInput(null, "Revise", "", null, null, 3)), "no version on create");
        assertFalse(wrote());
    }

    @Test void syllabusUnitsComeOnlyFromASyllabusTheStudentMaySee() {
        when(resources.detail(any(), eq(CollegeRole.STUDENT), eq(AcademicResources.Kind.SYLLABUS), eq(5L))).thenReturn(syllabus(5, JAVA));
        when(resources.detail(any(), eq(CollegeRole.STUDENT), eq(AcademicResources.Kind.SYLLABUS), eq(6L)))
                .thenThrow(ApiError.RESOURCE_NOT_FOUND.exception());
        when(resources.detail(any(), eq(CollegeRole.STUDENT), eq(AcademicResources.Kind.SYLLABUS), eq(7L))).thenReturn(syllabus(7, FOREIGN));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.markUnit(student(ME), 6, 1, new Done(true)), "not visible to this student");
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.markUnit(student(ME), 7, 1, new Done(true)), "not one of their subjects");
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.markUnit(student(ME), 5, 9, new Done(true)), "no such unit");
        assertFalse(wrote());
        goals.markUnit(student(ME), 5, 1, new Done(true));
        var insert = db.calls("INSERT INTO public.study_topics").getFirst();
        assertEquals(List.of(A, ME, PROGRAM, SEMESTER, JAVA), insert.args().subList(0, 5).stream().map(StudyGoalsTest::n).toList());
        assertEquals("Unit 1: Basics", insert.args().get(5), "the college's own wording, nothing invented");
    }

    @Test void syllabusTopicsKeepTheCollegesWording() {
        db.answer("FROM public.study_topics WHERE college_id = ? AND student_id = ? AND id = ?", args -> mine(args)
                ? List.of(new StudyGoals.Row(60, JAVA, "Unit 1: Basics", "SYLLABUS", 5L, 1, null, 0)) : List.of());
        assertCode(ApiError.STUDY_STATE_CONFLICT, () -> goals.renameTopic(student(ME), 60, new TopicInput(null, "My name", 0)));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> goals.markTopic(student(OTHER), 60, new Done(true)));
        assertFalse(wrote());
    }

    @Test void ownTopicsMustBeForOwnSubjects() {
        assertCode(ApiError.STUDY_INVALID, () -> goals.addTopic(student(ME), new TopicInput(FOREIGN, "Joins", null)));
        assertCode(ApiError.STUDY_INVALID, () -> goals.addTopic(student(ME), new TopicInput(JAVA, "", null)));
        assertFalse(wrote());
    }

    static void assertCode(ApiError expected, Runnable action) { assertCode(expected, action, null); }

    static void assertCode(ApiError expected, Runnable action, String message) {
        var failure = assertThrows(ApiError.Failure.class, action::run, message);
        assertEquals(expected, failure.error(), message);
    }
}
