package com.campussphere.backend.service;

import java.util.List;

import com.campussphere.backend.dto.CollegeInput;
import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.CollegeSetupService.NewCollege;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** The Super Admin adds a college with its first College Admin in one step (one transaction). */
class CollegeSetupServiceTest {
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final PlatformAccess access = mock(PlatformAccess.class);
    final PlatformCollegeService colleges = mock(PlatformCollegeService.class);
    final PasswordEncoder encoder = mock(PasswordEncoder.class);
    final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    final SimpleTransactionStatus tx = new SimpleTransactionStatus();
    static final String START = "College-start-12";
    CollegeSetupService service;

    @BeforeEach void setup() {
        var proxy = new ProxyFactory(new CollegeSetupService(jdbc, access, colleges, encoder));
        proxy.addAdvice(new TransactionInterceptor(transactions, new AnnotationTransactionAttributeSource()));
        service = (CollegeSetupService) proxy.getProxy();
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenReturn(tx);
        when(access.requireCurrentSuperAdmin(null)).thenReturn(7L);
        when(colleges.create(null, new CollegeInput("HILL-TEST", " Hillview Test College ")))
                .thenReturn(new PlatformCollegeService.CollegeDetails(12, "HILL-TEST", "Hillview Test College", false, null, null));
        when(colleges.status(null, 12, true))
                .thenReturn(new PlatformCollegeService.CollegeDetails(12, "HILL-TEST", "Hillview Test College", true, null, null));
        when(encoder.encode(START)).thenReturn("bcrypt-hash");
        when(jdbc.update(contains("INSERT INTO public.user_roles"), eq(30L), eq("COLLEGE_ADMIN"))).thenReturn(1);
    }

    NewCollege input(String email, String password) {
        return new NewCollege(" Hillview Test College ", " HILL-TEST ", " Hill  Admin ", email, password);
    }

    @Test void createsAnActiveCollegeAndItsAdminAndAuditsBoth() {
        when(jdbc.queryForList(contains("INSERT INTO public.users"), eq(Long.class), any(Object[].class))).thenReturn(List.of(30L));

        var created = service.create(null, input(" Hill@CampusSphere-Demo.TEST ", START));

        assertTrue(created.college().active());
        assertEquals(30L, created.adminId());
        assertEquals("hill@campussphere-demo.test", created.adminEmail());
        verify(colleges).status(null, 12, true);
        verify(jdbc).queryForList(contains("INSERT INTO public.users"), eq(Long.class),
                eq("Hill Admin"), eq("hill@campussphere-demo.test"), isNull(), eq("bcrypt-hash"), eq(12L),
                eq("hill@campussphere-demo.test"), isNull(), isNull());
        verify(jdbc).update(contains("INSERT INTO public.user_roles"), eq(30L), eq("COLLEGE_ADMIN"));
        verify(access).audit(7L, "COLLEGE_ADMIN_CREATED", 30L);
        verify(transactions).commit(tx);
        assertEquals("NewCollege[redacted]", input("a@b.test", START).toString());
    }

    @Test void aUsedEmailUndoesTheWholeStep() {
        when(jdbc.queryForList(contains("INSERT INTO public.users"), eq(Long.class), any(Object[].class))).thenReturn(List.of());
        assertEquals(ApiError.ACCOUNT_ALREADY_EXISTS, assertThrows(ApiError.Failure.class,
                () -> service.create(null, input("krishna@campussphere-demo.test", START))).error());
        when(jdbc.queryForList(contains("INSERT INTO public.users"), eq(Long.class), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("users_email_key"));
        assertEquals(ApiError.ACCOUNT_ALREADY_EXISTS, assertThrows(ApiError.Failure.class,
                () -> service.create(null, input("krishna@campussphere-demo.test", START))).error());
        verify(transactions, times(2)).rollback(tx);
        verify(transactions, never()).commit(any());
        verify(access, never()).audit(anyLong(), eq("COLLEGE_ADMIN_CREATED"), anyLong());
    }

    @Test void badInputIsRefusedBeforeAnythingIsCreated() {
        for (var bad : List.of(
                new NewCollege(" ", "HILL", "Admin", "a@b.test", START),
                new NewCollege("Hill", "-bad code", "Admin", "a@b.test", START),
                new NewCollege("x".repeat(151), "HILL", "Admin", "a@b.test", START),
                new NewCollege("Hill", "HILL", " ", "a@b.test", START),
                new NewCollege("Hill", "HILL", "Admin", "no-at-sign", START),
                new NewCollege("Hill", "HILL", "Admin", "a@b.test", "short-pass1"))) {
            assertEquals(ApiError.INVALID_REQUEST, assertThrows(ApiError.Failure.class, () -> service.create(null, bad)).error());
        }
        assertEquals(ApiError.INVALID_REQUEST, assertThrows(ApiError.Failure.class, () -> service.create(null, null)).error());
        verifyNoInteractions(colleges, jdbc, encoder);
    }

    @Test void onlyACurrentSuperAdminMayDoIt() {
        when(access.requireCurrentSuperAdmin(null)).thenThrow(ApiError.ACCESS_DENIED.exception());
        assertEquals(ApiError.ACCESS_DENIED, assertThrows(ApiError.Failure.class,
                () -> service.create(null, input("a@b.test", START))).error());
        verifyNoInteractions(colleges, jdbc, encoder);
    }
}
