package com.campussphere.backend.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyRules.*;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The student's own study planner (phase 1): their study profile, their study sessions and the daily and weekly views
 * built from real data (their sessions, their class's published timetable and their own study hours).
 *
 * The student and college always come from the signed-in account. Subjects must belong to the student's current
 * enrollment. Clashes, study hours and totals are worked out by {@link StudyRules}; nothing here is guessed.
 */
@Service
@Transactional
public class StudyPlanner {
    static final Set<String> TIMES_OF_DAY = Set.of("MORNING", "AFTERNOON", "EVENING", "ANY");
    static final Set<String> STYLES = Set.of("SHORT", "LONG");

    // ---- Shapes ----

    public record Subject(long id, String code, String name) {}
    public record Academic(boolean enrolled, String college, String department, String program, String academicYear,
                           String semester, String division, LocalDate semesterEnds, List<Subject> subjects,
                           int lessonsPerWeek) {}
    public record PreferencesInput(List<Integer> days, LocalTime from, LocalTime to, Integer dailyTargetMinutes,
                                   Integer weeklyTargetMinutes, Integer sessionMinutes, Integer breakMinutes,
                                   Integer breakAfterSessions, String timeOfDay, String sessionStyle,
                                   List<Long> focusSubjectIds, String personalGoals, Boolean completeSetup,
                                   Integer version) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Preferences(List<Integer> days, LocalTime from, LocalTime to, int dailyTargetMinutes,
                              int weeklyTargetMinutes, int sessionMinutes, int breakMinutes, int breakAfterSessions,
                              String timeOfDay, String sessionStyle, List<Long> focusSubjectIds, String personalGoals,
                              boolean setupCompleted, int version) {}
    public record Profile(Academic academic, Preferences preferences) {}

    public record SessionInput(Long subjectId, String topic, String goal, String notes, LocalDate date, LocalTime start,
                               LocalTime end, Boolean keepOutsideHours, Integer version) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record StatusChange(String action, Integer actualMinutes) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Session(long id, long subjectId, String subjectCode, String subject, String topic, String goal,
                          String notes, LocalDate date, LocalTime start, LocalTime end, int minutes, String status,
                          String source, boolean outsideHours, Integer actualMinutes, OffsetDateTime startedAt,
                          OffsetDateTime completedAt, int version) {}
    /** The preview before saving: problems block saving; clashes block saving; warnings need the student's OK. */
    public record Check(boolean canSave, List<String> problems, List<Clash> clashes, List<String> warnings) {}
    public record Lesson(LocalTime start, LocalTime end, String kind, String what) {}
    public record DayPlan(LocalDate date, boolean studyDay, LocalTime from, LocalTime to, int targetMinutes,
                          int plannedMinutes, int completedMinutes, int freeMinutes, List<Lesson> lessons,
                          List<Session> sessions) {}
    public record SubjectMinutes(long subjectId, String code, String name, int plannedMinutes, int completedMinutes) {}
    public record WeekPlan(LocalDate start, int weeklyTargetMinutes, int plannedMinutes, int completedMinutes,
                           List<DayPlan> days, List<SubjectMinutes> bySubject) {}
    public record WeekTotal(LocalDate start, int plannedMinutes, int completedMinutes) {}
    public record Progress(LocalDate weekStart, int weeklyTargetMinutes, int plannedMinutes, int completedMinutes,
                           Map<String, Integer> sessionsByStatus, List<SubjectMinutes> bySubject, List<WeekTotal> recentWeeks,
                           Consistency consistency, GoalCount goals) {}
    /** Days with at least one completed session in the last 28 days, and how many days in a row up to today. */
    public record Consistency(int daysStudied, int ofDays, int streakDays) {}
    public record GoalCount(int done, int open) {}

    /** The student's current class, taken from their enrollment; never from the request. */
    record Enrollment(long programId, long semesterId, String college, String department, String program,
                      String academicYear, String semester, String division, LocalDate semesterEnds) {}

    private final JdbcTemplate db;
    private final Timetables timetables;
    private final Clock clock;
    private final ZoneId zone;

    @Autowired
    public StudyPlanner(JdbcTemplate db, Timetables timetables, @Value("${app.timezone:Asia/Kolkata}") String zone) {
        this(db, timetables, Clock.systemUTC(), ZoneId.of(zone));
    }

    StudyPlanner(JdbcTemplate db, Timetables timetables, Clock clock, ZoneId zone) {
        this.db = db;
        this.timetables = timetables;
        this.clock = clock;
        this.zone = zone;
    }

    ZonedDateTime now() { return ZonedDateTime.now(clock).withZoneSameInstant(zone); }
    JdbcTemplate db() { return db; }
    ZoneId zone() { return zone; }

    // ---- Academic context ----

    Enrollment enrollment(long college, long student) {
        return db.query("""
                SELECT e.program_id, e.semester_id, c.name, d.name, p.name, y.name, sem.name, v.name, sem.end_date
                FROM public.student_enrollments e
                JOIN public.colleges c ON c.id = e.college_id
                JOIN public.departments d ON d.college_id = e.college_id AND d.id = e.department_id
                JOIN public.academic_programs p ON p.college_id = e.college_id AND p.id = e.program_id
                JOIN public.academic_years y ON y.college_id = e.college_id AND y.id = e.academic_year_id
                JOIN public.academic_semesters sem ON sem.college_id = e.college_id AND sem.id = e.semester_id
                JOIN public.academic_divisions v ON v.college_id = e.college_id AND v.id = e.division_id
                WHERE e.college_id = ? AND e.student_id = ? AND e.ended_at IS NULL
                ORDER BY e.id DESC LIMIT 1
                """, (r, i) -> new Enrollment(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5),
                r.getString(6), r.getString(7), r.getString(8), r.getObject(9, LocalDate.class)), college, student)
                .stream().findFirst().orElse(null);
    }

    List<Subject> subjects(long college, Enrollment e) {
        return db.query("""
                SELECT id, code, name FROM public.academic_subjects
                WHERE college_id = ? AND program_id = ? AND semester_id = ? ORDER BY code, id
                """, (r, i) -> new Subject(r.getLong(1), r.getString(2), r.getString(3)), college, e.programId(), e.semesterId());
    }

    /** Lessons of the student's own class, from the published timetable (empty when none is published). */
    Map<Integer, List<Lesson>> lessons(Account actor) {
        var byDay = new HashMap<Integer, List<Lesson>>();
        for (var slot : timetables.studentWeek(actor).slots()) {
            if (!"LESSON".equals(slot.kind())) continue;
            byDay.computeIfAbsent(slot.day(), d -> new ArrayList<>()).add(new Lesson(slot.start(), slot.end(), "LESSON",
                    "Class: " + (slot.subjectCode() == null ? "" : slot.subjectCode() + " ") + Objects.toString(slot.subject(), "")));
        }
        byDay.values().forEach(l -> l.sort(Comparator.comparing(Lesson::start)));
        return byDay;
    }

    // ---- Profile and preferences ----

    public Profile profile(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Enrollment e = enrollment(college, actor.id());
        Academic academic = e == null
                ? new Academic(false, null, null, null, null, null, null, null, List.of(), 0)
                : new Academic(true, e.college(), e.department(), e.program(), e.academicYear(), e.semester(), e.division(),
                        e.semesterEnds(), subjects(college, e), lessons(actor).values().stream().mapToInt(List::size).sum());
        return new Profile(academic, preferences(college, actor.id(), false));
    }

    Preferences preferences(long college, long student, boolean lock) {
        var rows = db.query("""
                SELECT study_days, day_start, day_end, daily_target_minutes, weekly_target_minutes, session_minutes,
                       break_minutes, break_after_sessions, time_of_day, session_style, personal_goals,
                       setup_completed_at IS NOT NULL, version
                FROM public.study_preferences WHERE college_id = ? AND student_id = ?
                """ + (lock ? " FOR UPDATE" : ""), (r, i) -> {
            int bits = r.getInt(1);
            var days = new ArrayList<Integer>();
            for (int d = 1; d <= 7; d++) if ((bits & (1 << (d - 1))) != 0) days.add(d);
            return new Preferences(days, r.getObject(2, LocalTime.class), r.getObject(3, LocalTime.class), r.getInt(4),
                    r.getInt(5), r.getInt(6), r.getInt(7), r.getInt(8), r.getString(9), r.getString(10), List.of(),
                    r.getString(11), r.getBoolean(12), r.getInt(13));
        }, college, student);
        if (rows.isEmpty()) return null;
        var p = rows.getFirst();
        List<Long> focus = db.queryForList("""
                SELECT subject_id FROM public.study_focus_subjects WHERE college_id = ? AND student_id = ? ORDER BY subject_id
                """, Long.class, college, student);
        return new Preferences(p.days(), p.from(), p.to(), p.dailyTargetMinutes(), p.weeklyTargetMinutes(), p.sessionMinutes(),
                p.breakMinutes(), p.breakAfterSessions(), p.timeOfDay(), p.sessionStyle(), focus == null ? List.of() : focus,
                p.personalGoals(), p.setupCompleted(), p.version());
    }

    private static String text(String value, int max) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > max) throw ApiError.STUDY_INVALID.exception();
        return clean;
    }

    /** Checks the profile form; the days become the stored bit set. */
    static int checkPreferences(PreferencesInput in) {
        if (in == null || in.days() == null || in.days().isEmpty() || in.from() == null || in.to() == null
                || !in.to().isAfter(in.from()) || in.dailyTargetMinutes() == null || in.weeklyTargetMinutes() == null
                || in.sessionMinutes() == null || in.breakMinutes() == null || in.breakAfterSessions() == null
                || in.dailyTargetMinutes() < 15 || in.dailyTargetMinutes() > 720
                || in.weeklyTargetMinutes() < in.dailyTargetMinutes() || in.weeklyTargetMinutes() > 5040
                || in.sessionMinutes() < 15 || in.sessionMinutes() > 240 || in.breakMinutes() < 0 || in.breakMinutes() > 60
                || in.breakAfterSessions() < 1 || in.breakAfterSessions() > 6
                || !TIMES_OF_DAY.contains(in.timeOfDay()) || !STYLES.contains(in.sessionStyle())
                || (in.focusSubjectIds() != null && in.focusSubjectIds().size() > 30))
            throw ApiError.STUDY_INVALID.exception();
        int bits = 0;
        for (Integer d : in.days()) {
            if (d == null || d < 1 || d > 7) throw ApiError.STUDY_INVALID.exception();
            bits |= 1 << (d - 1);
        }
        return bits;
    }

    /** Saves the study profile; [completeSetup] finishes first-time setup. Focus subjects must be the student's own. */
    public Profile savePreferences(Account actor, PreferencesInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        int bits = checkPreferences(in);
        String goals = text(in.personalGoals(), 1000);
        Enrollment e = enrollment(college, actor.id());
        if (e == null) throw ApiError.STUDY_NOT_ENROLLED.exception();
        var own = subjects(college, e).stream().map(Subject::id).toList();
        var focus = in.focusSubjectIds() == null ? List.<Long>of() : in.focusSubjectIds().stream().distinct().toList();
        if (!own.containsAll(focus)) throw ApiError.STUDY_NOT_FOUND.exception();
        Preferences current = preferences(college, actor.id(), true);
        boolean complete = Boolean.TRUE.equals(in.completeSetup());
        if (current == null) {
            db.update("""
                    INSERT INTO public.study_preferences (college_id, student_id, study_days, day_start, day_end,
                        daily_target_minutes, weekly_target_minutes, session_minutes, break_minutes, break_after_sessions,
                        time_of_day, session_style, personal_goals, setup_completed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CASE WHEN ? THEN statement_timestamp() END)
                    """, college, actor.id(), bits, in.from(), in.to(), in.dailyTargetMinutes(), in.weeklyTargetMinutes(),
                    in.sessionMinutes(), in.breakMinutes(), in.breakAfterSessions(), in.timeOfDay(), in.sessionStyle(), goals, complete);
        } else {
            if (in.version() == null || in.version() != current.version()) throw ApiError.STUDY_STALE.exception();
            db.update("""
                    UPDATE public.study_preferences SET study_days = ?, day_start = ?, day_end = ?, daily_target_minutes = ?,
                        weekly_target_minutes = ?, session_minutes = ?, break_minutes = ?, break_after_sessions = ?,
                        time_of_day = ?, session_style = ?, personal_goals = ?,
                        setup_completed_at = COALESCE(setup_completed_at, CASE WHEN ? THEN statement_timestamp() END),
                        version = version + 1, updated_at = statement_timestamp()
                    WHERE college_id = ? AND student_id = ?
                    """, bits, in.from(), in.to(), in.dailyTargetMinutes(), in.weeklyTargetMinutes(), in.sessionMinutes(),
                    in.breakMinutes(), in.breakAfterSessions(), in.timeOfDay(), in.sessionStyle(), goals, complete,
                    college, actor.id());
        }
        db.update("DELETE FROM public.study_focus_subjects WHERE college_id = ? AND student_id = ?", college, actor.id());
        for (Long subject : focus) {
            db.update("""
                    INSERT INTO public.study_focus_subjects (college_id, student_id, program_id, semester_id, subject_id)
                    VALUES (?, ?, ?, ?, ?)
                    """, college, actor.id(), e.programId(), e.semesterId(), subject);
        }
        return profile(actor);
    }

    // ---- Sessions ----

    private static final String SESSION_SELECT = """
            SELECT s.id, s.subject_id, sub.code, sub.name, s.topic, s.goal, s.notes, s.starts_at, s.ends_at, s.status,
                   s.source, s.outside_availability, s.actual_minutes, s.started_at, s.completed_at, s.version
            FROM public.study_sessions s
            JOIN public.academic_subjects sub ON sub.college_id = s.college_id AND sub.id = s.subject_id
            WHERE s.college_id = ? AND s.student_id = ?""";

    private Session session(ResultSet r) throws SQLException {
        ZonedDateTime starts = r.getObject("starts_at", OffsetDateTime.class).atZoneSameInstant(zone);
        ZonedDateTime ends = r.getObject("ends_at", OffsetDateTime.class).atZoneSameInstant(zone);
        Number actual = (Number) r.getObject("actual_minutes");
        return new Session(r.getLong("id"), r.getLong("subject_id"), r.getString("code"), r.getString("name"),
                r.getString("topic"), r.getString("goal"), r.getString("notes"), starts.toLocalDate(), starts.toLocalTime(),
                ends.toLocalTime(), (int) Duration.between(starts, ends).toMinutes(), r.getString("status"),
                r.getString("source"), r.getBoolean("outside_availability"), actual == null ? null : actual.intValue(),
                r.getObject("started_at", OffsetDateTime.class), r.getObject("completed_at", OffsetDateTime.class),
                r.getInt("version"));
    }

    /** The student's sessions starting in [from, to) (local dates), earliest first. */
    List<Session> sessions(long college, long student, LocalDate from, LocalDate to) {
        return db.query(SESSION_SELECT + " AND s.starts_at >= ? AND s.starts_at < ? ORDER BY s.starts_at, s.id",
                (r, i) -> session(r), college, student, from.atStartOfDay(zone).toOffsetDateTime(),
                to.atStartOfDay(zone).toOffsetDateTime());
    }

    Session find(long college, long student, long id, boolean lock) {
        return db.query(SESSION_SELECT + " AND s.id = ?" + (lock ? " FOR UPDATE OF s" : ""), (r, i) -> session(r),
                college, student, id).stream().findFirst().orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
    }

    public Session one(Account actor, long id) {
        return find(actor.requireCollege(CollegeRole.STUDENT, null), actor.id(), id, false);
    }

    /** Everything about a proposed session: what blocks it and what only needs the student's OK. */
    Check check(Account actor, long college, Preferences prefs, Enrollment e, SessionInput in, Long ignoreId) {
        var problems = new ArrayList<String>();
        if (in.subjectId() == null || subjects(college, e).stream().noneMatch(s -> s.id() == in.subjectId()))
            problems.add("Choose one of your own subjects.");
        if (in.date() == null || in.start() == null || in.end() == null) {
            problems.add("Choose the date, start and end time.");
            return new Check(false, problems, List.of(), List.of());
        }
        var span = new Span(in.start(), in.end());
        problems.addAll(StudyRules.timeProblems(in.date(), span, now()));
        var busy = new ArrayList<Clash>();
        lessons(actor).getOrDefault(in.date().getDayOfWeek().getValue(), List.of())
                .forEach(l -> busy.add(new Clash("LESSON", l.what(), l.start(), l.end())));
        sessions(college, actor.id(), in.date(), in.date().plusDays(1)).stream()
                .filter(s -> !Objects.equals(s.id(), ignoreId) && !s.status().equals("CANCELLED") && !s.status().equals("MISSED"))
                .forEach(s -> busy.add(new Clash("SESSION", "Study: " + s.subjectCode() + (s.topic().isBlank() ? "" : " · " + s.topic()),
                        s.start(), s.end())));
        var clashes = span.end().isAfter(span.start()) ? StudyRules.clashes(span, busy) : List.<Clash>of();
        var warnings = new ArrayList<>(outsideHours(prefs, in.date(), span));
        warnings.addAll(StudyRules.semesterWarnings(in.date(), e.semesterEnds()));
        return new Check(problems.isEmpty() && clashes.isEmpty(), problems, clashes, warnings);
    }

    /** Warnings about the student's own study days and hours only (what outside_availability records). */
    private static List<String> outsideHours(Preferences prefs, LocalDate date, Span span) {
        return StudyRules.availabilityWarnings(new Availability(daysBits(prefs), prefs.from(), prefs.to()), date, span);
    }

    private static boolean outsideHours(Preferences prefs, SessionInput in) {
        return !outsideHours(prefs, in.date(), new Span(in.start(), in.end())).isEmpty();
    }

    static int daysBits(Preferences p) {
        int bits = 0;
        for (int d : p.days()) bits |= 1 << (d - 1);
        return bits;
    }

    /** Setup must be done and the student enrolled before sessions can be planned; locks the student's planner row. */
    Preferences readyPreferences(long college, long student, boolean lock) {
        Preferences prefs = preferences(college, student, lock);
        if (prefs == null || !prefs.setupCompleted()) throw ApiError.STUDY_SETUP_REQUIRED.exception();
        return prefs;
    }

    Enrollment readyEnrollment(long college, long student) {
        Enrollment e = enrollment(college, student);
        if (e == null) throw ApiError.STUDY_NOT_ENROLLED.exception();
        return e;
    }

    @Transactional(readOnly = true)
    public Check preview(Account actor, SessionInput in, Long editingId) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null) throw ApiError.STUDY_INVALID.exception();
        text(in.topic(), 160); text(in.goal(), 300); text(in.notes(), 1000);
        Preferences prefs = readyPreferences(college, actor.id(), false);
        if (editingId != null) find(college, actor.id(), editingId, false);
        return check(actor, college, prefs, readyEnrollment(college, actor.id()), in, editingId);
    }

    /** Saves after the same checks as the preview; study-hour warnings need [keepOutsideHours]. */
    private void requireSaveable(Check check, SessionInput in) {
        if (!check.problems().isEmpty()) throw ApiError.STUDY_INVALID.exception();
        if (!check.clashes().isEmpty()) throw ApiError.STUDY_CONFLICT.exception();
        if (!check.warnings().isEmpty() && !Boolean.TRUE.equals(in.keepOutsideHours())) throw ApiError.STUDY_OUTSIDE_HOURS.exception();
    }

    public Session create(Account actor, SessionInput in) { return create(actor, in, "MANUAL"); }

    Session create(Account actor, SessionInput in, String source) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null) throw ApiError.STUDY_INVALID.exception();
        String topic = text(in.topic(), 160), goal = text(in.goal(), 300), notes = text(in.notes(), 1000);
        Preferences prefs = readyPreferences(college, actor.id(), true);
        Enrollment e = readyEnrollment(college, actor.id());
        Check check = check(actor, college, prefs, e, in, null);
        requireSaveable(check, in);
        long id = db.queryForObject("""
                INSERT INTO public.study_sessions (college_id, student_id, program_id, semester_id, subject_id, topic, goal,
                    notes, starts_at, ends_at, source, outside_availability)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, college, actor.id(), e.programId(), e.semesterId(), in.subjectId(), topic, goal, notes,
                in.date().atTime(in.start()).atZone(zone).toOffsetDateTime(), in.date().atTime(in.end()).atZone(zone).toOffsetDateTime(),
                source, outsideHours(prefs, in));
        return find(college, actor.id(), id, false);
    }

    /** Edits or reschedules a planned or missed session; a missed one that is moved becomes planned again. */
    public Session update(Account actor, long id, SessionInput in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null) throw ApiError.STUDY_INVALID.exception();
        String topic = text(in.topic(), 160), goal = text(in.goal(), 300), notes = text(in.notes(), 1000);
        Preferences prefs = readyPreferences(college, actor.id(), true);
        Session current = find(college, actor.id(), id, true);
        if (in.version() == null || in.version() != current.version()) throw ApiError.STUDY_STALE.exception();
        if (!current.status().equals("PLANNED") && !current.status().equals("MISSED")) throw ApiError.STUDY_STATE_CONFLICT.exception();
        Enrollment e = readyEnrollment(college, actor.id());
        Check check = check(actor, college, prefs, e, in, id);
        requireSaveable(check, in);
        db.update("""
                UPDATE public.study_sessions SET subject_id = ?, program_id = ?, semester_id = ?, topic = ?, goal = ?, notes = ?,
                    starts_at = ?, ends_at = ?, outside_availability = ?, status = 'PLANNED', started_at = NULL,
                    version = version + 1, updated_at = statement_timestamp()
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, in.subjectId(), e.programId(), e.semesterId(), topic, goal, notes,
                in.date().atTime(in.start()).atZone(zone).toOffsetDateTime(), in.date().atTime(in.end()).atZone(zone).toOffsetDateTime(),
                outsideHours(prefs, in), college, actor.id(), id);
        return find(college, actor.id(), id, false);
    }

    public void delete(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        find(college, actor.id(), id, true);
        db.update("DELETE FROM public.study_sessions WHERE college_id = ? AND student_id = ? AND id = ?", college, actor.id(), id);
    }

    /** Start, complete, mark missed or cancel. Completed time is what the student reports, never guessed. */
    public Session changeStatus(Account actor, long id, StatusChange change) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (change == null || change.action() == null) throw ApiError.STUDY_INVALID.exception();
        Session current = find(college, actor.id(), id, true);
        Instant startsAt = current.date().atTime(current.start()).atZone(zone).toInstant();
        String to = StudyRules.next(change.action(), current.status(), startsAt, now().toInstant());
        if (to == null) throw ApiError.STUDY_STATE_CONFLICT.exception();
        if (to.equals("COMPLETED")) {
            Integer minutes = change.actualMinutes();
            if (minutes == null || minutes < 0 || minutes > 720) throw ApiError.STUDY_INVALID.exception();
            db.update("""
                    UPDATE public.study_sessions SET status = 'COMPLETED', actual_minutes = ?, completed_at = statement_timestamp(),
                        version = version + 1, updated_at = statement_timestamp() WHERE college_id = ? AND student_id = ? AND id = ?
                    """, minutes, college, actor.id(), id);
        } else {
            db.update("UPDATE public.study_sessions SET status = ?, started_at = CASE WHEN ? = 'IN_PROGRESS' THEN statement_timestamp() "
                    + "ELSE started_at END, version = version + 1, updated_at = statement_timestamp() "
                    + "WHERE college_id = ? AND student_id = ? AND id = ?", to, to, college, actor.id(), id);
        }
        return find(college, actor.id(), id, false);
    }

    // ---- Views ----

    @Transactional(readOnly = true)
    public DayPlan day(Account actor, LocalDate date) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Preferences prefs = readyPreferences(college, actor.id(), false);
        LocalDate day = date == null ? now().toLocalDate() : date;
        return dayPlan(prefs, lessons(actor), day, sessions(college, actor.id(), day, day.plusDays(1)));
    }

    private DayPlan dayPlan(Preferences prefs, Map<Integer, List<Lesson>> lessons, LocalDate day, List<Session> sessions) {
        var availability = new Availability(daysBits(prefs), prefs.from(), prefs.to());
        var dayLessons = lessons.getOrDefault(day.getDayOfWeek().getValue(), List.of());
        var busy = new ArrayList<Span>();
        dayLessons.forEach(l -> busy.add(new Span(l.start(), l.end())));
        sessions.stream().filter(s -> !s.status().equals("CANCELLED")).forEach(s -> busy.add(new Span(s.start(), s.end())));
        var times = sessions.stream().map(s -> new SessionTime(s.status(), s.minutes(), s.actualMinutes())).toList();
        boolean studyDay = availability.studiesOn(day.getDayOfWeek());
        return new DayPlan(day, studyDay, prefs.from(), prefs.to(), studyDay ? prefs.dailyTargetMinutes() : 0,
                StudyRules.plannedMinutes(times), StudyRules.completedMinutes(times),
                StudyRules.freeMinutes(availability, day, busy), dayLessons, sessions);
    }

    @Transactional(readOnly = true)
    public WeekPlan week(Account actor, LocalDate anyDay) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Preferences prefs = readyPreferences(college, actor.id(), false);
        LocalDate start = StudyRules.weekStart(anyDay == null ? now().toLocalDate() : anyDay);
        var all = sessions(college, actor.id(), start, start.plusDays(7));
        var lessons = lessons(actor);
        var days = new ArrayList<DayPlan>();
        for (int i = 0; i < 7; i++) {
            LocalDate d = start.plusDays(i);
            days.add(dayPlan(prefs, lessons, d, all.stream().filter(s -> s.date().equals(d)).toList()));
        }
        var times = all.stream().map(s -> new SessionTime(s.status(), s.minutes(), s.actualMinutes())).toList();
        return new WeekPlan(start, prefs.weeklyTargetMinutes(), StudyRules.plannedMinutes(times),
                StudyRules.completedMinutes(times), days, bySubject(all));
    }

    private static List<SubjectMinutes> bySubject(List<Session> sessions) {
        var map = new LinkedHashMap<Long, SubjectMinutes>();
        for (Session s : sessions) {
            var t = List.of(new SessionTime(s.status(), s.minutes(), s.actualMinutes()));
            map.merge(s.subjectId(), new SubjectMinutes(s.subjectId(), s.subjectCode(), s.subject(),
                    StudyRules.plannedMinutes(t), StudyRules.completedMinutes(t)),
                    (a, b) -> new SubjectMinutes(a.subjectId(), a.code(), a.name(), a.plannedMinutes() + b.plannedMinutes(),
                            a.completedMinutes() + b.completedMinutes()));
        }
        return map.values().stream().sorted(Comparator.comparing(SubjectMinutes::code)).toList();
    }

    /** This week's totals plus the four weeks before, all from the student's own sessions. */
    @Transactional(readOnly = true)
    public Progress progress(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Preferences prefs = readyPreferences(college, actor.id(), false);
        LocalDate start = StudyRules.weekStart(now().toLocalDate());
        var recent = sessions(college, actor.id(), start.minusWeeks(4), start.plusDays(7));
        var thisWeek = recent.stream().filter(s -> !s.date().isBefore(start)).toList();
        var times = thisWeek.stream().map(s -> new SessionTime(s.status(), s.minutes(), s.actualMinutes())).toList();
        var counts = new TreeMap<String, Integer>();
        for (String status : List.of("PLANNED", "IN_PROGRESS", "COMPLETED", "MISSED", "CANCELLED")) counts.put(status, 0);
        thisWeek.forEach(s -> counts.merge(s.status(), 1, Integer::sum));
        var weeks = new ArrayList<WeekTotal>();
        for (int w = 4; w >= 1; w--) {
            LocalDate ws = start.minusWeeks(w);
            var t = recent.stream().filter(s -> !s.date().isBefore(ws) && s.date().isBefore(ws.plusDays(7)))
                    .map(s -> new SessionTime(s.status(), s.minutes(), s.actualMinutes())).toList();
            weeks.add(new WeekTotal(ws, StudyRules.plannedMinutes(t), StudyRules.completedMinutes(t)));
        }
        LocalDate today = now().toLocalDate();
        var studied = new TreeSet<LocalDate>();
        sessions(college, actor.id(), today.minusDays(27), today.plusDays(1)).stream()
                .filter(s -> s.status().equals("COMPLETED")).forEach(s -> studied.add(s.date()));
        int streak = 0;
        for (LocalDate d = studied.contains(today) ? today : today.minusDays(1); studied.contains(d); d = d.minusDays(1)) streak++;
        var goals = db.query("SELECT status, count(*) FROM public.study_goals WHERE college_id = ? AND student_id = ? GROUP BY status",
                (r, i) -> Map.entry(r.getString(1), r.getInt(2)), college, actor.id());
        int done = goals.stream().filter(g -> g.getKey().equals("DONE")).mapToInt(Map.Entry::getValue).sum();
        int open = goals.stream().filter(g -> g.getKey().equals("OPEN")).mapToInt(Map.Entry::getValue).sum();
        return new Progress(start, prefs.weeklyTargetMinutes(), StudyRules.plannedMinutes(times), StudyRules.completedMinutes(times),
                counts, bySubject(thisWeek), weeks, new Consistency(studied.size(), 28, streak), new GoalCount(done, open));
    }
}
