package com.campussphere.backend.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import com.campussphere.backend.security.ApiError;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Forgot password. Asking for a code always gets the same answer, whether or not the address has an account, so the
 * screen can't be used to find out who is registered; the email is sent in the background. A code is 6 digits, works
 * once, expires after 15 minutes and allows 5 wrong tries; at most 3 codes are sent to an account per hour; only a
 * salted SHA-256 of it is stored. Using a code changes the password and every sign-in issued before that moment stops
 * working (see {@link com.campussphere.backend.security.SignInCutoff}).
 */
@Service
public class PasswordResets {
    private static final Logger log = LoggerFactory.getLogger(PasswordResets.class);
    static final int CODE_MINUTES = 15, MAX_ATTEMPTS = 5, CODES_PER_HOUR = 3, MIN_PASSWORD = 8, MAX_PASSWORD = 72;

    public record Forgot(String email) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Reset(String email, String code, String newPassword) {
        @JsonAnySetter public void rejectUnknownField(String f, Object v) { throw new IllegalArgumentException("Unsupported field"); }
    }
    public record Sent(String message) {}
    public record Changed(String message) {}

    /** Runs work in one database transaction (the real one in the app; directly in tests). */
    interface Tx { <T> T run(Supplier<T> work); }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final Mailer mailer;
    private final Tx tx;
    private final ExecutorService background;

    @Autowired
    public PasswordResets(JdbcTemplate db, PasswordEncoder passwords, Mailer mailer, PlatformTransactionManager transactions) {
        this(db, passwords, mailer, new Tx() {
            final TransactionTemplate template = new TransactionTemplate(transactions);
            @Override public <T> T run(Supplier<T> work) { return template.execute(status -> work.get()); }
        }, Executors.newVirtualThreadPerTaskExecutor());
    }

    PasswordResets(JdbcTemplate db, PasswordEncoder passwords, Mailer mailer, Tx tx, ExecutorService background) {
        this.db = db;
        this.passwords = passwords;
        this.mailer = mailer;
        this.tx = tx;
        this.background = background;
    }

    static String normalize(String email) {
        return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
    }

    static byte[] hash(byte[] salt, String code) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            return digest.digest(code.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String newCode() { return String.format("%06d", RANDOM.nextInt(1_000_000)); }

    record Account(long id, String name, String email, boolean active) {}

    private Account account(String email) {
        return db.query("SELECT id, full_name, email, coalesce(is_active, false) FROM public.users WHERE lower(email) = ?",
                (r, i) -> new Account(r.getLong(1), r.getString(2), r.getString(3), r.getBoolean(4)), email)
                .stream().findFirst().orElse(null);
    }

    static final String SENT = "If an account uses that email, we've sent it a 6-digit code. It works for 15 minutes.";

    /** Sends a code to the account's own address, if there is an active account; the answer is always the same. */
    public Sent forgot(Forgot in) {
        String email = normalize(in == null ? null : in.email());
        if (email.isEmpty() || email.length() > 150 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))
            throw ApiError.INVALID_REQUEST.exception();
        String code = newCode();
        Account sendTo = tx.run(() -> {
            Account a = account(email);
            if (a == null || !a.active()) return null;
            db.queryForObject("SELECT id FROM public.users WHERE id = ? FOR UPDATE", Long.class, a.id());
            int recent = db.queryForObject("SELECT count(*) FROM public.password_reset_codes WHERE user_id = ? "
                    + "AND created_at > statement_timestamp() - interval '1 hour'", Integer.class, a.id());
            if (recent >= CODES_PER_HOUR) return null;
            db.update("UPDATE public.password_reset_codes SET retired_at = statement_timestamp() "
                    + "WHERE user_id = ? AND used_at IS NULL AND retired_at IS NULL", a.id());
            byte[] salt = new byte[16];
            RANDOM.nextBytes(salt);
            db.update("""
                    INSERT INTO public.password_reset_codes (user_id, salt, code_hash, expires_at)
                    VALUES (?, ?, ?, statement_timestamp() + make_interval(mins => ?))
                    """, a.id(), salt, hash(salt, code), CODE_MINUTES);
            return a;
        });
        if (sendTo != null) background.submit(() -> {
            try {
                mailer.send(sendTo.email(), "Your CampusSphere password reset code",
                        "Hi " + sendTo.name() + ",\n\nYour CampusSphere password reset code is: " + code + "\n\n"
                                + "It works once and expires in " + CODE_MINUTES + " minutes.\n\n"
                                + "If you didn't ask to reset your password, you can ignore this email: your password stays the same.\n");
            } catch (Exception e) {
                // The reason only (for example "Mail server answered 535"); never the code or the message.
                log.warn("Password reset email could not be sent ({}: {})", e.getClass().getSimpleName(), e.getMessage());
            }
        });
        return new Sent(SENT);
    }

    record Code(long id, byte[] salt, byte[] hash, int attempts) {}

    /** Changes the password with a valid code; a wrong code counts as a try (saved even though the request fails). */
    public Changed reset(Reset in) {
        String email = normalize(in == null ? null : in.email());
        String code = in == null || in.code() == null ? "" : in.code().strip();
        String password = in == null || in.newPassword() == null ? "" : in.newPassword();
        if (email.isEmpty() || !code.matches("\\d{6}")) throw ApiError.RESET_CODE_INVALID.exception();
        if (password.length() < MIN_PASSWORD || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD || password.isBlank())
            throw ApiError.RESET_PASSWORD_INVALID.exception();
        String encoded = passwords.encode(password);
        boolean changed = tx.run(() -> {
            Account a = account(email);
            if (a == null || !a.active()) return false;
            Code c = db.query("""
                    SELECT id, salt, code_hash, attempts FROM public.password_reset_codes
                    WHERE user_id = ? AND used_at IS NULL AND retired_at IS NULL AND expires_at > statement_timestamp()
                    ORDER BY created_at DESC, id DESC LIMIT 1 FOR UPDATE
                    """, (r, i) -> new Code(r.getLong(1), r.getBytes(2), r.getBytes(3), r.getInt(4)), a.id())
                    .stream().findFirst().orElse(null);
            if (c == null || c.attempts() >= MAX_ATTEMPTS) return false;
            if (!MessageDigest.isEqual(c.hash(), hash(c.salt(), code))) {
                db.update("UPDATE public.password_reset_codes SET attempts = attempts + 1 WHERE id = ?", c.id());
                return false;
            }
            db.update("UPDATE public.users SET password = ?, updated_at = ? WHERE id = ?", encoded, LocalDateTime.now(), a.id());
            db.update("UPDATE public.password_reset_codes SET used_at = statement_timestamp() WHERE id = ?", c.id());
            db.update("UPDATE public.password_reset_codes SET retired_at = statement_timestamp() "
                    + "WHERE user_id = ? AND id <> ? AND used_at IS NULL AND retired_at IS NULL", a.id(), c.id());
            return true;
        });
        if (!changed) throw ApiError.RESET_CODE_INVALID.exception();
        return new Changed("Your password has been changed. Sign in with your new password.");
    }
}
