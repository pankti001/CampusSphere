package com.campussphere.backend;

import java.util.Set;

import com.campussphere.backend.controller.AuthController;
import com.campussphere.backend.security.*;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.service.AuthService;
import com.campussphere.backend.service.FacultyAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** POST /api/auth/renew keeps a remembered sign-in going: only an already signed-in account gets a new token. */
@WebMvcTest(controllers = AuthController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, ApiSecurityErrors.class, AccountAccessPolicy.class})
class AuthRenewHttpTest {
    @Autowired MockMvc http;
    @MockitoBean AuthService auth;
    @MockitoBean FacultyAccessService faculty;
    @MockitoBean JwtService jwt;
    @MockitoBean CustomUserDetailsService users;
    @MockitoBean SignInCutoff signInCutoff;

    @Test void withoutASignInThereIsNoNewToken() throws Exception {
        http.perform(post("/api/auth/renew")).andExpect(status().isUnauthorized());
        verifyNoInteractions(auth);
    }

    @Test void everyRoleCanRenewItsOwnSignIn() throws Exception {
        for (var role : new String[]{"SUPER_ADMIN", "COLLEGE_ADMIN", "FACULTY", "STUDENT"}) {
            var account = new Account(7L, true, false, Set.of(role), new CollegeScope(10L, true));
            when(auth.renew(7L)).thenReturn("fresh-" + role);
            http.perform(post("/api/auth/renew").with(as(account)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.token").value("fresh-" + role));
        }
        verify(auth, times(4)).renew(7L);
    }

    private static RequestPostProcessor as(Account account) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(account, null, account.authorities()));
    }
}
