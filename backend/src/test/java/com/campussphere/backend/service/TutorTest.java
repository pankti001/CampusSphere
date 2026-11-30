package com.campussphere.backend.service;

import java.time.OffsetDateTime;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.*;
import com.campussphere.backend.service.Tutor.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The AI Personal Tutor: a student only reaches their own chats and notes; the model gets the student's course, the
 * chat's subject and syllabus units, the recent conversation and clear rules; nothing official is invented.
 */
class TutorTest {
    static final long A = 10L, ME = 6L, OTHER = 8L, JAVA = 300L, FOREIGN = 999L;
    static final OffsetDateTime T = OffsetDateTime.parse("2026-11-30T10:00:00+05:30");
    static final String CHATS = "FROM public.tutor_conversations c";
    static final String MESSAGES = "FROM public.tutor_messages\n";

    private final ScriptedJdbc db = new ScriptedJdbc();
    private final StudyPlanner planner = mock(StudyPlanner.class);
    private final StudyGoals goals = mock(StudyGoals.class);
    private final TutorModel model = mock(TutorModel.class);
    private Tutor tutor;

    static Account student(long id) { return new Account(id, true, false, Set.of("STUDENT"), new CollegeScope(A, true)); }
    static long n(Object v) { return ((Number) v).longValue(); }
    static Conversation chat(Long subjectId, String title) {
        return new Conversation(5, title, subjectId, subjectId == null ? null : "JAVA101", subjectId == null ? null : "Java Programming",
                T, T, null);
    }
    static Message msg(long id, String role, String text, String status) {
        return new Message(id, role, "ASK", "DETAILED", text, status, T);
    }

    @BeforeEach void setUp() {
        when(planner.db()).thenReturn(db);
        var e = new Enrollment(21, 31, "C", "D", "BSc Computer Science", "2026-27", "Semester 1", "Class A", null);
        when(planner.enrollment(A, ME)).thenReturn(e);
        when(planner.subjects(eq(A), any())).thenReturn(List.of(new Subject(JAVA, "JAVA101", "Java Programming")));
        when(goals.subject(any(), eq(JAVA))).thenReturn(new StudyGoals.SubjectTopics(new Subject(JAVA, "JAVA101", "Java Programming"),
                "Java syllabus (v1)", List.of(new StudyGoals.Topic(null, "S5-1", "Unit 1: Basics", "SYLLABUS", 5L, 1, "Variables, loops", false, null, 0),
                new StudyGoals.Topic(9L, "T9", "My own topic", "STUDENT", null, null, "", false, null, 0)), 0, 2));
        db.on("SELECT count(*) FROM public.tutor_messages m", 0);
        db.on("INSERT INTO public.tutor_messages", 70L);
        tutor = new Tutor(planner, goals, model);
    }

    private void myChat(Long subjectId, String title, List<Message> messages) {
        db.answer(CHATS, args -> n(args.get(0)) == A && n(args.get(1)) == ME ? List.of(chat(subjectId, title)) : List.of());
        db.answer(MESSAGES, args -> messages);
    }

    private boolean wrote() { return db.ran("INSERT INTO") || db.ran("UPDATE public") || db.ran("DELETE FROM"); }

    @Test void askingSavesTheQuestionAndGivesTheModelTheStudentsOwnContext() {
        myChat(JAVA, Tutor.NEW_CHAT, List.of(msg(1, "STUDENT", "What is a class?", "COMPLETE"), msg(2, "TUTOR", "A class is a blueprint.", "COMPLETE"),
                msg(3, "TUTOR", "", "FAILED")));
        var job = tutor.ask(student(ME), 5, new Ask("And what is an object?", null, "SIMPLE"));
        var insert = db.calls("INSERT INTO public.tutor_messages").getFirst();
        assertEquals(A, n(insert.args().get(0)));
        assertTrue(insert.sql().contains("'STUDENT'"), "the question is saved before any answer is written");
        assertTrue(db.calls("UPDATE public.tutor_conversations").getFirst().args().contains("And what is an object?"), "the chat gets a title");
        String system = job.turns().getFirst().content();
        assertTrue(system.contains("BSc Computer Science") && system.contains("JAVA101 Java Programming"), system);
        assertTrue(system.contains("Unit 1: Basics (Variables, loops)"), "the syllabus units, nothing invented");
        assertFalse(system.contains("My own topic"), "only the college's syllabus units are given as the syllabus");
        assertTrue(system.contains("Never invent the college's own information"));
        assertTrue(system.contains("very simple words"), "the chosen level");
        var roles = job.turns().stream().map(TutorModel.Turn::role).toList();
        assertEquals(List.of("system", "user", "assistant", "user"), roles, "history without the failed answer, then the question");
        assertEquals("And what is an object?", job.turns().getLast().content());
        verifyNoInteractions(model);
    }

