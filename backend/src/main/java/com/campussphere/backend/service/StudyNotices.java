package com.campussphere.backend.service;

import java.time.OffsetDateTime;
import java.util.List;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * In-app study notices (study planner, phase 2). There are no push notifications: notices are shown in the planner
 * while the app is open. The reminder job adds them; each has an event key, so a notice is never added twice.
 */
@Service
@Transactional
public class StudyNotices {
    public record Notice(long id, String kind, String title, String body, Long sessionId, Long examId, Long goalId,
                         OffsetDateTime createdAt, boolean read) {}

    private final StudyPlanner planner;

    public StudyNotices(StudyPlanner planner) {
        this.planner = planner;
    }

    @Transactional(readOnly = true)
    public List<Notice> list(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        return planner.db().query("""
                SELECT id, kind, title, body, session_id, exam_id, goal_id, created_at, read_at IS NOT NULL
                FROM public.study_notifications WHERE college_id = ? AND student_id = ? ORDER BY created_at DESC, id DESC LIMIT 50
                """, (r, i) -> new Notice(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                (Long) r.getObject(5, Long.class), (Long) r.getObject(6, Long.class), (Long) r.getObject(7, Long.class),
                r.getObject(8, OffsetDateTime.class), r.getBoolean(9)), college, actor.id());
    }

    @Transactional(readOnly = true)
    public int unread(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        return planner.db().query("SELECT count(*) FROM public.study_notifications WHERE college_id = ? AND student_id = ? "
                + "AND read_at IS NULL", (r, i) -> r.getInt(1), college, actor.id()).stream().findFirst().orElse(0);
    }

    public void markRead(Account actor, long id) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        int rows = planner.db().update("""
                UPDATE public.study_notifications SET read_at = coalesce(read_at, statement_timestamp())
                WHERE college_id = ? AND student_id = ? AND id = ?
                """, college, actor.id(), id);
        if (rows == 0) throw ApiError.STUDY_NOT_FOUND.exception();
    }

    public void markAllRead(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        planner.db().update("UPDATE public.study_notifications SET read_at = statement_timestamp() "
                + "WHERE college_id = ? AND student_id = ? AND read_at IS NULL", college, actor.id());
    }

    /**
     * One run of the reminder job, for every student:
     * - a planned session that ended more than 2 hours ago becomes MISSED, with a notice offering to move it;
     * - a notice 30 minutes before a planned session;
     * - a notice 7, 3 and 1 days before an exam date the student entered;
     * - a notice the day before an open goal's target date;
     * - from Monday, a summary of last week (only for students who had sessions that week).
     * Returns how many notices were added.
     */
    public int sendReminders() {
        var db = planner.db();
        String zone = planner.zone().getId();
        int added = db.update("""
                WITH missed AS (
                    UPDATE public.study_sessions s SET status = 'MISSED', version = s.version + 1, updated_at = statement_timestamp()
                    WHERE s.status = 'PLANNED' AND s.ends_at < statement_timestamp() - interval '2 hours'
                    RETURNING s.college_id, s.student_id, s.id, s.subject_id, s.starts_at)
                INSERT INTO public.study_notifications (college_id, student_id, kind, event_key, title, body, session_id)
                SELECT m.college_id, m.student_id, 'SESSION_MISSED', 'missed:' || m.id, 'Missed study session',
                       sub.code || ' · ' || sub.name || ', ' || to_char(m.starts_at AT TIME ZONE ?, 'Dy DD Mon HH24:MI')
                           || '. You can move it to a new time from the planner.', m.id
                FROM missed m JOIN public.academic_subjects sub ON sub.college_id = m.college_id AND sub.id = m.subject_id
                ON CONFLICT ON CONSTRAINT uq_study_notification_event DO NOTHING
                """, zone);
        added += db.update("""
                INSERT INTO public.study_notifications (college_id, student_id, kind, event_key, title, body, session_id)
                SELECT s.college_id, s.student_id, 'SESSION_SOON', 'soon:' || s.id, 'Study session at '
                           || to_char(s.starts_at AT TIME ZONE ?, 'HH24:MI'),
                       sub.code || ' · ' || sub.name || CASE WHEN s.topic <> '' THEN ' · ' || s.topic ELSE '' END, s.id
                FROM public.study_sessions s
                JOIN public.academic_subjects sub ON sub.college_id = s.college_id AND sub.id = s.subject_id
                WHERE s.status = 'PLANNED' AND s.starts_at > statement_timestamp()
                  AND s.starts_at <= statement_timestamp() + interval '30 minutes'
                ON CONFLICT ON CONSTRAINT uq_study_notification_event DO NOTHING
                """, zone);
        added += db.update("""
                INSERT INTO public.study_notifications (college_id, student_id, kind, event_key, title, body, exam_id)
                SELECT x.college_id, x.student_id, 'EXAM_SOON', 'exam:' || d.n || ':' || x.id || ':' || x.exam_date,
                       CASE WHEN d.n = 1 THEN 'Exam tomorrow' ELSE 'Exam in ' || d.n || ' days' END,
                       x.title || ' · ' || sub.code || ' on ' || to_char(x.exam_date, 'Dy DD Mon') || ' (your date, not official)', x.id
                FROM public.study_exams x
                JOIN public.academic_subjects sub ON sub.college_id = x.college_id AND sub.id = x.subject_id
                CROSS JOIN (VALUES (7), (3), (1)) d(n)
                WHERE x.exam_date - (statement_timestamp() AT TIME ZONE ?)::date = d.n
                ON CONFLICT ON CONSTRAINT uq_study_notification_event DO NOTHING
                """, zone);
        added += db.update("""
                INSERT INTO public.study_notifications (college_id, student_id, kind, event_key, title, body, goal_id)
                SELECT g.college_id, g.student_id, 'GOAL_DUE', 'goal:' || g.id || ':' || g.target_date, 'Goal due tomorrow', g.title, g.id
                FROM public.study_goals g
                WHERE g.status = 'OPEN' AND g.target_date = (statement_timestamp() AT TIME ZONE ?)::date + 1
                ON CONFLICT ON CONSTRAINT uq_study_notification_event DO NOTHING
                """, zone);
        added += db.update("""
                WITH week AS (SELECT date_trunc('week', statement_timestamp() AT TIME ZONE ?)::date - 7 AS start)
                INSERT INTO public.study_notifications (college_id, student_id, kind, event_key, title, body)
                SELECT s.college_id, s.student_id, 'WEEKLY_SUMMARY', 'week:' || w.start, 'Your study week',
                       'Week of ' || to_char(w.start, 'DD Mon') || ': studied '
                           || coalesce(sum(s.actual_minutes) FILTER (WHERE s.status = 'COMPLETED'), 0) || ' min of '
                           || coalesce(sum(extract(epoch FROM s.ends_at - s.starts_at)::int / 60) FILTER (WHERE s.status <> 'CANCELLED'), 0)
                           || ' min planned · ' || count(*) FILTER (WHERE s.status = 'COMPLETED') || ' completed, '
                           || count(*) FILTER (WHERE s.status = 'MISSED') || ' missed.'
                FROM public.study_sessions s CROSS JOIN week w
                WHERE (s.starts_at AT TIME ZONE ?)::date >= w.start AND (s.starts_at AT TIME ZONE ?)::date < w.start + 7
                GROUP BY s.college_id, s.student_id, w.start
                ON CONFLICT ON CONSTRAINT uq_study_notification_event DO NOTHING
                """, zone, zone, zone);
        return added;
    }
}
