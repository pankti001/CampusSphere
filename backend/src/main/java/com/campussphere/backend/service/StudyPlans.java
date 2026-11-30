package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyPlanner.*;
import com.campussphere.backend.service.StudyRules.Availability;
import com.campussphere.backend.service.StudyRules.Span;
import com.campussphere.backend.service.StudyScheduler.*;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Suggested plans (study planner, phase 2): a week plan, moving missed sessions, or exam revision. A suggestion is
 * only a proposal: it is saved for the student to look at, and becomes sessions only when they accept it (all of it,
 * or the items they keep). Accepting runs every normal session check again; if anything changed in the meantime the
 * whole suggestion is refused and nothing is saved. A suggestion can be used once and expires after a day.
 */
@Service
@Transactional
public class StudyPlans {
    static final Set<String> KINDS = Set.of("WEEK", "RESCHEDULE", "REVISION");
    static final int RESCHEDULE_DAYS = 7, MISSED_LOOKBACK_DAYS = 14;

    public record PlanRequest(String kind, Long examId, LocalDate from) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record AcceptRequest(List<Integer> itemNos) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record PlanItem(int itemNo, long subjectId, String subjectCode, String subject, String topic, LocalDate date,
                           LocalTime start, LocalTime end, int minutes, String reason, Long replacesSessionId,
                           Long sessionId, List<String> warnings) {}
    public record Plan(long id, String kind, String status, LocalDate from, LocalDate to, Long examId, List<String> notes,
                       OffsetDateTime expiresAt, int totalMinutes, List<PlanItem> items) {}
    public record Accepted(Plan plan, List<Session> sessions) {}

    private final StudyPlanner planner;
    private final StudyGoals goals;
    private final Assignments assignments;

    public StudyPlans(StudyPlanner planner, StudyGoals goals, Assignments assignments) {
        this.planner = planner;
        this.goals = goals;
        this.assignments = assignments;
    }

    private JdbcTemplate db() { return planner.db(); }

    static Settings settings(Preferences p) {
        return new Settings(new Availability(StudyPlanner.daysBits(p), p.from(), p.to()), p.timeOfDay(), p.sessionMinutes(),
                p.breakMinutes(), p.breakAfterSessions(), p.dailyTargetMinutes(), p.weeklyTargetMinutes());
    }

