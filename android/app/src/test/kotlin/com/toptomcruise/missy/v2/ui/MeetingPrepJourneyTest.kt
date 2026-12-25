package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import java.io.File
import java.io.FileOutputStream
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.prep.ConfirmedMeetingDeal
import com.toptomcruise.missy.v2.data.prep.MeetingDealOption
import com.toptomcruise.missy.v2.data.prep.MeetingPrepActions
import com.toptomcruise.missy.v2.data.prep.MeetingPrepHistoryRowUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepLastTalkedUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepProgressUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepQuestionUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSuggestedDealUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepTodoUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepView
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #435：會前準備畫面旅程測試（涵蓋「要的結果」與「狀況」每一列畫面行為）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MeetingPrepJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class FakeActions : MeetingPrepActions {
        val calls = mutableListOf<String>()
        override fun openMeetingPrep(occurrenceKey: String) { calls += "open:$occurrenceKey" }
        override fun closeMeetingPrep() { calls += "close" }
        override fun retryMeetingPrep() { calls += "retry" }
        override fun confirmSuggestedDeal(dealId: String, brandId: String, brandName: String, dealName: String) {
            calls += "confirm:$brandId/$dealId"
        }
        override fun openMeetingDealPicker() { calls += "picker" }
        override fun closeMeetingDealPicker() { calls += "closePicker" }
        override fun pickMeetingDeal(dealId: String, brandId: String, brandName: String, dealName: String) {
            calls += "pick:$brandId/$dealId"
        }
        override fun clearMeetingDeal() { calls += "clear" }
        override fun openMeetingPrepDeal() { calls += "openDeal" }
        override fun openMeetingPrepTodo(todoId: String) { calls += "openTodo:$todoId" }
        override fun openMeetingPrepDraft(draftId: String) { calls += "openDraft:$draftId" }
        override fun startRecordingFromPrep() { calls += "record" }
    }

    private fun textNorm(needle: String): SemanticsMatcher = SemanticsMatcher("text contains '$needle'") { node ->
        val raw = node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
        raw.replace("\u2060", "").replace("\u00A0", " ").contains(needle)
    }

    @Test
    fun nextMeetingOpensPrepWithAllSectionsAndDrillDown() {
        val actions = FakeActions()
        val view = MeetingPrepView(
            occurrenceKey = "work|ev1|0",
            title = "晴禾選品・五店 POS 討論",
            timeLabel = "14:00–15:00",
            countdownLabel = "還有 25 分鐘",
            calendarName = "工作",
            location = "信義區總部 5F",
            attendees = listOf("林經理"),
            description = "今天確認欄位與報價時程",
            confirmed = ConfirmedMeetingDeal("brand_q", "晴禾選品", "deal_q", "五店 POS 導入", 1L),
            hasHistory = true,
            lastTalked = MeetingPrepLastTalkedUi("上次確認先試 2 家門市，等總監看報價。", estimated = true, dateLabel = "2026-12-20", draftId = "draft_1"),
            questions = listOf(
                MeetingPrepQuestionUi("pending_1", "pending", "E", "預算簽核人是誰？", "上次待確認", "會後待查", "draft_1"),
            ),
            openTodos = listOf(
                MeetingPrepTodoUi("todo_1", "draft_1", "寄出欄位對照表", "12/26", overdue = false),
            ),
            progress = MeetingPrepProgressUi("提案／報價", listOf("寄正式報價單"), listOf("付款條件" to "月結 30 天")),
            history = listOf(
                MeetingPrepHistoryRowUi("draft:draft_1", "五店導入初談", "12/20・對話紀錄", "draft_1"),
            ),
        )
        compose.setContent { MissyTheme { MeetingPrepScreen(view, recording = false, armed = false, actions = actions) } }
        compose.waitForIdle()

        compose.onNode(textNorm("信義區總部 5F"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("Missy 估"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("上次確認先試 2 家門市"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("預算簽核人是誰？"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("寄出欄位對照表"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("推進：提案／報價"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("寄正式報價單"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("往來紀錄"), useUnmergedTree = true).assertExists()
        // 不搬 V0 的「範圍待確認」。
        compose.onAllNodes(textNorm("範圍待確認"), useUnmergedTree = true).assertCountEquals(0)

        compose.onNodeWithTag("meeting-prep-todo:todo_1").performScrollTo().performClick()
        compose.onNodeWithTag("meeting-prep-question:pending_1").performScrollTo().performClick()
        compose.onNodeWithTag("meeting-prep-record").performClick()
        assertEquals(listOf("openTodo:todo_1", "openDraft:draft_1", "record"), actions.calls)
    }

    @Test
    fun firstMeetingShowsOnlyQuestionsAndNoHistory() {
        val view = MeetingPrepView(
            occurrenceKey = "work|first|0",
            title = "海風物流 初訪",
            timeLabel = "16:00–17:00",
            countdownLabel = "還有 2 小時",
            calendarName = "工作",
            confirmed = ConfirmedMeetingDeal("brand_h", "海風物流", "deal_h", "初談", 1L),
            hasHistory = false,
            questions = listOf(
                MeetingPrepQuestionUi("meddic:I", "meddic", "I", "確認目前痛點", "首次見面先了解現況", "MEDDIC I", null),
            ),
            progress = MeetingPrepProgressUi("潛在", listOf("約初次會議"), emptyList()),
        )
        compose.setContent { MissyTheme { MeetingPrepScreen(view, recording = false, armed = false, actions = FakeActions()) } }
        compose.waitForIdle()

        compose.onNodeWithTag("meeting-prep-no-history").assertExists()
        compose.onNode(textNorm("確認目前痛點"), useUnmergedTree = true).assertExists()
        compose.onAllNodes(hasTestTag("meeting-prep-last-talked")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("meeting-prep-history")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("meeting-prep-progress")).assertCountEquals(0)
        compose.onAllNodes(textNorm("答應過還沒做的"), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun firstMeetingShowsManuallyAddedTodoWhenPresent() {
        val view = MeetingPrepView(
            occurrenceKey = "work|first-todo|0",
            title = "海風物流 初訪",
            timeLabel = "16:00–17:00",
            countdownLabel = "還有 2 小時",
            calendarName = "工作",
            confirmed = ConfirmedMeetingDeal("brand_h", "海風物流", "deal_h", "初談", 1L),
            hasHistory = false,
            questions = listOf(
                MeetingPrepQuestionUi("meddic:I", "meddic", "I", "確認目前痛點", "首次見面先了解現況", "MEDDIC I", null),
            ),
            openTodos = listOf(
                MeetingPrepTodoUi("todo_m1", "", "先寄公司簡介", "12/26", overdue = false),
            ),
            progress = MeetingPrepProgressUi("潛在", listOf("約初次會議"), emptyList()),
        )
        compose.setContent { MissyTheme { MeetingPrepScreen(view, recording = false, armed = false, actions = FakeActions()) } }
        compose.waitForIdle()

        compose.onNodeWithTag("meeting-prep-no-history").assertExists()
        compose.onNode(textNorm("確認目前痛點"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("答應過還沒做的"), useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("meeting-prep-todo:todo_m1").assertExists()
        compose.onAllNodes(hasTestTag("meeting-prep-progress")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("meeting-prep-last-talked")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("meeting-prep-history")).assertCountEquals(0)
    }

    @Test
    fun mailHistoryRowOpensFullContentSheet() {
        val actions = FakeActions()
        val view = MeetingPrepView(
            occurrenceKey = "work|mail|0",
            title = "晴禾週會",
            timeLabel = "14:00–15:00",
            countdownLabel = "還有 15 分鐘",
            calendarName = "工作",
            confirmed = ConfirmedMeetingDeal("brand_q", "晴禾選品", "deal_q", "五店 POS", 1L),
            hasHistory = true,
            history = listOf(
                MeetingPrepHistoryRowUi(
                    key = "mail:m_1",
                    title = "王經理確認先試兩家門市，報價預計下週三前簽核完成。",
                    meta = "12/20・王經理・來信",
                    draftId = null,
                    mailId = "m_1",
                    mailSender = "王經理",
                    mailDate = "12/20",
                ),
            ),
        )
        compose.setContent { MissyTheme { MeetingPrepScreen(view, recording = false, armed = false, actions = actions) } }
        compose.waitForIdle()

        compose.onNodeWithTag("meeting-prep-history:mail:m_1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(
            textNorm("王經理") and androidx.compose.ui.test.SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.Heading,
                Unit,
            ),
            useUnmergedTree = true,
        ).assertExists()
        compose.onNode(textNorm("開啟商機") and hasClickAction()).performClick()
        assertEquals(listOf("openDeal"), actions.calls)
    }

    @Test
    fun suggestedDealShowsConfirmActionAndOfflineShowsRetry() {
        val actions = FakeActions()
        val view = MeetingPrepView(
            occurrenceKey = "work|sugg|0",
            title = "晴禾選品・對欄位",
            timeLabel = "14:00–15:00",
            countdownLabel = "還有 15 分鐘",
            calendarName = "工作",
            offline = true,
            error = "連不上雲端，顯示手機上已有的資料",
            suggestedDeals = listOf(
                MeetingPrepSuggestedDealUi("deal_q", "brand_q", "晴禾選品", "五店 POS 導入", "標題含晴禾選品"),
            ),
            availableDeals = listOf(
                MeetingDealOption("brand_q", "晴禾選品", "deal_q", "五店 POS 導入", "提案／報價"),
            ),
        )
        compose.setContent { MissyTheme { MeetingPrepScreen(view, recording = false, armed = false, actions = actions) } }
        compose.waitForIdle()

        compose.onNodeWithTag("meeting-prep-offline").assertExists()
        compose.onNodeWithTag("meeting-prep-retry").performClick()
        compose.onNodeWithTag("meeting-prep-confirm:deal_q").performScrollTo().performClick()
        assertEquals(listOf("retry", "confirm:brand_q/deal_q"), actions.calls)
    }

    @Test
    fun homeNextMeetingCardShowsConfirmedDealLabelOnlyWhenMappedAndOpensPrep() {
        var opened = ""
        val actions = object : T1Actions {
            override fun openMeetingPrep(occurrenceKey: String) { opened = occurrenceKey }
        }
        val mapped = HomeNextEvent.Present(
            occurrenceKey = "work|ev1|0",
            title = "晴禾週會",
            timeLabel = "14:00–15:00",
            countdownLabel = "還有 25 分鐘",
            startClock = "14:00",
            calendarName = "工作",
            dealLabel = "晴禾選品 · 五店 POS",
        )
        compose.setContent { MissyTheme { HomeScreen(T1Ui(home = HomeView(nextEvent = mapped)), actions) } }
        compose.waitForIdle()
        compose.onNodeWithTag("home-next-deal", useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("晴禾選品 · 五店 POS"), useUnmergedTree = true).assertExists()
        compose.onNode(textNorm("晴禾週會") and hasClickAction()).performClick()
        assertEquals("work|ev1|0", opened)
    }

    @Test
    fun captureScreenshotsAt100And130WhenRequested() {
        val outDir = File("build/reports/meeting-prep-screenshots").apply { mkdirs() }
        val view = MeetingPrepView(
            occurrenceKey = "work|ev1|0",
            title = "晴禾選品・五店 POS 討論",
            timeLabel = "14:00–15:00",
            countdownLabel = "還有 25 分鐘",
            calendarName = "工作",
            location = "信義區總部 5F",
            attendees = listOf("林經理", "陳營運長"),
            description = "今天確認欄位與報價時程",
            confirmed = ConfirmedMeetingDeal("brand_q", "晴禾選品", "deal_q", "五店 POS 導入", 1L),
            hasHistory = true,
            lastTalked = MeetingPrepLastTalkedUi("上次確認先試 2 家門市，等總監看報價。", estimated = true, dateLabel = "2026-12-20", draftId = "draft_1"),
            questions = listOf(
                MeetingPrepQuestionUi("pending_1", "pending", "E", "預算簽核人是誰？", "上次待確認", "會後待查", "draft_1"),
                MeetingPrepQuestionUi("meddic:M", "meddic", "M", "確認量化指標", "還沒有原話依據", "MEDDIC M", null),
            ),
            openTodos = listOf(
                MeetingPrepTodoUi("todo_1", "draft_1", "寄出欄位對照表", "12/26", overdue = false),
            ),
            progress = MeetingPrepProgressUi("提案／報價", listOf("寄正式報價單"), listOf("付款條件" to "月結 30 天")),
            history = listOf(
                MeetingPrepHistoryRowUi("draft:draft_1", "五店導入初談", "12/20・對話紀錄", "draft_1"),
            ),
        )
        val scale = mutableFloatStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme { MeetingPrepScreen(view, recording = false, armed = false, actions = FakeActions()) }
            }
        }
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            val decor = compose.activity.window.decorView
            val bmp = Bitmap.createBitmap(decor.width.coerceAtLeast(1), decor.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { decor.draw(Canvas(bmp)) }
            val name = if (fontScale == 1f) "meeting-prep-100.png" else "meeting-prep-130.png"
            FileOutputStream(File(outDir, name)).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