    @Test void anotherStudentsChatOrNoteIsNotFound() {
        myChat(null, "Chat", List.of(msg(2, "TUTOR", "Answer", "COMPLETE")));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.ask(student(OTHER), 5, new Ask("hi", null, null)));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.conversation(student(OTHER), 5));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.delete(student(OTHER), 5));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.regenerate(student(OTHER), 5));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.saveNote(student(OTHER), new SaveNote(2L, null)));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.deleteNote(student(OTHER), 3));
        assertFalse(wrote());
        assertTrue(db.calls(CHATS).stream().allMatch(c -> n(c.args().get(0)) == A && n(c.args().get(1)) == OTHER));
    }

    @Test void questionsAreCheckedAndLimited() {
        myChat(null, "Chat", List.of());
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.ask(student(ME), 5, new Ask(" ", null, null)));
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.ask(student(ME), 5, new Ask("x".repeat(2001), null, null)));
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.ask(student(ME), 5, new Ask("hi", "CHAT", null)));
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.ask(student(ME), 5, new Ask("hi", null, "EXPERT")));
        db.answerFirst("SELECT count(*) FROM public.tutor_messages m", args -> 40);
        assertCode(ApiError.TUTOR_BUSY, () -> tutor.ask(student(ME), 5, new Ask("hi", null, null)));
        assertFalse(wrote());
        var faculty = new Account(4L, true, false, Set.of("FACULTY"), new CollegeScope(A, true));
        assertCode(ApiError.ACCESS_DENIED, () -> tutor.conversations(faculty));
        assertCode(ApiError.ACCESS_DENIED, () -> tutor.notes(faculty));
    }

    @Test void aChatCanOnlyBeAboutTheStudentsOwnSubjects() {
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.create(student(ME), new NewConversation(FOREIGN)));
        assertFalse(wrote());
    }

    @Test void writingAgainReplacesOnlyTheLastAnswer() {
        myChat(null, "Chat", List.of(msg(1, "STUDENT", "What is recursion?", "COMPLETE"), msg(2, "TUTOR", "Recursion is...", "STOPPED")));
        var job = tutor.regenerate(student(ME), 5);
        var delete = db.calls("DELETE FROM public.tutor_messages").getFirst();
        assertEquals(List.of(A, 5L, 2L), delete.args().stream().map(TutorTest::n).toList());
        assertEquals("What is recursion?", job.turns().getLast().content());
        assertEquals(1L, job.questionId());

        myChat(null, "Chat", List.of(msg(1, "STUDENT", "What is recursion?", "COMPLETE")));
        db.answerFirst(MESSAGES, args -> List.of(msg(1, "STUDENT", "What is recursion?", "COMPLETE")));
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.regenerate(student(ME), 5), "nothing to write again yet");
    }

    @Test void anAnswerIsSavedOnlyIntoTheStudentsOwnChat() {
        db.answer(MESSAGES, args -> List.of(msg(70, "TUTOR", "Partial", "STOPPED")));
        var job = new Job(A, ME, 5, 1, "ASK", "DETAILED", List.of(), 900);
        var saved = tutor.finish(job, "Partial", "STOPPED");
        var insert = db.calls("INSERT INTO public.tutor_messages").getFirst();
        assertTrue(insert.sql().contains("WHERE c.college_id = ? AND c.student_id = ? AND c.id = ?"));
        assertEquals(List.of(A, ME, 5L), insert.args().subList(5, 8).stream().map(TutorTest::n).toList());
        assertEquals("STOPPED", saved.status());
    }

    @Test void notesComeOnlyFromTheStudentsOwnRealAnswers() {
        db.answer("FROM public.tutor_messages m JOIN public.tutor_conversations c", args -> n(args.get(1)) == ME
                ? List.of(sourceRow(2, "## Recursion\n- calls itself", "COMPLETE", "TUTOR")) : List.of());
        db.on("SELECT count(*) FROM public.tutor_notes", 0L);
        db.on("INSERT INTO public.tutor_notes", 40L);
        db.answer("FROM public.tutor_notes n", args -> List.of(new Note(40, "What is recursion?", null, null, null, "## Recursion", 2L, T, T, 0)));
        tutor.saveNote(student(ME), new SaveNote(2L, null));
        var insert = db.calls("INSERT INTO public.tutor_notes").getFirst();
        assertEquals(List.of(A, ME), insert.args().subList(0, 2).stream().map(TutorTest::n).toList());
        assertEquals("What is recursion?", insert.args().get(5), "titled from the question");
        assertEquals("## Recursion\n- calls itself", insert.args().get(6), "the tutor's answer, unchanged");

        db.answerFirst("FROM public.tutor_messages m JOIN public.tutor_conversations c", args -> List.of(sourceRow(3, "", "FAILED", "TUTOR")));
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.saveNote(student(ME), new SaveNote(3L, null)));
        db.answerFirst("FROM public.tutor_messages m JOIN public.tutor_conversations c", args -> List.of(sourceRow(1, "my question", "COMPLETE", "STUDENT")));
        assertCode(ApiError.TUTOR_INVALID, () -> tutor.saveNote(student(ME), new SaveNote(1L, null)), "only tutor answers");
    }

    @Test void renamingANoteNeedsTheCurrentCopy() {
        db.answer("FROM public.tutor_notes n", args -> n(args.get(1)) == ME ? List.of(new Note(40, "Old", null, null, null, "Body", null, T, T, 2)) : List.of());
        assertCode(ApiError.TUTOR_STALE, () -> tutor.renameNote(student(ME), 40, new Rename("New", 1)));
        assertCode(ApiError.TUTOR_NOT_FOUND, () -> tutor.renameNote(student(OTHER), 40, new Rename("New", 2)));
        assertFalse(wrote());
    }

    /** A row of the saveNote source query (the answer, and the question before it). */
    private static Tutor.Source sourceRow(long id, String text, String status, String role) {
        return new Tutor.Source(id, text, status, role, null, null, null, "What is recursion?");
    }

    static void assertCode(ApiError expected, Runnable action) { assertCode(expected, action, null); }

    static void assertCode(ApiError expected, Runnable action, String message) {
        var failure = assertThrows(ApiError.Failure.class, action::run, message);
        assertEquals(expected, failure.error(), message);
    }
}
