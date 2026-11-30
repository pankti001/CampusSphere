package com.campussphere.backend.security;

import java.sql.SQLException;
import java.util.Date;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Sign-ins issued before a password reset stop working; later ones (and everyone before V31) are unaffected. */
class SignInCutoffTest {
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final SignInCutoff cutoff = new SignInCutoff(db);

    private void lastReset(Long epochSeconds) {
        when(db.queryForObject(anyString(), eq(Long.class), eq(6L))).thenReturn(epochSeconds);
    }

    @Test void noResetMeansNothingChanges() {
        lastReset(null);
        assertFalse(cutoff.endedByPasswordReset(6, new Date(1_000_000L)));
    }

    @Test void aSignInFromBeforeTheResetEnds() {
        lastReset(2_000L);
        assertTrue(cutoff.endedByPasswordReset(6, new Date(1_999_000L)));
        assertTrue(cutoff.endedByPasswordReset(6, null), "a token without an issue time counts as old");
    }

    @Test void aSignInFromTheSameSecondOrLaterStillWorks() {
        lastReset(2_000L);
        assertFalse(cutoff.endedByPasswordReset(6, new Date(2_000_900L)));
        assertFalse(cutoff.endedByPasswordReset(6, new Date(2_500_000L)));
    }

    @Test void beforeV31NoResetCanHaveHappened() {
        when(db.queryForObject(anyString(), eq(Long.class), eq(6L)))
                .thenThrow(new BadSqlGrammarException("cutoff", "SELECT", new SQLException("relation does not exist", "42P01")));
        assertFalse(cutoff.endedByPasswordReset(6, new Date()));
        assertFalse(cutoff.endedByPasswordReset(6, new Date()));
    }
}
