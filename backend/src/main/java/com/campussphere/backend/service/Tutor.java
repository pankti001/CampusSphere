package com.campussphere.backend.service;

import java.time.OffsetDateTime;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.Enrollment;
import com.campussphere.backend.service.StudyPlanner.Subject;
import com.campussphere.backend.service.TutorModel.Turn;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The AI Personal Tutor: a student's own chats with the tutor and the notes they keep. Only the student sees them;
 * the student and college always come from the signed-in account. A question is saved first; the answer is written
 * by {@link TutorModel} (streamed by the controller) and saved when it ends, as complete, stopped or failed.
 */
@Service
@Transactional
public class Tutor {
    static final int RATE_PER_HOUR = 40, MAX_QUESTION = 2000;
    static final Set<String> MODES = Set.of("ASK", "EXPLAIN", "NOTES"), LEVELS = Set.of("SIMPLE", "DETAILED", "EXAM");
    static final String NEW_CHAT = "New chat";

    public record Conversation(long id, String title, Long subjectId, String subjectCode, String subject,
                               OffsetDateTime createdAt, OffsetDateTime updatedAt, String preview) {}
    public record Message(long id, String role, String mode, String level, String text, String status, OffsetDateTime createdAt) {}
    public record ConversationDetail(Conversation conversation, List<Message> messages) {}
    public record Note(long id, String title, Long subjectId, String subjectCode, String subject, String body,
                       Long sourceMessageId, OffsetDateTime createdAt, OffsetDateTime updatedAt, int version) {}
    public record SubjectChoice(long id, String code, String name) {}
    public record Status(boolean available, List<SubjectChoice> subjects) {}