    /** What is already on each day: classes, and sessions that still take up time (not cancelled or missed). */
    private Map<LocalDate, DayState> dayStates(Account actor, long college, LocalDate from, LocalDate to) {
        var lessons = planner.lessons(actor);
        var sessions = planner.sessions(college, actor.id(), from, to.plusDays(1));
        var out = new HashMap<LocalDate, DayState>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            LocalDate day = d;
            var busy = new ArrayList<Span>();
            lessons.getOrDefault(day.getDayOfWeek().getValue(), List.of()).forEach(l -> busy.add(new Span(l.start(), l.end())));
            int planned = 0;
            for (Session s : sessions) {
                if (!s.date().equals(day) || s.status().equals("CANCELLED") || s.status().equals("MISSED")) continue;
                busy.add(new Span(s.start(), s.end()));
                planned += s.minutes();
            }
            out.put(day, new DayState(busy, planned));
        }
        return out;
    }

    private record Deadline(LocalDate date, String what) {}

    /** The earliest upcoming exam (the student's date) or assignment deadline for each subject. */
    private Map<Long, List<Deadline>> deadlines(Account actor, LocalDate today) {
        var out = new HashMap<Long, List<Deadline>>();
        for (var x : goals.exams(actor))
            if (!x.date().isBefore(today)) out.computeIfAbsent(x.subjectId(), k -> new ArrayList<>())
                    .add(new Deadline(x.date(), x.title() + " (your date)"));
        for (var a : assignments.studentList(actor, Assignments.StudentTab.PENDING, 0)) {
            if (a.dueAt() == null) continue;
            LocalDate due = a.dueAt().atZoneSameInstant(planner.zone()).toLocalDate();
            if (!due.isBefore(today)) out.computeIfAbsent(a.subjectId(), k -> new ArrayList<>())
                    .add(new Deadline(due, "assignment “" + a.title() + "”"));
        }
        out.values().forEach(l -> l.sort(Comparator.comparing(Deadline::date)));
        return out;
    }

    /**
     * How much time each subject should get, and why: a base share, more for subjects the student asked extra time
     * for, an assignment due within a week, an exam within a month, missed minutes to make up, and topics left.
     */
    List<Need> needs(Account actor, long college, Preferences prefs, List<Subject> subjects, LocalDate today) {
        var deadlines = deadlines(actor, today);
        var topics = goals.openTopics(actor, college, subjects);
        var allTopics = goals.subjects(actor);
        var missed = new HashMap<Long, Integer>();
        planner.sessions(college, actor.id(), today.minusDays(MISSED_LOOKBACK_DAYS), today.plusDays(1)).stream()
                .filter(s -> s.status().equals("MISSED")).forEach(s -> missed.merge(s.subjectId(), s.minutes(), Integer::sum));
        var out = new ArrayList<Need>();
        for (Subject s : subjects) {
            double weight = 1.0;
            String reason = null;
            for (Deadline d : deadlines.getOrDefault(s.id(), List.of())) {
                long days = Duration.between(today.atStartOfDay(), d.date().atStartOfDay()).toDays();
                boolean exam = d.what().endsWith("(your date)");
                if (exam && days <= 30) weight += 2.0 * (31 - days) / 30;
                else if (!exam && days <= 7) weight += 1.5 * (8 - days) / 7;
                else continue;
                if (reason == null) reason = (exam ? "Exam: " : "Due: ") + d.what() + " on " + d.date().format(StudyScheduler.DAY);
            }
            int missedMinutes = missed.getOrDefault(s.id(), 0);
            if (missedMinutes > 0) {
                weight += Math.min(missedMinutes / 60.0, 2) * 0.5;
                if (reason == null) reason = "Make up " + missedMinutes + " missed minutes";
            }
            if (prefs.focusSubjectIds().contains(s.id())) {
                weight += 1.0;
                if (reason == null) reason = "Extra time you asked for";
            }
            var t = allTopics.stream().filter(x -> x.subject().id() == s.id()).findFirst();
            if (t.isPresent() && t.get().total() > 0) {
                int open = t.get().total() - t.get().done();
                weight += 0.5 * open / t.get().total();
                if (reason == null && open > 0) reason = open + " of " + t.get().total() + " topics left";
            }
            out.add(new Need(s.id(), s.code(), weight, reason == null ? "Balanced study time" : reason,
                    topics.getOrDefault(s.id(), List.of())));
        }
        return out;
    }

    /** Makes a new suggestion; any older open suggestion of the same kind is discarded. Saves no sessions. */
    public Plan generate(Account actor, PlanRequest in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        if (in == null || !KINDS.contains(in.kind())) throw ApiError.STUDY_INVALID.exception();
        if (!"REVISION".equals(in.kind()) && in.examId() != null) throw ApiError.STUDY_INVALID.exception();
        Preferences prefs = planner.readyPreferences(college, actor.id(), true);
        Enrollment e = planner.readyEnrollment(college, actor.id());
        var subjects = planner.subjects(college, e);
        ZonedDateTime now = planner.now();
        LocalDate today = now.toLocalDate();
        Settings settings = settings(prefs);
        LocalDate from = today, to;
        Long examId = null;
        Result result;
        switch (in.kind()) {
            case "WEEK" -> {
                from = in.from() == null ? today : in.from();
                if (from.isBefore(today) || from.isAfter(today.plusDays(StudyRules.MAX_DAYS_AHEAD - 7)))
                    throw ApiError.STUDY_INVALID.exception();
                to = from.plusDays(6);
                var states = dayStates(actor, college, StudyRules.weekStart(from), StudyRules.weekStart(to).plusDays(6));
                result = StudyScheduler.week(settings, needs(actor, college, prefs, subjects, today), states, from, to, now);
            }
            case "RESCHEDULE" -> {
                if (in.from() != null) throw ApiError.STUDY_INVALID.exception();
                to = today.plusDays(RESCHEDULE_DAYS);
                var deadlines = deadlines(actor, today);
                var missed = planner.sessions(college, actor.id(), today.minusDays(MISSED_LOOKBACK_DAYS), today.plusDays(1))
                        .stream().filter(s -> s.status().equals("MISSED")).map(s -> {
                            var d = deadlines.getOrDefault(s.subjectId(), List.of()).stream()
                                    .filter(x -> x.date().isAfter(today)).findFirst();
                            return new Missed(s.id(), s.subjectId(), s.subjectCode(), s.topic(), s.date(), s.minutes(),
                                    d.map(Deadline::date).orElse(null), d.map(Deadline::what).orElse(null));
                        }).toList();
                result = StudyScheduler.reschedule(settings, missed, dayStates(actor, college, today, to), now, RESCHEDULE_DAYS);
            }
            default -> {
                if (in.examId() == null || in.from() != null) throw ApiError.STUDY_INVALID.exception();
                var exam = goals.exam(actor, in.examId());
                if (!exam.date().isAfter(today)) throw ApiError.STUDY_INVALID.exception();
                examId = exam.id();
                from = exam.date().minusDays(60).isAfter(today) ? exam.date().minusDays(60) : today;
                to = exam.date().minusDays(1);
                var need = needs(actor, college, prefs, subjects, today).stream()
                        .filter(n -> n.subjectId() == exam.subjectId()).findFirst().orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
                ZonedDateTime start = from.isAfter(today) ? from.atStartOfDay(planner.zone()) : now;
                result = StudyScheduler.revision(settings, need, exam.date(), exam.title(), exam.targetMinutes(),
                        dayStates(actor, college, from, to), start);
            }
        }
        var notes = new ArrayList<>(result.notes());
        if (e.semesterEnds() != null && result.placed().stream().anyMatch(p -> p.date().isAfter(e.semesterEnds())))
            notes.add("Some suggested days are after your semester ends (" + e.semesterEnds() + ").");
        db().update("""
                UPDATE public.study_plan_proposals SET status = 'DISCARDED', decided_at = statement_timestamp()
                WHERE college_id = ? AND student_id = ? AND kind = ? AND status = 'PENDING'
                """, college, actor.id(), in.kind());
        long id = db().queryForObject("""
                INSERT INTO public.study_plan_proposals (college_id, student_id, kind, range_from, range_to, exam_id, notes, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, statement_timestamp() + interval '1 day') RETURNING id
                """, Long.class, college, actor.id(), in.kind(), from, to, examId, clip(String.join("\n", notes), 2000));
        int no = 0;
        for (Placed p : result.placed().stream().sorted(Comparator.comparing(Placed::date)
                .thenComparing(x -> x.span().start())).limit(200).toList()) {
            db().update("""
                    INSERT INTO public.study_plan_items (college_id, proposal_id, item_no, program_id, semester_id, subject_id,
                        topic, starts_at, ends_at, reason, replaces_session_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, college, id, ++no, e.programId(), e.semesterId(), p.subjectId(), clip(p.topic(), 160),
                    p.date().atTime(p.span().start()).atZone(planner.zone()).toOffsetDateTime(),
                    p.date().atTime(p.span().end()).atZone(planner.zone()).toOffsetDateTime(), clip(p.reason(), 200),
                    p.replaces());
        }
        return plan(actor, college, id, false);
    }

    private static String clip(String s, int max) { return s == null ? "" : s.length() <= max ? s : s.substring(0, max - 3) + "..."; }

    record Header(long id, String kind, String status, LocalDate from, LocalDate to, Long examId, String notes,
                          OffsetDateTime expiresAt, boolean expired) {}

    private Header header(long college, long student, long id, boolean lock) {
        return db().query("""
                SELECT id, kind, status, range_from, range_to, exam_id, notes, expires_at, expires_at <= statement_timestamp()
                FROM public.study_plan_proposals WHERE college_id = ? AND student_id = ? AND id = ?
                """ + (lock ? " FOR UPDATE" : ""), (r, i) -> new Header(r.getLong(1), r.getString(2), r.getString(3),
                r.getObject(4, LocalDate.class), r.getObject(5, LocalDate.class), (Long) r.getObject(6, Long.class),
                r.getString(7), r.getObject(8, OffsetDateTime.class), r.getBoolean(9)), college, student, id)
                .stream().findFirst().orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
    }

    private List<PlanItem> items(long college, long id, LocalDate semesterEnds) {
        return db().query("""
                SELECT i.item_no, i.subject_id, sub.code, sub.name, i.topic, i.starts_at, i.ends_at, i.reason,
                       i.replaces_session_id, i.session_id
                FROM public.study_plan_items i
                JOIN public.academic_subjects sub ON sub.college_id = i.college_id AND sub.id = i.subject_id
                WHERE i.college_id = ? AND i.proposal_id = ? ORDER BY i.item_no
                """, (r, i) -> {
            ZonedDateTime starts = r.getObject(6, OffsetDateTime.class).atZoneSameInstant(planner.zone());
            ZonedDateTime ends = r.getObject(7, OffsetDateTime.class).atZoneSameInstant(planner.zone());
            return new PlanItem(r.getInt(1), r.getLong(2), r.getString(3), r.getString(4), r.getString(5),
                    starts.toLocalDate(), starts.toLocalTime(), ends.toLocalTime(), (int) Duration.between(starts, ends).toMinutes(),
                    r.getString(8), (Long) r.getObject(9, Long.class), (Long) r.getObject(10, Long.class),
                    StudyRules.semesterWarnings(starts.toLocalDate(), semesterEnds));
        }, college, id);
    }

    private Plan plan(Account actor, long college, long id, boolean lock) {
        Header h = header(college, actor.id(), id, lock);
        Enrollment e = planner.enrollment(college, actor.id());
        var items = items(college, id, e == null ? null : e.semesterEnds());
        String status = h.status().equals("PENDING") && h.expired() ? "EXPIRED" : h.status();
        return new Plan(h.id(), h.kind(), status, h.from(), h.to(), h.examId(),
                h.notes().isBlank() ? List.of() : List.of(h.notes().split("\n")), h.expiresAt(),
                items.stream().mapToInt(PlanItem::minutes).sum(), items);
    }

    @Transactional(readOnly = true)
    public Plan get(Account actor, long id) {
        return plan(actor, actor.requireCollege(CollegeRole.STUDENT, null), id, false);
    }

    /** The student's suggestions still waiting for a decision (newest first). */
    @Transactional(readOnly = true)
    public List<Plan> pending(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        return db().query("""
                SELECT id FROM public.study_plan_proposals WHERE college_id = ? AND student_id = ? AND status = 'PENDING'
                  AND expires_at > statement_timestamp() ORDER BY id DESC LIMIT 5
                """, (r, i) -> r.getLong(1), college, actor.id()).stream().map(id -> plan(actor, college, id, false)).toList();
    }

    /**
     * Accepts the suggestion (or only [itemNos] of it): each item becomes a session, or moves its missed session, after
     * the normal checks. Single use: a used, discarded or expired suggestion is refused; if any item no longer fits,
     * nothing is saved.
     */
    public Accepted accept(Account actor, long id, AcceptRequest in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Header h = header(college, actor.id(), id, true);
        if (!h.status().equals("PENDING") || h.expired()) throw ApiError.STUDY_PLAN_USED.exception();
        var all = items(college, id, null);
        List<PlanItem> chosen;
        if (in == null || in.itemNos() == null) chosen = all;
        else {
            var wanted = new HashSet<>(in.itemNos());
            if (wanted.isEmpty() || wanted.contains(null) || wanted.size() != in.itemNos().size()
                    || !all.stream().map(PlanItem::itemNo).toList().containsAll(wanted)) throw ApiError.STUDY_INVALID.exception();
            chosen = all.stream().filter(i -> wanted.contains(i.itemNo())).toList();
        }
        if (chosen.isEmpty()) throw ApiError.STUDY_INVALID.exception();
        String source = h.kind().equals("REVISION") ? "REVISION" : "PLAN";
        var made = new ArrayList<Session>();
        for (PlanItem item : chosen.stream().sorted(Comparator.comparing(PlanItem::date).thenComparing(PlanItem::start)).toList()) {
            Session s;
            try {
                if (item.replacesSessionId() != null) {
                    Session old = planner.find(college, actor.id(), item.replacesSessionId(), true);
                    if (!old.status().equals("MISSED")) throw ApiError.STUDY_PLAN_CHANGED.exception();
                    s = planner.update(actor, old.id(), new SessionInput(old.subjectId(), old.topic(), old.goal(), old.notes(),
                            item.date(), item.start(), item.end(), true, old.version()));
                } else {
                    s = planner.create(actor, new SessionInput(item.subjectId(), item.topic(), "", "", item.date(), item.start(),
                            item.end(), true, null), source);
                }
            } catch (ApiError.Failure f) {
                if (f.error() == ApiError.STUDY_PLAN_CHANGED || f.error() == ApiError.STUDY_CONFLICT
                        || f.error() == ApiError.STUDY_INVALID || f.error() == ApiError.STUDY_STALE
                        || f.error() == ApiError.STUDY_NOT_FOUND || f.error() == ApiError.STUDY_STATE_CONFLICT)
                    throw ApiError.STUDY_PLAN_CHANGED.exception();
                throw f;
            }
            db().update("UPDATE public.study_plan_items SET session_id = ? WHERE college_id = ? AND proposal_id = ? AND item_no = ?",
                    s.id(), college, id, item.itemNo());
            made.add(s);
        }
        db().update("""
                UPDATE public.study_plan_proposals SET status = 'ACCEPTED', decided_at = statement_timestamp()
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, college, actor.id(), id);
        return new Accepted(plan(actor, college, id, false), made);
    }

    public Plan discard(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        Header h = header(college, actor.id(), id, true);
        if (!h.status().equals("PENDING")) throw ApiError.STUDY_PLAN_USED.exception();
        db().update("""
                UPDATE public.study_plan_proposals SET status = 'DISCARDED', decided_at = statement_timestamp()
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, college, actor.id(), id);
        return plan(actor, college, id, false);
    }
}
