package com.campussphere.backend.service;

import java.time.*;
import java.util.*;
import java.util.regex.*;

/**
 * The study assistant's fixed rules for understanding a message: what the student wants (the intent), and the
 * subject, dates, times, length and title in it. No database and no AI: the result is only a reading of the text.
 * Everything it finds is checked again by the planner before anything is proposed, and nothing changes until the
 * student confirms.
 */
final class StudyAssistantParser {
    private StudyAssistantParser() {}

    enum Intent { CREATE, MOVE, DELETE, CANCEL, SHOW_DAY, SHOW_WEEK, TODAY_ADVICE, PROGRESS, PLAN_WEEK, RESCHEDULE, EXAM,
        NEXT_EXAM, MORE_TIME, GOAL, HELP, UNKNOWN }

    /** What the parser knows about the student: today, now, their study hours and their own subjects. */
    record Context(LocalDate today, LocalTime now, LocalTime studyFrom, LocalTime studyTo, List<StudyPlanner.Subject> subjects) {}

    /**
     * The reading of one message. [subjectIds] has every subject mentioned (more than one means "which one?").
     * [date]/[time]/[endTime] describe the session meant; for a move, [toDate]/[toTime] are where it should go.
     */
    record Parsed(Intent intent, List<Long> subjectIds, LocalDate date, LocalTime time, LocalTime endTime, LocalDate toDate,
                  LocalTime toTime, Integer minutes, Long sessionId, String title) {
        Long subjectId() { return subjectIds.size() == 1 ? subjectIds.getFirst() : null; }
    }

    private static final Map<String, Integer> NUMBERS = Map.ofEntries(Map.entry("a", 1), Map.entry("an", 1),
            Map.entry("one", 1), Map.entry("two", 2), Map.entry("three", 3), Map.entry("four", 4), Map.entry("five", 5),
            Map.entry("six", 6), Map.entry("seven", 7), Map.entry("eight", 8), Map.entry("nine", 9), Map.entry("ten", 10),
            Map.entry("eleven", 11), Map.entry("twelve", 12), Map.entry("fourteen", 14), Map.entry("fifteen", 15),
            Map.entry("twenty", 20), Map.entry("thirty", 30));
    private static final String NUM = "(\\d+|a|an|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|fourteen|fifteen|twenty|thirty)";
    private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");
    private static final List<String> DAYS = List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun");
    /** Words that are part of commands or dates, never a subject name. */
    private static final Set<String> STOP = Set.of("add", "create", "schedule", "plan", "plans", "make", "move", "shift",
            "change", "reschedule", "delete", "remove", "cancel", "show", "what", "whats", "list", "study", "studying",
            "session", "sessions", "my", "me", "for", "at", "on", "in", "to", "from", "the", "a", "an", "today", "tonight",
            "tomorrow", "yesterday", "week", "weekly", "exam", "exams", "test", "goal", "goals", "give", "more", "time",
            "next", "prepare", "progress", "subject", "subjects", "revision", "revise", "missed", "adjust", "hour", "hours",
            "min", "mins", "minute", "minutes", "and", "is", "of", "please", "i", "it", "this", "that", "day", "days",
            "should", "new", "with", "by", "have", "has", "am", "pm", "can", "you", "will", "need", "want", "do", "unit",
            "until", "till", "after", "before", "mid", "sem", "semester", "half", "extra", "focus", "how", "doing",
            "wise", "set", "put", "book", "postpone", "push", "see", "view", "display", "all", "any", "help", "hi",
            "hello", "hey", "be", "about", "up", "out", "lot", "some", "much", "work", "learn", "read");

    static String normalize(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replace('’', '\'').replace('–', '-')
                .replace('—', '-').replaceAll("\\s+", " ").strip();
    }

    private static boolean has(String t, String regex) { return Pattern.compile(regex).matcher(t).find(); }

    // ---- Subjects ----

