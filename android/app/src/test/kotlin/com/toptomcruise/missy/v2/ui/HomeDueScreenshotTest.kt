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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 首頁「今天到期」六個狀態的截圖：412dp 寬、字級 100% 與 130%。
 * 只當畫面自查用；行為另有 HomeDueScreenTest 與 HomeDueJourneyTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeDueScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val home = mutableStateOf(HomeView())
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureHomeDueStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(generation.intValue) { HomeScreen(T1Ui(home = home.value), NoActions) }
                }
            }
        }
        val out = File("build/reports/home-due").apply { mkdirs() }
        val states = listOf(
            Triple("01-today-3", HomeView(dueTodos = listOf(
                due("a", "整理 POS 欄位對照表"),
                due("b", "確認 91APP 訂單匯出格式"),
                due("c", "安排首週遠端協助"),
            )), null),
            Triple("02-notification-off", HomeView(
                notificationDenied = true,
                dueTodos = listOf(
                    due("a", "整理 POS 欄位對照表"),
                    due("b", "確認 91APP 訂單匯出格式"),
                    due("c", "安排首週遠端協助"),
                ),
            ), null),
            Triple("03-today-and-overdue", HomeView(dueTodos = listOf(
                due("a", "整理 POS 欄位對照表"),
                due("b", "確認 91APP 訂單匯出格式"),
                due("old", "回覆總部上週的匯入問題", "12月12日（六）", today = false),
            )), null),
            Triple("04-more-than-five", HomeView(
                dueTodos = (1..7).map { due("t$it", "第 $it 件今天到期的待辦") },
            ), "還有"),
            Triple("05-recording-and-drafts", HomeView(
                recording = RecordingView(
                    recordingId = "rec_live",
                    elapsedLabel = "12:40",
                    startedLabel = "16:30 開始",
                    autoStopLabel = "17:40 自動停止",
                    segmentsSaved = 2,
                    levels = listOf(0.2f, 0.6f),
                ),
                drafts = listOf(draft("draft_a", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。")),
                dueTodos = listOf(due("a", "整理 POS 欄位對照表"), due("b", "確認 91APP 訂單匯出格式")),
            ), null),
            Triple("06-not-sent", HomeView(dueTodos = listOf(
                due("a", "整理 POS 欄位對照表", notSent = true),
                due("b", "確認 91APP 訂單匯出格式"),
            )), null),
        )
        for ((name, view, scrollTo) in states) {
            generation.intValue++
            home.value = view
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                compose.waitForIdle()
                if (scrollTo != null) {
                    repeat(3) {
                        compose.onRoot().performTouchInput { swipeUp() }
                        compose.waitForIdle()
                    }
                }
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
        }
        println("Home due screenshots: ${out.absolutePath}")
    }

    private fun due(id: String, text: String, label: String = "今天", today: Boolean = true, notSent: Boolean = false) =
        HomeDueView(todoId = id, text = text, dateLabel = label, today = today, notSent = notSent)

    private fun draft(id: String, conclusion: String) = DraftCardView(
        draftId = id,
        recordingId = "rec_$id",
        brand = null,
        brandMonogram = "會",
        startedLabel = "今天 09:30",
        conclusion = conclusion,
        pendingOpen = 2,
        pendingAnswered = 0,
        todoOpen = 3,
        letterCount = 1,
        handled = false,
    )

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
