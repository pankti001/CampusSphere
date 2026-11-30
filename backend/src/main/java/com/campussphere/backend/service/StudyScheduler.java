package com.campussphere.backend.service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

import com.campussphere.backend.service.StudyRules.Availability;
import com.campussphere.backend.service.StudyRules.Span;

/**
 * The plan maker: fixed rules, no database and no AI. It only ever places sessions in the student's own study hours,
 * around their classes and existing sessions (with a 10-minute gap), and says why each one was suggested. The result
 * is a proposal; nothing here saves anything.
 */
final class StudyScheduler {
    private StudyScheduler() {}

    static final int GAP = 10, MAX_SUBJECT_SESSIONS_A_DAY = 2, MIN_SESSION = 15;
    static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK);

    /** The student's study profile, as the plan maker needs it. */
    record Settings(Availability availability, String timeOfDay, int sessionMinutes, int breakMinutes, int breakAfter,
                    int dailyTarget, int weeklyTarget) {}

    /** A subject to share time between: its weight, the main reason for it, and its open topics in order. */
    record Need(long subjectId, String code, double weight, String reason, List<String> topics) {}

    /** What is already on one day: classes and sessions (busy), and how many minutes are already planned. */
    record DayState(List<Span> busy, int plannedMinutes) {}

    /** A suggested session. [replaces] is the missed session it moves (rescheduling only). */
    record Placed(LocalDate date, Span span, long subjectId, String topic, String reason, Long replaces) {}

    /** Something that could not be placed, and why. */
    record Result(List<Placed> placed, List<String> notes) {}

    // ---- Free time ----

    private static int m(LocalTime t) { return t.toSecondOfDay() / 60; }
    private static LocalTime t(int minutes) { return minutes >= 24 * 60 ? LocalTime.MAX : LocalTime.ofSecondOfDay(minutes * 60L); }

    /** Free stretches of the study window on [date], keeping a gap around everything busy, starting no earlier than [notBefore]. */
    static List<Span> free(Availability a, LocalDate date, List<Span> busy, LocalTime notBefore) {
        if (!a.studiesOn(date.getDayOfWeek())) return List.of();
        int from = m(a.from()), to = m(a.to());
        if (notBefore != null) from = Math.max(from, roundUp(m(notBefore)));
        var blocked = busy.stream().map(b -> new int[]{Math.max(0, m(b.start()) - GAP), Math.min(24 * 60, m(b.end()) + GAP)})
                .sorted(Comparator.comparingInt(b -> b[0])).toList();
        var out = new ArrayList<Span>();
        int at = from;
        for (int[] b : blocked) {
            if (b[1] <= at) continue;
            if (b[0] > at) out.add(new Span(t(at), t(Math.min(b[0], to))));
            at = Math.max(at, b[1]);
            if (at >= to) break;
        }
        if (at < to) out.add(new Span(t(at), t(to)));
        return out.stream().filter(s -> s.end().isAfter(s.start())).toList();
    }

    private static int roundUp(int minutes) { return (minutes + 4) / 5 * 5; }

    /** Back-to-back session slots of [length] in each free stretch, with a break after every [breakAfter] sessions. */
    static List<Span> slots(List<Span> free, int length, int breakMinutes, int breakAfter) {
        var out = new ArrayList<Span>();
        for (Span f : free) {
            int at = m(f.start()), end = m(f.end()), count = 0;
            while (at + length <= end) {
                out.add(new Span(t(at), t(at + length)));
                at += length;
                if (++count % Math.max(1, breakAfter) == 0) at += breakMinutes;
            }
        }
        return out;
    }

    /** Slots in the order the student likes to study: morning first, evening first, around 14:00, or simply earliest. */
    static List<Span> byPreference(List<Span> slots, String timeOfDay) {
        Comparator<Span> order = switch (timeOfDay == null ? "ANY" : timeOfDay) {
            case "EVENING" -> Comparator.comparing(Span::start).reversed();
            case "AFTERNOON" -> Comparator.comparingInt((Span s) -> Math.abs(m(s.start()) - 14 * 60)).thenComparing(Span::start);
            default -> Comparator.comparing(Span::start);
        };
        return slots.stream().sorted(order).toList();
    }

    // ---- Sharing time between subjects ----

    /** The subject that is furthest behind its share, avoiding a third session of one subject a day and repeats in a row. */
    static Need choose(List<Need> needs, Map<Long, Integer> allocated, Map<Long, Integer> today, Long previous, int length) {
        Need best = null;
        double bestScore = -1;
        for (boolean allowRepeat : new boolean[]{false, true}) {
            for (Need n : needs) {
                if (n.weight() <= 0 || today.getOrDefault(n.subjectId(), 0) >= MAX_SUBJECT_SESSIONS_A_DAY) continue;
                if (!allowRepeat && Objects.equals(previous, n.subjectId())) continue;
                double score = n.weight() / (allocated.getOrDefault(n.subjectId(), 0) + length);
                if (score > bestScore + 1e-9 || (Math.abs(score - bestScore) <= 1e-9 && best != null && n.code().compareTo(best.code()) < 0)) {
                    best = n;
                    bestScore = score;
                }
            }
            if (best != null) return best;
        }
        return null;
    }

    private static String nextTopic(Need n, Map<Long, Integer> used) {
        if (n.topics().isEmpty()) return "";
        int i = used.merge(n.subjectId(), 1, Integer::sum) - 1;
        return n.topics().get(i % n.topics().size());
    }

    // ---- Plans ----

    /**
     * A plan for the days [from, to]: each study day is filled up to the daily target (and the week up to the weekly
     * target), counting what is already planned, with sessions of the student's length in their preferred time of day.
     */
    static Result week(Settings s, List<Need> needs, Map<LocalDate, DayState> days, LocalDate from, LocalDate to,
                       ZonedDateTime now) {
        var placed = new ArrayList<Placed>();
        var notes = new ArrayList<String>();
        if (needs.isEmpty()) return new Result(placed, List.of("You have no subjects to plan yet."));
        var allocated = new HashMap<Long, Integer>();
        var topicsUsed = new HashMap<Long, Integer>();
        var weekLeft = new HashMap<LocalDate, Integer>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            LocalDate wk = StudyRules.weekStart(d);
            if (!weekLeft.containsKey(wk)) {
                int planned = 0;
                for (int i = 0; i < 7; i++) planned += days.getOrDefault(wk.plusDays(i), new DayState(List.of(), 0)).plannedMinutes();
                weekLeft.put(wk, s.weeklyTarget() - planned);
            }
            if (!s.availability().studiesOn(d.getDayOfWeek())) continue;
            DayState state = days.getOrDefault(d, new DayState(List.of(), 0));
            int need = Math.min(s.dailyTarget() - state.plannedMinutes(), weekLeft.get(wk));
            if (need < MIN_SESSION) continue;
            LocalTime notBefore = d.equals(now.toLocalDate()) ? now.toLocalTime().plusMinutes(GAP) : null;
            if (d.isBefore(now.toLocalDate())) continue;
            int length = s.sessionMinutes();
            int count = Math.max(1, Math.round((float) need / length));
            var chosen = byPreference(slots(free(s.availability(), d, state.busy(), notBefore), length, s.breakMinutes(),
                    s.breakAfter()), s.timeOfDay()).stream().limit(count).sorted(Comparator.comparing(Span::start)).toList();
            if (chosen.size() < count && chosen.size() * length < need)
                notes.add(d.format(DAY) + ": only " + chosen.size() * length + " of " + need + " minutes fit around your classes.");
            var today = new HashMap<Long, Integer>();
            Long previous = null;
            int added = 0;
            for (Span slot : chosen) {
                Need n = choose(needs, allocated, today, previous, length);
                if (n == null) break;
                placed.add(new Placed(d, slot, n.subjectId(), nextTopic(n, topicsUsed), n.reason(), null));
                allocated.merge(n.subjectId(), length, Integer::sum);
                today.merge(n.subjectId(), 1, Integer::sum);
                previous = n.subjectId();
                added += length;
            }
            weekLeft.merge(wk, -added, Integer::sum);
        }
        if (placed.isEmpty() && notes.isEmpty())
            notes.add("Your plan already meets your targets for these days, or no study days are left in them.");
        return new Result(placed, notes);
    }

    /** A missed session to move, with the last day it should happen by (an exam or deadline), if any. */
    record Missed(long sessionId, long subjectId, String code, String topic, LocalDate date, int minutes, LocalDate before,
                  String beforeWhat) {}

    /**
     * Rescheduling: each missed session (nearest deadline first) moves to the earliest day with room before its deadline (within
     * the next [days] days), in the student's preferred time of day. Nothing is moved until the student accepts.
     */
    static Result reschedule(Settings s, List<Missed> missed, Map<LocalDate, DayState> days, ZonedDateTime now, int horizon) {
        var placed = new ArrayList<Placed>();
        var notes = new ArrayList<String>();
        var extraBusy = new HashMap<LocalDate, List<Span>>();
        // The ones with the nearest deadline go first, then the oldest.
        var order = Comparator.comparing(Missed::before, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Missed::date).thenComparing(Missed::sessionId);
        for (Missed x : missed.stream().sorted(order).toList()) {
            LocalDate last = now.toLocalDate().plusDays(horizon);
            if (x.before() != null && x.before().minusDays(1).isBefore(last)) last = x.before().minusDays(1);
            Placed found = null;
            for (LocalDate d = now.toLocalDate(); !d.isAfter(last) && found == null; d = d.plusDays(1)) {
                var busy = new ArrayList<>(days.getOrDefault(d, new DayState(List.of(), 0)).busy());
                busy.addAll(extraBusy.getOrDefault(d, List.of()));
                LocalTime notBefore = d.equals(now.toLocalDate()) ? now.toLocalTime().plusMinutes(GAP) : null;
                var slot = byPreference(slots(free(s.availability(), d, busy, notBefore), x.minutes(), 0, 1), s.timeOfDay())
                        .stream().findFirst();
                if (slot.isPresent()) {
                    String reason = "Missed on " + x.date().format(DAY) + (x.before() == null ? "" : " · before " + x.beforeWhat()
                            + " on " + x.before().format(DAY));
                    found = new Placed(d, slot.get(), x.subjectId(), x.topic(), reason, x.sessionId());
                    extraBusy.computeIfAbsent(d, k -> new ArrayList<>()).add(slot.get());
                }
            }
            if (found != null) placed.add(found);
            else notes.add(x.code() + " from " + x.date().format(DAY) + ": no free " + x.minutes() + " minutes"
                    + (x.before() == null ? " in the next " + horizon + " days." : " before " + x.beforeWhat() + "."));
        }
        if (missed.isEmpty()) notes.add("You have no missed sessions to move.");
        return new Result(placed, notes);
    }

    /**
     * Exam revision for one subject: the open topics are spread over the study days left before the exam, with a
     * lighter review session on the last day. [targetMinutes] is the student's revision target (or one session a day).
     */
    static Result revision(Settings s, Need subject, LocalDate examDate, String examLabel, Integer targetMinutes,
                           Map<LocalDate, DayState> days, ZonedDateTime now) {
        var placed = new ArrayList<Placed>();
        var notes = new ArrayList<String>();
        var studyDays = new ArrayList<LocalDate>();
        for (LocalDate d = now.toLocalDate(); d.isBefore(examDate); d = d.plusDays(1))
            if (s.availability().studiesOn(d.getDayOfWeek())) studyDays.add(d);
        if (studyDays.isEmpty()) return new Result(placed, List.of("No study days are left before " + examLabel + "."));
        int length = s.sessionMinutes();
        int review = Math.min(length, 30);
        int total = targetMinutes != null ? targetMinutes : length * studyDays.size();
        int main = Math.max(0, total - review);
        int mainDays = Math.max(1, studyDays.size() - 1);
        int perDay = studyDays.size() == 1 ? 0 : Math.min(MAX_SUBJECT_SESSIONS_A_DAY, Math.max(1, Math.round((float) main / mainDays / length)));
        int sessionsWanted = studyDays.size() == 1 ? 0 : Math.max(1, Math.round((float) main / length));
        var topics = subject.topics();
        String reason = examLabel + " on " + examDate.format(DAY) + " (your date) · "
                + Duration.between(now.toLocalDate().atStartOfDay(), examDate.atStartOfDay()).toDays() + " days left";
        var slotsByDay = new ArrayList<Placed>();
        for (int i = 0; i < studyDays.size() - 1 && slotsByDay.size() < sessionsWanted; i++) {
            LocalDate d = studyDays.get(i);
            DayState state = days.getOrDefault(d, new DayState(List.of(), 0));
            LocalTime notBefore = d.equals(now.toLocalDate()) ? now.toLocalTime().plusMinutes(GAP) : null;
            var chosen = byPreference(slots(free(s.availability(), d, state.busy(), notBefore), length, s.breakMinutes(),
                    s.breakAfter()), s.timeOfDay()).stream().limit(Math.min(perDay, sessionsWanted - slotsByDay.size()))
                    .sorted(Comparator.comparing(Span::start)).toList();
            chosen.forEach(slot -> slotsByDay.add(new Placed(d, slot, subject.subjectId(), "", reason, null)));
        }
        // Topics in order over the sessions: several topics share a session when there are more topics than sessions.
        int n = slotsByDay.size();
        for (int i = 0; i < n; i++) {
            String topic = "Revision";
            if (!topics.isEmpty()) {
                int fromT = i * topics.size() / n, toT = Math.max(fromT + 1, (i + 1) * topics.size() / n);
                topic = String.join(", ", topics.subList(Math.min(fromT, topics.size() - 1), Math.min(toT, topics.size())));
                if (topic.length() > 160) topic = topic.substring(0, 157) + "...";
            }
            Placed p = slotsByDay.get(i);
            placed.add(new Placed(p.date(), p.span(), p.subjectId(), topic, p.reason(), null));
        }
        LocalDate lastDay = studyDays.getLast();
        DayState lastState = days.getOrDefault(lastDay, new DayState(List.of(), 0));
        LocalTime notBefore = lastDay.equals(now.toLocalDate()) ? now.toLocalTime().plusMinutes(GAP) : null;
        var reviewSlot = byPreference(slots(free(s.availability(), lastDay, lastState.busy(), notBefore), review, 0, 1),
                s.timeOfDay()).stream().findFirst();
        reviewSlot.ifPresent(slot -> placed.add(new Placed(lastDay, slot, subject.subjectId(),
                topics.isEmpty() ? "Light review" : "Light review of all topics", reason, null)));
        if (reviewSlot.isEmpty()) notes.add("No free time for a last review on " + lastDay.format(DAY) + ".");
        if (n < sessionsWanted) notes.add("Only " + n + " of " + sessionsWanted + " revision sessions fit before " + examLabel + ".");
        return new Result(placed, notes);
    }
}
