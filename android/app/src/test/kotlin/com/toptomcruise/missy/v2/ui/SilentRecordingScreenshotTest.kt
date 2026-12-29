package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #535：首頁一筆沒聲音＋一筆正在轉錄、內頁結果、刪除後復原，各 100% 與 130%（412dp）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SilentRecordingScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val ui = mutableStateOf(T1Ui())
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureSilentRecordingStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(generation.intValue) { T1CatalogScreen(ui.value) }
            }
        }
        val out = File("build/reports/silent-recording-535").apply { mkdirs() }
        val active = ProcessingView(
            recordingId = "rec_active",
            phase = ProcessingPhases.Uploading,
            startedLabel = "今天 14:00",
            headline = "正在轉逐字稿",
            subline = "可以先離開這頁，好了會通知你",
            segmentsTotal = 5,
            segmentsDone = 2,
            segmentsSaved = 5,
            segmentStates = listOf(
                ProcessingCoordinator.PHASE_TRANSCRIBED,
                ProcessingCoordinator.PHASE_TRANSCRIBED,
                ProcessingCoordinator.PHASE_UPLOADING,
                ProcessingCoordinator.PHASE_LOCAL,
                ProcessingCoordinator.PHASE_LOCAL,
            ),
            failedSegments = emptyList(),
            skippedSegments = emptyList(),
            missingRanges = emptyList(),
            draftId = null,
            quotaLabel = null,
            detail = "",
            durationLabel = "48 分 12 秒",
            transcriptUntilLabel = null,
        )
        val silent = ProcessingView(
            recordingId = "rec_silent",
            phase = ProcessingPhases.Failed,
            startedLabel = "今天 13:05",
            headline = "這段錄音沒有聽到說話",
            subline = "麥克風有開著，但沒有收到能轉成文字的聲音。這場沒有摘要、信稿與待辦。",
            segmentsTotal = 1,
            segmentsDone = 1,
            segmentsSaved = 1,
            segmentStates = listOf(ProcessingCoordinator.PHASE_TRANSCRIBED),
            failedSegments = emptyList(),
            skippedSegments = emptyList(),
            missingRanges = emptyList(),
            draftId = null,
            quotaLabel = null,
            detail = ProcessingPhases.EmptyTranscript,
            durationLabel = "48 分 12 秒",
            transcriptUntilLabel = null,
        )
        val both = HomeView(processings = listOf(active), silentRecordings = listOf(silent))
        val states = listOf(
            "01-home-silent-and-transcribing" to T1Ui(screen = T1Screen.Home, home = both),
            "02-silent-inner" to T1Ui(screen = T1Screen.Processing, home = both, processing = silent),
            "03-after-delete-undo" to T1Ui(
                screen = T1Screen.Home,
                home = HomeView(processings = listOf(active)),
                notice = NoticeView("已刪除這筆錄音", UndoView("silent-delete:1", "已刪除這筆錄音")),
            ),
        )
        for ((name, value) in states) {
            for (fontScale in listOf(1f, 1.3f)) {
                ui.value = value
                scale.floatValue = fontScale
                generation.intValue++
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
        }
        println("Silent recording screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 截圖尺寸 > 0", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
