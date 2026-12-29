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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DealProgressCandidate
import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseBasis
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.ExpectedCloseSuggestion
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.MeddicSource
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.data.timeline.TimelineItem
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import com.toptomcruise.missy.v2.data.timeline.timelineSpine
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #538 截圖與高度量測（Pixel 7：412×915dp）：
 * 10 件客戶在意的事、8 件待辦、2 筆往來（談過兩次的商機）。
 * 輸出至 build/reports/deal-order-538/<phase>/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealOrder538ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val uiState = mutableStateOf(sampleUi(pending = false))
    private val gen = mutableIntStateOf(0)
    private val phase = System.getenv("MISSY_SHOT_PHASE") ?: System.getProperty("missy.shotPhase", "after")
    private val out by lazy { File("build/reports/deal-order-538/$phase").apply { mkdirs() } }

    @Test
    fun captureFullAndStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(gen.intValue) {
                        DealScreen(uiState.value, NoOpActions)
                    }
                }
            }
        }
        val report = StringBuilder()

        for (fontScale in listOf(1f, 1.3f)) {
            val pct = (fontScale * 100).toInt()
            // 1. 平常狀態：改前／改後整頁長圖 + 高度與往來位置
            reset(fontScale, pending = false)
            val metrics = captureLong("deal-full-$pct.png")
            val timelineTopDp = timelineTopInContentDp()
            val screensToTimeline = timelineTopDp / 915f
            val totalScreens = metrics.totalDp / 915f
            report.appendLine("[$phase] normal $pct%: totalHeight=${metrics.totalDp.roundToInt()}dp (${"%.2f".format(totalScreens)} screens), timelineTop=${timelineTopDp.roundToInt()}dp (${"%.2f".format(screensToTimeline)} screens)")

            if (phase == "after" && fontScale == 1f) {
                assertTrue(
                    "100% 字級下往來必須在 3 個 Pixel 7 螢幕內看得到（實測 ${"%.2f".format(screensToTimeline)} 螢幕，${timelineTopDp.roundToInt()}dp）",
                    screensToTimeline < 3f,
                )
            }
            // 2. 客戶在意的事：收合與展開截圖（只有 after 模式有展開切換鈕；before 直接截該段）
            val factsToggle = compose.onAllNodes(SemanticsMatcher("facts-toggle") {
                it.config.getOrNull(SemanticsProperties.TestTag) == "facts-toggle"
            }).fetchSemanticsNodes()
            if (factsToggle.isNotEmpty()) {
                compose.onNodeWithTag("facts-toggle").performScrollTo()
                compose.waitForIdle()
                captureViewport("facts-collapsed-$pct.png")
                compose.onNodeWithTag("facts-toggle").performClick()
                compose.waitForIdle()
                captureViewport("facts-expanded-$pct.png")
                // 點開第一張有原話的卡片看原話與出處
                val firstToggle = compose.onAllNodes(SemanticsMatcher("first fact toggle") {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "fact-toggle:fact_1"
                }).fetchSemanticsNodes()
                if (firstToggle.isNotEmpty()) {
                    compose.onNodeWithTag("fact-toggle:fact_1").performScrollTo().performClick()
                    compose.waitForIdle()
                    captureViewport("facts-item-expanded-$pct.png")
                }
            } else {
                val label = compose.onAllNodes(SemanticsMatcher("最新事實") {
                    it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == "最新事實" }
                }).fetchSemanticsNodes()
                if (label.isNotEmpty()) {
                    scrollToNode(SemanticsMatcher("最新事實") {
                        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { t -> t.text == "最新事實" }
                    })
                    captureViewport("facts-before-$pct.png")
                }
            }

            // 3. 有一項待決定（階段待確認 + 預期成交日建議 + 推進待確認 + 失敗重試）
            reset(fontScale, pending = true)
            val pendingMetrics = captureLong("deal-pending-$pct.png")
            captureViewport("deal-pending-top-$pct.png", scrollTop = true)
            report.appendLine("[$phase] pending $pct%: totalHeight=${pendingMetrics.totalDp.roundToInt()}dp (${"%.2f".format(pendingMetrics.totalDp / 915f)} screens)")
        }
        File(out, "metrics.txt").writeText(report.toString())
        println(report.toString())
    }

    private fun reset(fontScale: Float, pending: Boolean) {
        scale.floatValue = fontScale
        uiState.value = sampleUi(pending = pending)
        gen.intValue++
        compose.waitForIdle()
    }

    private fun scrollNode() = compose.onNode(
        SemanticsMatcher("scrollable") { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null },
    )

    private fun timelineTopInContentDp(): Float {
        val density = compose.activity.resources.displayMetrics.density
        val scroller = scrollNode().fetchSemanticsNode()
        val axis = scroller.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: return -1f
        val curScrollPx = axis.value()
        val scrollerTopPx = scroller.positionInRoot.y
        val timeline = compose.onNodeWithTag("deal-timeline").fetchSemanticsNode()
        return (timeline.positionInRoot.y - scrollerTopPx + curScrollPx) / density
    }

    private fun scrollToNode(matcher: SemanticsMatcher) {
        val scroller = scrollNode().fetchSemanticsNode()
        val axis = scroller.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) ?: return
        val target = compose.onNode(matcher).fetchSemanticsNode()
        val desired = (target.boundsInRoot.top - scroller.boundsInRoot.top + axis.value() - 80f)
            .coerceIn(0f, axis.maxValue())
        compose.onNode(SemanticsMatcher("scrollable") {
            it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
        }).fetchSemanticsNode().config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, desired - axis.value())
        compose.waitForIdle()
    }

    private data class LongMetrics(val totalDp: Float, val widthPx: Int, val heightPx: Int)

    private fun captureViewport(name: String, scrollTop: Boolean = false) {
        if (scrollTop) {
            val scroller = scrollNode().fetchSemanticsNode()
            val axis = scroller.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            if (axis != null && axis.value() > 0f) {
                scroller.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, -axis.value())
                compose.waitForIdle()
            }
        }
        val view = compose.activity.window.decorView
        assertTrue("view has size", view.width > 0 && view.height > 0)
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bmp)) }
        File(out, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun captureLong(name: String): LongMetrics {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val density = compose.activity.resources.displayMetrics.density
        val scrollerNode = scrollNode().fetchSemanticsNode()
        val scrollAction = scrollerNode.config.getOrNull(SemanticsActions.ScrollBy)?.action
        val initialAxis = scrollerNode.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
            ?: error("missing scroll axis")
        val maxScroll = initialAxis.maxValue()
        val scrollerTop = scrollerNode.boundsInRoot.top.roundToInt()
        val scrollerHeight = scrollerNode.boundsInRoot.height.roundToInt()
        val totalHeightPx = (scrollerTop + scrollerHeight + maxScroll).roundToInt()
        val outBmp = Bitmap.createBitmap(view.width, totalHeightPx, Bitmap.Config.ARGB_8888)
        val outCanvas = Canvas(outBmp)

        // 先回到頂端抓頂欄與第一屏
        val startScroll = initialAxis.value()
        if (startScroll != 0f) {
            scrollAction?.invoke(0f, -startScroll)
            compose.waitForIdle()
        }
        val firstSlice = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(firstSlice)) }
        outCanvas.drawBitmap(firstSlice, 0f, 0f, null)

        var drawnEnd = scrollerTop + scrollerHeight
        val step = (scrollerHeight * 0.85f).roundToInt().coerceAtLeast(100)
        var target = step.toFloat()
        var current = 0f
        while (drawnEnd < totalHeightPx && maxScroll > 0f) {
            val next = target.coerceAtMost(maxScroll)
            scrollAction?.invoke(0f, next - current)
            compose.waitForIdle()
            val axisNow = scrollNode().fetchSemanticsNode()
                .config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)!!
            current = axisNow.value()
            val slice = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(slice)) }
            val destTop = (scrollerTop + current).roundToInt()
            val overlap = (drawnEnd - destTop).coerceAtLeast(0)
            val srcTop = (scrollerTop + overlap).coerceAtMost(view.height)
            val copyH = (scrollerHeight - overlap).coerceAtMost(totalHeightPx - drawnEnd).coerceAtMost(view.height - srcTop)
            if (copyH > 0) {
                val srcRect = android.graphics.Rect(0, srcTop, view.width, srcTop + copyH)
                val dstRect = android.graphics.Rect(0, drawnEnd, view.width, drawnEnd + copyH)
                outCanvas.drawBitmap(slice, srcRect, dstRect, null)
                drawnEnd += copyH
            }
            if (current >= maxScroll - 0.5f) break
            target += step
        }
        // 捲回頂端方便後續量測
        if (current > 0f) {
            scrollAction?.invoke(0f, -current)
            compose.waitForIdle()
        }
        File(out, name).outputStream().use { outBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return LongMetrics(totalHeightPx / density, view.width, totalHeightPx)
    }

    private companion object {
        val NoOpActions = object : T1Actions {}

        fun ts(seconds: Long): Timestamp = Timestamp.newBuilder().setSeconds(seconds).build()

        fun sampleUi(pending: Boolean): T1Ui {
            val today = LocalDate.of(2026, 12, 29)
            val facts = listOf(
                DealFactView(
                    "fact_1", "希望五店在週年慶前一起上線", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("如果能五店同時上線，我們活動就不用人工對帳了。", "會議 04:12"),
                    asksNow = true,
                ),
                DealFactView(
                    "fact_2", "總部預算需經董事會季度審核", DealFactStateUi.CONFIRMED,
                    DealFactSourceView("這筆預算要送下個月董事會確認。", "會議 08:30"),
                ),
                DealFactView(
                    "fact_3", "想保留現有會員點數制度", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("舊會員的點數一定要無痛移轉過來。", "通話 02:18"),
                    asksNow = true,
                    sync = if (pending) MutationSyncView(state = MutationSyncStateUi.REJECTED, clientMutationId = "m_fact_3", retryEnabled = true, onlineAction = true) else null,
                ),
                DealFactView(
                    "fact_4", "IT 窗口每週三下午才有空對接", DealFactStateUi.CONFIRMED,
                    DealFactSourceView("技術對接麻煩都排週三下午。", "會議 11:05"),
                ),
                DealFactView(
                    "fact_5", "希望報價拆成第一期與第二期", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("先給兩階段報價，這樣我們比較好過。", "通話 05:44"),
                    asksNow = true,
                ),
                DealFactView(
                    "fact_6", "重視資料匯出成 Excel 的彈性", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("財會每月底都需要自己拉 Excel 報表。", "會議 14:22"),
                    asksNow = true,
                ),
                DealFactView(
                    "fact_7", "門市店長希望操作畫面字大一點", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("資深店長反映平板上的字太小看不清楚。", "會議 18:03"),
                    asksNow = true,
                ),
                DealFactView(
                    "fact_8", "希望上線前安排一場倉管線上說明會", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("倉管同事比較少碰新系統，需要教學。", "通話 09:11"),
                    asksNow = true,
                ),
                DealFactView(
                    "fact_9", "要求保留三年交易歷史查詢", DealFactStateUi.CONFIRMED,
                    DealFactSourceView("稽核要求系統內查得到三年內的單。", "會議 22:17"),
                ),
                DealFactView(
                    "fact_10", "合約希望包含首年免費電話支援", DealFactStateUi.CUSTOMER_HOPE,
                    DealFactSourceView("剛上線那年如果能含電話客服我們會安心很多。", "通話 13:50"),
                    asksNow = true,
                ),
            )
            val todos = listOf(
                DealTodoView("t1", "整理 POS 欄位對照表寄給林經理", "12月30日（三）", dueDate = "2026-12-30"),
                DealTodoView("t2", "準備兩階段報價單初稿", "1月2日（六）", dueDate = "2027-01-02"),
                DealTodoView("t3", "確認舊會員點數匯入規格", "1月4日（一）", dueDate = "2027-01-04"),
                DealTodoView("t4", "約週三下午 IT 技術對接會議", "1月6日（三）", dueDate = "2027-01-06"),
                DealTodoView("t5", "提供 Excel 報表範例檔給財會", "1月7日（四）", dueDate = "2027-01-07"),
                DealTodoView("t6", "安排倉管線上說明會時段", "1月8日（五）", dueDate = "2027-01-08"),
                DealTodoView("t7", "確認三年歷史資料搬移費用", "1月10日（日）", dueDate = "2027-01-10"),
                DealTodoView("t8", "請客服主管確認首年電話支援方案", "1月12日（二）", dueDate = "2027-01-12"),
            )
            val timeline = timelineSpine(
                listOf(
                    TimelineItem(
                        kind = TimelineKind.MEETING,
                        date = LocalDate.of(2026, 12, 26),
                        atMs = 1_798_262_400_000L,
                        draftId = "draft_2",
                        title = "第二次需求與報價對齊會議",
                        hasTranscript = true,
                        durationMs = 2_400_000L,
                    ),
                    TimelineItem(
                        kind = TimelineKind.MEETING,
                        date = LocalDate.of(2026, 12, 18),
                        atMs = 1_797_571_200_000L,
                        draftId = "draft_1",
                        title = "初次拜訪與展店目標討論",
                        hasTranscript = true,
                        durationMs = 1_800_000L,
                    ),
                ),
                today,
            )
            val meddic = listOf(
                MeddicCell("M", MeddicState.EVIDENCE, listOf(MeddicSource("draft_2", "M", MeddicState.EVIDENCE, 1_798_262_400_000L, LocalDate.of(2026, 12, 26), "對齊會", "會議", "週年慶前五店上線", listOf("人工對帳每月少三天")))),
                MeddicCell("E", MeddicState.CONFIRMED, listOf(MeddicSource("draft_1", "E", MeddicState.CONFIRMED, 1_797_571_200_000L, LocalDate.of(2026, 12, 18), "初訪", "會議", "林經理與董事會", emptyList()))),
                MeddicCell("D1", MeddicState.NEEDS_REVIEW, emptyList()),
                MeddicCell("D2", MeddicState.GAP, emptyList()),
                MeddicCell("I", MeddicState.EVIDENCE, emptyList()),
                MeddicCell("C", MeddicState.MANUAL, emptyList()),
            )
            val close = ExpectedClose.newBuilder()
                .setDate("2027-01-30")
                .setOrigin(ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY)
                .setRevision(1)
                .setBasis(
                    ExpectedCloseBasis.newBuilder()
                        .setDraftId("draft_2")
                        .setQuote("林經理說董事會通過後，預計 1 月 30 日簽約")
                        .setOccurredAt(ts(1_798_262_400L)),
                )
                .apply {
                    if (pending) {
                        setSuggestion(
                            ExpectedCloseSuggestion.newBuilder()
                                .setDate("2027-02-15")
                                .setBasis(
                                    ExpectedCloseBasis.newBuilder()
                                        .setDraftId("draft_2")
                                        .setQuote("如果法務審比較久，可能會拖到二月中")
                                        .setOccurredAt(ts(1_798_262_400L)),
                                ),
                        )
                    }
                }
                .build()
            val stageAuto = DraftAutoAction.newBuilder()
                .setDraftId("draft_2")
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE)
                .setState(if (pending) DraftAutoState.DRAFT_AUTO_STATE_PENDING else DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
                .setStage(if (pending) DealStage.DEAL_STAGE_NEGOTIATION.number else DealStage.DEAL_STAGE_PROPOSAL.number)
                .setQuote(if (pending) "我們可以進到議價階段討論折扣" else "今天正式把提案與報價送出去了")
                .setOccurredAt(ts(1_798_262_400L))
                .build()
            val closeAuto = DraftAutoAction.newBuilder()
                .setDraftId("draft_2")
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE)
                .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
                .setText("2027-01-30")
                .setQuote("林經理說董事會通過後，預計 1 月 30 日簽約")
                .setOccurredAt(ts(1_798_262_400L))
                .build()
            val progressAuto = DraftAutoAction.newBuilder()
                .setDraftId("draft_2")
                .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS)
                .setItemId("proposal_and_quote_sent")
                .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
                .setDone(true)
                .setQuote("方案和報價今天都送出去了")
                .setOccurredAt(ts(1_798_262_400L))
                .build()
            val progressEntries = mapOf(
                "proposal_and_quote_sent" to DealProgressEntry.newBuilder()
                    .setItemId("proposal_and_quote_sent")
                    .setDone(true)
                    .setRevision(1)
                    .setRecordedAt(ts(1_798_262_400L))
                    .build(),
            )
            val candidates = if (pending) {
                listOf(
                    DealProgressCandidate.newBuilder()
                        .setDraftId("draft_2")
                        .setItemId("cooperation_and_launch_timeline")
                        .setState(DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING)
                        .setAutoState(DraftAutoState.DRAFT_AUTO_STATE_PENDING)
                        .setValue(DealTermValue.newBuilder().setText("二月簽約，四月正式上線"))
                        .setQuote("法務確認後可能改成二月簽約")
                        .setOccurredAt(ts(1_798_262_400L))
                        .build(),
                )
            } else {
                emptyList()
            }
            val deal = DealSummaryView(
                dealId = "deal_wudian",
                shortName = "五店擴點",
                facts = facts,
                todos = todos,
                data = DealDataState.READY,
                stage = DealPhase.PROPOSAL,
                expectedClose = close,
                progress = DealProgressUi(
                    revision = 1,
                    entries = progressEntries,
                    done = setOf("proposal_and_quote_sent"),
                    today = today,
                    candidates = candidates,
                ),
                autoActions = listOf(stageAuto, closeAuto, progressAuto),
                timeline = timeline,
                meddic = meddic,
            )
            val brand = BrandPageView(
                brandId = "brand_qinghe",
                brandDisplayName = "晴禾選品",
                deals = listOf(deal),
                data = DealDataState.READY,
                contacts = listOf(
                    ContactCardView(
                        id = "c_1",
                        name = "林經理",
                        title = "資訊部",
                        phoneMasked = "0912-***-678",
                        email = "lin@qinghe.example",
                    ),
                ),
            )
            return T1Ui(
                stateId = T1StateId.S38,
                screen = T1Screen.Deal,
                brandPage = brand,
                dealPage = deal,
                gmail = GmailView(state = GmailConnectionStateUi.CONNECTED, email = "tom@missy.example"),
            )
        }
    }
}
