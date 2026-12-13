package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyColors
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 首頁多場草稿：錄音入口永遠在最上面；每張草稿各自展開、各自動作、各自收據。
 * 這一組測試刻意不經過 Repository，只給畫面固定資料；資料層另有 HomeDraftFeed／Journey 測試。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeDraftStackUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val actions = Recorder()

    private fun card(
        id: String,
        conclusion: String,
        startedLabel: String = "今天 09:30",
        startedToday: Boolean = true,
        pending: Int = 0,
        todos: Int = 0,
        letters: Int = 0,
        handled: Boolean = false,
        snoozed: Boolean = false,
    ) = DraftCardView(
        draftId = id,
        recordingId = "rec_$id",
        brand = null,
        brandMonogram = "會",
        startedLabel = startedLabel,
        startedToday = startedToday,
        conclusion = conclusion,
        pendingOpen = pending,
        pendingAnswered = 0,
        todoOpen = todos,
        letterCount = letters,
        handled = handled,
        snoozedUntilMs = if (snoozed) 1_766_000_300_000L else null,
        snoozedUntilLabel = if (snoozed) "今天 17:00" else null,
    )

    private fun render(home: HomeView) {
        val withSnooze = if (home.nextSnoozeLabel.isBlank()) home.copy(nextSnoozeLabel = "今天 17:00") else home
        compose.setContent { HomeScreen(T1Ui(home = withSnooze), actions) }
        compose.waitForIdle()
    }

    @Test
    fun startRecordingStaysAvailableWithOneDraft() {
        render(HomeView(drafts = listOf(card("a", "第一場結論", pending = 1, todos = 1, letters = 1))))
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("startRecording"), actions.calls)
    }

    @Test
    fun startRecordingStaysAvailableWithTwoDraftsAndProcessing() {
        render(
            HomeView(
                drafts = listOf(card("a", "第一場結論"), card("b", "第二場結論")),
                processings = listOf(processing("rec_p", "正在轉逐字稿")),
                online = false,
            ),
        )
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("startRecording"), actions.calls)
    }

    @Test
    fun twoDraftsBothVisibleAndEachActionUsesItsOwnDraftId() {
        render(
            HomeView(
                drafts = listOf(
                    card("a", "第一場結論", pending = 1, todos = 1, letters = 1),
                    card("b", "第二場結論", pending = 1, todos = 1, letters = 3),
                ),
            ),
        )
        compose.onNode(textContains("第一場結論") and hasClickAction()).performScrollTo().assertIsDisplayed()
        compose.onNode(textContains("第二場結論") and hasClickAction()).performScrollTo().assertIsDisplayed()

        compose.onNode(textContains("逐項處理（5 項）") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("openPagerById:b"), actions.calls)

        actions.calls.clear()
        compose.onNode(textContains("逐項處理（3 項）") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("openPagerById:a"), actions.calls)

        actions.calls.clear()
        compose.onNode(textContains("第二場結論") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(textContains("看全文") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("openDraftById:b"), actions.calls)
    }

    @Test
    fun recordingAndTwoProcessingsAreAllVisible() {
        render(
            HomeView(
                recording = RecordingView(
                    recordingId = "rec_live",
                    elapsedLabel = "12:40",
                    startedLabel = "16:30 開始",
                    autoStopLabel = "17:40 自動停止",
                    segmentsSaved = 2,
                    levels = listOf(0.2f, 0.6f),
                ),
                processings = listOf(
                    processing("rec_1", "正在轉逐字稿", "第 2／5 段"),
                    processing("rec_2", "今天的整理次數用完了", "明天 00:00 後會自動整理", phase = ProcessingPhases.Quota),
                ),
            ),
        )
        compose.onAllNodes(textContains("正在錄音")).assertCountEquals(1)
        compose.onAllNodes(textContains("錄音中")).assertCountEquals(2)
        compose.onNode(textContains("回到錄音") and hasClickAction()).assertIsDisplayed()
        compose.onNode(textContains("停止") and hasClickAction()).assertIsDisplayed()
        compose.onNode(textContains("正在轉逐字稿")).performScrollTo().assertIsDisplayed()
        compose.onNode(textContains("今天的整理次數用完了")).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun microphoneDeniedShowsPermissionEntryAndKeepsDrafts() {
        render(HomeView(microphoneDenied = true, drafts = listOf(card("a", "草稿照常顯示"))))
        compose.onNode(textContains("沒有麥克風權限")).assertIsDisplayed()
        compose.onNode(textContains("去開啟麥克風") and hasClickAction()).performClick()
        compose.onNode(textContains("草稿照常顯示") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun draftCardHasOneActionRowAndNoStandaloneExpandButton() {
        render(HomeView(drafts = listOf(card("a", "第一場結論"))))
        // 示意稿只有「稍後｜逐項處理」一列；展開靠卡身。
        compose.onAllNodes(textContains("展開明細") and hasClickAction()).assertCountEquals(0)
        compose.onNode(textContains("第一場結論") and hasClickAction() and hasContentDescription("展開明細"))
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNode(textContains("第一場結論") and hasClickAction()).performClick()
        compose.onNode(hasContentDescription("收起明細") and hasClickAction()).assertExists()
        compose.onNode(textContains("看全文") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun moreMenuIsARealMenuAndTargetsTheSameDraft() {
        render(HomeView(drafts = listOf(card("a", "第一場結論"), card("b", "第二場結論"))))
        compose.onAllNodes(hasContentDescription("草稿卡更多動作"))[1].performScrollTo().performClick()
        compose.onNode(textContains("看全文") and hasClickAction()).performClick()
        assertEquals(listOf("openDraftById:b"), actions.calls)
    }

    @Test
    fun moreMenuCanExpandTheCard() {
        render(HomeView(drafts = listOf(card("a", "第一場結論"))))
        compose.onAllNodes(hasContentDescription("草稿卡更多動作"))[0].performScrollTo().performClick()
        compose.onNode(textContains("展開明細") and hasClickAction()).performClick()
        compose.onNode(textContains("看全文") and hasClickAction()).performScrollTo().assertIsDisplayed()
        compose.onNode(hasContentDescription("收起明細") and hasClickAction()).assertExists()
    }

    @Test
    fun draftSectionShowsCountWhenAllAreToday() {
        render(HomeView(drafts = listOf(card("a", "第一場結論"), card("b", "第二場結論"))))
        compose.onNode(textContains("今天的草稿（2）")).assertExists()
    }

    @Test
    fun draftSectionIsNotCalledTodayWhenAnOlderDraftIsPending() {
        render(
            HomeView(
                drafts = listOf(
                    card("a", "今天那一場", startedLabel = "今天 09:30"),
                    card("b", "上週那一場", startedLabel = "12月5日（六）09:30", startedToday = false),
                ),
            ),
        )
        compose.onNode(textContains("待處理的草稿（2）")).performScrollTo().assertIsDisplayed()
        compose.onAllNodes(textContains("今天的草稿")).assertCountEquals(0)
    }

    @Test
    fun pendingCountUsesEmphasisOnlyWhenItIsNotZero() {
        render(HomeView(drafts = listOf(card("a", "有待查的", pending = 2))))
        val node = compose.onNodeWithTag("draft-counts:a", useUnmergedTree = true)
            .performScrollTo()
            .fetchSemanticsNode()
        assertTrue("待查數量要用 highlighter.text", capture(node).any { it == MissyColors.highlighterText.toArgb() })
    }

    @Test
    fun zeroPendingCountIsNotEmphasized() {
        render(HomeView(drafts = listOf(card("a", "沒有待查的", pending = 0, todos = 2))))
        val node = compose.onNodeWithTag("draft-counts:a", useUnmergedTree = true)
            .performScrollTo()
            .fetchSemanticsNode()
        assertTrue("0 處待查不該用待查色", capture(node).none { it == MissyColors.highlighterText.toArgb() })
    }

    @Test
    fun processingCardShowsRealSegmentCountAndLeaveNote() {
        render(
            HomeView(
                processings = listOf(
                    processing("rec_progress", "正在轉逐字稿", segmentsTotal = 3, segmentsDone = 1),
                ),
            ),
        )
        compose.onNode(textContains("可以先離開，好了會出現在這裡。")).performScrollTo().assertIsDisplayed()
        compose.onNode(hasTestTag("processing-progress:rec_progress:0")).assertExists()
        compose.onNode(hasTestTag("processing-progress:rec_progress:2")).assertExists()
        compose.onAllNodes(hasTestTag("processing-progress:rec_progress:3")).assertCountEquals(0)
    }

    @Test
    fun snoozeFromMoreMenuCanBeRestoredWithinFourSeconds() {
        render(HomeView(drafts = listOf(card("a", "第一場結論"))))
        compose.onAllNodes(hasContentDescription("草稿卡更多動作"))[0].performScrollTo().performClick()
        compose.onNode(textContains("今天 17:00 再回來") and hasClickAction()).performClick()
        assertEquals(listOf("snoozeDraft:a"), actions.calls)

        compose.waitUntilAtLeastOneExists(textContains("復原") and hasClickAction(), 5_000)
        compose.onNode(textContains("復原") and hasClickAction()).performClick()
        assertEquals(listOf("snoozeDraft:a", "restoreDraft:a"), actions.calls)
    }

    @Test
    fun leftSwipeSnoozesTheSameCard() {
        render(HomeView(drafts = listOf(card("a", "第一場結論"))))
        compose.onNode(textContains("第一場結論") and hasClickAction())
            .performScrollTo()
            .performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(listOf("snoozeDraft:a"), actions.calls)
    }

    @Test
    fun swipeKeepsTargetWhenAnotherDraftIsInserted() {
        val a = card("a", "第一場結論")
        val b = card("b", "第二場結論")
        val rows = androidx.compose.runtime.mutableStateOf(listOf(a))
        compose.setContent { HomeScreen(T1Ui(home = HomeView(drafts = rows.value)), actions) }
        val node = compose.onNode(textContains("第一場結論") and hasClickAction()).performScrollTo()
        node.performTouchInput { down(centerRight); moveTo(centerLeft, 100) }
        compose.runOnIdle { rows.value = listOf(b, a) }
        compose.waitForIdle()
        compose.onRoot().performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("snoozeDraft:a"), actions.calls)
    }

    @Test
    fun longPressKeepsTargetWhenAnotherDraftIsInserted() {
        val a = card("a", "第一場結論")
        val b = card("b", "第二場結論")
        val rows = androidx.compose.runtime.mutableStateOf(listOf(a))
        compose.setContent { HomeScreen(T1Ui(home = HomeView(drafts = rows.value)), actions) }
        compose.onNode(textContains("第一場結論") and hasClickAction())
            .performScrollTo()
            .performTouchInput { click() }
        compose.waitForIdle()
        compose.runOnIdle { rows.value = listOf(b, a) }
        compose.onNode(textContains("第二場結論") and hasClickAction())
            .performScrollTo()
            .performTouchInput { longClick() }
        compose.onNode(textContains("再回來") and hasClickAction()).performClick()
        assertEquals(listOf("snoozeDraft:b"), actions.calls)
    }

    @Test
    fun snoozedRowShowsActualWakeTimeInsteadOfNextSnoozeTime() {
        val a = card("a", "第一場結論", snoozed = true).copy(snoozedUntilLabel = "今天 09:00")
        render(HomeView(snoozedDrafts = listOf(a), nextSnoozeLabel = "今天 17:00"))
        compose.onAllNodes(textContains("今天 17:00")).assertCountEquals(0)
        compose.onNode(textContains("今天 09:00")).assertExists()
    }

    @Test
    fun fiftyDraftRecompositionTiming() {
        val rows = androidx.compose.runtime.mutableStateOf(List(50) { index ->
            card("perf_$index", "第 $index 場結論", pending = 1, todos = 1, letters = 1)
        })
        compose.setContent { HomeScreen(T1Ui(home = HomeView(drafts = rows.value)), actions) }
        compose.waitForIdle()
        val started = System.nanoTime()
        compose.runOnIdle { rows.value = rows.value.drop(1) }
        compose.waitForIdle()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        println("PERF recompose50to49=${elapsedMs}ms")
        compose.onAllNodes(textContains("第 0 場結論")).assertCountEquals(0)
    }

    @Test
    fun completedSegmentAfterAFailedOneIsDrawnAsCompletedNotTreating() {
        val row = processing(
            "r",
            "有一段轉不出來",
            phase = ProcessingPhases.Failed,
            segmentsTotal = 2,
            segmentsDone = 1,
        ).copy(
            failedSegments = listOf(0),
            segmentStates = listOf(
                com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator.PHASE_FAILED,
                com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator.PHASE_TRANSCRIBED,
            ),
        )
        render(HomeView(processings = listOf(row)))
        val second = compose.onNodeWithTag("processing-progress:r:1", useUnmergedTree = true)
            .performScrollTo()
            .fetchSemanticsNode()
        val pixels = capture(second)
        assertTrue("第 2 段已轉好，應畫完成色", pixels.any { it == MissyColors.textPrimary.toArgb() })
        assertTrue("第 2 段不該畫處理中色", pixels.none { it == MissyColors.missy.toArgb() })
    }

    @Test
    fun loadingHomeDoesNotOfferStartRecording() {
        render(HomeView(loaded = false))
        compose.onAllNodes(textContains("正在讀取首頁")).assertCountEquals(2)
        compose.onAllNodes(textContains("開始錄音") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun snoozedRowExpandsAndRestoresImmediately() {
        val snoozed = card("a", "先收起來的那場", snoozed = true)
        render(HomeView(snoozedDrafts = listOf(snoozed)))
        compose.onNode(textContains("稍後 · 1 場") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(textContains("拿回來") and hasClickAction()).performScrollTo().performClick()
        assertEquals(listOf("restoreDraft:a"), actions.calls)
    }

    @Test
    fun receiptTellsTheTruthAboutUnsentLettersAndStillOpensTheDraft() {
        val done = card("a", "今天處理完的那場", handled = true, letters = 3)
        render(HomeView(handledToday = listOf(done)))
        compose.onNode(textContains("還有 3 封信稿沒寄") and hasClickAction())
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf("openDraftById:a"), actions.calls)
    }

    @Test
    fun earlierReceiptsAreOneCollapsedRow() {
        render(
            HomeView(
                handledEarlier = listOf(
                    card("old", "上週處理完的", startedLabel = "12月5日（六）09:30", handled = true),
                ),
            ),
        )
        compose.onNode(textContains("之前處理好的 1 場") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(textContains("上週處理完的") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    private fun processing(
        recordingId: String,
        headline: String,
        subline: String = "",
        phase: String = ProcessingPhases.Uploading,
        segmentsTotal: Int = 5,
        segmentsDone: Int = 2,
    ) = ProcessingView(
        recordingId = recordingId,
        phase = phase,
        startedLabel = "今天 14:00",
        headline = headline,
        subline = subline,
        segmentsTotal = segmentsTotal,
        segmentsDone = segmentsDone,
        segmentsSaved = segmentsTotal,
        failedSegments = emptyList(),
        skippedSegments = emptyList(),
        missingRanges = emptyList(),
        draftId = null,
        quotaLabel = null,
        detail = "",
        durationLabel = null,
        transcriptUntilLabel = null,
    )

    private fun capture(node: androidx.compose.ui.semantics.SemanticsNode): List<Int> {
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val bounds = node.boundsInRoot
        val pixels = mutableListOf<Int>()
        for (x in bounds.left.toInt().coerceAtLeast(0) until bounds.right.toInt().coerceAtMost(view.width)) {
            for (y in bounds.top.toInt().coerceAtLeast(0) until bounds.bottom.toInt().coerceAtMost(view.height)) {
                pixels += bitmap.getPixel(x, y)
            }
        }
        return pixels
    }

    /** 設計稿用 U+00A0 綁數字與單位；測試只看人眼文字。 */
    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun startRecording() { calls += "startRecording" }
        override fun openDraftById(draftId: String, tab: DraftTab) { calls += "openDraftById:$draftId" }
        override fun openPagerById(draftId: String) { calls += "openPagerById:$draftId" }
        override fun snoozeDraft(draftId: String) { calls += "snoozeDraft:$draftId" }
        override fun restoreDraft(draftId: String) { calls += "restoreDraft:$draftId" }
    }
}
