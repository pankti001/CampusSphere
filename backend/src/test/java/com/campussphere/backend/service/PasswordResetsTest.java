package com.campussphere.backend.service;

import java.util.*;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import com.campussphere.backend.security.ApiError;
import com.campussphere.backend.service.PasswordResets.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Forgot password: the same answer whether or not an account exists, a hashed single-use code with a try limit, and a
 * password change only with the right code.
 */
class PasswordResetsTest {
    static final String USERS = "FROM public.users WHERE lower(email) = ?";
    static final String ACTIVE_CODE = "SELECT id, salt, code_hash, attempts FROM public.password_reset_codes";

    /** Runs background work straight away, so the test sees the email. */
    static final class Direct extends AbstractExecutorService {
        @Override public void execute(Runnable r) { r.run(); }
        @Override public void shutdown() {}
        @Override public List<Runnable> shutdownNow() { return List.of(); }
        @Override public boolean isShutdown() { return false; }
        @Override public boolean isTerminated() { return false; }
        @Override public boolean awaitTermination(long t, TimeUnit u) { return true; }
    }

    private final ScriptedJdbc db = new ScriptedJdbc();
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final Mailer mailer = mock(Mailer.class);
    private PasswordResets resets;

    @BeforeEach void setUp() {
        when(encoder.encode(anyString())).thenReturn("{bcrypt}encoded");
        db.answer(USERS, args -> "asha@campussphere-demo.test".equals(args.get(0))
                ? List.of(accountRow(6, "Asha Test", "asha@campussphere-demo.test", true)) : List.of());
        db.on("SELECT id FROM public.users WHERE id = ? FOR UPDATE", 6L);
        db.on("SELECT count(*) FROM public.password_reset_codes", 0);
        resets = new PasswordResets(db, encoder, mailer, new PasswordResets.Tx() {
            @Override public <T> T run(Supplier<T> work) { return work.get(); }
        }, new Direct());
    }

    private static Account accountRow(long id, String name, String email, boolean active) {
        return new Account(id, name, email, active);
    }

    private static Code codeRow(long id, byte[] salt, byte[] hash, int attempts) {
        return new Code(id, salt, hash, attempts);
    }

    @Test void theAnswerIsTheSameWhetherOrNotTheAccountExists() throws Exception {
        var unknown = resets.forgot(new Forgot("nobody@example.test"));
        var known = resets.forgot(new Forgot("  Asha@CampusSphere-Demo.test "));
        assertEquals(unknown.message(), known.message());
        assertEquals(1, db.calls("INSERT INTO public.password_reset_codes").size(), "a code only for the real account");
        verify(mailer, times(1)).send(eq("asha@campussphere-demo.test"), anyString(), anyString());
    }

    @Test void onlyAHashOfTheCodeIsStoredAndTheCodeIsEmailed() throws Exception {
        resets.forgot(new Forgot("asha@campussphere-demo.test"));
        var insert = db.calls("INSERT INTO public.password_reset_codes").getFirst();
        byte[] salt = (byte[]) insert.args().get(1), hash = (byte[]) insert.args().get(2);
        assertEquals(16, salt.length);
        assertEquals(32, hash.length);
        assertEquals(15, ((Number) insert.args().get(3)).intValue(), "expires in 15 minutes");
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(mailer).send(eq("asha@campussphere-demo.test"), eq("Your CampusSphere password reset code"), body.capture());
        String code = body.getValue().replaceAll("(?s).*code is: (\\d{6}).*", "$1");
        assertTrue(code.matches("\\d{6}"), body.getValue());
        assertArrayEquals(PasswordResets.hash(salt, code), hash, "the stored hash is of the emailed code");
        assertFalse(insert.args().contains(code), "the code itself is never stored");
        assertTrue(db.calls("UPDATE public.password_reset_codes SET retired_at").getFirst().sql().contains("used_at IS NULL"),
                "older unused codes stop working");
    }

