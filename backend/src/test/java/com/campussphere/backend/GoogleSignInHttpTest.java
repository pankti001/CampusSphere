package com.campussphere.backend;

import com.campussphere.backend.controller.GoogleSignInController;
import com.campussphere.backend.security.*;
import com.campussphere.backend.service.GoogleSignIn;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** "Continue with Google" is open without a sign-in, and its input is checked before anything else runs. */
@WebMvcTest(controllers = GoogleSignInController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, ApiSecurityErrors.class, AccountAccessPolicy.class})
class GoogleSignInHttpTest {
    @Autowired MockMvc http;
    @MockitoBean GoogleSignIn google;
    @MockitoBean JwtService jwt;
    @MockitoBean CustomUserDetailsService users;
    @MockitoBean SignInCutoff signInCutoff;

    private org.springframework.test.web.servlet.ResultActions send(String path, String body) throws Exception {
        return http.perform(post("/api/auth/google" + path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test void aKnownPersonGetsATokenAndANewOneDoesNot() throws Exception {
        when(google.signIn("known")).thenReturn(new GoogleSignIn.Result("jwt", "Riya", "riya@gmail.com"));
        when(google.signIn("new")).thenReturn(new GoogleSignIn.Result(null, "Dev", "dev@gmail.com"));
        send("", "{\"idToken\":\"known\"}").andExpect(status().isOk()).andExpect(jsonPath("$.token").value("jwt"));
        send("", "{\"idToken\":\"new\"}").andExpect(status().isOk()).andExpect(jsonPath("$.token").isEmpty())
                .andExpect(jsonPath("$.email").value("dev@gmail.com"));
    }

    @Test void registeringPassesTheChoicesOn() throws Exception {
        when(google.register("new", "FACULTY", "9876543210", "KS001"))
                .thenReturn(new GoogleSignIn.Result("jwt", "Dev", "dev@gmail.com"));
        send("/register", "{\"idToken\":\"new\",\"role\":\"FACULTY\",\"phone\":\"9876543210\",\"collegeCode\":\"KS001\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.token").value("jwt"));
    }

    @Test void badInputAndRefusalsAreClear() throws Exception {
        send("", "{\"idToken\":\"\"}").andExpect(status().isBadRequest());
        send("/register", "{\"idToken\":\"new\",\"role\":\"STUDENT\",\"phone\":\"12\"}").andExpect(status().isBadRequest());
        verifyNoInteractions(google);
        when(google.signIn("x")).thenThrow(ApiError.GOOGLE_EMAIL_NOT_SUPPORTED.exception());
        send("", "{\"idToken\":\"x\"}").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GOOGLE_EMAIL_NOT_SUPPORTED"));
    }
}
