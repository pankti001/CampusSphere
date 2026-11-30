package com.campussphere.backend.service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;

import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeRole;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.StudyAssistantParser.*;
import com.campussphere.backend.service.StudyPlanner.*;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * The study assistant (study planner, phase 3). It reads a message with fixed rules ({@link StudyAssistantParser}),
 * optionally helped by a free local model ({@link StudyLocalModel}), and answers from the student's real data.
 *
 * It never changes anything by itself. A change (add, move, delete or cancel a session, add a goal or exam date, give
 * a subject extra time) is first checked by the planner and saved as a pending action with a summary card; it runs
 * only when the student confirms that card. An action is single use, belongs to that student, and expires after 10
 * minutes. Plans (week, missed sessions, exam revision) are the phase 2 suggestions, used from the plan preview.
 * A reply never says something worked before the database says so.
 */
@Service
public class StudyAssistant {
    static final int RATE_PER_HOUR = 30, MAX_TEXT = 500, KEEP_DAYS = 30;
    static final List<String> SUGGESTIONS = List.of("Create my weekly study plan", "What should I study today?",
            "Give me more time for Java", "Reschedule my missed sessions", "Prepare me for my next exam",
            "Show my subject-wise progress", "Add a new study goal");
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK);
    static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    public record Choice(String label, String text) {}
    public record ActionCard(String token, String type, String status, OffsetDateTime expiresAt, String summary,
                             String result, Long sessionId) {}
    public record Message(long id, String role, String kind, String text, OffsetDateTime createdAt, ActionCard action,
                          Long planId, List<Choice> choices, String understoodBy) {}
    public record Conversation(List<Message> messages, List<String> suggestions, boolean localModel) {}
    public record Ask(String text) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }

    /** What an action will do, exactly as checked when it was proposed (never free text from the student). */
    record Payload(Long subjectId, Long sessionId, Integer version, LocalDate date, LocalTime start, LocalTime end,
                   String title, Integer prefsVersion) {}

    /** Runs work in one database transaction (the real one in the app; directly in tests). */
    interface Tx { <T> T run(Supplier<T> work); }

    private final StudyPlanner planner;
    private final StudyGoals goals;
    private final StudyPlans plans;
    private final StudyHome home;
    private final StudyLocalModel local;
    private final ObjectMapper json;
    private final Tx tx;

    @Autowired
    public StudyAssistant(StudyPlanner planner, StudyGoals goals, StudyPlans plans, StudyHome home, StudyLocalModel local,
                          ObjectMapper json, PlatformTransactionManager transactions) {
        this(planner, goals, plans, home, local, json, new Tx() {
            final TransactionTemplate template = new TransactionTemplate(transactions);
            @Override public <T> T run(Supplier<T> work) { return template.execute(status -> work.get()); }
        });
    }

    StudyAssistant(StudyPlanner planner, StudyGoals goals, StudyPlans plans, StudyHome home, StudyLocalModel local,
                   ObjectMapper json, Tx tx) {
        this.planner = planner;
        this.goals = goals;
        this.plans = plans;
        this.home = home;
        this.local = local;
        this.json = json;
        this.tx = tx;
    }

    private JdbcTemplate db() { return planner.db(); }

    // ---- Reading the conversation ----

    private static final String MESSAGE_SELECT = """
            SELECT m.id, m.role, m.kind, m.text, m.created_at, m.plan_id, m.choices::text, m.understood_by,
                   a.token, a.action, a.status, a.expires_at, a.summary, a.result, a.session_id,
                   a.expires_at <= statement_timestamp()
            FROM public.study_assistant_messages m
            LEFT JOIN public.study_assistant_actions a ON a.college_id = m.college_id AND a.id = m.action_id
            WHERE m.college_id = ? AND m.student_id = ? AND m.created_at > statement_timestamp() - interval '30 days'""";

    private Message message(java.sql.ResultSet r) throws java.sql.SQLException {
        ActionCard card = null;
        if (r.getString(9) != null) {
            String status = r.getString(11);
            if (status.equals("PENDING") && r.getBoolean(16)) status = "EXPIRED";
            card = new ActionCard(r.getString(9), r.getString(10), status, r.getObject(12, OffsetDateTime.class),
                    r.getString(13), r.getString(14), (Long) r.getObject(15, Long.class));
        }
        List<Choice> choices = null;
        if (r.getString(7) != null)
            choices = Arrays.asList(json.readValue(r.getString(7), Choice[].class));
        return new Message(r.getLong(1), r.getString(2), r.getString(3), r.getString(4), r.getObject(5, OffsetDateTime.class),
                card, (Long) r.getObject(6, Long.class), choices, r.getString(8));
    }

    /** The last 30 days of the student's conversation, oldest first, with each card's current state. */
    public Conversation conversation(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        planner.readyPreferences(college, actor.id(), false);
        var rows = db().query(MESSAGE_SELECT + " ORDER BY m.created_at DESC, m.id DESC LIMIT 200", (r, i) -> message(r),
                college, actor.id());
        var list = new ArrayList<>(rows);
        Collections.reverse(list);
        return new Conversation(list, SUGGESTIONS, local.available());
    }

    private List<Message> since(long college, long student, long afterId) {
        return db().query(MESSAGE_SELECT + " AND m.id > ? ORDER BY m.id", (r, i) -> message(r), college, student, afterId);
    }

    // ---- Writing ----

    private long say(long college, long student, String role, String kind, String text, Long actionId, Long planId,
                     List<Choice> choices, String understoodBy) {
        String clean = text.length() > 2000 ? text.substring(0, 1997) + "..." : text;
        return db().queryForObject("""
                INSERT INTO public.study_assistant_messages (college_id, student_id, role, kind, text, action_id, plan_id,
                    choices, understood_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?) RETURNING id
                """, Long.class, college, student, role, kind, clean, actionId, planId,
                choices == null || choices.isEmpty() ? null : json.writeValueAsString(choices.stream().limit(6).toList()),
                understoodBy);
    }

    private long propose(long college, long student, String action, Payload payload, String summary, Long sessionId) {
        return db().queryForObject("""
                INSERT INTO public.study_assistant_actions (college_id, student_id, token, action, payload, summary, session_id,
                    expires_at)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?, statement_timestamp() + interval '10 minutes') RETURNING id
                """, Long.class, college, student, UUID.randomUUID(), action, json.writeValueAsString(payload), summary, sessionId);
    }

    /** One reply: the message to add, and optionally the action or plan it carries. */
    record Reply(String kind, String text, String action, Payload payload, String summary, Long sessionId, Long planId,
                 List<Choice> choices) {
        static Reply text(String text) { return new Reply("TEXT", text, null, null, null, null, null, null); }
        static Reply error(String text) { return new Reply("ERROR", text, null, null, null, null, null, null); }
        static Reply choose(String text, List<Choice> choices) { return new Reply("CHOICE", text, null, null, null, null, null, choices); }
        static Reply plan(String text, long planId) { return new Reply("PLAN", text, null, null, null, null, planId, null); }
        static Reply action(String action, Payload payload, String summary, Long sessionId) {
            return new Reply("ACTION", "Here's what I'll do. Nothing changes until you confirm.", action, payload, summary, sessionId, null, null);
        }
    }

    // ---- Asking ----

    /**
     * The student's message: saved, read (rules first, then the optional local model), answered from real data. Returns
     * the new messages (the student's and the reply). A request the planner refuses becomes a plain answer, not a crash.
     */
    public List<Message> ask(Account actor, Ask in) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        String text = in == null || in.text() == null ? "" : in.text().strip();
        if (text.isEmpty() || text.length() > MAX_TEXT) throw ApiError.STUDY_INVALID.exception();
        Context context = tx.run(() -> {
            Preferences prefs = planner.readyPreferences(college, actor.id(), false);
            Enrollment e = planner.readyEnrollment(college, actor.id());
            int recent = db().queryForObject("""
                    SELECT count(*) FROM public.study_assistant_messages WHERE college_id = ? AND student_id = ? AND role = 'STUDENT'
                      AND created_at > statement_timestamp() - interval '1 hour'
                    """, Integer.class, college, actor.id());
            if (recent >= RATE_PER_HOUR) throw ApiError.STUDY_ASSISTANT_BUSY.exception();
            ZonedDateTime now = planner.now();
            return new Context(now.toLocalDate(), now.toLocalTime(), prefs.from(), prefs.to(), planner.subjects(college, e));
        });
        Parsed parsed = StudyAssistantParser.parse(text, context);
        String by = "RULES";
        if (parsed.intent() == Intent.UNKNOWN) {
            // Outside any transaction: the local model can take a while.
            var command = local.command(text, context.subjects(), context.today());
            if (command.isPresent()) {
                Parsed again = StudyAssistantParser.parse(command.get(), context);
                if (again.intent() != Intent.UNKNOWN && again.intent() != Intent.HELP) { parsed = again; by = "LOCAL"; }
            }
        }
        Parsed understood = parsed;
        String understoodBy = by;
        long last = tx.run(() -> db().queryForObject("SELECT coalesce(max(id), 0) FROM public.study_assistant_messages "
                + "WHERE college_id = ? AND student_id = ?", Long.class, college, actor.id()));
        try {
            tx.run(() -> {
                say(college, actor.id(), "STUDENT", "TEXT", text, null, null, null, null);
                Reply reply = reply(actor, college, context, understood);
                save(college, actor.id(), reply, understoodBy);
                return null;
            });
        } catch (ApiError.Failure f) {
            if (f.error() == ApiError.ACCESS_DENIED) throw f;
            tx.run(() -> {
                say(college, actor.id(), "STUDENT", "TEXT", text, null, null, null, null);
                say(college, actor.id(), "ASSISTANT", "ERROR", f.error().body().message(), null, null, null, understoodBy);
                return null;
            });
        }
        return tx.run(() -> since(college, actor.id(), last));
    }

    private void save(long college, long student, Reply r, String understoodBy) {
        Long actionId = r.action() == null ? null : propose(college, student, r.action(), r.payload(), r.summary(), r.sessionId());
        say(college, student, "ASSISTANT", r.kind(), r.text(), actionId, r.planId(), r.choices(), understoodBy);
    }

    // ---- Answers ----

    private static String day(LocalDate d, LocalDate today) {
        return d.equals(today) ? "today (" + d.format(DAY) + ")" : d.equals(today.plusDays(1)) ? "tomorrow (" + d.format(DAY) + ")" : d.format(DAY);
    }

    private static String span(LocalTime a, LocalTime b) { return a.format(HM) + "\u2013" + b.format(HM); }

    private static String minutes(int m) { return m >= 60 ? (m / 60) + " h" + (m % 60 == 0 ? "" : " " + (m % 60) + " min") : m + " min"; }

    private static Subject subject(Context c, Long id) {
        return id == null ? null : c.subjects().stream().filter(s -> s.id() == id).findFirst().orElse(null);
    }

    /** "Which subject?" with one button per subject; each button repeats the message with that subject's code. */
    private static Reply whichSubject(String question, Context c, String original, List<Long> among) {
        var options = c.subjects().stream().filter(s -> among.isEmpty() || among.contains(s.id()))
                .map(s -> new Choice(s.code() + " \u00b7 " + s.name(), original + " " + s.code())).toList();
        return Reply.choose(question, options);
    }

    Reply reply(Account actor, long college, Context c, Parsed p) {
        return switch (p.intent()) {
            case CREATE -> create(actor, c, p);
            case MOVE -> move(actor, college, c, p);
            case DELETE, CANCEL -> remove(actor, college, c, p);
            case SHOW_DAY -> showDay(actor, c, p.date() == null ? c.today() : p.date());
            case SHOW_WEEK -> showWeek(actor, c, p.date() == null ? c.today() : p.date());
            case TODAY_ADVICE -> today(actor, c);
            case PROGRESS -> progress(actor);
            case PLAN_WEEK -> plan(actor, "WEEK", null);
            case RESCHEDULE -> plan(actor, "RESCHEDULE", null);
            case EXAM -> exam(actor, c, p);
            case NEXT_EXAM -> nextExam(actor);
            case MORE_TIME -> moreTime(college, actor, c, p);
            case GOAL -> goal(c, p);
            case HELP, UNKNOWN -> help(p.intent() == Intent.UNKNOWN);
        };
    }

    private Reply help(boolean unknown) {
        return Reply.choose((unknown ? "Sorry, I didn't understand that. " : "") + "I can add, move, cancel or delete your study "
                + "sessions, show your day or week, make a week plan, move missed sessions, plan revision for an exam, add goals "
                + "and give a subject more time. For example: \u201cAdd Java tomorrow at 6 PM for 1 hour\u201d.",
                SUGGESTIONS.stream().map(s -> new Choice(s, s)).toList());
    }

    private Reply create(Account actor, Context c, Parsed p) {
        if (p.subjectId() == null)
            return whichSubject(p.subjectIds().isEmpty() ? "Which subject should I add?" : "Which of these subjects?", c,
                    rebuild(p, c), p.subjectIds());
        if (p.time() == null)
            return Reply.text("What time should it start? For example: \u201cAdd " + subject(c, p.subjectId()).code()
                    + " tomorrow at 6 PM for 1 hour\u201d.");
        Preferences prefs = planner.readyPreferences(actor.requireCollege(CollegeRole.STUDENT, null), actor.id(), false);
        LocalDate date = p.date() != null ? p.date() : p.time().isAfter(c.now().plusMinutes(5)) ? c.today() : c.today().plusDays(1);
        int length = p.endTime() != null ? (int) Duration.between(p.time(), p.endTime()).toMinutes()
                : p.minutes() != null ? p.minutes() : prefs.sessionMinutes();
        if (length < 10 || length > 360 || p.time().plusMinutes(length).isBefore(p.time()))
            return Reply.text("A session can be 10 minutes to 6 hours long, within one day.");
        LocalTime end = p.time().plusMinutes(length);
        Subject s = subject(c, p.subjectId());
        var in = new SessionInput(s.id(), "", "", "", date, p.time(), end, null, null);
        Check check = planner.preview(actor, in, null);
        Reply refused = refused(check, "add that", s, date, length, actor, c);
        if (refused != null) return refused;
        String summary = "Add a study session\n" + s.code() + " \u00b7 " + s.name() + "\n" + day(date, c.today()) + ", "
                + span(p.time(), end) + " (" + minutes(length) + ")" + warnings(check);
        return Reply.action("CREATE_SESSION", new Payload(s.id(), null, null, date, p.time(), end, null, null), summary, null);
    }

    /** The message rebuilt from what was understood, for "which subject?" buttons. */
    private static String rebuild(Parsed p, Context c) {
        var b = new StringBuilder("add");
        if (p.date() != null) b.append(" on ").append(p.date());
        if (p.time() != null) b.append(" at ").append(p.time().format(HM));
        if (p.endTime() != null) b.append(" for ").append(Duration.between(p.time(), p.endTime()).toMinutes()).append(" minutes");
        else if (p.minutes() != null) b.append(" for ").append(p.minutes()).append(" minutes");
        return b.toString();
    }

    private static String warnings(Check check) {
        return check.warnings().isEmpty() ? "" : "\n" + String.join("\n", check.warnings()) + " Confirming keeps it anyway.";
    }

    /** Why the planner refuses the time, and the next free time that day as a button (or null when it's fine). */
    private Reply refused(Check check, String what, Subject s, LocalDate date, int length, Account actor, Context c) {
        if (!check.problems().isEmpty()) return Reply.error("I can't " + what + ": " + String.join(" ", check.problems()));
        if (check.clashes().isEmpty()) return null;
        var clash = check.clashes().getFirst();
        String text = "I can't " + what + ": it clashes with " + clash.what() + " (" + span(clash.start(), clash.end()) + ").";
        var day = planner.day(actor, date);
        var busy = new ArrayList<StudyRules.Span>();
        day.lessons().forEach(l -> busy.add(new StudyRules.Span(l.start(), l.end())));
        day.sessions().stream().filter(x -> !x.status().equals("CANCELLED") && !x.status().equals("MISSED"))
                .forEach(x -> busy.add(new StudyRules.Span(x.start(), x.end())));
        var prefs = planner.readyPreferences(actor.requireCollege(CollegeRole.STUDENT, null), actor.id(), false);
        var free = StudyScheduler.slots(StudyScheduler.free(new StudyRules.Availability(StudyPlanner.daysBits(prefs), prefs.from(),
                prefs.to()), date, busy, date.equals(c.today()) ? c.now().plusMinutes(10) : null), length, 0, 1);
        if (free.isEmpty()) return Reply.error(text + " There's no other free " + length + " minutes in your study hours that day.");
        var slot = free.getFirst();
        return new Reply("CHOICE", text + " The next free time that day is " + span(slot.start(), slot.end()) + ".", null, null,
                null, null, null, List.of(new Choice("Use " + span(slot.start(), slot.end()),
                "add " + s.code() + " on " + date + " at " + slot.start().format(HM) + " for " + length + " minutes")));
    }

    /** The student's own sessions that fit what was said (subject, day, start time), soonest first. */
    private List<Session> find(Account actor, long college, Context c, Parsed p, Set<String> statuses) {
        if (p.sessionId() != null) {
            try {
                var s = planner.one(actor, p.sessionId());
                return statuses.contains(s.status()) ? List.of(s) : List.of();
            } catch (ApiError.Failure notMine) {
                return List.of();
            }
        }
        LocalDate from = p.date() != null ? p.date() : c.today(), to = p.date() != null ? p.date() : c.today().plusDays(14);
        return planner.sessions(college, actor.id(), from, to.plusDays(1)).stream()
                .filter(s -> statuses.contains(s.status()))
                .filter(s -> p.subjectIds().isEmpty() || p.subjectIds().contains(s.subjectId()))
                .filter(s -> p.time() == null || s.start().equals(p.time()))
                .filter(s -> !s.date().atTime(s.end()).isBefore(c.today().atTime(c.now())) || p.date() != null)
                .toList();
    }

    private static String describe(Session s, LocalDate today) {
        return s.subjectCode() + " \u00b7 " + day(s.date(), today) + ", " + span(s.start(), s.end())
                + (s.topic() == null || s.topic().isBlank() ? "" : " \u00b7 " + s.topic());
    }

    private Reply move(Account actor, long college, Context c, Parsed p) {
        var found = find(actor, college, c, p, Set.of("PLANNED", "MISSED"));
        if (found.isEmpty()) return Reply.text("I couldn't find a planned session like that to move. Say the subject and day, "
                + "for example \u201cMove my Java session tomorrow to 7 PM\u201d.");
        String where = (p.toDate() != null ? " to " + p.toDate() : "") + (p.toTime() != null ? (p.toDate() != null ? " at " : " to ")
                + p.toTime().format(HM) : "");
        if (found.size() > 1)
            return Reply.choose("Which session should I move?", found.stream().limit(6)
                    .map(s -> new Choice(describe(s, c.today()), "move session " + s.id() + where)).toList());
        Session s = found.getFirst();
        if (p.toDate() == null && p.toTime() == null)
            return Reply.text("Where should it go? For example: \u201cMove session " + s.id() + " to 7 PM\u201d or \u201cto Friday\u201d.");
        LocalDate date = p.toDate() != null ? p.toDate() : s.date();
        LocalTime start = p.toTime() != null ? p.toTime() : s.start();
        LocalTime end = start.plusMinutes(s.minutes());
        if (end.isBefore(start)) return Reply.text("That would run past midnight. Pick an earlier time.");
        var in = new SessionInput(s.subjectId(), s.topic(), s.goal(), s.notes(), date, start, end, null, s.version());
        Check check = planner.preview(actor, in, s.id());
        Reply refused = refused(check, "move it there", subject(c, s.subjectId()), date, s.minutes(), actor, c);
        if (refused != null) return refused.choices() == null ? refused : Reply.choose(refused.text(), refused.choices().stream()
                .map(x -> new Choice(x.label(), "move session " + s.id() + " to " + date + " at " + x.text().replaceAll(".* at (\\d\\d:\\d\\d) .*", "$1")))
                .toList());
        String summary = "Move a study session\n" + s.subjectCode() + " \u00b7 " + s.subject() + "\nFrom " + day(s.date(), c.today())
                + ", " + span(s.start(), s.end()) + "\nTo " + day(date, c.today()) + ", " + span(start, end) + warnings(check);
        return Reply.action("MOVE_SESSION", new Payload(s.subjectId(), s.id(), s.version(), date, start, end, null, null), summary, s.id());
    }

    private Reply remove(Account actor, long college, Context c, Parsed p) {
        boolean delete = p.intent() == Intent.DELETE;
        var found = find(actor, college, c, p, delete ? Set.of("PLANNED", "IN_PROGRESS", "COMPLETED", "MISSED", "CANCELLED")
                : Set.of("PLANNED"));
        String verb = delete ? "delete" : "cancel";
        if (found.isEmpty()) return Reply.text("I couldn't find a " + (delete ? "" : "planned ") + "session like that to " + verb
                + ". Say the subject and day, for example \u201c" + (delete ? "Delete" : "Cancel") + " my Java session tomorrow\u201d.");
        if (found.size() > 1)
            return Reply.choose("Which session should I " + verb + "?", found.stream().limit(6)
                    .map(s -> new Choice(describe(s, c.today()), verb + " session " + s.id())).toList());
        Session s = found.getFirst();
        String summary = (delete ? "Delete this study session for good" : "Cancel this study session (it stays on your plan, marked cancelled)")
                + "\n" + s.subjectCode() + " \u00b7 " + s.subject() + "\n" + day(s.date(), c.today()) + ", " + span(s.start(), s.end())
                + (s.topic() == null || s.topic().isBlank() ? "" : "\n" + s.topic());
        return Reply.action(delete ? "DELETE_SESSION" : "CANCEL_SESSION", new Payload(s.subjectId(), s.id(), s.version(), null, null,
                null, null, null), summary, s.id());
    }

    private static String sessionLine(Session s) {
        return "\u2022 " + span(s.start(), s.end()) + " " + s.subjectCode() + (s.topic() == null || s.topic().isBlank() ? "" : " \u00b7 "
                + s.topic()) + " (" + s.status().charAt(0) + s.status().substring(1).toLowerCase(Locale.ROOT).replace('_', ' ') + ")";
    }

    private Reply showDay(Account actor, Context c, LocalDate date) {
        var day = planner.day(actor, date);
        if (day.sessions().isEmpty())
            return Reply.choose("Nothing is planned for " + day(date, c.today()) + "." + (day.studyDay() ? " You have "
                    + minutes(day.freeMinutes()) + " free in your study hours." : " It isn't one of your study days."),
                    List.of(new Choice("Create my weekly study plan", "Create my weekly study plan")));
        var b = new StringBuilder("Your plan for " + day(date, c.today()) + ":\n");
        day.sessions().forEach(s -> b.append(sessionLine(s)).append('\n'));
        b.append("Planned ").append(minutes(day.plannedMinutes())).append(", completed ").append(minutes(day.completedMinutes()))
                .append(day.targetMinutes() > 0 ? " of your " + minutes(day.targetMinutes()) + " target." : ".");
        return Reply.text(b.toString());
    }

    private Reply showWeek(Account actor, Context c, LocalDate any) {
        var week = planner.week(actor, any);
        var b = new StringBuilder("Your week from " + week.start().format(DAY) + ":\n");
        int shown = 0;
        for (var d : week.days()) {
            if (d.sessions().isEmpty()) continue;
            b.append(d.date().format(DAY)).append(":\n");
            d.sessions().forEach(s -> b.append(sessionLine(s)).append('\n'));
            shown++;
        }
        if (shown == 0) b.append("Nothing planned yet.\n");
        b.append("Planned ").append(minutes(week.plannedMinutes())).append(", completed ").append(minutes(week.completedMinutes()))
                .append(" of your ").append(minutes(week.weeklyTargetMinutes())).append(" weekly target.");
        return shown == 0 ? Reply.choose(b.toString(), List.of(new Choice("Create my weekly study plan", "Create my weekly study plan")))
                : Reply.text(b.toString());
    }

    private Reply today(Account actor, Context c) {
        var h = home.home(actor);
        var b = new StringBuilder();
        var open = h.today().sessions().stream().filter(s -> s.status().equals("PLANNED") || s.status().equals("IN_PROGRESS")).toList();
        if (open.isEmpty()) b.append("You have nothing planned for the rest of today.\n");
        else { b.append("Today you have:\n"); open.forEach(s -> b.append(sessionLine(s)).append('\n')); }
        b.append("Suggestions:");
        var choices = new ArrayList<Choice>();
        for (var s : h.suggestions()) {
            b.append("\n\u2022 ").append(s.text());
            if ("WEEK".equals(s.action())) choices.add(new Choice("Make a week plan", "Create my weekly study plan"));
            if ("RESCHEDULE".equals(s.action())) choices.add(new Choice("Move missed sessions", "Reschedule my missed sessions"));
            if ("REVISION".equals(s.action())) h.exams().stream().filter(x -> Objects.equals(x.id(), s.examId())).findFirst()
                    .ifPresent(x -> choices.add(new Choice("Revision plan for " + x.subjectCode(), "Make a revision plan for " + x.subjectCode())));
        }
        var distinct = choices.stream().distinct().toList();
        return distinct.isEmpty() ? Reply.text(b.toString()) : Reply.choose(b.toString(), distinct);
    }

    private Reply progress(Account actor) {
        var p = planner.progress(actor);
        var b = new StringBuilder("This week: completed " + minutes(p.completedMinutes()) + " of your " + minutes(p.weeklyTargetMinutes())
                + " target (" + minutes(p.plannedMinutes()) + " planned).\n");
        for (var t : goals.subjects(actor)) {
            var m = p.bySubject().stream().filter(x -> x.subjectId() == t.subject().id()).findFirst();
            b.append("\u2022 ").append(t.subject().code()).append(": ")
                    .append(t.total() == 0 ? "no topics yet" : t.done() + " of " + t.total() + " topics done").append(", ")
                    .append(minutes(m.map(SubjectMinutes::completedMinutes).orElse(0))).append(" studied of ")
                    .append(minutes(m.map(SubjectMinutes::plannedMinutes).orElse(0))).append(" planned this week\n");
        }
        b.append("Studied on ").append(p.consistency().daysStudied()).append(" of the last 28 days; goals: ")
                .append(p.goals().done()).append(" done, ").append(p.goals().open()).append(" open.");
        return Reply.text(b.toString());
    }

    private Reply plan(Account actor, String kind, Long examId) {
        var plan = plans.generate(actor, new StudyPlans.PlanRequest(kind, examId, null));
        String what = switch (kind) { case "WEEK" -> "a week plan"; case "RESCHEDULE" -> "new times for your missed sessions";
            default -> "a revision plan"; };
        if (plan.items().isEmpty())
            return Reply.text("I couldn't make " + what + " right now." + (plan.notes().isEmpty() ? "" : " " + String.join(" ", plan.notes())));
        return Reply.plan("I made " + what + ": " + plan.items().size() + (plan.items().size() == 1 ? " session, " : " sessions, ")
                + minutes(plan.totalMinutes()) + ". Open it to check each one and use the ones you want. Nothing is saved until you do.",
                plan.id());
    }

    private Reply exam(Account actor, Context c, Parsed p) {
        var upcoming = goals.exams(actor).stream().filter(x -> x.daysLeft() >= 1).toList();
        Subject s = subject(c, p.subjectId());
        if (s == null) {
            if (p.subjectIds().isEmpty() && p.date() == null && upcoming.size() == 1) return plan(actor, "REVISION", upcoming.getFirst().id());
            return whichSubject("Which subject is the exam for?", c, p.date() == null ? "make a revision plan for"
                    : "my exam is on " + p.date() + ", make a revision plan for", p.subjectIds());
        }
        var forSubject = upcoming.stream().filter(x -> x.subjectId() == s.id()).toList();
        var match = forSubject.stream().filter(x -> p.date() == null || x.date().equals(p.date())).findFirst();
        if (match.isPresent()) return plan(actor, "REVISION", match.get().id());
        if (p.date() == null)
            return Reply.text("When is your " + s.code() + " exam? For example: \u201cMy " + s.code() + " exam is on 12 Dec\u201d. "
                    + "I'll save it as your own date, not an official one.");
        if (!p.date().isAfter(c.today()) || p.date().isAfter(c.today().plusDays(366)))
            return Reply.text("That exam date needs to be after today and within a year.");
        String summary = "Add your own exam date (not official)\n" + s.code() + " exam \u00b7 " + p.date().format(DAY)
                + " (" + Duration.between(c.today().atStartOfDay(), p.date().atStartOfDay()).toDays() + " days from now)"
                + "\nAfter that I can make a revision plan for it.";
        return Reply.action("CREATE_EXAM", new Payload(s.id(), null, null, p.date(), null, null, s.code() + " exam", null), summary, null);
    }

    private Reply nextExam(Account actor) {
        var next = goals.exams(actor).stream().filter(x -> x.daysLeft() >= 1).findFirst();
        if (next.isEmpty()) return Reply.text("You haven't added an exam date yet. Tell me, for example: \u201cMy Java exam is on 12 Dec\u201d.");
        return plan(actor, "REVISION", next.get().id());
    }

    private Reply moreTime(long college, Account actor, Context c, Parsed p) {
        Subject s = subject(c, p.subjectId());
        if (s == null) return whichSubject("Which subject should get more time?", c, "give me more time for", p.subjectIds());
        Preferences prefs = planner.readyPreferences(college, actor.id(), false);
        if (prefs.focusSubjectIds().contains(s.id()))
            return Reply.choose(s.code() + " already gets extra time in your plans.",
                    List.of(new Choice("Create my weekly study plan", "Create my weekly study plan")));
        String summary = "Give " + s.code() + " \u00b7 " + s.name() + " extra time\nNew plans will give it more sessions. "
                + "You can change this in Study preferences.";
        return Reply.action("ADD_FOCUS", new Payload(s.id(), null, null, null, null, null, null, prefs.version()), summary, null);
    }

    private Reply goal(Context c, Parsed p) {
        if (p.title() == null || p.title().isBlank())
            return Reply.text("What's the goal? For example: \u201cAdd goal: finish Unit 2 notes by Friday\u201d.");
        Subject s = subject(c, p.subjectId());
        if (p.date() != null && (p.date().isBefore(c.today()) || p.date().isAfter(c.today().plusDays(366))))
            return Reply.text("The target date needs to be from today and within a year.");
        String summary = "Add a goal\n" + p.title() + (s == null ? "" : "\nFor " + s.code())
                + (p.date() == null ? "" : "\nBy " + p.date().format(DAY));
        return Reply.action("CREATE_GOAL", new Payload(s == null ? null : s.id(), null, null, p.date(), null, null, p.title(), null),
                summary, null);
    }

    // ---- Confirming ----

    record Pending(long id, String action, String payload, String status, boolean expired) {}

    private Pending pending(long college, long student, UUID token, boolean lock) {
        return db().query("""
                SELECT id, action, payload::text, status, expires_at <= statement_timestamp()
                FROM public.study_assistant_actions WHERE college_id = ? AND student_id = ? AND token = ?
                """ + (lock ? " FOR UPDATE" : ""), (r, i) -> new Pending(r.getLong(1), r.getString(2), r.getString(3),
                r.getString(4), r.getBoolean(5)), college, student, token).stream().findFirst()
                .orElseThrow(ApiError.STUDY_NOT_FOUND::exception);
    }

    private static UUID token(String token) {
        try { return UUID.fromString(token); } catch (RuntimeException e) { throw ApiError.STUDY_NOT_FOUND.exception(); }
    }

    /**
     * Runs a proposed action once: only the student's own, only while pending and not expired. The backend runs it with
     * the normal checks; if the planner refuses (something changed), the action is marked failed and the reply says why.
     */
    public List<Message> confirm(Account actor, String rawToken) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        UUID token = token(rawToken);
        long last = tx.run(() -> db().queryForObject("SELECT coalesce(max(id), 0) FROM public.study_assistant_messages "
                + "WHERE college_id = ? AND student_id = ?", Long.class, college, actor.id()));
        try {
            tx.run(() -> {
                Pending a = pending(college, actor.id(), token, true);
                if (!a.status().equals("PENDING") || a.expired()) throw ApiError.STUDY_ACTION_USED.exception();
                var result = run(actor, a.action(), json.readValue(a.payload(), Payload.class));
                db().update("""
                        UPDATE public.study_assistant_actions SET status = 'CONFIRMED', decided_at = statement_timestamp(), result = ?
                        WHERE college_id = ? AND student_id = ? AND id = ?
                        """, clip(result.text(), 600), college, actor.id(), a.id());
                say(college, actor.id(), "ASSISTANT", "RESULT", result.text(), a.id(), null, result.choices(), null);
                return null;
            });
        } catch (ApiError.Failure f) {
            if (f.error() == ApiError.STUDY_ACTION_USED || f.error() == ApiError.STUDY_NOT_FOUND || f.error() == ApiError.ACCESS_DENIED)
                throw f;
            tx.run(() -> {
                Pending a = pending(college, actor.id(), token, true);
                if (a.status().equals("PENDING")) {
                    String why = "That didn't work: " + f.error().body().message();
                    db().update("""
                            UPDATE public.study_assistant_actions SET status = 'FAILED', decided_at = statement_timestamp(), result = ?
                            WHERE college_id = ? AND student_id = ? AND id = ? AND status = 'PENDING'
                            """, clip(why, 600), college, actor.id(), a.id());
                    say(college, actor.id(), "ASSISTANT", "ERROR", why, a.id(), null, null, null);
                }
                return null;
            });
        }
        return tx.run(() -> since(college, actor.id(), last));
    }

    private static String clip(String s, int max) { return s.length() <= max ? s : s.substring(0, max - 3) + "..."; }

    private record Done(String text, List<Choice> choices) {}

    /** The action itself, through the planner's own checks. The result text comes from what was saved. */
    private Done run(Account actor, String action, Payload p) {
        LocalDate today = planner.now().toLocalDate();
        return switch (action) {
            case "CREATE_SESSION" -> {
                var s = planner.create(actor, new SessionInput(p.subjectId(), "", "", "", p.date(), p.start(), p.end(), true, null), "ASSISTANT");
                yield new Done("Added: " + describe(s, today) + ".", null);
            }
            case "MOVE_SESSION" -> {
                var old = planner.one(actor, p.sessionId());
                var s = planner.update(actor, p.sessionId(), new SessionInput(old.subjectId(), old.topic(), old.goal(), old.notes(),
                        p.date(), p.start(), p.end(), true, p.version()));
                yield new Done("Moved: " + describe(s, today) + ".", null);
            }
            case "DELETE_SESSION" -> {
                var s = planner.one(actor, p.sessionId());
                if (s.version() != p.version()) throw ApiError.STUDY_STALE.exception();
                planner.delete(actor, p.sessionId());
                yield new Done("Deleted: " + describe(s, today) + ".", null);
            }
            case "CANCEL_SESSION" -> {
                var before = planner.one(actor, p.sessionId());
                if (before.version() != p.version()) throw ApiError.STUDY_STALE.exception();
                var s = planner.changeStatus(actor, p.sessionId(), new StatusChange("CANCEL", null));
                yield new Done("Cancelled: " + describe(s, today) + ". It stays on your plan, marked cancelled.", null);
            }
            case "CREATE_GOAL" -> {
                var g = goals.createGoal(actor, new StudyGoals.GoalInput(p.subjectId(), p.title(), "", p.date(), null, null));
                yield new Done("Goal added: " + g.title() + (g.targetDate() == null ? "" : ", by " + g.targetDate().format(DAY)) + ".", null);
            }
            case "CREATE_EXAM" -> {
                var x = goals.createExam(actor, new StudyGoals.ExamInput(p.subjectId(), p.title(), p.date(), null, "", null));
                yield new Done("Exam date added: " + x.subjectCode() + " on " + x.date().format(DAY) + " (" + x.label().toLowerCase(Locale.ROOT)
                        + ", " + x.daysLeft() + " days left).", List.of(new Choice("Make a revision plan", "Make a revision plan for " + x.subjectCode())));
            }
            case "ADD_FOCUS" -> {
                long college = actor.requireCollege(CollegeRole.STUDENT, null);
                Preferences now = planner.readyPreferences(college, actor.id(), false);
                if (now.version() != p.prefsVersion()) throw ApiError.STUDY_STALE.exception();
                var focus = new ArrayList<>(now.focusSubjectIds());
                if (!focus.contains(p.subjectId())) focus.add(p.subjectId());
                planner.savePreferences(actor, new PreferencesInput(now.days(), now.from(), now.to(), now.dailyTargetMinutes(),
                        now.weeklyTargetMinutes(), now.sessionMinutes(), now.breakMinutes(), now.breakAfterSessions(), now.timeOfDay(),
                        now.sessionStyle(), focus, now.personalGoals(), true, now.version()));
                var code = planner.subjects(college, planner.readyEnrollment(college, actor.id())).stream()
                        .filter(s -> s.id() == p.subjectId()).map(Subject::code).findFirst().orElse("That subject");
                yield new Done(code + " now gets extra time in new plans.", List.of(new Choice("Make a week plan", "Create my weekly study plan")));
            }
            default -> throw ApiError.STUDY_INVALID.exception();
        };
    }

    /** Cancels a proposed action (only the student's own, only while pending). */
    public List<Message> cancel(Account actor, String rawToken) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        UUID token = token(rawToken);
        return tx.run(() -> {
            long last = db().queryForObject("SELECT coalesce(max(id), 0) FROM public.study_assistant_messages "
                    + "WHERE college_id = ? AND student_id = ?", Long.class, college, actor.id());
            Pending a = pending(college, actor.id(), token, true);
            if (!a.status().equals("PENDING") || a.expired()) throw ApiError.STUDY_ACTION_USED.exception();
            db().update("""
                    UPDATE public.study_assistant_actions SET status = 'CANCELLED', decided_at = statement_timestamp()
                    WHERE college_id = ? AND student_id = ? AND id = ?
                    """, college, actor.id(), a.id());
            say(college, actor.id(), "ASSISTANT", "TEXT", "OK, I've left it as it was.", a.id(), null, null, null);
            return since(college, actor.id(), last);
        });
    }

    /** Clears the conversation; anything still waiting for confirmation is cancelled. */
    public void clear(Account actor) {
        long college = actor.requireCollege(CollegeRole.STUDENT, null);
        tx.run(() -> {
            db().update("UPDATE public.study_assistant_actions SET status = 'CANCELLED', decided_at = statement_timestamp() "
                    + "WHERE college_id = ? AND student_id = ? AND status = 'PENDING'", college, actor.id());
            db().update("DELETE FROM public.study_assistant_messages WHERE college_id = ? AND student_id = ?", college, actor.id());
            return null;
        });
    }

    /** The 30-day limit: older messages and old decided actions are removed (run by the reminder job). */
    public int purge() {
        return tx.run(() -> db().update("DELETE FROM public.study_assistant_messages WHERE created_at < statement_timestamp() - interval '30 days'")
                + db().update("DELETE FROM public.study_assistant_actions WHERE created_at < statement_timestamp() - interval '30 days'"));
    }
}
