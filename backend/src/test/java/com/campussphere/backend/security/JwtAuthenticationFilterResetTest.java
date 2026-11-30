package com.campussphere.backend.security;

import java.util.Date;

import com.campussphere.backend.entity.User;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** After a password reset, a sign-in (token) issued before it is refused; a new sign-in works. */
class JwtAuthenticationFilterResetTest {
    private final JwtService jwt = mock(JwtService.class);
    private final CustomUserDetailsService accounts = mock(CustomUserDetailsService.class);
    private final AccountAccessPolicy policy = mock(AccountAccessPolicy.class);
    private final ApiSecurityErrors errors = mock(ApiSecurityErrors.class);
    private final SignInCutoff cutoff = mock(SignInCutoff.class);
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwt, accounts, policy, errors, cutoff);
    private final Date issued = new Date(1_000_000L);

    @BeforeEach void setUp() {
        when(jwt.parseToken("t")).thenReturn(Jwts.claims().subject("asha@campussphere-demo.test").add("userId", 6L)
                .issuedAt(issued).expiration(new Date(System.currentTimeMillis() + 60_000)).build());
        User user = mock(User.class);
        when(user.getIsActive()).thenReturn(true);
        when(user.getEmail()).thenReturn("asha@campussphere-demo.test");
        when(accounts.loadAccount(6L)).thenReturn(user);
    }

    @AfterEach void clear() { SecurityContextHolder.clearContext(); }

    private MockFilterChain run() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/student/me");
        request.addHeader("Authorization", "Bearer t");
        var chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return chain;
    }

    @Test void aSignInFromBeforeTheResetIsRefused() throws Exception {
        when(cutoff.endedByPasswordReset(6L, issued)).thenReturn(true);
        var chain = run();
        assertNull(chain.getRequest(), "the request goes no further");
        verify(errors).write(any(), eq(ApiError.INVALID_AUTHENTICATION));
        verifyNoInteractions(policy);
    }

    @Test void otherwiseTheSignInStillWorks() throws Exception {
        when(cutoff.endedByPasswordReset(6L, issued)).thenReturn(false);
        when(policy.account(any())).thenReturn(new AccountAccessPolicy.Account(6L, true, false, java.util.Set.of("STUDENT"),
                new AccountAccessPolicy.CollegeScope(10L, true)));
        var chain = run();
        assertNotNull(chain.getRequest());
        verify(errors, never()).write(any(), any());
    }
}
