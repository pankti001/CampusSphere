package com.campussphere.app.ui.brand

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput

/** Who made the app. The same name is in AndroidManifest.xml (com.campussphere.creator). */
const val CREATOR = "Pankti Prajapati"

/** Counts quick taps in a row: a pause of more than [gapMillis] starts again. */
class TapCounter(private val needed: Int = 7, private val gapMillis: Long = 1_000) {
    private var count = 0
    private var last = 0L

    /** True on the tap that completes the row. */
    fun tap(now: Long): Boolean {
        count = if (count > 0 && now - last <= gapMillis) count + 1 else 1
        last = now
        if (count < needed) return false
        count = 0
        return true
    }
}

/** Wraps the logo. Nothing shows until it is tapped seven times quickly; then the creator's name appears. */
@Composable
fun CreatorMark(content: @Composable () -> Unit) {
    val taps = remember { TapCounter() }
    var shown by remember { mutableStateOf(false) }
    Box(Modifier.pointerInput(Unit) { detectTapGestures { if (taps.tap(System.currentTimeMillis())) shown = true } }) { content() }
    if (shown) AlertDialog(
        onDismissRequest = { shown = false },
        title = { Text("CampusSphere") },
        text = { Text("Created by $CREATOR") },
        confirmButton = { TextButton(onClick = { shown = false }) { Text("Close") } },
    )
}
