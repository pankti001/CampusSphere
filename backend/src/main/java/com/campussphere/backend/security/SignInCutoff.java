package com.campussphere.backend.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Ends sign-ins issued before a password reset: when an account's password was changed with a reset code, a token
 * issued before that moment no longer counts (someone who knew the old password is signed out everywhere). A token
 * issued in the same second as the reset still counts. Before V31 exists no reset can have happened.
 */
@Component
public class SignInCutoff {
    private static final Logger log = LoggerFactory.getLogger(SignInCutoff.class);
    private final JdbcTemplate db;
    private volatile boolean missingLogged;

    public SignInCutoff(JdbcTemplate db) {
        this.db = db;
    }

    public boolean endedByPasswordReset(long userId, java.util.Date issuedAt) {
        try {
            Long last = db.queryForObject("SELECT floor(extract(epoch FROM max(used_at)))::bigint FROM public.password_reset_codes "
                    + "WHERE user_id = ? AND used_at IS NOT NULL", Long.class, userId);
            if (last == null) return false;
            long issued = issuedAt == null ? Long.MIN_VALUE : issuedAt.toInstant().getEpochSecond();
            return issued < last;
        } catch (BadSqlGrammarException missingTable) {
            if (!missingLogged) log.info("Password reset codes table not present yet (V31); sign-ins are not checked against resets");
            missingLogged = true;
            return false;
        }
    }
}
