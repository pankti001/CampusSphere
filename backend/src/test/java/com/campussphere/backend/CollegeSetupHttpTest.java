package com.campussphere.backend;

import java.util.Set;

import com.campussphere.backend.controller.CollegeSetupController;
import com.campussphere.backend.security.*;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.service.CollegeSetupService;
import com.campussphere.backend.service.CollegeSetupService.NewCollege;
import com.campussphere.backend.service.PlatformCollegeService.CollegeDetails;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = CollegeSetupController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, ApiSecurityErrors.class, AccountAccessPolicy.class})
class CollegeSetupHttpTest {
    @Autowired MockMvc http;
    @MockitoBean CollegeSetupService setup;
    @MockitoBean JwtService jwt;
    @MockitoBean CustomUserDetailsService users;
    @MockitoBean SignInCutoff signInCutoff;

    static final String BODY = "{\"name\":\"Hillview Test College\",\"code\":\"HILL-TEST\",\"adminName\":\"Hill Admin\","
            + "\"adminEmail\":\"hill@campussphere-demo.test\",\"adminPassword\":\"College-start-12\"}";

    @Test void onlySuperAdminsCanAddACollegeWithItsAdmin() throws Exception {
        http.perform(post("/api/platform/colleges/with-admin").contentType("application/json").content(BODY))
                .andExpect(status().isUnauthorized());
        for (var role : new String[]{"COLLEGE_ADMIN", "FACULTY", "STUDENT"})
            http.perform(post("/api/platform/colleges/with-admin").with(as(new Account(5L, true, false, Set.of(role),
                    new CollegeScope(10L, true)))).contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        verifyNoInteractions(setup);
    }

    @Test void theResultNeverEchoesThePassword() throws Exception {
        var superAdmin = new Account(1L, true, false, Set.of("SUPER_ADMIN"), null);
        when(setup.create(eq(superAdmin), any())).thenReturn(new CollegeSetupService.Created(
                new CollegeDetails(12, "HILL-TEST", "Hillview Test College", true, null, null), 30, "hill@campussphere-demo.test"));
        http.perform(post("/api/platform/colleges/with-admin").with(as(superAdmin)).contentType("application/json").content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.college.active").value(true))
                .andExpect(jsonPath("$.adminEmail").value("hill@campussphere-demo.test"))
                .andExpect(content().string(not(containsString("College-start-12"))));
        verify(setup).create(superAdmin, new NewCollege("Hillview Test College", "HILL-TEST", "Hill Admin",
                "hill@campussphere-demo.test", "College-start-12"));

        when(setup.create(eq(superAdmin), any())).thenThrow(ApiError.COLLEGE_CODE_CONFLICT.exception());
        http.perform(post("/api/platform/colleges/with-admin").with(as(superAdmin)).contentType("application/json").content(BODY))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COLLEGE_CODE_CONFLICT"));
    }

    private static RequestPostProcessor as(Account account) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(account, null, account.authorities()));
    }
}
