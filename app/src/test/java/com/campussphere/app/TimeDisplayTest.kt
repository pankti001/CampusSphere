package com.campussphere.app

import com.campussphere.app.presentation.materials.materialTime
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class TimeDisplayTest {
    @Test fun serverTimesAreShownInThePhonesTimeZone() {
        // The server sends UTC; a phone in India must see 11:16, not 05:46.
        assertEquals("27 Nov 2026, 11:16", materialTime("2026-11-27T05:46:00Z", ZoneId.of("Asia/Kolkata")))
        assertEquals("27 Nov 2026, 11:16", materialTime("2026-11-27T11:16:00+05:30", ZoneId.of("Asia/Kolkata")))
    }

    @Test fun unreadableTimesAreShownAsSent() {
        assertEquals("soon", materialTime("soon"))
    }
}