    /** Subjects mentioned by code (JAVA101), code letters (java, db, dbms), or a word of the name only one subject has. */
    static List<Long> subjects(String t, List<StudyPlanner.Subject> subjects) {
        var nameWords = new HashMap<String, Integer>();
        for (var s : subjects)
            for (String w : new HashSet<>(Arrays.asList(normalize(s.name()).split("[^a-z0-9+#]+"))))
                if (w.length() >= 3 && !STOP.contains(w)) nameWords.merge(w, 1, Integer::sum);
        var found = new LinkedHashSet<Long>();
        var tokens = Arrays.stream(t.split("[^a-z0-9+#]+")).filter(w -> !w.isBlank() && !STOP.contains(w)).toList();
        // A full subject code (JAVA101) settles it, even when a looser word also matches another subject.
        var exact = subjects.stream().filter(s -> tokens.contains(normalize(s.code()).replaceAll("[^a-z0-9]", "")))
                .map(StudyPlanner.Subject::id).toList();
        if (!exact.isEmpty()) return exact;
        for (var s : subjects) {
            String code = normalize(s.code()).replaceAll("[^a-z0-9]", "");
            String letters = code.replaceAll("[0-9]+$", "");
            var words = Arrays.stream(normalize(s.name()).split("[^a-z0-9+#]+"))
                    .filter(w -> w.length() >= 3 && nameWords.getOrDefault(w, 0) == 1).toList();
            for (String tok : tokens) {
                boolean byCode = tok.equals(code) || (letters.length() >= 2 && (tok.equals(letters)
                        || (tok.startsWith(letters) && tok.length() <= letters.length() + 2 && !MONTHS.contains(tok.substring(0, 3 > tok.length() ? tok.length() : 3)))));
                boolean byName = words.contains(tok) || (tok.length() >= 4 && words.stream().anyMatch(w -> w.startsWith(tok)));
                if (byCode || byName) { found.add(s.id()); break; }
            }
        }
        return List.copyOf(found);
    }

    // ---- Dates ----

    record Found<T>(T value, int start, int end) {}

