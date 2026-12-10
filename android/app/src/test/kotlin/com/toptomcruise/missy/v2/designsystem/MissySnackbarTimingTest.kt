package com.toptomcruise.missy.v2.designsystem

import androidx.compose.material3.SnackbarDuration
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class MissySnackbarTimingTest {
    @Test
    fun `plain notice lasts 2 seconds and an undoable one 4 seconds`() {
        assertEquals(2_000L, MissySnackbarTiming.durationMillis(undoable = false))
        assertEquals(4_000L, MissySnackbarTiming.durationMillis(undoable = true))
    }

    @Test
    fun `visuals opt out of the M3 timers so the Missy timer is the only one`() {
        val visuals = MissySnackbarVisuals("已移除", "復原")
        assertEquals(SnackbarDuration.Indefinite, visuals.duration)
        assertEquals(false, visuals.withDismissAction)
    }
}
