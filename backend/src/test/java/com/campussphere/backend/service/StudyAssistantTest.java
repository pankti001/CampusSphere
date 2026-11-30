package com.campussphere.backend.service;

import java.time.*;
import java.util.*;
import java.util.function.Supplier;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyAssistant.*;
import com.campussphere.backend.service.StudyPlanner.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The assistant never changes anything by itself: a change is only proposed, and runs once when the student confirms
 * their own card within 10 minutes. Refusals are reported, not hidden; the local model only feeds the same checks.
 */
class StudyAssistantTest {
    static final long A = 10L, ME = 6L, OTHER = 8L, JAVA = 300L, DB = 301L;
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZONE); // Tuesday
    static final LocalDate WED = LocalDate.of(2026, 12, 2);
    static final UUID TOKEN = UUID.fromString("11111111-2222-3333-4444-555555555555");
    static final String ACTIONS = "FROM public.study_assistant_actions WHERE";

    private final ScriptedJdbc db = new ScriptedJdbc();
    private final StudyPlanner planner = mock(StudyPlanner.class);
    private final StudyGoals goals = mock(StudyGoals.class);
    private final StudyPlans plans = mock(StudyPlans.class);
    private final StudyHome home = mock(StudyHome.class);
    private final StudyLocalModel local = mock(StudyLocalModel.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private StudyAssistant assistant;

    static Account student(long id) { return new Account(id, true, false, Set.of("STUDENT"), new CollegeScope(A, true)); }
    static long n(Object v) { return ((Number) v).longValue(); }
    static Session session(long id, long subject, String code, LocalDate date, String start, int version) {
        LocalTime s = LocalTime.parse(start);
        return new Session(id, subject, code, code, "", "", "", date, s, s.plusMinutes(45), 45, "PLANNED", "MANUAL", false, null,
                null, null, version);
    }

    @BeforeEach void setUp() {
        when(planner.db()).thenReturn(db);
        when(planner.now()).thenReturn(NOW);
        when(planner.zone()).thenReturn(ZONE);
        when(planner.readyPreferences(eq(A), eq(ME), anyBoolean())).thenReturn(new Preferences(List.of(1, 2, 3, 4, 5),
                LocalTime.parse("16:00"), LocalTime.parse("21:00"), 90, 450, 45, 10, 2, "EVENING", "SHORT", List.of(), "", true, 3));
        when(planner.readyEnrollment(A, ME)).thenReturn(new Enrollment(21, 31, "C", "D", "P", "Y", "S", "Class A", null));
        when(planner.subjects(eq(A), any())).thenReturn(List.of(new Subject(JAVA, "JAVA101", "Java Programming"),
                new Subject(DB, "DB101", "Database Systems")));
        when(planner.preview(any(), any(), any())).thenReturn(new Check(true, List.of(), List.of(), List.of()));
        when(local.command(any(), any(), any())).thenReturn(Optional.empty());
        db.on("SELECT count(*) FROM public.study_assistant_messages", 0);
        db.on("SELECT coalesce(max(id), 0)", 0L);
        db.on("INSERT INTO public.study_assistant_messages", 1L);
        db.on("INSERT INTO public.study_assistant_actions", 2L);
        assistant = new StudyAssistant(planner, goals, plans, home, local, json, new StudyAssistant.Tx() {
            @Override public <T> T run(Supplier<T> work) { return work.get(); }
        });
    }

    private void card(String action, StudyAssistant.Payload payload, String status, boolean expired) {
        db.answer(ACTIONS, args -> n(args.get(0)) == A && n(args.get(1)) == ME && TOKEN.equals(args.get(2))
                ? List.of(new StudyAssistant.Pending(2, action, json.writeValueAsString(payload), status, expired)) : List.of());
    }

    private List<String> assistantKinds() {
        return db.calls("INSERT INTO public.study_assistant_messages").stream()
                .filter(c -> "ASSISTANT".equals(c.args().get(2))).map(c -> (String) c.args().get(3)).toList();
    }

    private boolean changedAnything() {
        return mockingDetails(planner).getInvocations().stream().anyMatch(i -> Set.of("create", "update", "delete", "changeStatus",
                "savePreferences").contains(i.getMethod().getName()))
                || mockingDetails(goals).getInvocations().stream().anyMatch(i -> i.getMethod().getName().startsWith("create"));
    }

    @Test void addingASessionOnlyProposesIt() {
        assistant.ask(student(ME), new Ask("Add Java study tomorrow at 6 PM for one hour."));
        verify(planner).preview(any(), argThat(in -> in.subjectId() == JAVA && in.date().equals(WED)
                && in.start().equals(LocalTime.parse("18:00")) && in.end().equals(LocalTime.parse("19:00"))), isNull());
        var insert = db.calls("INSERT INTO public.study_assistant_actions").getFirst();
        assertEquals(List.of(A, ME), insert.args().subList(0, 2).stream().map(StudyAssistantTest::n).toList());
        assertEquals("CREATE_SESSION", insert.args().get(3));
        var payload = json.readValue((String) insert.args().get(4), StudyAssistant.Payload.class);
        assertEquals(WED, payload.date());
        assertEquals(LocalTime.parse("18:00"), payload.start());
        assertTrue(((String) insert.args().get(5)).contains("JAVA101"), "the card says what will happen");
        assertEquals(List.of("ACTION"), assistantKinds());
        assertFalse(changedAnything(), "nothing changes until the student confirms");
    }

    @Test void aClashIsReportedWithTheNextFreeTimeAndNothingIsProposed() {
        when(planner.preview(any(), any(), any())).thenReturn(new Check(false, List.of(),
                List.of(new StudyRules.Clash("LESSON", "Class: JAVA101", LocalTime.parse("18:00"), LocalTime.parse("19:00"))), List.of()));
        when(planner.day(any(), eq(WED))).thenReturn(new DayPlan(WED, true, LocalTime.parse("16:00"), LocalTime.parse("21:00"), 90,
                0, 0, 240, List.of(new Lesson(LocalTime.parse("18:00"), LocalTime.parse("19:00"), "LESSON", "Class: JAVA101")), List.of()));
        assistant.ask(student(ME), new Ask("add java tomorrow at 6pm for 1 hour"));
        assertFalse(db.ran("INSERT INTO public.study_assistant_actions"));
        assertEquals(List.of("CHOICE"), assistantKinds());
        var reply = db.calls("INSERT INTO public.study_assistant_messages").getLast();
        assertTrue(((String) reply.args().get(4)).contains("clashes with Class: JAVA101"), (String) reply.args().get(4));
        assertTrue(((String) reply.args().get(7)).contains("add JAVA101 on 2026-12-02 at 16:00 for 60 minutes"), "the free time as a button");
    }

    @Test void moreThanOneMatchAsksWhichOne() {
        when(planner.sessions(eq(A), eq(ME), any(), any())).thenReturn(List.of(session(50, DB, "DB101", WED, "17:00", 0),
                session(51, DB, "DB101", WED, "19:00", 0)));
        assistant.ask(student(ME), new Ask("Delete my DBMS session tomorrow"));
        assertFalse(db.ran("INSERT INTO public.study_assistant_actions"), "no guessing between two sessions");
        assertEquals(List.of("CHOICE"), assistantKinds());
        String choices = (String) db.calls("INSERT INTO public.study_assistant_messages").getLast().args().get(7);
        assertTrue(choices.contains("delete session 50") && choices.contains("delete session 51"), choices);
    }

    @Test void confirmingRunsTheCheckedActionOnce() {
        var payload = new StudyAssistant.Payload(JAVA, null, null, WED, LocalTime.parse("18:00"), LocalTime.parse("19:00"), null, null);
        card("CREATE_SESSION", payload, "PENDING", false);
        when(planner.create(any(), any(), eq("ASSISTANT"))).thenReturn(session(70, JAVA, "JAVA101", WED, "18:00", 0));
        assistant.confirm(student(ME), TOKEN.toString());
        verify(planner).create(any(), argThat(in -> in.subjectId() == JAVA && in.date().equals(WED) && Boolean.TRUE.equals(in.keepOutsideHours())),
                eq("ASSISTANT"));
        var done = db.calls("UPDATE public.study_assistant_actions").getFirst();
        assertTrue(done.sql().contains("'CONFIRMED'"));
        assertEquals(List.of("RESULT"), assistantKinds());
        assertTrue(db.calls(ACTIONS).getFirst().sql().contains("FOR UPDATE"), "locked while it runs");

        // Confirming again, or after expiry, does nothing.
        card("CREATE_SESSION", payload, "CONFIRMED", false);
        db.answerFirst(ACTIONS, args -> List.of(new StudyAssistant.Pending(2, "CREATE_SESSION", json.writeValueAsString(payload), "CONFIRMED", false)));
        assertCode(ApiError.STUDY_ACTION_USED, () -> assistant.confirm(student(ME), TOKEN.toString()));
        db.answerFirst(ACTIONS, args -> List.of(new StudyAssistant.Pending(2, "CREATE_SESSION", json.writeValueAsString(payload), "PENDING", true)));
        assertCode(ApiError.STUDY_ACTION_USED, () -> assistant.confirm(student(ME), TOKEN.toString()));
        verify(planner, times(1)).create(any(), any(), anyString());
    }

    @Test void anotherStudentsCardIsNotFound() {
        card("DELETE_SESSION", new StudyAssistant.Payload(JAVA, 50L, 0, null, null, null, null, null), "PENDING", false);
        assertCode(ApiError.STUDY_NOT_FOUND, () -> assistant.confirm(student(OTHER), TOKEN.toString()));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> assistant.cancel(student(OTHER), TOKEN.toString()));
        assertCode(ApiError.STUDY_NOT_FOUND, () -> assistant.confirm(student(ME), "not-a-token"));
        assertTrue(db.calls(ACTIONS).stream().allMatch(c -> n(c.args().get(0)) == A && n(c.args().get(1)) == OTHER));
        assertFalse(changedAnything());
    }

    @Test void ifThePlannerRefusesTheActionFailsAndSaysWhy() {
        card("MOVE_SESSION", new StudyAssistant.Payload(JAVA, 50L, 2, WED, LocalTime.parse("19:00"), LocalTime.parse("19:45"), null, null),
                "PENDING", false);
        when(planner.one(any(), eq(50L))).thenReturn(session(50, JAVA, "JAVA101", WED, "17:00", 3));
        when(planner.update(any(), eq(50L), any())).thenThrow(ApiError.STUDY_STALE.exception());
        assistant.confirm(student(ME), TOKEN.toString());
        var updates = db.calls("UPDATE public.study_assistant_actions");
        assertTrue(updates.stream().noneMatch(c -> c.sql().contains("'CONFIRMED'")));
        assertTrue(updates.stream().anyMatch(c -> c.sql().contains("'FAILED'")));
        assertEquals(List.of("ERROR"), assistantKinds(), "never claims success the database didn't confirm");
    }

    @Test void cancellingLeavesEverythingAsItWas() {
        card("DELETE_SESSION", new StudyAssistant.Payload(JAVA, 50L, 0, null, null, null, null, null), "PENDING", false);
        assistant.cancel(student(ME), TOKEN.toString());
        assertTrue(db.calls("UPDATE public.study_assistant_actions").getFirst().sql().contains("'CANCELLED'"));
        assertFalse(changedAnything());
    }

    @Test void theLocalModelOnlyFeedsTheSameRulesAndChecks() {
        when(local.command(any(), any(), any())).thenReturn(Optional.of("add JAVA101 on 2026-12-02 at 18:00 for 60 minutes"));
        assistant.ask(student(ME), new Ask("could u pls slot in some java revision tmrw evening around six, about an hr"));
        verify(planner).preview(any(), argThat(in -> in.subjectId() == JAVA && in.start().equals(LocalTime.parse("18:00"))), isNull());
        var reply = db.calls("INSERT INTO public.study_assistant_messages").getLast();
        assertEquals("ACTION", reply.args().get(3));
        assertEquals("LOCAL", reply.args().get(8), "the reply says it was understood with the local model");
        assertFalse(changedAnything());
    }

    @Test void unknownWithoutTheLocalModelGetsHelp() {
        assistant.ask(student(ME), new Ask("what's the weather like"));
        assertEquals(List.of("CHOICE"), assistantKinds());
        assertTrue(((String) db.calls("INSERT INTO public.study_assistant_messages").getLast().args().get(4)).startsWith("Sorry, I didn't understand"));
        assertFalse(db.ran("INSERT INTO public.study_assistant_actions"));
    }

    @Test void messagesAreLimited() {
        assertCode(ApiError.STUDY_INVALID, () -> assistant.ask(student(ME), new Ask(" ")));
        assertCode(ApiError.STUDY_INVALID, () -> assistant.ask(student(ME), new Ask("x".repeat(501))));
        db.answerFirst("SELECT count(*) FROM public.study_assistant_messages", args -> 30);
        assertCode(ApiError.STUDY_ASSISTANT_BUSY, () -> assistant.ask(student(ME), new Ask("show my week")));
        assertFalse(db.ran("INSERT INTO"));
        var faculty = new Account(4L, true, false, Set.of("FACULTY"), new CollegeScope(A, true));
        assertCode(ApiError.ACCESS_DENIED, () -> assistant.ask(faculty, new Ask("show my week")));
        assertCode(ApiError.ACCESS_DENIED, () -> assistant.confirm(faculty, TOKEN.toString()));
    }

    static void assertCode(ApiError expected, Runnable action) {
        var failure = assertThrows(ApiError.Failure.class, action::run);
        assertEquals(expected, failure.error());
    }
}
