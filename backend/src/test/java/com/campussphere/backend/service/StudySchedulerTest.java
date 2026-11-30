package com.campussphere.backend.service;

import java.time.*;
import java.util.*;

import com.campussphere.backend.service.StudyRules.Availability;
import com.campussphere.backend.service.StudyRules.Span;
import com.campussphere.backend.service.StudyScheduler.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The plan maker's fixed rules: free time, slot order, sharing time between subjects, rescheduling and revision. */
class StudySchedulerTest {
    static final ZoneId ZONE = ZoneId.of("Asia/Kolkata");
    static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZONE); // Tuesday 10:00
    static final LocalDate TUE = NOW.toLocalDate(), WED = TUE.plusDays(1), THU = TUE.plusDays(2), SUN = LocalDate.of(2026, 12, 6);
    static final Availability WEEKDAYS_16_21 = new Availability(0b0011111, LocalTime.parse("16:00"), LocalTime.parse("21:00"));
    static Span span(String a, String b) { return new Span(LocalTime.parse(a), LocalTime.parse(b)); }
    static Settings settings(int daily, int weekly, String timeOfDay) {
        return new Settings(WEEKDAYS_16_21, timeOfDay, 45, 10, 2, daily, weekly);
    }
    static Need need(long id, String code, double weight) { return new Need(id, code, weight, code + " reason", List.of()); }

    @Test void freeTimeKeepsAGapAroundClassesAndSessions() {
        var free = StudyScheduler.free(WEEKDAYS_16_21, WED, List.of(span("15:00", "16:30"), span("18:00", "18:45")), null);
        assertEquals(List.of(span("16:40", "17:50"), span("18:55", "21:00")), free);
        assertTrue(StudyScheduler.free(WEEKDAYS_16_21, SUN, List.of(), null).isEmpty(), "Sunday is not a study day");
        assertEquals(List.of(span("17:15", "21:00")), StudyScheduler.free(WEEKDAYS_16_21, WED, List.of(), LocalTime.parse("17:12")),
                "not before now, rounded up to 5 minutes");
        assertTrue(StudyScheduler.free(WEEKDAYS_16_21, WED, List.of(span("15:00", "22:00")), null).isEmpty());
    }

    @Test void slotsArePackedWithABreakAfterEverySecondSession() {
        var slots = StudyScheduler.slots(List.of(span("17:10", "21:00")), 45, 10, 2);
        assertEquals(List.of(span("17:10", "17:55"), span("17:55", "18:40"), span("18:50", "19:35"), span("19:35", "20:20")), slots);
        assertEquals(span("19:35", "20:20"), StudyScheduler.byPreference(slots, "EVENING").getFirst());
        assertEquals(span("17:10", "17:55"), StudyScheduler.byPreference(slots, "MORNING").getFirst());
    }

    @Test void aWeekPlanFillsTheDailyTargetAroundClassesAndExistingSessions() {
        var days = new HashMap<LocalDate, DayState>();
        days.put(WED, new DayState(List.of(span("16:00", "17:00")), 0));                     // a class
        days.put(THU, new DayState(List.of(span("19:00", "19:45")), 45));                   // already 45 min planned
        var result = StudyScheduler.week(settings(90, 1000, "ANY"), List.of(need(1, "DB101", 1), need(2, "JAVA101", 1)),
                days, WED, THU, NOW);
        var wed = result.placed().stream().filter(p -> p.date().equals(WED)).toList();
        var thu = result.placed().stream().filter(p -> p.date().equals(THU)).toList();
        assertEquals(2, wed.size(), "90 minutes = two 45-minute sessions");
        assertEquals(1, thu.size(), "45 already planned, so one more");
        for (Placed p : result.placed()) {
            var busy = days.get(p.date()).busy();
            assertTrue(busy.stream().noneMatch(b -> b.overlaps(p.span())), "never on a class or session: " + p);
            assertFalse(p.span().start().isBefore(LocalTime.parse("16:00")) || p.span().end().isAfter(LocalTime.parse("21:00")),
                    "only in study hours");
        }
        assertEquals(LocalTime.parse("17:10"), wed.getFirst().span().start(), "10 minutes after the class");
        assertNotEquals(wed.get(0).subjectId(), wed.get(1).subjectId(), "not the same subject twice in a row");
    }

    @Test void theWeeklyTargetAndPastTimesAreRespected() {
        var result = StudyScheduler.week(settings(90, 180, "EVENING"), List.of(need(1, "DB101", 1)), Map.of(), TUE, SUN,
                NOW.withHour(20).withMinute(0));
        int total = result.placed().stream().mapToInt(p -> p.span().minutes()).sum();
        assertTrue(total <= 180 + 45, "stops at the weekly target: " + total);
        assertTrue(result.placed().stream().noneMatch(p -> p.date().equals(SUN) || p.date().getDayOfWeek() == DayOfWeek.SATURDAY));
        assertTrue(result.placed().stream().filter(p -> p.date().equals(TUE)).allMatch(p -> !p.span().start().isBefore(LocalTime.parse("20:10"))),
                "nothing before now + 10 minutes today");
        assertTrue(result.placed().stream().filter(p -> p.date().equals(WED)).count() <= 2, "at most two sessions of one subject a day");
    }

    @Test void moreWeightMeansMoreTime() {
        var result = StudyScheduler.week(settings(90, 2000, "ANY"),
                List.of(need(1, "DB101", 3), need(2, "JAVA101", 1), need(3, "PY101", 1)), Map.of(), WED, LocalDate.of(2026, 12, 4), NOW);
        var count = new HashMap<Long, Long>();
        result.placed().forEach(p -> count.merge(p.subjectId(), 1L, Long::sum));
        assertTrue(count.get(1L) > count.getOrDefault(2L, 0L) && count.get(1L) > count.getOrDefault(3L, 0L), count.toString());
        assertTrue(count.containsKey(2L) && count.containsKey(3L), "every subject still gets some time: " + count);
        assertTrue(result.placed().stream().allMatch(p -> p.reason().endsWith("reason")), "every session says why");
    }

    @Test void missedSessionsMoveToTheEarliestFreeTimeBeforeTheirDeadline() {
        // The older JAVA101 session has no deadline and would fill Wednesday; DB101 is due Thursday, so it goes first.
        var missed = List.of(new Missed(50, 1, "DB101", "Joins", TUE.minusDays(1), 45, THU, "assignment “ER”"),
                new Missed(51, 2, "JAVA101", "", TUE.minusDays(2), 300, null, null),
                new Missed(52, 3, "PY101", "", TUE.minusDays(3), 360, null, null));
        var days = Map.of(TUE, new DayState(List.of(span("16:00", "21:00")), 0));        // today is full
        var result = StudyScheduler.reschedule(settings(90, 1000, "ANY"), missed, days, NOW, 7);
        Placed db = result.placed().stream().filter(p -> p.replaces() == 50L).findFirst().orElseThrow();
        assertEquals(WED, db.date(), "today is full, so tomorrow, still before Thursday's deadline");
        assertEquals("Joins", db.topic());
        assertTrue(db.reason().contains("before assignment"));
        Placed java = result.placed().stream().filter(p -> p.replaces() == 51L).findFirst().orElseThrow();
        assertTrue(java.date().isAfter(WED), "Wednesday already has DB101: " + java);
        assertTrue(result.placed().stream().noneMatch(p -> p.replaces() == 52L));
        assertEquals(1, result.notes().size(), "6 hours never fit in a 5-hour study window: " + result.notes());
    }

    @Test void revisionSpreadsTopicsAndEndsWithALightReview() {
        var java = new Need(2, "JAVA101", 1, "", List.of("Streams", "Generics", "Collections"));
        LocalDate exam = LocalDate.of(2026, 12, 7); // Monday; study days left: Tue to Fri
        var result = StudyScheduler.revision(settings(90, 1000, "ANY"), java, exam, "Mid-sem", null, Map.of(), NOW);
        assertTrue(result.placed().stream().allMatch(p -> p.date().isBefore(exam)), "nothing on or after the exam day");
        assertTrue(result.placed().stream().allMatch(p -> p.subjectId() == 2));
        Placed review = result.placed().getLast();
        assertEquals(LocalDate.of(2026, 12, 4), review.date(), "last study day before the exam");
        assertEquals("Light review of all topics", review.topic());
        assertTrue(review.span().minutes() <= 30);
        var topics = result.placed().stream().limit(result.placed().size() - 1).map(Placed::topic).toList();
        assertTrue(String.join(",", topics).contains("Streams") && String.join(",", topics).contains("Collections"), topics.toString());
        assertTrue(review.reason().contains("(your date)"), "never presented as an official date");
        var none = StudyScheduler.revision(settings(90, 1000, "ANY"), java, TUE, "Mid-sem", null, Map.of(), NOW);
        assertTrue(none.placed().isEmpty());
        assertEquals(List.of("No study days are left before Mid-sem."), none.notes());
    }

    @Test void aRevisionTargetSetsHowMuchIsPlanned() {
        var java = new Need(2, "JAVA101", 1, "", List.of());
        LocalDate exam = LocalDate.of(2026, 12, 7);
        var result = StudyScheduler.revision(settings(90, 1000, "ANY"), java, exam, "Mid-sem", 120, Map.of(), NOW);
        int main = result.placed().stream().limit(result.placed().size() - 1).mapToInt(p -> p.span().minutes()).sum();
        assertEquals(90, main, "120 minutes wanted: 30-minute review plus two 45-minute sessions");
        assertEquals("Revision", result.placed().getFirst().topic(), "no topics yet: plain revision, nothing invented");
    }
}
