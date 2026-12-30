package com.campussphere.backend.service;

import java.util.Optional;

import com.campussphere.backend.dto.RegisterRequest;
import com.campussphere.backend.security.ApiError;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GoogleSignInTest {
    private final GoogleIdentity google = mock(GoogleIdentity.class);
    private final AuthService auth = mock(AuthService.class);
    private final GoogleSignIn signIn = new GoogleSignIn(google, auth);

    @Test void someoneNewIsNotRegisteredUntilTheyChoose() {
        when(google.verify("t")).thenReturn(new GoogleIdentity.Person("dev@gmail.com", "Dev"));
        when(auth.signInByEmail("dev@gmail.com")).thenReturn(Optional.empty());
        assertEquals(new GoogleSignIn.Result(null, "Dev", "dev@gmail.com"), signIn.signIn("t"));
        verify(auth, never()).register(any());
    }

    @Test void registeringUsesGooglesNameAndEmailAndASecretPassword() {
        when(google.verify("t")).thenReturn(new GoogleIdentity.Person("dev@gmail.com", "Dev"));
        when(auth.signInByEmail("dev@gmail.com")).thenReturn(Optional.of("jwt"));
        assertEquals("jwt", signIn.register("t", "STUDENT", "9876543210", null).token());
        signIn.register("t", "STUDENT", null, null);
        var sent = ArgumentCaptor.forClass(RegisterRequest.class);
        verify(auth, times(2)).register(sent.capture());
        var first = sent.getAllValues().get(0);
        assertEquals("dev@gmail.com", first.getEmail());
        assertEquals("Dev", first.getFullName());
        assertEquals(43, first.getPassword().length());
        assertNotEquals(first.getPassword(), sent.getAllValues().get(1).getPassword());
    }

    @Test void aBadTokenNeverReachesTheAccounts() {
        when(google.verify("bad")).thenThrow(ApiError.INVALID_AUTHENTICATION.exception());
        assertThrows(RuntimeException.class, () -> signIn.register("bad", "STUDENT", null, null));
        verifyNoInteractions(auth);
    }
}