    static List<Found<LocalDate>> dates(String t, LocalDate today) {
        var out = new ArrayList<Found<LocalDate>>();
        Matcher m = Pattern.compile("\\bday after tomorrow\\b").matcher(t);
        while (m.find()) out.add(new Found<>(today.plusDays(2), m.start(), m.end()));
        m = Pattern.compile("\\b(today|tonight|tomorrow|tmrw|tmr|yesterday)('s)?\\b").matcher(t);
        while (m.find()) {
            if (overlaps(out, m.start(), m.end())) continue;
            int shift = switch (m.group(1)) { case "today", "tonight" -> 0; case "yesterday" -> -1; default -> 1; };
            out.add(new Found<>(today.plusDays(shift), m.start(), m.end()));
        }
        m = Pattern.compile("\\b(next |this |on |coming )?(mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)(day|nesday|sday|urday|rsday)?\\b").matcher(t);
        while (m.find()) {
            int target = DAYS.indexOf(m.group(2).substring(0, 3)) + 1;
            int diff = (target - today.getDayOfWeek().getValue() + 7) % 7;
            if (m.group(1) != null && m.group(1).equals("next ") && diff == 0) diff = 7;
            out.add(new Found<>(today.plusDays(diff), m.start(), m.end()));
        }
        m = Pattern.compile("\\bin " + NUM + " (day|days|week|weeks)\\b").matcher(t);
        while (m.find()) {
            int n = number(m.group(1));
            out.add(new Found<>(today.plusDays(m.group(2).startsWith("week") ? 7L * n : n), m.start(), m.end()));
        }
        m = Pattern.compile("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b").matcher(t);
        while (m.find()) {
            try { out.add(new Found<>(LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))), m.start(), m.end())); }
            catch (DateTimeException ignored) { }
        }
        m = Pattern.compile("\\b(\\d{1,2})(st|nd|rd|th)?( of)? (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\b").matcher(t);
        while (m.find()) addDayMonth(out, today, Integer.parseInt(m.group(1)), MONTHS.indexOf(m.group(4)) + 1, m.start(), m.end());
        m = Pattern.compile("\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]* (\\d{1,2})(st|nd|rd|th)?\\b").matcher(t);
        while (m.find()) if (!overlaps(out, m.start(), m.end()))
            addDayMonth(out, today, Integer.parseInt(m.group(2)), MONTHS.indexOf(m.group(1)) + 1, m.start(), m.end());
        m = Pattern.compile("\\b(\\d{1,2})/(\\d{1,2})(/(\\d{2,4}))?\\b").matcher(t);
        while (m.find()) addDayMonth(out, today, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), m.start(), m.end());
        out.sort(Comparator.comparingInt(Found::start));
        return out;
    }

    private static void addDayMonth(List<Found<LocalDate>> out, LocalDate today, int day, int month, int start, int end) {
        try {
            LocalDate d = LocalDate.of(today.getYear(), month, day);
            if (d.isBefore(today.minusDays(30))) d = d.plusYears(1);
            out.add(new Found<>(d, start, end));
        } catch (DateTimeException ignored) { }
    }

    private static boolean overlaps(List<? extends Found<?>> found, int start, int end) {
        return found.stream().anyMatch(f -> start < f.end() && f.start() < end);
    }

    static int number(String word) {
        return NUMBERS.containsKey(word) ? NUMBERS.get(word) : Integer.parseInt(word);
    }

    // ---- Times ----

    /** A bare hour (no am/pm): the reading inside the student's study hours, else afternoon for 1-7, morning for 8-11. */
    static LocalTime bareHour(int hour, int minute, LocalTime from, LocalTime to) {
        if (hour == 0 || hour >= 12) return LocalTime.of(hour % 24, minute);
        LocalTime am = LocalTime.of(hour, minute), pm = LocalTime.of(hour + 12, minute);
        boolean amIn = !am.isBefore(from) && am.isBefore(to), pmIn = !pm.isBefore(from) && pm.isBefore(to);
        if (pmIn && !amIn) return pm;
        if (amIn && !pmIn) return am;
        return hour <= 7 ? pm : am;
    }

    private static LocalTime withMeridiem(int hour, int minute, String meridiem) {
        if (hour < 1 || hour > 12 || minute > 59) return null;
        boolean pm = meridiem.startsWith("p");
        return LocalTime.of(pm ? (hour % 12) + 12 : hour % 12, minute);
    }

    static List<Found<LocalTime>> times(String t, LocalTime from, LocalTime to) {
        var out = new ArrayList<Found<LocalTime>>();
        // A range sharing one am/pm: "6-7pm", "6 to 7 pm".
        Matcher m = Pattern.compile("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(?:-|to|till|until)\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)").matcher(t);
        while (m.find()) {
            String mer = m.group(5);
            LocalTime end = withMeridiem(Integer.parseInt(m.group(3)), m.group(4) == null ? 0 : Integer.parseInt(m.group(4)), mer);
            LocalTime start = withMeridiem(Integer.parseInt(m.group(1)), m.group(2) == null ? 0 : Integer.parseInt(m.group(2)), mer);
            if (start == null || end == null) continue;
            if (!start.isBefore(end) && mer.startsWith("p")) start = withMeridiem(Integer.parseInt(m.group(1)), m.group(2) == null ? 0 : Integer.parseInt(m.group(2)), "am");
            out.add(new Found<>(start, m.start(1), m.end(2) > 0 ? m.end(2) : m.end(1)));
            out.add(new Found<>(end, m.start(3), m.end()));
        }
        m = Pattern.compile("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.)").matcher(t);
        while (m.find()) {
            if (overlaps(out, m.start(), m.end())) continue;
            LocalTime v = withMeridiem(Integer.parseInt(m.group(1)), m.group(2) == null ? 0 : Integer.parseInt(m.group(2)), m.group(3));
            if (v != null) out.add(new Found<>(v, m.start(), m.end()));
        }
        m = Pattern.compile("\\b(\\d{1,2}):(\\d{2})\\b").matcher(t);
        while (m.find()) {
            if (overlaps(out, m.start(), m.end())) continue;
            int h = Integer.parseInt(m.group(1)), min = Integer.parseInt(m.group(2));
            if (h > 23 || min > 59) continue;
            out.add(new Found<>(h >= 13 || h == 0 ? LocalTime.of(h, min) : bareHour(h, min, from, to), m.start(), m.end()));
        }
        m = Pattern.compile("\\b(at|from|to|till|until|around|by) (\\d{1,2})\\b(?!\\s*(?:/|-\\d|:|day|days|week|weeks|min|mins|minute|minutes|hour|hours|hrs|h\\b|st\\b|nd\\b|rd\\b|th\\b|of\\b|jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec))").matcher(t);
        while (m.find()) {
            if (overlaps(out, m.start(2), m.end(2))) continue;
            int h = Integer.parseInt(m.group(2));
            if (h > 23) continue;
            out.add(new Found<>(bareHour(h, 0, from, to), m.start(2), m.end(2)));
        }
        if (has(t, "\\bnoon\\b")) { Matcher n = Pattern.compile("\\bnoon\\b").matcher(t); n.find(); out.add(new Found<>(LocalTime.NOON, n.start(), n.end())); }
        out.sort(Comparator.comparingInt(Found::start));
        return out;
    }

    /** "for one hour", "for 45 minutes", "half an hour", "1.5 hours", "an hour and a half", "1 hour 30 minutes". */
    static Integer minutes(String t) {
        if (has(t, "\\bhalf an hour\\b")) return 30;
        if (has(t, "\\b(an|one|1) hour and a half\\b|\\b(one|1) and a half hours?\\b")) return 90;
        Matcher m = Pattern.compile("\\b(\\d+(?:\\.\\d+)?|" + NUM.substring(1, NUM.length() - 1) + ")\\s*(?:hours?|hrs?|h)\\b(?:\\s*(?:and\\s*)?(\\d+)\\s*(?:minutes?|mins?|m)\\b)?").matcher(t);
        if (m.find()) {
            double h = m.group(1).matches("[\\d.]+") ? Double.parseDouble(m.group(1)) : number(m.group(1));
            return (int) Math.round(h * 60) + (m.group(2) == null ? 0 : Integer.parseInt(m.group(2)));
        }
        m = Pattern.compile("\\b(\\d+)\\s*(?:minutes?|mins?|m)\\b").matcher(t);
        if (m.find()) return Integer.parseInt(m.group(1));
        return null;
    }

    // ---- Intent ----

    private static final String SHOW = "\\b(show|see|view|list|display|what's on|whats on|what is on|what do i have|what have i got)\\b";

    static Intent intent(String t, boolean subject, boolean time) {
        if (t.isEmpty() || has(t, "^(help|hi|hello|hey|start)\\W*$") || has(t, "what can you do|how do i use|\\bhelp\\b")) return Intent.HELP;
        if (has(t, "\\bmissed\\b") || has(t, "\\badjust (my )?(schedule|plan)\\b") || has(t, "\\bcatch up\\b")) return Intent.RESCHEDULE;
        if (has(t, "\\bgoals?\\b") && has(t, "\\b(add|create|new|set|make)\\b")) return Intent.GOAL;
        if (has(t, "\\bnext exam\\b|\\bupcoming exam\\b")) return Intent.NEXT_EXAM;
        if (has(t, "\\b(exam|exams|test)\\b|\\brevision plan\\b|\\brevise for\\b")) return Intent.EXAM;
        if (has(t, "\\b(more|extra) time\\b|\\bfocus (more )?on\\b|\\bprioriti[sz]e\\b")) return Intent.MORE_TIME;
        if (has(t, "\\bprogress\\b|how am i doing|subject[- ]?wise")) return Intent.PROGRESS;
        if (has(t, "what should i (study|do|learn)|what to study|suggest")) return Intent.TODAY_ADVICE;
        if (!has(t, SHOW) && has(t, "\\b(create|make|generate|build|plan|prepare|give me)\\b") && has(t, "\\b(week|weekly)\\b")) return Intent.PLAN_WEEK;
        if (has(t, "^plan my (week|days?)\\b|\\bplan (for )?(the|this|next) week\\b")) return Intent.PLAN_WEEK;
        if (has(t, SHOW)) return has(t, "\\b(week|weekly)\\b") ? Intent.SHOW_WEEK : Intent.SHOW_DAY;
        if (has(t, "\\b(move|shift|reschedule|postpone|push|change)\\b")) return Intent.MOVE;
        if (has(t, "\\b(delete|remove)\\b")) return Intent.DELETE;
        if (has(t, "\\bcancel\\b")) return Intent.CANCEL;
        if (has(t, "\\b(add|create|schedule|book|put|plan|study|block)\\b") || (subject && time)) return Intent.CREATE;
        return Intent.UNKNOWN;
    }

    // ---- Whole message ----

    static Parsed parse(String text, Context c) {
        String t = normalize(text);
        var subjectIds = subjects(t, c.subjects());
        var dates = dates(t, c.today());
        var times = times(t, c.studyFrom(), c.studyTo());
        Integer minutes = minutes(t);
        Long sessionId = null;
        Matcher ref = Pattern.compile("\\bsession (?:#|no\\.? ?)?(\\d{1,12})\\b|#(\\d{1,12})\\b").matcher(t);
        if (ref.find()) sessionId = Long.parseLong(ref.group(1) != null ? ref.group(1) : ref.group(2));
        Intent intent = intent(t, !subjectIds.isEmpty(), !times.isEmpty());

        LocalDate date = null, toDate = null;
        LocalTime time = null, end = null, toTime = null;
        if (intent == Intent.MOVE) {
            // Before the first " to " is the session as it is now; after it is where it should go.
            Matcher to = Pattern.compile("\\b(to|until|till)\\b").matcher(t);
            int split = to.find() ? to.start() : Integer.MAX_VALUE;
            for (var d : dates) { if (d.start() > split) { if (toDate == null) toDate = d.value(); } else if (date == null) date = d.value(); }
            for (var x : times) { if (x.start() > split) { if (toTime == null) toTime = x.value(); } else if (time == null) time = x.value(); }
        } else {
            if (!dates.isEmpty()) date = dates.getFirst().value();
            if (!times.isEmpty()) time = times.getFirst().value();
            if (times.size() >= 2 && times.get(1).value().isAfter(time)) end = times.get(1).value();
        }
        String title = null;
        if (intent == Intent.GOAL) {
            Matcher g = Pattern.compile("\\bgoals?\\b\\s*(?::|-|to|of|that|called)?\\s*(.+)$").matcher(t);
            if (g.find()) {
                String raw = text.strip();
                int at = raw.toLowerCase(Locale.ROOT).replace('’', '\'').indexOf(g.group(1).substring(0, Math.min(5, g.group(1).length())));
                String found = at >= 0 ? raw.substring(at) : g.group(1);
                found = found.replaceAll("(?i)\\s+by\\s+.*$", "").replaceAll("[.!]+$", "").strip();
                if (!found.isBlank()) title = found.length() > 160 ? found.substring(0, 160) : found;
            }
        }
        return new Parsed(intent, subjectIds, date, time, end, toDate, toTime, minutes, sessionId, title);
    }

}
