package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.*;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The student's subjects, topics, goals and exam dates (study planner, phase 2).
 *
 * Official topics are only ever the units of the published syllabus the student may already see; anything the student
 * adds is labelled as theirs. Exam dates are always the student's own: CampusSphere has no official exam timetable, so
 * every exam is shown as "your date, not official". The student and college always come from the signed-in account.
 */
@Service
@Transactional
public class StudyGoals {
    public static final String EXAM_LABEL = "Your date, not official";

    public record Topic(Long id, String key, String title, String source, Long syllabusVersionId, Integer unitNumber,
                        String details, boolean done, OffsetDateTime completedAt, int version) {}
    public record SubjectTopics(Subject subject, String syllabus, List<Topic> topics, int done, int total) {}
    public record TopicInput(Long subjectId, String title, Integer version) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Done(Boolean done) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Goal(long id, Long subjectId, String subjectCode, String subject, String title, String details,
                       LocalDate targetDate, Integer targetMinutes, String status, OffsetDateTime completedAt,
                       boolean overdue, int version) {}
    public record GoalInput(Long subjectId, String title, String details, LocalDate targetDate, Integer targetMinutes,
                            Integer version) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    /** Study time is the student's own sessions of that subject from the day the exam was added until the exam. */
    public record Exam(long id, long subjectId, String subjectCode, String subject, String title, LocalDate date,
                       long daysLeft, Integer targetMinutes, String notes, String source, String label, int topicsDone,
                       int topicsTotal, int plannedMinutes, int completedMinutes, int version) {}
    public record ExamInput(Long subjectId, String title, LocalDate date, Integer targetMinutes, String notes, Integer version) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }

    private final StudyPlanner planner;
    private final AcademicResources resources;

    public StudyGoals(StudyPlanner planner, AcademicResources resources) {
        this.planner = planner;
        this.resources = resources;
    }

    private org.springframework.jdbc.core.JdbcTemplate db() { return planner.db(); }

    private static String text(String value, int max, boolean required) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > max || (required && clean.isEmpty())) throw ApiError.STUDY_INVALID.exception();
        return clean;
    }

    /** One of the student's own subjects, or STUDY_INVALID. */
    private Subject ownSubject(long college, Enrollment e, Long subjectId) {
        if (subjectId == null) throw ApiError.STUDY_INVALID.exception();
        return planner.subjects(college, e).stream().filter(s -> s.id() == subjectId).findFirst()
                .orElseThrow(ApiError.STUDY_INVALID::exception);
    }

    // ---- Topics ----

    /** The published syllabus of the subject the student may see (current version first), with its units. */
    private Optional<AcademicResources.Entry> syllabus(Account actor, long subjectId) {
        var list = resources.list(actor, CollegeRole.STUDENT, AcademicResources.Kind.SYLLABUS,
                new AcademicResources.Filter(subjectId, null, null, null, null, null, null, 0));
        return list.stream().filter(AcademicResources.Entry::current).findFirst().or(() -> list.stream().findFirst())
                .map(e -> resources.detail(actor, CollegeRole.STUDENT, AcademicResources.Kind.SYLLABUS, e.id()));
    }

    record Row(long id, long subjectId, String title, String source, Long versionId, Integer unit,
                       OffsetDateTime completedAt, int version) {}

    private List<Row> topicRows(long college, long student) {
        return db().query("""
                SELECT id, subject_id, title, source, syllabus_version_id, unit_number, completed_at, version
                FROM public.study_topics WHERE college_id = ? AND student_id = ? ORDER BY subject_id, id
                """, (r, i) -> new Row(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
                (Long) r.getObject(5, Long.class), r.getObject(6) == null ? null : r.getInt(6),
                r.getObject(7, OffsetDateTime.class), r.getInt(8)), college, student);
    }

    private SubjectTopics topicsOf(Account actor, Subject s, List<Row> rows) {
        var topics = new ArrayList<Topic>();
        var syllabus = syllabus(actor, s.id());
        String label = null;
        if (syllabus.isPresent()) {
            var entry = syllabus.get();
            label = entry.title() + (entry.versionLabel() == null ? "" : " (" + entry.versionLabel() + ")");
            for (var unit : entry.units()) {
                var row = rows.stream().filter(r -> "SYLLABUS".equals(r.source()) && Objects.equals(r.versionId(), entry.id())
                        && Objects.equals(r.unit(), unit.number())).findFirst();
                topics.add(new Topic(row.map(Row::id).orElse(null), "S" + entry.id() + "-" + unit.number(),
                        "Unit " + unit.number() + ": " + unit.title(), "SYLLABUS", entry.id(), unit.number(), unit.topics(),
                        row.map(r -> r.completedAt() != null).orElse(false), row.map(Row::completedAt).orElse(null),
                        row.map(Row::version).orElse(0)));
            }
        }
        rows.stream().filter(r -> r.subjectId() == s.id() && "STUDENT".equals(r.source())).forEach(r -> topics.add(
                new Topic(r.id(), "T" + r.id(), r.title(), "STUDENT", null, null, "", r.completedAt() != null,
                        r.completedAt(), r.version())));
        int done = (int) topics.stream().filter(Topic::done).count();
        return new SubjectTopics(s, label, topics, done, topics.size());
    }

    /** Every subject of the student's class with its topics (official syllabus units and the student's own). */
    @Transactional(readOnly = true)
    public List<SubjectTopics> subjects(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Enrollment e = planner.enrollment(college, actor.id());
        if (e == null) return List.of();
        var rows = topicRows(college, actor.id());
        return planner.subjects(college, e).stream().map(s -> topicsOf(actor, s, rows)).toList();
    }

    @Transactional(readOnly = true)
    public SubjectTopics subject(Account actor, long subjectId) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Enrollment e = planner.readyEnrollment(college, actor.id());
        Subject s = planner.subjects(college, e).stream().filter(x -> x.id() == subjectId).findFirst()
                .orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
        return topicsOf(actor, s, topicRows(college, actor.id()));
    }

    /** Open topics of one subject in order (for plans): syllabus units first, then the student's own. */
    List<String> openTopics(Account actor, Subject s, List<Row> rows) {
        return topicsOf(actor, s, rows).topics().stream().filter(t -> !t.done()).map(Topic::title).toList();
    }

    Map<Long, List<String>> openTopics(Account actor, long college, List<Subject> subjects) {
        var rows = topicRows(college, actor.id());
        var out = new HashMap<Long, List<String>>();
        subjects.forEach(s -> out.put(s.id(), openTopics(actor, s, rows)));
        return out;
    }

    public SubjectTopics addTopic(Account actor, TopicInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null || in.version() != null) throw ApiError.STUDY_INVALID.exception();
        String title = text(in.title(), 160, true);
        planner.readyPreferences(college, actor.id(), true);
        Enrollment e = planner.readyEnrollment(college, actor.id());
        Subject s = ownSubject(college, e, in.subjectId());
        int existing = db().queryForObject("SELECT count(*) FROM public.study_topics WHERE college_id = ? AND student_id = ? "
                + "AND subject_id = ? AND source = 'STUDENT'", Integer.class, college, actor.id(), s.id());
        if (existing >= 100) throw ApiError.STUDY_INVALID.exception();
        db().update("""
                INSERT INTO public.study_topics (college_id, student_id, program_id, semester_id, subject_id, title, source)
                VALUES (?, ?, ?, ?, ?, ?, 'STUDENT')
                """, college, actor.id(), e.programId(), e.semesterId(), s.id(), title);
        return subject(actor, s.id());
    }

    private Row ownTopic(long college, long student, long id) {
        return db().query("""
                SELECT id, subject_id, title, source, syllabus_version_id, unit_number, completed_at, version
                FROM public.study_topics WHERE college_id = ? AND student_id = ? AND id = ? FOR UPDATE
                """, (r, i) -> new Row(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4),
                (Long) r.getObject(5, Long.class), r.getObject(6) == null ? null : r.getInt(6),
                r.getObject(7, OffsetDateTime.class), r.getInt(8)), college, student, id)
                .stream().findFirst().orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
    }

    /** Renames one of the student's own topics (syllabus units keep the college's wording). */
    public SubjectTopics renameTopic(Account actor, long id, TopicInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null) throw ApiError.STUDY_INVALID.exception();
        String title = text(in.title(), 160, true);
        Row row = ownTopic(college, actor.id(), id);
        if (!"STUDENT".equals(row.source())) throw ApiError.STUDY_STATE_CONFLICT.exception();
        if (in.version() == null || in.version() != row.version()) throw ApiError.STUDY_STALE.exception();
        db().update("UPDATE public.study_topics SET title = ?, version = version + 1, updated_at = statement_timestamp() "
                + "WHERE college_id = ? AND student_id = ? AND id = ?", title, college, actor.id(), id);
        return subject(actor, row.subjectId());
    }

    /** Removes one of the student's own topics, or clears the progress of a syllabus unit. */
    public SubjectTopics deleteTopic(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Row row = ownTopic(college, actor.id(), id);
        db().update("DELETE FROM public.study_topics WHERE college_id = ? AND student_id = ? AND id = ?", college, actor.id(), id);
        return subject(actor, row.subjectId());
    }

    public SubjectTopics markTopic(Account actor, long id, Done in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null || in.done() == null) throw ApiError.STUDY_INVALID.exception();
        Row row = ownTopic(college, actor.id(), id);
        db().update("""
                UPDATE public.study_topics SET completed_at = CASE WHEN ? THEN coalesce(completed_at, statement_timestamp()) END,
                    version = version + 1, updated_at = statement_timestamp() WHERE college_id = ? AND student_id = ? AND id = ?
                """, in.done(), college, actor.id(), id);
        return subject(actor, row.subjectId());
    }

    /** Marks a unit of the published syllabus done or not; only a syllabus the student may see, of their own subject. */
    public SubjectTopics markUnit(Account actor, long versionId, int unitNumber, Done in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null || in.done() == null) throw ApiError.STUDY_INVALID.exception();
        planner.readyPreferences(college, actor.id(), true);
        Enrollment e = planner.readyEnrollment(college, actor.id());
        AcademicResources.Entry entry;
        try {
            entry = resources.detail(actor, CollegeRole.STUDENT, AcademicResources.Kind.SYLLABUS, versionId);
        } catch (ApiError.Failure notVisible) {
            throw ApiError.STUDY_NOT_FOUND.exception();
        }
        Subject s = planner.subjects(college, e).stream().filter(x -> x.id() == entry.subjectId()).findFirst()
                .orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
        var unit = entry.units().stream().filter(u -> Objects.equals(u.number(), unitNumber)).findFirst()
                .orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
        db().update("""
                INSERT INTO public.study_topics (college_id, student_id, program_id, semester_id, subject_id, title, source,
                    syllabus_version_id, unit_number, completed_at)
                VALUES (?, ?, ?, ?, ?, ?, 'SYLLABUS', ?, ?, CASE WHEN ? THEN statement_timestamp() END)
                ON CONFLICT (college_id, student_id, syllabus_version_id, unit_number) WHERE source = 'SYLLABUS'
                DO UPDATE SET completed_at = CASE WHEN ? THEN coalesce(study_topics.completed_at, statement_timestamp()) END,
                    version = study_topics.version + 1, updated_at = statement_timestamp()
                """, college, actor.id(), e.programId(), e.semesterId(), s.id(),
                text("Unit " + unit.number() + ": " + unit.title(), 160, true), versionId, unitNumber, in.done(), in.done());
        return subject(actor, s.id());
    }

    // ---- Goals ----

    private static final String GOAL_SELECT = """
            SELECT g.id, g.subject_id, sub.code, sub.name, g.title, g.details, g.target_date, g.target_minutes, g.status,
                   g.completed_at, g.version
            FROM public.study_goals g
            LEFT JOIN public.academic_subjects sub ON sub.college_id = g.college_id AND sub.id = g.subject_id
            WHERE g.college_id = ? AND g.student_id = ?""";

    private Goal goal(java.sql.ResultSet r, LocalDate today) throws java.sql.SQLException {
        LocalDate target = r.getObject(7, LocalDate.class);
        String status = r.getString(9);
        return new Goal(r.getLong(1), (Long) r.getObject(2, Long.class), r.getString(3), r.getString(4), r.getString(5),
                r.getString(6), target, r.getObject(8) == null ? null : r.getInt(8), status,
                r.getObject(10, OffsetDateTime.class), "OPEN".equals(status) && target != null && target.isBefore(today),
                r.getInt(11));
    }

    /** Open goals first (soonest target first), then done ones. */
    @Transactional(readOnly = true)
    public List<Goal> goals(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        LocalDate today = planner.now().toLocalDate();
        return db().query(GOAL_SELECT + " ORDER BY g.status DESC, g.target_date NULLS LAST, g.id",
                (r, i) -> goal(r, today), college, actor.id());
    }

    private Goal findGoal(long college, long student, long id, boolean lock) {
        LocalDate today = planner.now().toLocalDate();
        return db().query(GOAL_SELECT + " AND g.id = ?" + (lock ? " FOR UPDATE OF g" : ""), (r, i) -> goal(r, today),
                college, student, id).stream().findFirst().orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
    }

    private record GoalFields(Subject subject, String title, String details, LocalDate targetDate, Integer targetMinutes) {}

    private GoalFields goalFields(long college, Enrollment e, GoalInput in, LocalDate current) {
        if (in == null) throw ApiError.STUDY_INVALID.exception();
        String title = text(in.title(), 160, true), details = text(in.details(), 500, false);
        Subject s = in.subjectId() == null ? null : ownSubject(college, e, in.subjectId());
        LocalDate today = planner.now().toLocalDate();
        if (in.targetDate() != null && !in.targetDate().equals(current)
                && (in.targetDate().isBefore(today) || in.targetDate().isAfter(today.plusDays(366))))
            throw ApiError.STUDY_INVALID.exception();
        if (in.targetMinutes() != null && (in.targetMinutes() < 15 || in.targetMinutes() > 6000))
            throw ApiError.STUDY_INVALID.exception();
        return new GoalFields(s, title, details, in.targetDate(), in.targetMinutes());
    }

    public Goal createGoal(Account actor, GoalInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in != null && in.version() != null) throw ApiError.STUDY_INVALID.exception();
        planner.readyPreferences(college, actor.id(), true);
        Enrollment e = planner.readyEnrollment(college, actor.id());
        GoalFields f = goalFields(college, e, in, null);
        long open = db().queryForObject("SELECT count(*) FROM public.study_goals WHERE college_id = ? AND student_id = ? "
                + "AND status = 'OPEN'", Long.class, college, actor.id());
        if (open >= 50) throw ApiError.STUDY_INVALID.exception();
        long id = db().queryForObject("""
                INSERT INTO public.study_goals (college_id, student_id, program_id, semester_id, subject_id, title, details,
                    target_date, target_minutes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, college, actor.id(), f.subject() == null ? null : e.programId(),
                f.subject() == null ? null : e.semesterId(), f.subject() == null ? null : f.subject().id(), f.title(),
                f.details(), f.targetDate(), f.targetMinutes());
        return findGoal(college, actor.id(), id, false);
    }

    public Goal updateGoal(Account actor, long id, GoalInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Goal current = findGoal(college, actor.id(), id, true);
        if (in == null || in.version() == null || in.version() != current.version()) throw ApiError.STUDY_STALE.exception();
        Enrollment e = planner.readyEnrollment(college, actor.id());
        GoalFields f = goalFields(college, e, in, current.targetDate());
        db().update("""
                UPDATE public.study_goals SET program_id = ?, semester_id = ?, subject_id = ?, title = ?, details = ?,
                    target_date = ?, target_minutes = ?, version = version + 1, updated_at = statement_timestamp()
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, f.subject() == null ? null : e.programId(), f.subject() == null ? null : e.semesterId(),
                f.subject() == null ? null : f.subject().id(), f.title(), f.details(), f.targetDate(), f.targetMinutes(),
                college, actor.id(), id);
        return findGoal(college, actor.id(), id, false);
    }

    public Goal markGoal(Account actor, long id, Done in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null || in.done() == null) throw ApiError.STUDY_INVALID.exception();
        findGoal(college, actor.id(), id, true);
        db().update("""
                UPDATE public.study_goals SET status = CASE WHEN ? THEN 'DONE' ELSE 'OPEN' END,
                    completed_at = CASE WHEN ? THEN coalesce(completed_at, statement_timestamp()) END,
                    version = version + 1, updated_at = statement_timestamp() WHERE college_id = ? AND student_id = ? AND id = ?
                """, in.done(), in.done(), college, actor.id(), id);
        return findGoal(college, actor.id(), id, false);
    }

    public void deleteGoal(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        findGoal(college, actor.id(), id, true);
        db().update("DELETE FROM public.study_goals WHERE college_id = ? AND student_id = ? AND id = ?", college, actor.id(), id);
    }

    // ---- Exams (the student's own dates) ----

    private static final String EXAM_SELECT = """
            SELECT x.id, x.subject_id, sub.code, sub.name, x.title, x.exam_date, x.target_minutes, x.notes, x.version,
                   (x.created_at AT TIME ZONE ?)::date
            FROM public.study_exams x
            JOIN public.academic_subjects sub ON sub.college_id = x.college_id AND sub.id = x.subject_id
            WHERE x.college_id = ? AND x.student_id = ?""";

    record ExamRow(long id, long subjectId, String code, String subject, String title, LocalDate date,
                           Integer targetMinutes, String notes, int version, LocalDate addedOn) {}

    private List<ExamRow> examRows(long college, long student, String extra, Object... args) {
        var all = new ArrayList<Object>(List.of(planner.zone().getId(), college, student));
        all.addAll(Arrays.asList(args));
        return db().query(EXAM_SELECT + extra, (r, i) -> new ExamRow(r.getLong(1), r.getLong(2), r.getString(3),
                r.getString(4), r.getString(5), r.getObject(6, LocalDate.class), r.getObject(7) == null ? null : r.getInt(7),
                r.getString(8), r.getInt(9), r.getObject(10, LocalDate.class)), all.toArray());
    }

    private Exam exam(Account actor, long college, ExamRow x, List<SubjectTopics> topics) {
        LocalDate today = planner.now().toLocalDate();
        var t = topics.stream().filter(s -> s.subject().id() == x.subjectId()).findFirst();
        LocalDate from = x.addedOn().isBefore(today) ? x.addedOn() : today;
        var sessions = planner.sessions(college, actor.id(), from, x.date()).stream()
                .filter(s -> s.subjectId() == x.subjectId())
                .map(s -> new StudyRules.SessionTime(s.status(), s.minutes(), s.actualMinutes())).toList();
        return new Exam(x.id(), x.subjectId(), x.code(), x.subject(), x.title(), x.date(),
                Duration.between(today.atStartOfDay(), x.date().atStartOfDay()).toDays(), x.targetMinutes(), x.notes(),
                "STUDENT", EXAM_LABEL, t.map(SubjectTopics::done).orElse(0), t.map(SubjectTopics::total).orElse(0),
                StudyRules.plannedMinutes(sessions), StudyRules.completedMinutes(sessions), x.version());
    }

    /** Upcoming exams first (soonest first), then past ones (latest first). */
    @Transactional(readOnly = true)
    public List<Exam> exams(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        LocalDate today = planner.now().toLocalDate();
        var rows = examRows(college, actor.id(), " ORDER BY x.exam_date < ?, CASE WHEN x.exam_date >= ? THEN x.exam_date END, "
                + "x.exam_date DESC, x.id", today, today);
        if (rows.isEmpty()) return List.of();
        var topics = subjects(actor);
        return rows.stream().map(x -> exam(actor, college, x, topics)).toList();
    }

    Exam exam(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        var x = examRows(college, actor.id(), " AND x.id = ?", id).stream().findFirst()
                .orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
        return exam(actor, college, x, subjects(actor));
    }

    private void lockExam(long college, long student, long id) {
        if (db().query("SELECT id FROM public.study_exams WHERE college_id = ? AND student_id = ? AND id = ? FOR UPDATE",
                (r, i) -> r.getLong(1), college, student, id).isEmpty()) throw ApiError.STUDY_NOT_FOUND.exception();
    }

    private record ExamFields(Subject subject, String title, LocalDate date, Integer targetMinutes, String notes) {}

    private ExamFields examFields(long college, Enrollment e, ExamInput in) {
        if (in == null || in.date() == null) throw ApiError.STUDY_INVALID.exception();
        Subject s = ownSubject(college, e, in.subjectId());
        String title = text(in.title(), 120, true), notes = text(in.notes(), 500, false);
        LocalDate today = planner.now().toLocalDate();
        if (in.date().isBefore(today) || in.date().isAfter(today.plusDays(366))) throw ApiError.STUDY_INVALID.exception();
        if (in.targetMinutes() != null && (in.targetMinutes() < 15 || in.targetMinutes() > 6000))
            throw ApiError.STUDY_INVALID.exception();
        return new ExamFields(s, title, in.date(), in.targetMinutes(), notes);
    }

    public Exam createExam(Account actor, ExamInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in != null && in.version() != null) throw ApiError.STUDY_INVALID.exception();
        planner.readyPreferences(college, actor.id(), true);
        Enrollment e = planner.readyEnrollment(college, actor.id());
        ExamFields f = examFields(college, e, in);
        long count = db().queryForObject("SELECT count(*) FROM public.study_exams WHERE college_id = ? AND student_id = ?",
                Long.class, college, actor.id());
        if (count >= 60) throw ApiError.STUDY_INVALID.exception();
        long id = db().queryForObject("""
                INSERT INTO public.study_exams (college_id, student_id, program_id, semester_id, subject_id, title, exam_date,
                    target_minutes, notes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, college, actor.id(), e.programId(), e.semesterId(), f.subject().id(), f.title(), f.date(),
                f.targetMinutes(), f.notes());
        return exam(actor, id);
    }

    public Exam updateExam(Account actor, long id, ExamInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        lockExam(college, actor.id(), id);
        var current = examRows(college, actor.id(), " AND x.id = ?", id).getFirst();
        if (in == null || in.version() == null || in.version() != current.version()) throw ApiError.STUDY_STALE.exception();
        Enrollment e = planner.readyEnrollment(college, actor.id());
        ExamFields f = examFields(college, e, in);
        db().update("""
                UPDATE public.study_exams SET program_id = ?, semester_id = ?, subject_id = ?, title = ?, exam_date = ?,
                    target_minutes = ?, notes = ?, version = version + 1, updated_at = statement_timestamp()
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, e.programId(), e.semesterId(), f.subject().id(), f.title(), f.date(), f.targetMinutes(), f.notes(),
                college, actor.id(), id);
        return exam(actor, id);
    }

    /**
     * Deletes the exam date and the revision suggestions made for it (a revision plan always belongs to an exam).
     * Sessions already made from an accepted revision plan stay: they are the student's own sessions.
     */
    public void deleteExam(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        lockExam(college, actor.id(), id);
        db().update("DELETE FROM public.study_plan_proposals WHERE college_id = ? AND student_id = ? AND exam_id = ?",
                college, actor.id(), id);
        db().update("DELETE FROM public.study_exams WHERE college_id = ? AND student_id = ? AND id = ?", college, actor.id(), id);
    }
}
