package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 首頁「今天到期」區：逾期最久的在前、今天在最後、只有過期時改叫「還沒處理」、超過五件收合、
 * 通知沒開的小卡只在清單有東西且首頁讀完時出現；錄音入口永遠在最上面。
 * 這一組只給畫面固定資料，資料層另有 HomeDueListTest 與 HomeDueJourneyTest。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@OptIn(ExperimentalTestApi::class)
class HomeDueScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val actions = Recorder()
    private var settingsOpened = 0

    private fun due(
        id: String,
        text: String,
        label: String = "今天",
        today: Boolean = true,
        notSent: Boolean = false,
        brandName: String = "",
        dealName: String = "",
    ) = HomeDueView(
        todoId = id,
        text = text,
        dateLabel = label,
        today = today,
        notSent = notSent,
        brandName = brandName,
        dealName = dealName,
        actions = com.toptomcruise.missy.v2.data.draft.TodoActionAvailability(
            complete = true,
            snooze = true,
            remove = true,
            add = false,
            reply = true,
            editText = true,
        ),
    )

    private fun render(home: HomeView) {
        compose.setContent {
            HomeScreen(T1Ui(home = home), actions, onOpenSettings = { settingsOpened++ })
        }
        compose.waitForIdle()
    }

    @Test
    fun 今天到期照順序列出並顯示件數() {
        render(
            HomeView(
                dueTodos = listOf(
                    due("a", "整理 POS 欄位對照表"),
                    due("b", "確認 91APP 訂單匯出格式"),
                    due("c", "安排首週遠端協助"),
                ),
            ),
        )

        compose.onNode(textEquals("今天到期")).assertExists()
        compose.onNode(textEquals("3 件")).assertExists()
        val first = compose.onNodeWithTag("home-due:a").fetchSemanticsNode().boundsInRoot.top
        val second = compose.onNodeWithTag("home-due:b").fetchSemanticsNode().boundsInRoot.top
        val third = compose.onNodeWithTag("home-due:c").fetchSemanticsNode().boundsInRoot.top
        assertTrue("列要照資料層的順序排：$first／$second／$third", first < second && second < third)
    }

    @Test
    fun 還沒歸品牌的待辦照實顯示還沒歸不拿會冒充() {
        render(HomeView(dueTodos = listOf(due("a", "整理 POS 欄位對照表"))))

        compose.onNode(textContains("還沒歸品牌")).assertExists()
        compose.onAllNodes(textEquals("會")).assertCountEquals(0)
    }

    @Test
    fun 很長的品牌名稱不擠掉待辦文字與日期() {
        val title = "整理 POS 欄位對照表與首週導入排程"
        render(
            HomeView(
                dueTodos = listOf(
                    due("short", title, label = "今天", brandName = "晴禾選品", dealName = "五店擴點"),
                    due(
                        "long",
                        title,
                        label = "昨天到期",
                        today = false,
                        brandName = "山霧美業國際股份有限公司台北旗艦門市與南部加盟事業處",
                        dealName = "品牌官網改版",
                    ),
                ),
            ),
        )

        compose.onNode(textEquals("晴禾選品"), useUnmergedTree = true).assertExists()
        compose.onNode(textEquals("五店擴點"), useUnmergedTree = true).assertExists()
        compose.onNode(textContains("山霧美業國際"), useUnmergedTree = true).assertExists()
        compose.onNode(textEquals("品牌官網改版"), useUnmergedTree = true).assertExists()

        val titles = compose.onAllNodes(textEquals(title), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("兩列都要看得到待辦文字", 2, titles.size)
        val shortWidth = titles[0].boundsInRoot.width
        val longWidth = titles[1].boundsInRoot.width
        assertTrue("很長的品牌不擠掉待辦文字：$shortWidth／$longWidth", kotlin.math.abs(shortWidth - longWidth) <= 1f)

        val dates = compose.onAllNodes(textEquals("今天"), useUnmergedTree = true).fetchSemanticsNodes() +
            compose.onAllNodes(textEquals("昨天到期"), useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("兩列的日期都看得到", 2, dates.size)
        val dateLefts = dates.map { it.boundsInRoot.left }
        assertTrue("很長的品牌不擠掉日期：$dateLefts", kotlin.math.abs(dateLefts.max() - dateLefts.min()) <= 1f)
    }

    @Test
    fun 點哪一列就開哪一件() {
        render(
            HomeView(
                dueTodos = listOf(due("a", "第一件"), due("b", "第二件")),
            ),
        )
        compose.onNodeWithTag("home-due:b").performScrollTo().performClick()
        assertEquals(listOf("openTodoById:b"), actions.calls)
    }

    @Test
    fun 只有過期時區名寫還沒處理() {
        render(
            HomeView(
                dueTodos = listOf(
                    due("old", "更早到期的那件", "12月11日（五）", today = false),
                    due("yesterday", "昨天到期的那件", "昨天到期", today = false),
                ),
            ),
        )

        compose.onNode(textEquals("還沒處理")).assertExists()
        compose.onAllNodes(textEquals("今天到期")).assertCountEquals(0)
        compose.onAllNodes(textEquals("到期")).assertCountEquals(0)
    }

    @Test
    fun 今天加過期區名寫到期件數算全部() {
        render(
            HomeView(
                dueTodos = listOf(
                    due("a", "今天第一件"),
                    due("b", "今天第二件"),
                    due("old", "更早到期的那件", "12月11日（五）", today = false),
                ),
            ),
        )

        compose.onNode(textEquals("到期")).assertExists()
        compose.onAllNodes(textEquals("今天到期")).assertCountEquals(0)
        compose.onNode(textEquals("3 件")).assertExists()
        compose.onNode(textContains("今天有 2 件到期。")).assertExists()
    }

    @Test
    fun 超過五件先放五件其餘收進還有兩件原地展開() {
        render(HomeView(dueTodos = (1..7).map { due("t$it", "第 $it 件") }))

        compose.onNode(hasTestTag("home-due:t5")).assertExists()
        compose.onAllNodes(hasTestTag("home-due:t6")).assertCountEquals(0)
        compose.onNode(textContains("還有 2 件") and hasClickAction()).performScrollTo().performClick()
        compose.onNode(hasTestTag("home-due:t6")).performScrollTo().assertExists()
        compose.onNode(hasTestTag("home-due:t7")).performScrollTo().assertExists()
    }

    @Test
    fun 逾期很多件今天被收進還有N件時不用展開也看得出今天幾件() {
        render(
            HomeView(
                dueTodos = listOf(
                    due("o1", "逾期第一件", "12月9日（三）", today = false),
                    due("o2", "逾期第二件", "12月10日（四）", today = false),
                    due("o3", "逾期第三件", "12月11日（五）", today = false),
                    due("o4", "逾期第四件", "12月12日（六）", today = false),
                    due("o5", "逾期第五件", "12月13日（日）", today = false),
                    due("t1", "今天第一件"),
                    due("t2", "今天第二件"),
                ),
            ),
        )

        compose.onNode(hasTestTag("home-due:o5")).assertExists()
        compose.onAllNodes(hasTestTag("home-due:t1")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("home-due:t2")).assertCountEquals(0)
        compose.onNode(textContains("還有 2 件") and hasClickAction()).assertExists()
        compose.onNode(textContains("今天 2 件")).assertExists()
    }

    @Test
    fun 通知沒開且有清單時顯示小卡按了去系統設定() {
        render(HomeView(dueTodos = listOf(due("a", "到期的事")), notificationDenied = true))

        compose.onNode(textContains("通知沒開")).assertExists()
        compose.onNode(textContains("今天到期的事還是會出現在首頁。")).assertExists()
        compose.onNode(textContains("去開啟通知") and hasClickAction()).performScrollTo().performClick()
        assertEquals(1, settingsOpened)
    }

    @Test
    fun 通知沒開但沒有要列的時候不顯示提示卡() {
        render(HomeView(notificationDenied = true))
        compose.onAllNodes(textContains("通知沒開")).assertCountEquals(0)
    }

    @Test
    fun 首頁還在讀不先閃出通知沒開或空的一區() {
        render(
            HomeView(
                loaded = false,
                notificationDenied = true,
                dueTodos = listOf(due("a", "到期的事")),
            ),
        )

        compose.onAllNodes(textContains("通知沒開")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天到期")).assertCountEquals(0)
        compose.onAllNodes(textContains("到期的事")).assertCountEquals(0)
    }

    @Test
    fun 沒有要列的整區不出現() {
        render(HomeView())
        compose.onAllNodes(textContains("今天到期")).assertCountEquals(0)
        compose.onAllNodes(textContains("還沒處理")).assertCountEquals(0)
    }

    @Test
    fun 今天到期在正在處理下面草稿上面() {
        render(
            HomeView(
                processings = listOf(
                    ProcessingView(
                        recordingId = "rec_p",
                        phase = ProcessingPhases.Uploading,
                        startedLabel = "今天 14:00",
                        headline = "正在轉逐字稿",
                        subline = "",
                        segmentsTotal = 2,
                        segmentsDone = 1,
                        segmentsSaved = 2,
                        failedSegments = emptyList(),
                        skippedSegments = emptyList(),
                        missingRanges = emptyList(),
                        draftId = null,
                        quotaLabel = null,
                        detail = "",
                        durationLabel = null,
                        transcriptUntilLabel = null,
                    ),
                ),
                drafts = listOf(
                    DraftCardView(
                        draftId = "draft_a",
                        recordingId = "rec_a",
                        brand = null,
                        brandMonogram = "會",
                        conclusion = "這一場的結論",
                        pendingOpen = 0,
                        pendingAnswered = 0,
                        todoOpen = 0,
                        letterCount = 0,
                        handled = false,
                    ),
                ),
                dueTodos = listOf(due("a", "到期的事")),
            ),
        )

        val processingTop = compose.onNode(textContains("正在轉逐字稿")).fetchSemanticsNode().boundsInRoot.top
        val dueTop = compose.onNodeWithTag("home-due:a").fetchSemanticsNode().boundsInRoot.top
        val draftTop = compose.onNode(textContains("會後草稿好了")).fetchSemanticsNode().boundsInRoot.top
        assertTrue("今天到期要在正在處理下面：$processingTop／$dueTop", processingTop < dueTop)
        assertTrue("今天到期要在草稿上面：$dueTop／$draftTop", dueTop < draftTop)
    }

    @Test
    fun 正在錄音時錄音入口仍在今天到期上面() {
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
                dueTodos = listOf(due("a", "到期的事")),
            ),
        )

        val recordingTop = compose.onNode(textContains("回到錄音")).fetchSemanticsNode().boundsInRoot.top
        val dueTop = compose.onNodeWithTag("home-due:a").fetchSemanticsNode().boundsInRoot.top
        assertTrue("錄音入口要在今天到期上面：$recordingTop／$dueTop", recordingTop < dueTop)
    }

    @Test
    fun 沒送出那一列標沒有送出() {
        render(HomeView(dueTodos = listOf(due("a", "完成沒送出", notSent = true))))

        compose.onNode(textContains("沒有送出")).assertExists()
        compose.onNodeWithTag("home-due:a").performScrollTo().performClick()
        assertEquals(listOf("openTodoById:a"), actions.calls)
    }

    @Test
    fun 有草稿時那句還講草稿不講到期件數() {
        render(
            HomeView(
                drafts = listOf(
                    DraftCardView(
                        draftId = "draft_a",
                        recordingId = "rec_a",
                        brand = null,
                        brandMonogram = "會",
                        conclusion = "這一場的結論",
                        pendingOpen = 0,
                        pendingAnswered = 0,
                        todoOpen = 0,
                        letterCount = 0,
                        handled = false,
                    ),
                ),
                dueTodos = listOf(due("a", "今天第一件"), due("b", "今天第二件")),
            ),
        )

        compose.onNode(textContains("今天有 1 場草稿要處理")).assertExists()
        compose.onAllNodes(textContains("今天有 2 件到期。")).assertCountEquals(0)
    }

    /** 設計稿用 U+00A0 綁數字與單位；測試只看人眼文字。 */
    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private fun textEquals(value: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $value") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "") == value
            }
        }

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun openTodoById(todoId: String) {
            calls += "openTodoById:$todoId"
        }
    }
}
