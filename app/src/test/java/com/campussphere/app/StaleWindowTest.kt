package com.campussphere.app

import com.campussphere.app.presentation.auth.viewmodel.isStaleWindow
import com.campussphere.app.presentation.timetable.hhmm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A window must never keep showing an account after the app signed out of it or signed in as someone else. */
class StaleWindowTest {
    @Test fun theWindowWithTheCurrentSignInIsNotStale() {
        assertFalse(isStaleWindow("token-a", "token-a"))
    }

    @Test fun aWindowIsStaleAfterAnotherWindowSignsOut() {
        assertTrue(isStaleWindow("token-a", null))
    }

    @Test fun aWindowIsStaleAfterAnotherWindowSignsInAsSomeoneElse() {
        assertTrue(isStaleWindow("faculty-token", "super-admin-token"))
    }

    @Test fun aSignedOutWindowIsNeverStale() {
        assertFalse(isStaleWindow(null, null))
        assertFalse(isStaleWindow(null, "token-a"))
    }

    @Test fun lessonTimesDropTheSeconds() {
        assertEquals("09:00", hhmm("09:00:00"))
        assertEquals("10:00", hhmm("10:00"))
    }
}
