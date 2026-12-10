package com.campussphere.backend;

import java.util.List;
import java.util.Set;

import com.campussphere.backend.controller.QuickSetupController;
import com.campussphere.backend.dto.QuickSetupInput;
import com.campussphere.backend.security.*;
import com.campussphere.backend.security.AccountAccessPolicy.Account;
import com.campussphere.backend.security.AccountAccessPolicy.CollegeScope;
import com.campussphere.backend.service.QuickSetupService;
import com.campussphere.backend.service.QuickSetupService.Item;
import com.campussphere.backend.service.QuickSetupService.Result;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = QuickSetupController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, ApiSecurityErrors.class, AccountAccessPolicy.class})
class QuickSetupHttpTest {
    private static final String PATH = "/api/college/quick-setup";
    private static final String BODY = "{\"departmentName\":\"BCA\",\"classes\":[{\"name\":\"A\"}],"
            + "\"subjects\":[{\"name\":\"Java Programming\",\"code\":\"JAVA\"}]}";

    @Autowired MockMvc http;
    @MockitoBean QuickSetupService setup;
    @MockitoBean JwtService jwt;
    @MockitoBean CustomUserDetailsService users;
    @MockitoBean SignInCutoff signInCutoff;

    @Test void onlyCollegeAdminsCanUseQuickSetup() throws Exception {
        http.perform(post(PATH).contentType("application/json").content(BODY)).andExpect(status().isUnauthorized());
        for (var role : new String[]{"SUPER_ADMIN", "FACULTY", "STUDENT"})
            http.perform(post(PATH).with(as(new Account(5L, true, false, Set.of(role), new CollegeScope(10L, true))))
                    .contentType("application/json").content(BODY)).andExpect(status().isForbidden());
        verifyNoInteractions(setup);
    }

    @Test void theFormIsPassedOnAndTheSavedItemsComeBack() throws Exception {
        var admin = new Account(3L, true, false, Set.of("COLLEGE_ADMIN"), new CollegeScope(10L, true));
        var bca = new Item(1, "BCA", "BCA", true);
        when(setup.create(eq(admin), any())).thenReturn(new Result(bca, bca, new Item(2, "2026-2027", "Academic Year 2026-27", false),
                new Item(3, "1", "Semester 1", true), List.of(new Item(4, "A", "A", true)),
                List.of(new Item(5, "JAVA", "Java Programming", true))));
        http.perform(post(PATH).with(as(admin)).contentType("application/json").content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.department.created").value(true))
                .andExpect(jsonPath("$.academicYear.created").value(false))
                .andExpect(jsonPath("$.subjects[0].code").value("JAVA"));
        verify(setup).create(admin, new QuickSetupInput("BCA", null, null, null, null, null,
                List.of(new QuickSetupInput.Entry("A", null)), List.of(new QuickSetupInput.Entry("Java Programming", "JAVA"))));

        http.perform(post(PATH).with(as(admin)).contentType("application/json").content("{\"departmentName\":\"BCA\",\"extra\":1}"))
                .andExpect(status().isBadRequest());
    }

    private static RequestPostProcessor as(Account account) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(account, null, account.authorities()));
    }
}
