package com.campussphere.app

import com.campussphere.app.ui.brand.CREATOR
import com.campussphere.app.ui.brand.TapCounter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CreatorMarkTest {
    @Test fun `only the seventh quick tap shows the name`() {
        val taps = TapCounter()
        assertEquals(List(6) { false } + true, List(7) { taps.tap(1_000L + it * 200) })
        assertEquals(List(6) { false } + true, List(7) { taps.tap(3_000L + it * 200) })
    }

    @Test fun `slow taps never show it and a pause starts again`() {
        val slow = TapCounter()
        assertTrue(List(20) { slow.tap(1_000L + it * 1_500) }.none { it })
        val paused = TapCounter()
        repeat(6) { paused.tap(1_000L + it * 200) }
        assertEquals(false, paused.tap(9_000L))
    }

    @Test fun `the app file carries the same name`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\"com.campussphere.creator\" android:value=\"$CREATOR\""))
    }
}