    public record NewConversation(Long subjectId) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Rename(String title, Integer version) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Ask(String text, String mode, String level) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record SaveNote(Long messageId, String title) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }

    /** Everything needed to write one answer: who asked, in which chat, and what to send to the model. */
    public record Job(long college, long student, long conversationId, long questionId, String mode, String level,
                      List<Turn> turns, int maxTokens) {}

    private final StudyPlanner planner;
    private final StudyGoals goals;
    private final TutorModel model;

    public Tutor(StudyPlanner planner, StudyGoals goals, TutorModel model) {
        this.planner = planner;
        this.goals = goals;
        this.model = model;
    }

    private JdbcTemplate db() { return planner.db(); }

    private static String text(String value, int max, boolean required) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > max || (required && clean.isEmpty())) throw ApiError.TUTOR_INVALID.exception();
        return clean;
    }

    private List<Subject> subjects(long college, long student) {
        Enrollment e = planner.enrollment(college, student);
        return e == null ? List.of() : planner.subjects(college, e);
    }

    /** Whether the tutor can answer now, and the subjects a chat can be about. */
    @Transactional(readOnly = true)
    public Status status(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        return new Status(model.available(), subjects(college, actor.id()).stream()
                .map(s -> new SubjectChoice(s.id(), s.code(), s.name())).toList());
    }

    // ---- Conversations ----

    private static final String CONVERSATION_SELECT = """
            SELECT c.id, c.title, c.subject_id, sub.code, sub.name, c.created_at, c.updated_at,
                   (SELECT left(m.text, 140) FROM public.tutor_messages m WHERE m.college_id = c.college_id
                        AND m.conversation_id = c.id ORDER BY m.id DESC LIMIT 1)
            FROM public.tutor_conversations c
            LEFT JOIN public.academic_subjects sub ON sub.college_id = c.college_id AND sub.id = c.subject_id
            WHERE c.college_id = ? AND c.student_id = ?""";

    private static Conversation conversation(java.sql.ResultSet r) throws java.sql.SQLException {
        return new Conversation(r.getLong(1), r.getString(2), (Long) r.getObject(3, Long.class), r.getString(4), r.getString(5),
                r.getObject(6, OffsetDateTime.class), r.getObject(7, OffsetDateTime.class), r.getString(8));
    }

    @Transactional(readOnly = true)
    public List<Conversation> conversations(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        return db().query(CONVERSATION_SELECT + " ORDER BY c.updated_at DESC, c.id DESC LIMIT 100", (r, i) -> conversation(r),
                college, actor.id());
    }

    private Conversation find(long college, long student, long id, boolean lock) {
        return db().query(CONVERSATION_SELECT + " AND c.id = ?" + (lock ? " FOR UPDATE OF c" : ""), (r, i) -> conversation(r),
                college, student, id).stream().findFirst().orElseThrow(ApiError.TUTOR_NOT_FOUND::exception);
    }

    private List<Message> messages(long college, long conversationId) {
        return db().query("""
                SELECT id, role, mode, level, text, status, created_at FROM public.tutor_messages
                WHERE college_id = ? AND conversation_id = ? ORDER BY id
                """, (r, i) -> new Message(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getString(5),
                r.getString(6), r.getObject(7, OffsetDateTime.class)), college, conversationId);
    }

    @Transactional(readOnly = true)
    public ConversationDetail conversation(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Conversation c = find(college, actor.id(), id, false);
        return new ConversationDetail(c, messages(college, c.id()));
    }

    /** A new, empty chat: general, or about one of the student's own subjects. */
    public ConversationDetail create(Account actor, NewConversation in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Long subjectId = in == null ? null : in.subjectId();
        Enrollment e = null;
        if (subjectId != null) {
            e = planner.enrollment(college, actor.id());
            if (e == null || planner.subjects(college, e).stream().noneMatch(s -> s.id() == subjectId))
                throw ApiError.TUTOR_INVALID.exception();
        }
        long count = db().queryForObject("SELECT count(*) FROM public.tutor_conversations WHERE college_id = ? AND student_id = ?",
                Long.class, college, actor.id());
        if (count >= 300) throw ApiError.TUTOR_INVALID.exception();
        long id = db().queryForObject("""
                INSERT INTO public.tutor_conversations (college_id, student_id, program_id, semester_id, subject_id, title)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, college, actor.id(), e == null ? null : e.programId(), e == null ? null : e.semesterId(),
                subjectId, NEW_CHAT);
        return conversation(actor, id);
    }

    public Conversation rename(Account actor, long id, Rename in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        String title = text(in == null ? null : in.title(), 120, true);
        find(college, actor.id(), id, true);
        db().update("UPDATE public.tutor_conversations SET title = ?, updated_at = statement_timestamp() "
                + "WHERE college_id = ? AND student_id = ? AND id = ?", title, college, actor.id(), id);
        return find(college, actor.id(), id, false);
    }

    public void delete(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        find(college, actor.id(), id, true);
        db().update("DELETE FROM public.tutor_conversations WHERE college_id = ? AND student_id = ? AND id = ?",
                college, actor.id(), id);
    }

    // ---- Asking ----

    private TutorPrompts.Context context(Account actor, long college, Conversation c) {
        Enrollment e = planner.enrollment(college, actor.id());
        String program = e == null ? null : e.program(), semester = e == null ? null : e.semester();
        if (c.subjectId() == null || e == null) return new TutorPrompts.Context(program, semester, null, null, null, List.of());
        var topics = goals.subject(actor, c.subjectId());
        var units = topics.topics().stream().filter(t -> "SYLLABUS".equals(t.source()))
                .map(t -> t.title() + (t.details() == null || t.details().isBlank() ? "" : " (" + clip(t.details(), 160) + ")")).toList();
        return new TutorPrompts.Context(program, semester, c.subjectCode(), c.subject(), topics.syllabus(), units);
    }

    private static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max - 3) + "..."; }

    private void checkRate(long college, long student) {
        int recent = db().queryForObject("""
                SELECT count(*) FROM public.tutor_messages m JOIN public.tutor_conversations c
                    ON c.college_id = m.college_id AND c.id = m.conversation_id
                WHERE c.college_id = ? AND c.student_id = ? AND m.role = 'TUTOR' AND m.created_at > statement_timestamp() - interval '1 hour'
                """, Integer.class, college, student);
        if (recent >= RATE_PER_HOUR) throw ApiError.TUTOR_BUSY.exception();
    }

    private List<TutorPrompts.Past> history(long college, long conversationId, long beforeId) {
        return messages(college, conversationId).stream().filter(m -> m.id() < beforeId && !m.status().equals("FAILED"))
                .map(m -> new TutorPrompts.Past(m.role(), m.text())).toList();
    }

    /** Saves the student's question and returns the job for writing the answer. */
    public Job ask(Account actor, long conversationId, Ask in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null) throw ApiError.TUTOR_INVALID.exception();
        String question = text(in.text(), MAX_QUESTION, true);
        String mode = in.mode() == null ? "ASK" : in.mode(), level = in.level() == null ? "DETAILED" : in.level();
        if (!MODES.contains(mode) || !LEVELS.contains(level)) throw ApiError.TUTOR_INVALID.exception();
        Conversation c = find(college, actor.id(), conversationId, true);
        checkRate(college, actor.id());
        long questionId = db().queryForObject("""
                INSERT INTO public.tutor_messages (college_id, conversation_id, role, mode, level, text)
                VALUES (?, ?, 'STUDENT', ?, ?, ?) RETURNING id
                """, Long.class, college, c.id(), mode, level, question);
        db().update("""
                UPDATE public.tutor_conversations SET updated_at = statement_timestamp(),
                    title = CASE WHEN title = ? THEN ? ELSE title END
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, NEW_CHAT, TutorPrompts.title(mode, question), college, actor.id(), c.id());
        var turns = TutorPrompts.build(context(actor, college, c), mode, level, history(college, c.id(), questionId), question);
        return new Job(college, actor.id(), c.id(), questionId, mode, level, turns, TutorPrompts.maxTokens(mode));
    }

    /** Writes the last answer again: the chat must end with a tutor answer to a question. */
    public Job regenerate(Account actor, long conversationId) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Conversation c = find(college, actor.id(), conversationId, true);
        var all = messages(college, c.id());
        if (all.size() < 2 || !all.getLast().role().equals("TUTOR") || !all.get(all.size() - 2).role().equals("STUDENT"))
            throw ApiError.TUTOR_INVALID.exception();
        checkRate(college, actor.id());
        Message question = all.get(all.size() - 2);
        db().update("DELETE FROM public.tutor_messages WHERE college_id = ? AND conversation_id = ? AND id = ?",
                college, c.id(), all.getLast().id());
        var turns = TutorPrompts.build(context(actor, college, c), question.mode(), question.level(),
                history(college, c.id(), question.id()), question.text());
        return new Job(college, actor.id(), c.id(), question.id(), question.mode(), question.level(), turns,
                TutorPrompts.maxTokens(question.mode()));
    }

    /** Saves the answer as it ended: COMPLETE, STOPPED (by the student) or FAILED (the model wasn't available). */
    public Message finish(Job job, String answer, String status) {
        String clean = answer == null ? "" : answer.length() > 20_000 ? answer.substring(0, 20_000) : answer;
        long id = db().queryForObject("""
                INSERT INTO public.tutor_messages (college_id, conversation_id, role, mode, level, text, status)
                SELECT ?, c.id, 'TUTOR', ?, ?, ?, ? FROM public.tutor_conversations c
                WHERE c.college_id = ? AND c.student_id = ? AND c.id = ? RETURNING id
                """, Long.class, job.college(), job.mode(), job.level(), clean, status, job.college(), job.student(), job.conversationId());
        db().update("UPDATE public.tutor_conversations SET updated_at = statement_timestamp() WHERE college_id = ? AND id = ?",
                job.college(), job.conversationId());
        return messages(job.college(), job.conversationId()).stream().filter(m -> m.id() == id).findFirst()
                .orElseThrow(ApiError.TUTOR_NOT_FOUND::exception);
    }

    // ---- Notes ----

    private static final String NOTE_SELECT = """
            SELECT n.id, n.title, n.subject_id, sub.code, sub.name, n.body, n.source_message_id, n.created_at, n.updated_at, n.version
            FROM public.tutor_notes n
            LEFT JOIN public.academic_subjects sub ON sub.college_id = n.college_id AND sub.id = n.subject_id
            WHERE n.college_id = ? AND n.student_id = ?""";

    private static Note note(java.sql.ResultSet r) throws java.sql.SQLException {
        return new Note(r.getLong(1), r.getString(2), (Long) r.getObject(3, Long.class), r.getString(4), r.getString(5),
                r.getString(6), (Long) r.getObject(7, Long.class), r.getObject(8, OffsetDateTime.class),
                r.getObject(9, OffsetDateTime.class), r.getInt(10));
    }

    @Transactional(readOnly = true)
    public List<Note> notes(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        return db().query(NOTE_SELECT + " ORDER BY n.updated_at DESC, n.id DESC LIMIT 200", (r, i) -> note(r), college, actor.id());
    }

    private Note findNote(long college, long student, long id, boolean lock) {
        return db().query(NOTE_SELECT + " AND n.id = ?" + (lock ? " FOR UPDATE OF n" : ""), (r, i) -> note(r), college, student, id)
                .stream().findFirst().orElseThrow(ApiError.TUTOR_NOT_FOUND::exception);
    }

    @Transactional(readOnly = true)
    public Note note(Account actor, long id) {
        return findNote(actor.requireCollege(CollegeRole.STUDENT, null), actor.id(), id, false);
    }

    record Source(long id, String text, String status, String role, Long programId, Long semesterId, Long subjectId,
                          String question) {}

    /** Keeps a complete tutor answer from the student's own chat as a note (titled from the question unless given). */
    public Note saveNote(Account actor, SaveNote in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null || in.messageId() == null) throw ApiError.TUTOR_INVALID.exception();
        String title = text(in.title(), 160, false);
        Source s = db().query("""
                SELECT m.id, m.text, m.status, m.role, c.program_id, c.semester_id, c.subject_id,
                       (SELECT q.text FROM public.tutor_messages q WHERE q.college_id = m.college_id AND q.conversation_id = m.conversation_id
                            AND q.id < m.id AND q.role = 'STUDENT' ORDER BY q.id DESC LIMIT 1)
                FROM public.tutor_messages m JOIN public.tutor_conversations c ON c.college_id = m.college_id AND c.id = m.conversation_id
                WHERE c.college_id = ? AND c.student_id = ? AND m.id = ?
                """, (r, i) -> new Source(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                (Long) r.getObject(5, Long.class), (Long) r.getObject(6, Long.class), (Long) r.getObject(7, Long.class), r.getString(8)),
                college, actor.id(), in.messageId()).stream().findFirst().orElseThrow(ApiError.TUTOR_NOT_FOUND::exception);
        if (!s.role().equals("TUTOR") || s.text().isBlank() || s.status().equals("FAILED")) throw ApiError.TUTOR_INVALID.exception();
        if (title.isEmpty()) title = clip((s.question() == null ? "Tutor notes" : s.question()).replaceAll("\\s+", " ").strip(), 160);
        long count = db().queryForObject("SELECT count(*) FROM public.tutor_notes WHERE college_id = ? AND student_id = ?",
                Long.class, college, actor.id());
        if (count >= 500) throw ApiError.TUTOR_INVALID.exception();
        long id = db().queryForObject("""
                INSERT INTO public.tutor_notes (college_id, student_id, program_id, semester_id, subject_id, title, body, source_message_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, college, actor.id(), s.programId(), s.semesterId(), s.subjectId(), title, s.text(), s.id());
        return findNote(college, actor.id(), id, false);
    }

    public Note renameNote(Account actor, long id, Rename in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        String title = text(in == null ? null : in.title(), 160, true);
        Note current = findNote(college, actor.id(), id, true);
        if (in.version() == null || in.version() != current.version()) throw ApiError.TUTOR_STALE.exception();
        db().update("UPDATE public.tutor_notes SET title = ?, version = version + 1, updated_at = statement_timestamp() "
                + "WHERE college_id = ? AND student_id = ? AND id = ?", title, college, actor.id(), id);
        return findNote(college, actor.id(), id, false);
    }

    public void deleteNote(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        findNote(college, actor.id(), id, true);
        db().update("DELETE FROM public.tutor_notes WHERE college_id = ? AND student_id = ? AND id = ?", college, actor.id(), id);
    }
}
