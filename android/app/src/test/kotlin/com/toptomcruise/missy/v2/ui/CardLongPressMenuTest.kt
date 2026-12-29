package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi
import com.toptomcruise.missy.v2.data.brandimport.OpportunityActionKind
import com.toptomcruise.missy.v2.data.brief.BriefActionKind
import com.toptomcruise.missy.v2.data.brief.BriefCardUi
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #536：長按、滑動、捲動、點擊互不誤觸；震動跟隨錄音狀態；離線選單看得出來。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CardLongPressMenuTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val buzzes = mutableListOf<HapticFeedbackType>()
    private val phone = object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            buzzes += hapticFeedbackType
        }
    }

    @After
    fun tearDown() {
        RecorderState.capturing = false
    }

    private fun showHostCard(
        menuItems: List<CardMenuItem>,
        events: MutableList<String>,
        withScroll: Boolean = false,
    ) {
        compose.setContent {
            MissyTheme {
                CompositionLocalProvider(LocalHapticFeedback provides phone) {
                    val container = if (withScroll) {
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("scroll-host")
                    } else {
                        Modifier.fillMaxSize()
                    }
                    Column(container) {
                        Box(Modifier.testTag("card-host")) {
                            SwipeCard(
                                rightLabel = "完成",
                                onRight = { events += "right" },
                                onLeft = { events += "left" },
                                menuItems = menuItems,
                                tag = "test-card",
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(96.dp)
                                        .clickable { events += "tap" }
                                        .swipeCardActions()
                                        .testTag("test-card-body"),
                                )
                            }
                        }
                        if (withScroll) {
                            repeat(20) {
                                Box(Modifier.fillMaxWidth().height(96.dp))
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun longPressOpensMenuBuzzesOnceAndDoesNotTap() {
        val events = mutableListOf<String>()
        showHostCard(
            menuItems = listOf(CardMenuItem("移除") { events += "remove" }),
            events = events,
        )

        compose.longPressCard("card-host")
        compose.onNodeWithTag("card-menu").assertIsDisplayed()
        assertEquals(listOf(HapticFeedbackType.Confirm), buzzes)
        assertEquals("長按放手不可誤觸點擊", emptyList<String>(), events)

        compose.clickCardMenuItem("移除")
        assertEquals(listOf("remove"), events)
        compose.onAllNodes(hasTestTag("card-menu")).fetchSemanticsNodes().let {
            assertTrue("點選後選單要收起", it.isEmpty())
        }
    }

    @Test
    fun tapSwipeAndScrollDoNotTriggerLongPressMenu() {
        val events = mutableListOf<String>()
        showHostCard(
            menuItems = listOf(CardMenuItem("移除") { events += "remove" }),
            events = events,
            withScroll = true,
        )

        compose.onNodeWithTag("test-card-body").performClick()
        compose.waitForIdle()
        assertEquals(listOf("tap"), events)
        assertTrue(buzzes.isEmpty())
        compose.onAllNodes(hasTestTag("card-menu")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        events.clear()
        compose.onNodeWithTag("card-host").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(listOf("right"), events)
        compose.onAllNodes(hasTestTag("card-menu")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        events.clear()
        buzzes.clear()
        compose.onNodeWithTag("card-host").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(listOf("left"), events)
        compose.onAllNodes(hasTestTag("card-menu")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        events.clear()
        buzzes.clear()
        compose.onNodeWithTag("card-host").performTouchInput {
            down(center)
            moveBy(Offset(0f, -240f), delayMillis = 200)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 150L)
            up()
        }
        compose.waitForIdle()
        assertTrue("滑過觸控容差後就算停住也不該開選單：$events", events.isEmpty())
        assertTrue("垂直捲動不該震", buzzes.isEmpty())
        compose.onAllNodes(hasTestTag("card-menu")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }

        compose.onNodeWithTag("scroll-host").performTouchInput { swipeUp() }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("card-menu")).fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test
    fun longPressMenuDoesNotBuzzWhileRecording() {
        val events = mutableListOf<String>()
        showHostCard(
            menuItems = listOf(CardMenuItem("刪除") { events += "delete" }),
            events = events,
        )
        RecorderState.capturing = true

        compose.longPressCard("card-host")
        compose.onNodeWithTag("card-menu").assertIsDisplayed()
        assertTrue("錄音中不震", buzzes.isEmpty())
    }

    @Test
    fun offlineMenuItemsAreVisiblyDisabledAndShowHint() {
        val events = mutableListOf<String>()
        showHostCard(
            menuItems = listOf(
                CardMenuItem("改歸到別的商機", enabled = false, disabledHint = offlineDisabledHint(false)) {
                    events += "reassign"
                },
                CardMenuItem("刪除") { events += "delete" },
            ),
            events = events,
        )

        compose.longPressCard("card-host")
        compose.onNodeWithTag("card-menu-item:改歸到別的商機").assertIsNotEnabled()
        val menuTexts = compose.onAllNodes(
            androidx.compose.ui.test.SemanticsMatcher("any text") { true },
            useUnmergedTree = true,
        ).fetchSemanticsNodes().flatMap { node ->
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty()
        }.map { it.text.replace("\u2060", "") }
        assertTrue("停用的選單要看得出離線原因：$menuTexts", menuTexts.any { "離線時不能用" in it })
        compose.onNodeWithTag("card-menu-item:改歸到別的商機").performClick()
        compose.waitForIdle()
        assertTrue("停用的項目點了不執行", events.isEmpty())
    }

    @Test
    fun homeDueRowSwipesCompletesSnoozesAndOpensLongPressMenu() {
        val calls = mutableListOf<String>()
        val actions = object : T1Actions {
            override fun openTodoById(todoId: String) { calls += "open:$todoId" }
            override fun openDueEditForTodo(todoId: String) { calls += "dueEdit:$todoId" }
            override fun todoNudgeSeen(key: String): Boolean = true
            override fun todo(
                todoId: String,
                kind: TodoActionKind,
                snoozeUntilMs: Long?,
                replyText: String,
                removalReason: SuppressionReason?,
            ): String {
                calls += "todo:${kind.name.removePrefix("TODO_ACTION_KIND_")}:$todoId"
                return "cm_1"
            }
        }
        val available = TodoActionAvailability(complete = true, snooze = true, remove = true, add = false, reply = true, editText = true)
        compose.setContent {
            MissyTheme {
                HomeScreen(
                    T1Ui(
                        home = HomeView(
                            online = true,
                            dueTodos = listOf(
                                HomeDueView("todo_1", "整理報價單", "今天", today = true, brandName = "山嵐", dealName = "年約", actions = available),
                            ),
                        ),
                    ),
                    actions,
                )
            }
        }
        compose.waitForIdle()

        val custom = compose.onNodeWithTag("home-due-swipe:todo_1").fetchSemanticsNode().config
            .getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        assertTrue("TalkBack 要有全部動作：$custom", custom.containsAll(listOf("完成", "稍後", "改期限", "移除")))

        compose.onNodeWithTag("home-due:todo_1").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("open:todo_1"), calls)

        calls.clear()
        compose.swipeCard("home-due-swipe:todo_1", right = true)
        assertEquals(listOf("todo:COMPLETE:todo_1"), calls)

        calls.clear()
        compose.swipeCard("home-due-swipe:todo_1", right = false)
        assertEquals(listOf("todo:SNOOZE:todo_1"), calls)

        calls.clear()
        compose.longPressCard("home-due-swipe:todo_1")
        compose.clickCardMenuItem("改期限")
        assertEquals(listOf("dueEdit:todo_1"), calls)

        calls.clear()
        compose.longPressCard("home-due-swipe:todo_1")
        compose.clickCardMenuItem("移除")
        assertEquals(listOf("todo:REMOVE:todo_1"), calls)
    }

    @Test
    fun homeDueRowOfflineBlocksSwipeAndDisablesMenu() {
        val calls = mutableListOf<String>()
        val actions = object : T1Actions {
            override fun openDueEditForTodo(todoId: String) { calls += "dueEdit:$todoId" }
            override fun todoNudgeSeen(key: String): Boolean = true
            override fun todo(
                todoId: String,
                kind: TodoActionKind,
                snoozeUntilMs: Long?,
                replyText: String,
                removalReason: SuppressionReason?,
            ): String {
                calls += "todo:${kind.name.removePrefix("TODO_ACTION_KIND_")}:$todoId"
                return "cm_1"
            }
        }
        compose.setContent {
            MissyTheme {
                HomeScreen(
                    T1Ui(
                        home = HomeView(
                            online = false,
                            dueTodos = listOf(
                                HomeDueView(
                                    todoId = "todo_1",
                                    text = "整理報價單",
                                    dateLabel = "今天",
                                    today = true,
                                    brandName = "山嵐",
                                    dealName = "年約",
                                    actions = TodoActionAvailability.None,
                                ),
                            ),
                        ),
                    ),
                    actions,
                )
            }
        }
        compose.waitForIdle()

        compose.swipeCard("home-due-swipe:todo_1", right = true)
        compose.swipeCard("home-due-swipe:todo_1", right = false)
        assertTrue("離線拉不動也不送動作：$calls", calls.isEmpty())

        compose.longPressCard("home-due-swipe:todo_1")
        compose.onNodeWithTag("card-menu-item:改期限").assertIsNotEnabled()
        compose.onNodeWithTag("card-menu-item:移除").assertIsNotEnabled()
    }

    @Test
    fun homeDueRowOnlineBlockedSwipeDoesNotFlashOfflineIcon() {
        val online = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            MissyTheme {
                HomeScreen(
                    T1Ui(
                        home = HomeView(
                            online = online.value,
                            dueTodos = listOf(
                                HomeDueView(
                                    todoId = "todo_1",
                                    text = "整理報價單",
                                    dateLabel = "今天",
                                    today = true,
                                    brandName = "山嵐",
                                    dealName = "年約",
                                    actions = TodoActionAvailability.None,
                                ),
                            ),
                        ),
                    ),
                    object : T1Actions {
                        override fun todoNudgeSeen(key: String): Boolean = true
                    },
                )
            }
        }
        compose.waitForIdle()
        val offlineIcon = androidx.compose.ui.test.hasContentDescription("沒有網路")

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("home-due-swipe:todo_1").performTouchInput { swipeRight() }
        compose.mainClock.advanceTimeBy(150)
        compose.waitForIdle()
        assertEquals("有網路時手勢被擋不該閃離線圖示", 0, compose.onAllNodes(offlineIcon).fetchSemanticsNodes().size)

        compose.mainClock.autoAdvance = true
        online.value = false
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("home-due-swipe:todo_1").performTouchInput { swipeRight() }
        compose.mainClock.advanceTimeBy(150)
        compose.waitForIdle()
        assertEquals("沒網路時手勢被擋要閃離線圖示", 1, compose.onAllNodes(offlineIcon).fetchSemanticsNodes().size)
    }

    @Test
    fun briefOpportunityAndSilentRowsHaveNoInlineButtonsAndUseLongPressMenu() {
        val calls = mutableListOf<String>()
        val actions = object : T1Actions {
            override fun todoNudgeSeen(key: String): Boolean = true
            override fun startBrief(itemId: String, kind: BriefActionKind) { calls += "brief:${kind.name}:$itemId" }
            override fun startImportOpportunity(opportunityId: String, kind: OpportunityActionKind) {
                calls += "impopp:${kind.name}:$opportunityId"
            }
            override fun deleteSilentRecording(recordingId: String) { calls += "silentDelete:$recordingId" }
            override fun openProcessing(recordingId: String) { calls += "openProcessing:$recordingId" }
        }
        val brief = BriefCardView(
            BriefCardUi(
                itemId = "brief_1",
                dealId = "deal_1",
                brandId = "brand_1",
                brandName = "山嵐",
                dealName = "年約",
                reason = "兩週沒聯絡",
                nextStep = "確認報價進度",
            ),
        )
        val opp = ImportOpportunityCardUi(
            opportunityId = "opp_1",
            dealId = "deal_2",
            brandId = "brand_2",
            brandName = "晴禾",
            dealName = "年度續約",
            suggestedStage = DealPhase.PROPOSAL,
            nextStep = "寄出方案",
            dueDate = "2026-12-30",
            quote = "下週確認預算",
        )
        val silent = ProcessingView(
            recordingId = "rec_silent",
            phase = ProcessingPhases.Failed,
            startedLabel = "今天 13:05",
            headline = "沒有聽到說話",
            subline = "",
            segmentsTotal = 1,
            segmentsDone = 1,
            segmentsSaved = 1,
            failedSegments = emptyList(),
            skippedSegments = emptyList(),
            missingRanges = emptyList(),
            draftId = null,
            quotaLabel = null,
            detail = ProcessingPhases.EmptyTranscript,
            durationLabel = "3 秒",
            transcriptUntilLabel = null,
        )
        compose.setContent {
            MissyTheme {
                HomeScreen(
                    T1Ui(
                        home = HomeView(
                            online = true,
                            brief = listOf(brief),
                            opportunities = listOf(opp),
                            silentRecordings = listOf(silent),
                        ),
                    ),
                    actions,
                )
            }
        }
        compose.waitForIdle()

        assertTrue(compose.onAllNodes(hasTestTag("brief-remove:brief_1")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasTestTag("impopp-remove:opp_1")).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasTestTag("silent-recording-delete:rec_silent")).fetchSemanticsNodes().isEmpty())

        compose.longPressCard("brief-swipe:brief_1")
        compose.clickCardMenuItem("移除")
        assertEquals(listOf("brief:REMOVE:brief_1"), calls)

        calls.clear()
        compose.longPressCard("impopp-swipe:opp_1")
        compose.clickCardMenuItem("移除")
        assertEquals(listOf("impopp:REMOVE:opp_1"), calls)

        calls.clear()
        val silentActions = compose.onNodeWithTag("silent-recording:rec_silent").fetchSemanticsNode().config
            .getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        assertTrue("沒聽到說話的列 TalkBack 要有刪除：$silentActions", "刪除" in silentActions)
        compose.onNodeWithTag("silent-recording:rec_silent").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("openProcessing:rec_silent"), calls)

        calls.clear()
        compose.longPressCard("silent-recording-menu:rec_silent")
        compose.clickCardMenuItem("刪除")
        assertEquals(listOf("silentDelete:rec_silent"), calls)
    }

    @Test
    fun silentRecordingProcessingScreenUsesTopBarOverflowMenu() {
        val calls = mutableListOf<String>()
        val silent = ProcessingView(
            recordingId = "rec_silent",
            phase = ProcessingPhases.Failed,
            startedLabel = "今天 13:05",
            headline = "沒有聽到說話",
            subline = "沒有產生摘要、信稿與待辦",
            segmentsTotal = 1,
            segmentsDone = 1,
            segmentsSaved = 1,
            failedSegments = emptyList(),
            skippedSegments = emptyList(),
            missingRanges = emptyList(),
            draftId = null,
            quotaLabel = null,
            detail = ProcessingPhases.EmptyTranscript,
            durationLabel = "3 秒",
            transcriptUntilLabel = null,
        )
        compose.setContent {
            MissyTheme {
                ProcessingScreen(
                    T1Ui(screen = T1Screen.Processing, processing = silent),
                    object : T1Actions {
                        override fun deleteSilentRecording(recordingId: String) { calls += "delete:$recordingId" }
                    },
                )
            }
        }
        compose.waitForIdle()

        assertTrue(compose.onAllNodes(hasTestTag("silent-recording-page-delete:rec_silent")).fetchSemanticsNodes().isEmpty())
        compose.openTopBarMenu()
        compose.clickCardMenuItem("刪除")
        assertEquals(listOf("delete:rec_silent"), calls)
    }
}
