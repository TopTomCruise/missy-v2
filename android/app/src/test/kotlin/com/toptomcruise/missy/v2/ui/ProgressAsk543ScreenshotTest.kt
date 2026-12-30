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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskStatus
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #543 截圖與行為驗收（412×915dp，100% 與 130% 字級）：
 * 1. 商機頁不再有推進清單（deal-progress 不存在），點階段看得到「以前記過的事」與階段歷史。
 * 2. 對話框提問卡：未回答、送了（升階＋復原）、還沒（待辦＋復原）、不用送（不再問＋復原）、復原後、標成交先問。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ProgressAsk543ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val gen = mutableIntStateOf(0)
    private val screenMode = mutableStateOf("chat")
    private val chatState = mutableStateOf(ChatView(progressAsks = listOf(sampleAsk())))
    private val dealUiState = mutableStateOf(sampleDealUi(withStageSheet = false))
    private val out by lazy { File("build/reports/progress-ask-543").apply { mkdirs() } }
    private var lastAction: String? = null

    private val actions = object : T1Actions {
        override fun answerProgressAsk(questionId: String, intent: ProgressAskIntent, text: String) {
            lastAction = "answer:$questionId:${intent.name}:$text"
        }
        override fun undoProgressAsk(questionId: String) {
            lastAction = "undo:$questionId"
        }
        override fun confirmDealWonFromAsk(dealId: String) {
            lastAction = "won:$dealId"
        }
    }

    @Test
    fun capturesChatAndDealStatesAt100And130AndVerifiesActions() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(gen.intValue) {
                        if (screenMode.value == "chat") {
                            MissyChatSheet(chatState.value, actions)
                        } else {
                            DealScreen(dealUiState.value, actions)
                        }
                    }
                }
            }
        }

        for (fontScale in listOf(1f, 1.3f)) {
            val pct = (fontScale * 100).toInt()

            // 1. 提問卡（未回答）
            showChat(fontScale, listOf(sampleAsk()))
            compose.onNodeWithTag("progress-ask-opt:ask_q1:PROGRESS_ASK_INTENT_DONE").performClick()
            assertEquals("answer:ask_q1:PROGRESS_ASK_INTENT_DONE:送了", lastAction)
            capture("01-ask-$pct.png")

            // 2. 已回答：送了（升階 + 復原）
            showChat(
                fontScale,
                listOf(
                    sampleAsk(
                        status = ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED,
                        answerIntent = ProgressAskIntent.PROGRESS_ASK_INTENT_DONE,
                        answerText = "送了",
                        recordedText = "方案設計與報價送出：已送給林經理",
                        stageChangeLabel = "提案／報價 → 議價",
                        dateLabel = "12月29日（二）",
                        canUndo = true,
                    ),
                ),
            )
            compose.onNodeWithTag("progress-ask-undo:ask_q1").performClick()
            assertEquals("undo:ask_q1", lastAction)
            capture("02-sent-$pct.png")

            // 3. 已回答：還沒（排成待辦 + 復原）
            showChat(
                fontScale,
                listOf(
                    sampleAsk(
                        status = ProgressAskStatus.PROGRESS_ASK_STATUS_TODO_CREATED,
                        answerIntent = ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET,
                        answerText = "還沒",
                        todoText = "寄五店導入報價給林經理",
                        todoDueLabel = "1月4日（一）",
                        dateLabel = "12月29日（二）",
                        canUndo = true,
                    ),
                ),
            )
            capture("03-notyet-$pct.png")

            // 4. 已回答：不用送（不再問 + 復原）
            showChat(
                fontScale,
                listOf(
                    sampleAsk(
                        status = ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED,
                        answerIntent = ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP,
                        answerText = "不用送",
                        canUndo = true,
                    ),
                ),
            )
            capture("04-skip-$pct.png")

            // 5. 復原後回到可回答
            showChat(
                fontScale,
                listOf(
                    sampleAsk(
                        status = ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED,
                        resultSummary = "已復原，可以重新回答。階段回到「提案／報價」，剛剛記下的也移除了。",
                    ),
                ),
            )
            compose.onNodeWithTag("progress-ask-undone:ask_q1").assertIsDisplayed()
            capture("05-undone-$pct.png")

            // 6. 標成交先問（不直接改成交）
            showChat(
                fontScale,
                listOf(
                    sampleAsk(
                        questionId = "ask_won",
                        question = "林經理說合約簽回了，要標成成交嗎？",
                        reason = "簽回後就可以結案；標成交前會先跟你確認。",
                        status = ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED,
                        answerIntent = ProgressAskIntent.PROGRESS_ASK_INTENT_DONE,
                        answerText = "簽回了",
                        recordedText = "合約與報價簽回",
                        needsWonConfirm = true,
                        dateLabel = "1月8日（五）",
                        canUndo = true,
                    ),
                ),
            )
            compose.onNodeWithTag("progress-ask-won-gate:ask_won").assertIsDisplayed()
            capture("06-won-gate-$pct.png")

            // 7. 商機頁：沒有推進清單
            showDeal(fontScale, withStageSheet = false)
            compose.onNodeWithTag("deal-progress").assertDoesNotExist()
            compose.onNodeWithTag("progress-section-toggle").assertDoesNotExist()
            capture("07-deal-$pct.png")

            // 8. 點階段：看到「以前記過的事」與階段歷史
            showDeal(fontScale, withStageSheet = true)
            compose.onNodeWithTag("stage-recorded-items").assertIsDisplayed()
            compose.onNodeWithTag("stage-recorded:executive_value_restatement").assertIsDisplayed()
            compose.onNodeWithText("高層會議重述價值", substring = true).assertIsDisplayed()
            capture("08-stage-sheet-$pct.png")
        }
        assertTrue(File(out, "01-ask-100.png").exists())
        assertTrue(File(out, "01-ask-130.png").exists())
        assertTrue(File(out, "08-stage-sheet-130.png").exists())
    }

    private fun applySystemFontScale(fontScale: Float) {
        // 對話與底部面板是獨立 Dialog 視窗，必須更新系統資源 fontScale 才會真的套用 130%。
        val resources = compose.activity.resources
        resources.configuration.fontScale = fontScale
        @Suppress("DEPRECATION")
        resources.displayMetrics.scaledDensity = resources.displayMetrics.density * fontScale
        @Suppress("DEPRECATION")
        resources.updateConfiguration(resources.configuration, resources.displayMetrics)
        scale.floatValue = fontScale
    }

    private fun showChat(fontScale: Float, asks: List<ProgressAskView>) {
        applySystemFontScale(fontScale)
        screenMode.value = "chat"
        chatState.value = ChatView(progressAsks = asks)
        gen.intValue += 1
        compose.waitForIdle()
    }

    private fun showDeal(fontScale: Float, withStageSheet: Boolean) {
        applySystemFontScale(fontScale)
        screenMode.value = "deal"
        dealUiState.value = sampleDealUi(withStageSheet = withStageSheet)
        gen.intValue += 1
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val width = view.width.coerceAtLeast(1)
        val height = view.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
        }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun sampleAsk(
        questionId: String = "ask_q1",
        question: String = "晴禾的報價送出去了嗎？",
        reason: String = "林經理說下週一預算要送審；報價沒送就進不了議價。",
        status: ProgressAskStatus = ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED,
        answerIntent: ProgressAskIntent = ProgressAskIntent.PROGRESS_ASK_INTENT_UNSPECIFIED,
        answerText: String = "",
        todoText: String = "",
        todoDueLabel: String = "",
        recordedText: String = "",
        stageChangeLabel: String = "",
        needsWonConfirm: Boolean = false,
        dateLabel: String = "",
        resultSummary: String = "",
        canUndo: Boolean = false,
    ) = ProgressAskView(
        questionId = questionId,
        dealId = "deal_wudian",
        brandName = "晴禾選品",
        dealName = "五店擴點",
        draftId = "draft_1229",
        question = question,
        reason = reason,
        options = listOf(
            ProgressAskOptionView(ProgressAskIntent.PROGRESS_ASK_INTENT_DONE, "送了"),
            ProgressAskOptionView(ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET, "還沒"),
            ProgressAskOptionView(ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP, "不用送"),
        ),
        sourceTimecode = "14:20",
        sourceQuote = "預算我下週一送審，報價要一起附進去。",
        sourceDateLabel = "12月29日（二）",
        status = status,
        answerIntent = answerIntent,
        answerText = answerText,
        todoText = todoText,
        todoDueLabel = todoDueLabel,
        recordedText = recordedText,
        stageChangeLabel = stageChangeLabel,
        needsWonConfirm = needsWonConfirm,
        dateLabel = dateLabel,
        resultSummary = resultSummary,
        canUndo = canUndo,
    )

    private fun sampleDealUi(withStageSheet: Boolean): T1Ui {
        val entry = DealProgressEntry.newBuilder()
            .setItemId("executive_value_restatement")
            .setDone(true)
            .setNote("已向林經理確認")
            .setRevision(2)
            .setRecordedAt(Timestamp.newBuilder().setSeconds(1766364000L))
            .build()
        val progress = DealProgressUi(
            revision = 2L,
            entries = mapOf("executive_value_restatement" to entry),
            done = setOf("executive_value_restatement"),
            candidates = emptyList(),
            suggestion = null,
            today = LocalDate.of(2026, 12, 29),
        )
        val deal = DealSummaryView(
            dealId = "deal_wudian",
            shortName = "五店擴點",
            facts = emptyList(),
            todos = listOf(
                DealTodoView(
                    todoId = "t1",
                    text = "寄五店導入時程給林經理",
                    dueLabel = "12月30日（三）",
                    revision = 1,
                ),
            ),
            stage = DealPhase.PROPOSAL,
            stageHistory = listOf(
                DealStageChangeView(
                    from = DealPhase.PROSPECT,
                    to = DealPhase.PROPOSAL,
                    atMs = 1766018400000L,
                ),
            ),
            progress = progress,
        )
        return T1Ui(
            brandPage = BrandPageView(
                brandId = "brand_qinghe",
                brandDisplayName = "晴禾選品",
                note = "",
                deals = listOf(deal),
            ),
            dealPage = deal,
            dealStagePanel = if (withStageSheet) {
                DealStagePanelView(
                    dealId = deal.dealId,
                    current = DealPhase.PROPOSAL,
                    online = true,
                    busy = false,
                    token = 1,
                )
            } else null,
        )
    }
}
