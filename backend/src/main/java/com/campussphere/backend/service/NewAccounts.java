package com.campussphere.backend.service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import com.campussphere.backend.security.ApiError;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Accounts that an administrator creates by hand (a College Admin adding a faculty member or student, or the Super
 * Admin adding a college with its first College Admin). The administrator chooses a starting password and tells the
 * person; the person can change it later with "Forgot password?". The account is ready to use at once: active,
 * verified and in the college, exactly like an approved request. The password is stored only as a BCrypt hash.
 */
final class NewAccounts {
    static final int MIN_PASSWORD = 12;
    static final int MAX_PASSWORD_BYTES = 72;

    private NewAccounts() {}

    static String name(String raw) {
        String name = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (name.isEmpty() || name.length() > 100) throw ApiError.INVALID_REQUEST.exception();
        return name;
    }

    static String email(String raw) {
        String email = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (email.length() > 150 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) throw ApiError.INVALID_REQUEST.exception();
        return email;
    }

    static String phone(String raw) {
        String digits = raw == null ? "" : raw.strip();
        if (!digits.isEmpty() && !digits.matches("[0-9]{10}")) throw ApiError.INVALID_REQUEST.exception();
        return digits.isEmpty() ? null : digits;
    }

    static String password(String raw) {
        if (raw == null || raw.isBlank() || raw.codePointCount(0, raw.length()) < MIN_PASSWORD
                || raw.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw ApiError.INVALID_REQUEST.exception();
        }
        return raw;
    }

    /**
     * Inserts the user in the college with exactly one role and returns the new id. An email (any letter case) or
     * phone number that another account already uses is refused with ACCOUNT_ALREADY_EXISTS.
     */
    static long create(JdbcTemplate jdbc, PasswordEncoder encoder, long college, String role,
                       String name, String email, String phone, String password) {
        String hash = encoder.encode(password);
        java.util.List<Long> ids;
        try {
            ids = jdbc.queryForList("""
                    INSERT INTO public.users (full_name, email, phone, password, college_id, is_active, is_verified,
                                              created_at, updated_at)
                    SELECT ?, ?, ?, ?, ?, TRUE, TRUE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
                    WHERE NOT EXISTS (SELECT 1 FROM public.users WHERE lower(btrim(email)) = ?)
                      AND NOT EXISTS (SELECT 1 FROM public.users WHERE CAST(? AS varchar) IS NOT NULL AND phone = ?)
                    RETURNING id
                    """, Long.class, name, email, phone, hash, college, email, phone, phone);
        } catch (DuplicateKeyException e) {
            throw ApiError.ACCOUNT_ALREADY_EXISTS.exception();
        }
        if (ids.isEmpty()) throw ApiError.ACCOUNT_ALREADY_EXISTS.exception();
        long id = ids.getFirst();
        if (jdbc.update("INSERT INTO public.user_roles (user_id, role_id) SELECT ?, id FROM public.roles WHERE name = ?",
                id, role) != 1) {
            throw new IllegalStateException("Required role missing: " + role);
        }
        return id;
    }
}
