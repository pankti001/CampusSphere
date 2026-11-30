package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

/**
 * The study planner's fixed rules, with no database and no AI: time windows, clashes with the college timetable and
 * other sessions, the student's own study hours, and minute totals. The AI never does these sums.
 */
final class StudyRules {
    private StudyRules() {}

    static final int MAX_DAYS_AHEAD = 180;

    /** A time range on one day, used for lessons and sessions alike. */
    record Span(LocalTime start, LocalTime end) {
        boolean overlaps(Span other) { return start.isBefore(other.end) && other.start.isBefore(end); }
        int minutes() { return (int) Duration.between(start, end).toMinutes(); }
    }

    /** The study hours a student set: which weekdays (bit 0 = Monday) and the daily window. */
    record Availability(int days, LocalTime from, LocalTime to) {
        boolean studiesOn(DayOfWeek day) { return (days & (1 << (day.getValue() - 1))) != 0; }
    }

    /** An advisory note: the student may keep the session anyway. */
    static List<String> availabilityWarnings(Availability availability, LocalDate date, Span span) {
        var warnings = new ArrayList<String>();
        if (!availability.studiesOn(date.getDayOfWeek()))
            warnings.add("This is on a day you didn't choose for studying.");
        if (span.start().isBefore(availability.from()) || span.end().isAfter(availability.to()))
            warnings.add("This is outside your study hours (" + availability.from() + "–" + availability.to() + ").");
        return warnings;
    }

    /** After the semester's last day students may still revise (for example for exams), so this only needs their OK. */
    static List<String> semesterWarnings(LocalDate date, LocalDate lastDay) {
        return lastDay != null && date.isAfter(lastDay)
                ? List.of("This is after your semester ends (" + lastDay + ").") : List.of();
    }

    /** Times that can't be used at all; returns why, or nothing when the time is fine. */
    static List<String> timeProblems(LocalDate date, Span span, ZonedDateTime now) {
        var problems = new ArrayList<String>();
        if (!span.end().isAfter(span.start())) problems.add("The end time must be after the start time.");
        else if (span.minutes() < 10) problems.add("A session needs at least 10 minutes.");
        else if (span.minutes() > 360) problems.add("A session can be at most 6 hours.");
        ZonedDateTime starts = date.atTime(span.start()).atZone(now.getZone());
        if (starts.isBefore(now.minusMinutes(1))) problems.add("The start time has already passed.");
        if (date.isAfter(now.toLocalDate().plusDays(MAX_DAYS_AHEAD))) problems.add("Plan at most 180 days ahead.");
        return problems;
    }

    /** A named clash, e.g. a lesson or another study session at the same time. */
    record Clash(String kind, String what, LocalTime start, LocalTime end) {}

    static List<Clash> clashes(Span span, List<Clash> busy) {
        return busy.stream().filter(b -> span.overlaps(new Span(b.start(), b.end()))).toList();
    }

    /** Monday of the week containing [date]. */
    static LocalDate weekStart(LocalDate date) { return date.minusDays(date.getDayOfWeek().getValue() - 1L); }

    /** Minutes of the day window left after removing busy times (lessons and sessions); never below zero. */
    static int freeMinutes(Availability availability, LocalDate date, List<Span> busy) {
        if (!availability.studiesOn(date.getDayOfWeek())) return 0;
        Span window = new Span(availability.from(), availability.to());
        var cut = busy.stream().filter(window::overlaps)
                .map(b -> new Span(max(b.start(), window.start()), min(b.end(), window.end())))
                .sorted(Comparator.comparing(Span::start)).toList();
        int used = 0;
        LocalTime reach = window.start();
        for (Span b : cut) {
            LocalTime from = max(b.start(), reach);
            if (b.end().isAfter(from)) { used += new Span(from, b.end()).minutes(); reach = b.end(); }
        }
        return Math.max(0, window.minutes() - used);
    }

    /** Planned time counts every session that isn't cancelled; completed time is only what the student marked done. */
    static int plannedMinutes(List<SessionTime> sessions) {
        return sessions.stream().filter(s -> !s.status().equals("CANCELLED")).mapToInt(SessionTime::plannedMinutes).sum();
    }

    static int completedMinutes(List<SessionTime> sessions) {
        return sessions.stream().filter(s -> s.status().equals("COMPLETED") && s.actualMinutes() != null)
                .mapToInt(SessionTime::actualMinutes).sum();
    }

    record SessionTime(String status, int plannedMinutes, Integer actualMinutes) {}

    /** Which status changes a student may make, and when. */
    static String next(String action, String from, Instant startsAt, Instant now) {
        return switch (action) {
            case "START" -> from.equals("PLANNED") && !now.isBefore(startsAt.minus(Duration.ofMinutes(30))) ? "IN_PROGRESS" : null;
            case "COMPLETE" -> from.equals("PLANNED") || from.equals("IN_PROGRESS") ? "COMPLETED" : null;
            case "MISS" -> (from.equals("PLANNED") || from.equals("IN_PROGRESS")) && !now.isBefore(startsAt) ? "MISSED" : null;
            case "CANCEL" -> from.equals("PLANNED") ? "CANCELLED" : null;
            default -> null;
        };
    }

    private static LocalTime max(LocalTime a, LocalTime b) { return a.isAfter(b) ? a : b; }
    private static LocalTime min(LocalTime a, LocalTime b) { return a.isBefore(b) ? a : b; }
}
