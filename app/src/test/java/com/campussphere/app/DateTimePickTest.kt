package com.campussphere.app

import com.campussphere.app.presentation.homework.pickedDate
import com.campussphere.app.presentation.homework.pickedTime
import com.campussphere.app.presentation.homework.showDate
import com.campussphere.app.presentation.homework.showTime
import com.campussphere.app.presentation.homework.timeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class DateTimePickTest {
    @Test fun pickedValuesKeepTheFormFormat() {
        assertEquals("09:05", timeText(LocalTime.of(9, 5)))
        assertEquals("23:59", timeText(LocalTime.of(23, 59)))
        assertEquals(LocalDate.of(2026, 12, 15), pickedDate("2026-12-15"))
        assertEquals(LocalTime.of(18, 30), pickedTime("18:30"))
        assertNull(pickedDate(""))
        assertNull(pickedTime("6pm"))
    }

    @Test fun datesShowInWords() {
        assertEquals("15 Dec 2026", showDate("2026-12-15"))
        assertEquals("5:59 PM", showTime("17:59"))
        assertEquals("9:00 AM", showTime("09:00"))
        assertEquals("—", showTime("—"))
        assertEquals("", showDate(""))
    }
}
