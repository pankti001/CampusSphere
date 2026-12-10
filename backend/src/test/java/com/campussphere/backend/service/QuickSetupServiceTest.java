package com.campussphere.backend.service;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import com.campussphere.backend.dto.QuickSetupInput;
import com.campussphere.backend.dto.QuickSetupInput.Entry;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.security.ApiError;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuickSetupServiceTest {
    private static final LocalDate DECEMBER = LocalDate.of(2026, 12, 10);

    @Test void onlyTheDepartmentNameIsNeededAndTheRestHasDefaults() {
        var plan = QuickSetupService.plan(input("  Computer   Science ", null, null, null, null, null, null), DECEMBER);
        assertEquals(new QuickSetupService.Named("Computer Science", "CS", false), plan.department());
        assertSame(plan.department(), plan.course(), "the department is also the course");
        assertEquals("2026-2027", plan.year());
        assertEquals(1, plan.semester());
        assertEquals(List.of(), plan.classes());
        assertEquals(List.of(), plan.subjects());
    }

    @Test void aSeparateCourseAndTypedCodesAreKept() {
        var plan = QuickSetupService.plan(new QuickSetupInput("Commerce", "com", "B.Com Honours", "bcom-h", "2025-2026", 3,
                List.of(new Entry("A", null), new Entry("Evening batch", "eve")),
                List.of(new Entry("Accounts 1", null))), DECEMBER);
        assertEquals(new QuickSetupService.Named("Commerce", "COM", true), plan.department());
        assertEquals(new QuickSetupService.Named("B.Com Honours", "BCOM-H", true), plan.course());
        assertEquals("2025-2026", plan.year());
        assertEquals(3, plan.semester());
        assertEquals(List.of(new QuickSetupService.Named("A", "A", false), new QuickSetupService.Named("Evening batch", "EVE", true)),
                plan.classes());
        assertEquals(List.of(new QuickSetupService.Named("Accounts 1", "A1", false)), plan.subjects());
    }

    @Test void aTypedCourseCodeWithoutACourseNameNamesTheCourseAfterTheDepartment() {
        var plan = QuickSetupService.plan(input("BCA", null, "bca-1", null, null, null, null), DECEMBER);
        assertEquals(new QuickSetupService.Named("BCA", "BCA-1", true), plan.course());
    }

    @Test void codesAreMadeLikeTheAppMakesThem() {
        assertEquals("CS", QuickSetupService.suggestedCode("Computer Science", "X"));
        assertEquals("JP1", QuickSetupService.suggestedCode("Java Programming 1", "X"));
        assertEquals("PHYSIC", QuickSetupService.suggestedCode("Physics", "X"));
        assertEquals("SUBJECT", QuickSetupService.suggestedCode("गणित", "SUBJECT"));
        assertEquals("FY-A", QuickSetupService.suggestedCode("fy-a", "X"));
        assertEquals("BSC_CS", QuickSetupService.suggestedCode("BSc_CS", "X"));
        assertEquals("BC", QuickSetupService.suggestedCode("B.Com", "X"));
        assertEquals("JP-2", QuickSetupService.numbered("JP", 2));
        assertEquals(30, QuickSetupService.numbered("A".repeat(30), 12).length());
        assertTrue(QuickSetupService.numbered("A".repeat(30), 12).endsWith("-12"));
    }

    @Test void theAcademicYearStartsInJune() {
        assertEquals("2025-2026", QuickSetupService.currentAcademicYear(LocalDate.of(2026, 5, 31)));
        assertEquals("2026-2027", QuickSetupService.currentAcademicYear(LocalDate.of(2026, 6, 1)));
    }

    @Test void badFormsAreRefusedBeforeAnythingIsWritten() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new QuickSetupService(jdbc);
        var admin = new Account(1L, true, false, Set.of("COLLEGE_ADMIN"), new CollegeScope(10L, true));
        for (var bad : List.of(
                input(" ", null, null, null, null, null, null),
                input("BCA", null, null, "2026-2028", null, null, null),
                input("BCA", null, null, "2026", null, null, null),
                input("BCA", null, null, null, 0, null, null),
                input("BCA", null, null, null, 100, null, null),
                input("BCA", "bad code!", null, null, null, null, null),
                input("BCA", null, null, null, null, List.of(new Entry("A", null), new Entry(" a ", null)), null),
                input("BCA", null, null, null, null, null, List.of(new Entry("", null))),
                input("BCA", null, null, null, null, Collections.nCopies(31, new Entry("A", null)), null),
                input("x".repeat(151), null, null, null, null, null, null)))
            assertEquals(ApiError.INVALID_REQUEST, assertThrows(ApiError.Failure.class, () -> service.create(admin, bad)).error());
        verifyNoInteractions(jdbc);
    }

    @Test void onlyAnActiveCollegeAdminCanUseIt() {
        var jdbc = mock(JdbcTemplate.class);
        var service = new QuickSetupService(jdbc);
        var form = input("BCA", null, null, null, null, null, null);
        var inactive = new Account(1L, true, false, Set.of("COLLEGE_ADMIN"), new CollegeScope(10L, false));
        var faculty = new Account(2L, true, false, Set.of("FACULTY"), new CollegeScope(10L, true));
        for (var account : new Account[]{null, inactive, faculty})
            assertEquals(ApiError.ACCESS_DENIED, assertThrows(ApiError.Failure.class, () -> service.create(account, form)).error());
        verifyNoInteractions(jdbc);
    }

    private static QuickSetupInput input(String department, String departmentCode, String courseCode, String year,
                                         Integer semester, List<Entry> classes, List<Entry> subjects) {
        return new QuickSetupInput(department, departmentCode, null, courseCode, year, semester, classes, subjects);
    }
}
