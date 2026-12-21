package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #186 第一半：首頁下一場卡 C1–C4 的 Compose 畫面狀態與按鈕。
 * 只餵固定 HomeView（資料層走真的路徑在 HomeNextEventJourneyTest），
 * 守卡片欄位、C2 一句話不留空卡、C3 不出現、C4 已更新、手動入口每種狀態都在、既有優先順序不變。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeNextEventUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun startRecording() { calls += "startRecording" }
        override fun startRecordingForOccurrence(occurrenceKey: String) {
            calls += "startRecordingForOccurrence:$occurrenceKey"
        }
        override fun signInWithGoogle() { calls += "signInWithGoogle" }
        override fun unsupported(message: String) { calls += "unsupported:$message" }
    }

    private val next = HomeNextEvent.Present(
        occurrenceKey = "work|ev1|0",
        title = "晴禾選品・五店擴點討論",
        timeLabel = "14:00–15:00",
        countdownLabel = "還有 25 分鐘",
        startClock = "14:00",
        calendarName = "工作",
    )

    private fun render(home: HomeView, actions: T1Actions = Recorder(), onRequestMicrophone: () -> Unit = {}) {
        compose.setContent { MissyTheme { HomeScreen(T1Ui(home = home), actions, onRequestMicrophone = onRequestMicrophone) } }
        compose.waitForIdle()
    }

    @Test
    fun c1CardShowsTitleTimeCalendarAndSingleStartButtonWithoutRepeatingNextMeetingAbove() {
        val actions = Recorder()
        render(HomeView(nextEvent = next), actions)

        compose.onNode(textContains("晴禾選品・五店擴點討論")).assertExists()
        compose.onNode(textContains("14:00–15:00")).assertExists()
        compose.onNode(textContains("工作")).assertExists()
        compose.onNode(textContains("還有 25 分鐘")).assertExists()
        compose.onNode(textContains("下一場")).assertExists()
        compose.onAllNodes(textContains("開始錄音") and hasClickAction()).assertCountEquals(1)
        compose.onAllNodes(textContains("不在行事曆上？現在錄一場")).assertCountEquals(1)

        // 卡片上方不再重複寫一次下一場，也不寫假裝沒有的狀態句。
        compose.onAllNodes(textContains("會議要開始了")).assertCountEquals(0)
        compose.onAllNodes(textContains("目前沒有要錄的會議")).assertCountEquals(0)
        compose.onAllNodes(textContains("現在沒有排定的會議")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)

        compose.onNode(textContains("開始錄音") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("startRecordingForOccurrence:work|ev1|0"), actions.calls)

        compose.onNode(textContains("不在行事曆上？現在錄一場") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(
            listOf("startRecordingForOccurrence:work|ev1|0", "startRecording"),
            actions.calls,
        )
    }

    @Test
    fun emptyHomeHasNoGhostBlockBetweenRecordAndDraftsAt100And130() {
        val failures = mutableListOf<String>()
        val scale = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    HomeScreen(T1Ui(home = HomeView(nextEvent = HomeNextEvent.Absent)), NoActions)
                }
            }
        }
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            val record = compose.onNodeWithTag("home-manual-record").fetchSemanticsNode().boundsInRoot
            val emptyText = compose.onNode(textContains("今天還沒有草稿。")).fetchSemanticsNode().boundsInRoot
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            val density = compose.activity.resources.displayMetrics.density
            val width = view.width
            val refX = (width * 0.55f).toInt()
            val fromX = (width * 0.70f).toInt()
            val toX = (width * 0.98f).toInt()
            val top = (record.bottom + 2f * density).toInt().coerceAtLeast(0)
            val bottom = (emptyText.top - 18f * density).toInt().coerceAtMost(view.height - 1)
            assertTrue("fontScale=$fontScale 取樣區間為空 record=$record empty=$emptyText", bottom > top)
            var maxDiff = 0
            var worst = ""
            for (y in top until bottom step 2) {
                val ref = bitmap.getPixel(refX, y)
                for (x in fromX until toX step 4) {
                    val p = bitmap.getPixel(x, y)
                    val diff = maxOf(
                        kotlin.math.abs(Color.red(ref) - Color.red(p)),
                        kotlin.math.abs(Color.green(ref) - Color.green(p)),
                        kotlin.math.abs(Color.blue(ref) - Color.blue(p)),
                    )
                    if (diff > maxDiff) {
                        maxDiff = diff
                        worst = "x=$x y=$y ref=$ref pixel=$p"
                    }
                }
            }
            if (maxDiff > 2) {
                failures += "fontScale=$fontScale 首頁卡與草稿之間有不應出現的灰塊：maxDiff=$maxDiff（$worst；record=$record empty=$emptyText）"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun loadingNextEventShowsNeitherNoneSentenceNorCardNorManualRow() {
        val actions = Recorder()
        render(HomeView(nextEvent = HomeNextEvent.Loading), actions)

        compose.onNode(textContains("正在讀取首頁…")).assertExists()
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("開始錄音")).assertCountEquals(0)
        compose.onAllNodes(textContains("現在錄一場")).assertCountEquals(0)
        assertTrue(actions.calls.isEmpty())
    }

    @Test
    fun c2ShowsOneSentenceNoEmptyCardAndKeepsManualRecordEntry() {
        val actions = Recorder()
        render(HomeView(nextEvent = HomeNextEvent.None), actions)

        compose.onNode(textContains("今天沒有下一場了。")).assertExists()
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("home-next-card:updated")).assertCountEquals(0)
        compose.onAllNodes(textContains("開始錄音")).assertCountEquals(0)
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
        compose.onAllNodes(textContains("不在行事曆上？")).assertCountEquals(0)

        compose.onNode(textContains("現在錄一場") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("startRecording"), actions.calls)
    }

    @Test
    fun c3AbsentHidesCardAndNoneSentenceButKeepsOtherHomeContentAndManualEntry() {
        val actions = Recorder()
        val home = HomeView(
            nextEvent = HomeNextEvent.Absent,
            dueTodos = listOf(HomeDueView("todo_a", "整理 POS 欄位對照表", "今天", today = true)),
        )
        render(home, actions)

        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)
        compose.onAllNodes(textContains("開始錄音")).assertCountEquals(0)
        // 首頁其他內容照常：待辦列仍在。
        compose.onNode(hasTestTag("home-due:todo_a")).assertExists()
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
        compose.onAllNodes(textContains("不在行事曆上？")).assertCountEquals(0)

        compose.onNode(textContains("現在錄一場") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("startRecording"), actions.calls)
    }

    @Test
    fun c4UpdatedSameEventShowsUpdatedChipAndStillOneCard() {
        render(HomeView(nextEvent = next.copy(timeLabel = "15:30–16:30", countdownLabel = "還有 1 小時 55 分鐘", startClock = "15:30", updated = true)))

        compose.onNode(hasTestTag("home-next-card:updated")).assertExists()
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onNode(textContains("15:30–16:30")).assertExists()
        compose.onNode(textContains("已更新")).assertExists()
        compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).assertCountEquals(1)
        compose.onAllNodes(textContains("開始錄音") and hasClickAction()).assertCountEquals(1)
    }

    @Test
    fun recordingCardTakesPriorityOverNextEventCard() {
        val home = HomeView(
            nextEvent = next,
            recording = RecordingView(
                recordingId = "rec_1",
                elapsedLabel = "00:12",
                startedLabel = "14:00 開始",
                autoStopLabel = "15:10 自動停止",
                segmentsSaved = 1,
                levels = emptyList(),
            ),
        )
        render(home)

        assertTrue(
            "要有錄音中的卡片狀態",
            compose.onAllNodes(textContains("錄音中")).fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onNode(textContains("回到錄音") and hasClickAction()).assertExists()
        compose.onAllNodes(textContains("開始錄音")).assertCountEquals(0)
        compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).assertCountEquals(0)
    }

    @Test
    fun expiredSessionKeepsNextEventCardAndGoogleSignInEntry() {
        val actions = Recorder()
        render(HomeView(nextEvent = next, expired = true), actions)

        compose.onNode(textContains("晴禾選品・五店擴點討論")).assertExists()
        compose.onNode(textContains("14:00–15:00")).assertExists()
        compose.onNode(textContains("開始錄音") and hasClickAction()).assertExists()
        compose.onNode(textContains("用 Google 登入") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("signInWithGoogle"), actions.calls)
    }

    @Test
    fun expiredSessionWithoutNextEventStillShowsGoogleSignInAndManualEntry() {
        render(HomeView(nextEvent = HomeNextEvent.None, expired = true))

        compose.onNode(textContains("今天沒有下一場了。")).assertExists()
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
        compose.onNode(textContains("用 Google 登入") and hasClickAction()).performScrollTo().assertExists()
    }

    @Test
    fun microphoneDeniedCardTakesPriorityAndStillDescribesNextEvent() {
        render(HomeView(nextEvent = next, microphoneDenied = true))

        compose.onNode(textContains("沒有麥克風權限，無法錄音")).assertExists()
        compose.onNode(textContains("晴禾選品・五店擴點討論")).assertExists()
        compose.onNode(textContains("去開啟麥克風") and hasClickAction()).assertExists()
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
    }

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }
}