    @Test void atMostThreeCodesAnHour() throws Exception {
        db.answerFirst("SELECT count(*) FROM public.password_reset_codes", args -> 3);
        var answer = resets.forgot(new Forgot("asha@campussphere-demo.test"));
        assertEquals(PasswordResets.SENT, answer.message(), "the same answer, so the limit doesn't reveal the account");
        assertFalse(db.ran("INSERT INTO public.password_reset_codes"));
        verify(mailer, never()).send(anyString(), anyString(), anyString());
    }

    @Test void badInputIsRefused() {
        assertCode(ApiError.INVALID_REQUEST, () -> resets.forgot(new Forgot("not-an-email")));
        assertCode(ApiError.RESET_CODE_INVALID, () -> resets.reset(new Reset("asha@campussphere-demo.test", "12ab56", "longenough")));
        assertCode(ApiError.RESET_PASSWORD_INVALID, () -> resets.reset(new Reset("asha@campussphere-demo.test", "123456", "short")));
        assertCode(ApiError.RESET_PASSWORD_INVALID, () -> resets.reset(new Reset("asha@campussphere-demo.test", "123456", "x".repeat(73))));
        assertFalse(db.ran("UPDATE public.users"));
    }

    @Test void aWrongCodeCountsAsATryAndChangesNothing() {
        byte[] salt = new byte[16];
        db.answer(ACTIVE_CODE, args -> List.of(codeRow(40, salt, PasswordResets.hash(salt, "111111"), 2)));
        assertCode(ApiError.RESET_CODE_INVALID, () -> resets.reset(new Reset("asha@campussphere-demo.test", "222222", "new password 1")));
        assertTrue(db.calls("UPDATE public.password_reset_codes SET attempts = attempts + 1").stream().anyMatch(c -> c.args().contains(40L)));
        assertFalse(db.ran("UPDATE public.users"));
    }

    @Test void afterFiveWrongTriesEvenTheRightCodeIsRefused() {
        byte[] salt = new byte[16];
        db.answer(ACTIVE_CODE, args -> List.of(codeRow(40, salt, PasswordResets.hash(salt, "111111"), 5)));
        assertCode(ApiError.RESET_CODE_INVALID, () -> resets.reset(new Reset("asha@campussphere-demo.test", "111111", "new password 1")));
        assertFalse(db.ran("UPDATE public.users"));
    }

    @Test void theRightCodeChangesThePasswordOnce() {
        byte[] salt = new byte[16];
        db.answer(ACTIVE_CODE, args -> List.of(codeRow(40, salt, PasswordResets.hash(salt, "111111"), 1)));
        resets.reset(new Reset("Asha@campussphere-demo.test", " 111111 ", "new password 1"));
        var update = db.calls("UPDATE public.users SET password").getFirst();
        assertEquals("{bcrypt}encoded", update.args().get(0), "stored scrambled, never as typed");
        assertEquals(6L, ((Number) update.args().get(2)).longValue());
        assertTrue(db.calls("UPDATE public.password_reset_codes SET used_at").getFirst().args().contains(40L));
        assertTrue(db.calls("UPDATE public.password_reset_codes SET retired_at").getFirst().sql().contains("id <> ?"),
                "every other code stops working");
        verify(encoder).encode("new password 1");
    }

    @Test void unknownOrInactiveAccountsGetTheSameRefusal() {
        assertCode(ApiError.RESET_CODE_INVALID, () -> resets.reset(new Reset("nobody@example.test", "111111", "new password 1")));
        db.answerFirst(USERS, args -> List.of(accountRow(6, "Asha Test", "asha@campussphere-demo.test", false)));
        assertCode(ApiError.RESET_CODE_INVALID, () -> resets.reset(new Reset("asha@campussphere-demo.test", "111111", "new password 1")));
        assertFalse(db.ran("UPDATE public.users"));
    }

    static void assertCode(ApiError expected, Runnable action) {
        var failure = assertThrows(ApiError.Failure.class, action::run);
        assertEquals(expected, failure.error());
    }
}
