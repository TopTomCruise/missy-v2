package com.toptomcruise.missy.v2.ocr

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Rerunnable timing probe. Prints only durations and counts, never image bytes or recognized text.
 * Run: adb logcat -s CardOcrMeasure & connectedDebugAndroidTest with class CardOcrMeasurementTest.
 */
@RunWith(AndroidJUnit4::class)
class CardOcrMeasurementTest {
    @Test
    fun measure_cold_load_and_single_card_recognition() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        runBlocking {
            try {
                CardOcrEngine.release()
                val uri = FictionalCardImages.writeFictionalCard(context, FictionalCardImages.CARD_A)

                val cold = CardOcrEngine.recognize(context, uri)
                val warm = CardOcrEngine.recognize(context, uri)

                val summary = "CardOcrMeasure coldLoadMs=${cold.engineLoadMs} firstCardMs=${cold.elapsedMs} " +
                    "warmCardMs=${warm.elapsedMs}"
                Log.i("CardOcrMeasure", summary)
                println(summary)

                assertTrue(cold.lines.isNotEmpty())
                assertTrue(cold.engineLoadMs > 0)
                assertTrue(cold.elapsedMs > 0)
                assertTrue(warm.elapsedMs > 0)
            } finally {
                CardOcrEngine.release()
            }
        }
    }
}
