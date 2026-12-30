package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.Deal
import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.MorningBriefItem
import com.toptomcruise.missy.v2.ProgressAskOption
import com.toptomcruise.missy.v2.ProgressAsk
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskStatus
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ProgressAskFakeCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #543 端到端旅程測試（真路徑）：
 * 整理完會議草稿 → 雲端自動觸發評估（不手動呼叫 progress-ask API）→ 使用者開對話框看到題目 →
 * 三種回答（送了／還沒／不用送）與復原 → 重開 App 狀態還在 → 標成交一律先問。
 * 同時以真資料路徑輸出 100% 與 130% 截圖到 build/reports/progress-ask-543-e2e/。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ProgressAskJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = ProgressAskFakeCloud()
    private val network = FakeOnlineNetwork()
    private val dir = TestDatabaseDirs.newDir("progress-ask-e2e-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>
    private val out by lazy { File("build/reports/progress-ask-543-e2e").apply { mkdirs() } }

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        vault = testVault(clock)
        auth = AuthRepository(api, FakeAuthSession(), { _, _ -> "id-token" }, "client-id")
        seedDeal()
        repository = buildRepository(vault)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
    }

    private fun seedDeal() {
        api.base.base.brands[BRAND_ID] = Brand.newBuilder()
            .setBrandId(BRAND_ID)
            .setDisplayName("晴禾選品")
            .setRevision(1)
            .build()
        api.base.deals[DEAL_ID] = Deal.newBuilder()
            .setDealId(DEAL_ID)
            .setBrandId(BRAND_ID)
            .setShortName("五店擴點")
            .setStage(DealStage.DEAL_STAGE_PROPOSAL)
            .setRevision(1)
            .build()
        api.dealStages[DEAL_ID] = DealStage.DEAL_STAGE_PROPOSAL
    }

    @Test
    fun 會議整理完自動提問_三種回答與復原_重開App仍在() {
        // 1. 會議整理完並歸到商機（不手動呼叫任何 progress-ask API）。
        val draft = runBlocking {
            api.createDraft(
                recordingId = "rec_e2e_1",
                brandId = BRAND_ID,
                transcript = emptyList(),
                startedAtMs = 1_766_000_000_000L,
                timezone = "Asia/Taipei",
                durationMs = 60_000L,
                segmentCount = 1,
                missingRanges = emptyList(),
                dealId = DEAL_ID,
            )
        }
        val qId = "ask_${draft.draftId}"
        show()

        // 2. 使用者打開對話框 → 自動拉回題目。
        openChat()
        settle { exists("progress-ask:$qId") }
        assertTrue("應該走過正式 listProgressAsks 端點", api.listCalls >= 1)
        assertSays("報價已經送給林經理了嗎？")
        captureBothScales("e2e-01-ask")

        // 3. 按「送了」（DONE）→ 升階＋可復原。
        clickTag("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_DONE.name}")
        settle { exists("progress-ask-result:$qId") && count("提案／報價 → 議價") > 0 }
        assertEquals(DealStage.DEAL_STAGE_NEGOTIATION, api.dealStages[DEAL_ID])
        assertEquals(ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED, api.asks[qId]?.status)
        captureBothScales("e2e-02-done")

        // 4. 復原 → 階段退回、題目回到可重新回答。
        clickTag("progress-ask-undo:$qId")
        settle { exists("progress-ask-undone:$qId") && exists("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_DONE.name}") }
        assertEquals(DealStage.DEAL_STAGE_PROPOSAL, api.dealStages[DEAL_ID])
        assertEquals(ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED, api.asks[qId]?.status)
        captureBothScales("e2e-05-undone")

        // 5. 按「還沒」（NOT_YET）→ 建待辦。
        clickTag("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET.name}")
        settle { exists("progress-ask-result:$qId") && count("已加入待辦") > 0 }
        assertTrue(api.createdTodos.contains("寄報價單給林經理"))
        captureBothScales("e2e-03-notyet")

        // 6. 復原後改按「不用送」（SKIP）→ 不再問。
        clickTag("progress-ask-undo:$qId")
        settle { exists("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP.name}") }
        assertFalse(api.createdTodos.contains("寄報價單給林經理"))
        clickTag("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP.name}")
        settle { exists("progress-ask-result:$qId") && count("好，以後不再問這件事") > 0 }
        assertTrue(api.suppressedKeys.contains("$DEAL_ID:quote_sent"))
        captureBothScales("e2e-04-skip")

        // 7. 模擬重開 App：丟掉舊 Repository 與 Presenter，重建並再打開對話框 → 結果仍在。
        repository = buildRepository(vault)
        val reopened = newPresenter()
        compose.runOnUiThread { presenter.value = reopened }
        compose.waitForIdle()
        openChat()
        settle { exists("progress-ask-result:$qId") && count("好，以後不再問這件事") > 0 }
        assertEquals(ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED, api.asks[qId]?.status)
        assertTrue("重開後應再次拉取雲端狀態", api.listCalls >= 2)
    }

    @Test
    fun 標成交一律先問_按標成成交才改階段() {
        api.onAutoEvaluate = { draft -> ProgressAskFakeCloud.defaultAskFor(draft, DealStage.DEAL_STAGE_WON) }
        api.base.deals[DEAL_ID] = api.base.deals[DEAL_ID]!!.toBuilder().setStage(DealStage.DEAL_STAGE_NEGOTIATION).build()
        api.dealStages[DEAL_ID] = DealStage.DEAL_STAGE_NEGOTIATION
        vault.saveDeal(api.base.deals[DEAL_ID]!!, pending = false)

        val draft = runBlocking {
            api.createDraft(
                recordingId = "rec_e2e_won",
                brandId = BRAND_ID,
                transcript = emptyList(),
                startedAtMs = 1_766_000_000_000L,
                timezone = "Asia/Taipei",
                durationMs = 60_000L,
                segmentCount = 1,
                missingRanges = emptyList(),
                dealId = DEAL_ID,
            )
        }
        val qId = "ask_${draft.draftId}"
        show()
        openChat()
        settle { exists("progress-ask:$qId") }

        clickTag("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_DONE.name}")
        settle { exists("progress-ask-won-gate:$qId") }
        assertEquals("問句只出現一次", 1, countIn("progress-ask-result:$qId", "要標成成交嗎"))
        assertEquals("還沒按標成成交前不能自動改成成交", DealStage.DEAL_STAGE_NEGOTIATION, api.dealStages[DEAL_ID])
        captureBothScales("e2e-06-won-gate")

        clickTag("progress-ask-won-confirm:$qId")
        settle { count("已標成成交") > 0 }
        assertEquals(DealStage.DEAL_STAGE_WON, api.base.deals[DEAL_ID]?.stage)
    }

    @Test
    fun 舊版雲端回不支援與409衝突_對話照常運作不覆蓋() {
        // 舊版雲端不支援 /v1/progress-asks → 對話照常打開。
        api.oldCloudUnsupported = true
        show()
        openChat()
        assertEquals(0, compose.onAllNodes(hasTag("progress-ask:")).fetchSemanticsNodes().size)
        compose.runOnUiThread { presenter.value.closeMissy() }
        compose.waitForIdle()

        // 恢復新版雲端，模擬別台先回答導致 409。
        api.oldCloudUnsupported = false
        val draft = runBlocking {
            api.createDraft(
                recordingId = "rec_e2e_conflict",
                brandId = BRAND_ID,
                transcript = emptyList(),
                startedAtMs = 1_766_000_000_000L,
                timezone = "Asia/Taipei",
                durationMs = 60_000L,
                segmentCount = 1,
                missingRanges = emptyList(),
                dealId = DEAL_ID,
            )
        }
        val qId = "ask_${draft.draftId}"
        openChat()
        settle { exists("progress-ask:$qId") }

        // 別處先回答成 SKIP，revision 變成 2。
        api.asks[qId] = api.asks[qId]!!.toBuilder()
            .setStatus(ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED)
            .setAnswerIntent(ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP)
            .setAnswerText("不用送")
            .setResultSummary("好，以後不再問這件事")
            .setRevision(2L)
            .build()

        clickTag("progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_DONE.name}")
        settle { count("剛在別處改過，先顯示最新的") > 0 && count("好，以後不再問這件事") > 0 }
        assertEquals(ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED, api.asks[qId]?.status)
    }

    @Test
    fun 送出中不能重複送出_逾時重試沿用同一編號() {
        val draft = runBlocking {
            api.createDraft(
                recordingId = "rec_e2e_retry",
                brandId = BRAND_ID,
                transcript = emptyList(),
                startedAtMs = 1_766_000_000_000L,
                timezone = "Asia/Taipei",
                durationMs = 60_000L,
                segmentCount = 1,
                missingRanges = emptyList(),
                dealId = DEAL_ID,
            )
        }
        val qId = "ask_${draft.draftId}"
        val doneTag = "progress-ask-opt:$qId:${ProgressAskIntent.PROGRESS_ASK_INTENT_DONE.name}"
        show()
        openChat()
        settle { exists(doneTag) }

        // 1. 擋住第一次回答回應：送出中選項停用，直接再呼叫 controller 也不得發出第二筆請求。
        val gate = CompletableDeferred<Unit>()
        api.answerGate = gate
        clickTag(doneTag)
        settle { api.answerCalls == 1 && ui().missy?.chat?.busy == true }
        compose.onNodeWithTag(doneTag).assertIsNotEnabled()
        compose.runOnUiThread {
            presenter.value.answerProgressAsk(qId, ProgressAskIntent.PROGRESS_ASK_INTENT_DONE, "送了")
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        compose.waitForIdle()
        assertEquals("送出中不得送出第二筆回答請求", 1, api.answerCalls)

        // 2. 模擬逾時失敗 → 按鈕恢復可按，重送沿用完全相同的 clientMutationId 並成功套用。
        api.failNextAnswerTimeout = true
        gate.complete(Unit)
        settle { count("回應逾時") > 0 && ui().missy?.chat?.busy == false }
        api.answerGate = null

        clickTag(doneTag)
        settle { exists("progress-ask-result:$qId") && count("提案／報價 → 議價") > 0 }
        assertEquals(2, api.answerCalls)
        assertEquals(2, api.answerMutationIds.size)
        assertTrue(api.answerMutationIds[0].isNotBlank())
        assertEquals("逾時重試必須沿用同一個 clientMutationId", api.answerMutationIds[0], api.answerMutationIds[1])
        assertEquals(DealStage.DEAL_STAGE_NEGOTIATION, api.dealStages[DEAL_ID])
    }

    @Test
    fun 早報與對話同步_任一處答過另一處已回答_復原一起回到待答() {
        val qId = createAsk("rec_home_sync")
        show()
        // 沒開對話框，首頁「要你回答」就看得到同一題。
        settle { exists(homeOption(qId, DONE)) }
        assertSays("要你回答")
        assertEquals("首頁卡第一行是品牌・商機", 1, countIn("home-progress-ask:$qId", BRAND_LINE))
        assertEquals("區段標題已經說要你回答", 0, count("Missy 想問你"))

        // 首頁答 → 對話框顯示已回答。
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-result:$qId") }
        openChat()
        settle { exists("progress-ask-result:$qId") }
        assertFalse(exists("progress-ask-opt:$qId:${DONE.name}"))
        assertEquals("對話框題目卡也有品牌・商機", 1, countIn("progress-ask:$qId", BRAND_LINE))
        assertEquals("對話框的階段改動只講一次", 1, countIn("progress-ask-result:$qId", "議價"))

        // 對話框復原 → 兩處回到待答。
        clickTag("progress-ask-undo:$qId")
        settle { exists("progress-ask-opt:$qId:${DONE.name}") }
        assertEquals("「已復原」不重複", 1, countIn("chat-panel", "已復原"))
        closeChat()
        settle { exists(homeOption(qId, DONE)) && !exists("home-progress-ask-result:$qId") }

        // 對話框答 → 首頁顯示已回答。
        openChat()
        settle { exists("progress-ask-opt:$qId:${NOT_YET.name}") }
        clickTag("progress-ask-opt:$qId:${NOT_YET.name}")
        settle { exists("progress-ask-result:$qId") }
        closeChat()
        settle { exists("home-progress-ask-result:$qId") && !exists(homeOption(qId, NOT_YET)) }
        assertSays("已回答・還沒")

        // 首頁復原 → 兩處回到待答，首頁回到原本那張題目卡，不多一張「已復原」。
        clickTag("home-progress-ask-undo:$qId")
        settle { exists(homeOption(qId, NOT_YET)) }
        assertFalse(exists("home-progress-ask-result:$qId"))
        assertEquals(0, countIn("home-progress-ask:$qId", "已復原"))
        openChat()
        settle { exists("progress-ask-opt:$qId:${NOT_YET.name}") }
        assertFalse(exists("progress-ask-result:$qId"))
    }

    @Test
    fun 首頁答過收成一張小卡_答了什麼改了什麼和復原() {
        val qId = createAsk("rec_compact")
        show()
        settle { exists(homeOption(qId, DONE)) }
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-result:$qId") }
        val card = "home-progress-ask:$qId"
        assertEquals(1, countIn(card, BRAND_LINE))
        assertEquals(1, countIn(card, "報價已經送給林經理了嗎？"))
        assertEquals(1, countIn(card, "已回答・送了"))
        assertEquals("改了什麼只講一次", 1, countIn(card, "議價"))
        assertEquals(0, countIn(card, "記下來了") + countIn(card, "會議說下週送審") + countIn(card, "看會議"))
        assertTrue(exists("home-progress-ask-undo:$qId"))
    }

    @Test
    fun 首頁標成交只問一次_標成成交和復原同一排() {
        api.onAutoEvaluate = { draft -> ProgressAskFakeCloud.defaultAskFor(draft, DealStage.DEAL_STAGE_WON) }
        vault.saveDeal(api.base.deals[DEAL_ID]!!, pending = false) // 同步過的商機本機一定有。
        val qId = createAsk("rec_won_home")
        show()
        settle { exists(homeOption(qId, DONE)) }
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-won-gate:$qId") }
        assertEquals(1, countIn("home-progress-ask:$qId", "要標成成交嗎"))
        assertEquals(top("home-progress-ask-won-confirm:$qId"), top("home-progress-ask-undo:$qId"), 1f)

        clickTag("home-progress-ask-won-confirm:$qId")
        settle { count("已標成成交") > 0 }
        assertEquals("標好了只講一次", 1, count("已標成成交"))
    }

    @Test
    fun 首頁最多兩題待答_加上今天答過的_剛復原的留在原位() {
        serverAsk("oldest_open", askedAt = 100L)
        serverAsk("older_open", askedAt = 200L)
        serverAsk("newer_open", askedAt = 300L)
        serverAsk("done_today", askedAt = 50L, answeredAt = NOW_SECONDS)
        serverAsk("done_yesterday", askedAt = 400L, answeredAt = NOW_SECONDS - 86_400L)
        show()

        settle { exists("home-progress-ask:done_today") }
        assertTrue(exists("home-progress-ask:newer_open") && exists("home-progress-ask:older_open"))
        assertFalse("第三舊的待答不上首頁", exists("home-progress-ask:oldest_open"))
        assertFalse("昨天答過的隔天收掉", exists("home-progress-ask:done_yesterday"))

        clickTag("home-progress-ask-undo:done_today")
        settle { exists(homeOption("done_today", DONE)) }
        val order = listOf("newer_open", "older_open", "done_today").map { top("home-progress-ask:$it") }
        assertEquals("復原的那題留在原位", order.sorted(), order)
        assertFalse(exists("home-progress-ask:oldest_open"))
    }

    @Test
    fun 別處問的與答的_草稿整理好或回到前景就同步() {
        show()
        assertFalse("沒有題目整段不出現", exists("home-progress-ask-title") || count("要你回答") > 0)

        // 停在首頁時草稿整理好：不必開對話框就看得到。
        val draft = createDraft("rec_late")
        val qId = "ask_${draft.draftId}"
        vault.saveDraft(draft)
        settle { exists(homeOption(qId, DONE)) }

        // 另一台答了、又復原了：回到前景（MainActivity.onResume 呼叫的同一個入口）就跟上。
        api.asks[qId] = answered(api.asks[qId]!!, NOW_SECONDS).toBuilder().setRevision(2).build()
        compose.runOnUiThread { presenter.value.refreshProgressAsks() }
        settle { exists("home-progress-ask-result:$qId") }
        api.asks[qId] = api.asks[qId]!!.toBuilder().setStatus(ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED)
            .clearAnsweredAt().setAnswerText("").setRevision(3).build()
        compose.runOnUiThread { presenter.value.refreshProgressAsks() }
        settle { exists(homeOption(qId, DONE)) && !exists("home-progress-ask-result:$qId") }
    }

    @Test
    fun 比回答晚到的舊清單不蓋掉剛答的() {
        val qId = createAsk("rec_stale")
        show()
        settle { exists(homeOption(qId, DONE)) }
        val gate = CompletableDeferred<Unit>()
        api.listGate = gate
        val before = api.listCalls
        compose.runOnUiThread { presenter.value.refreshProgressAsks() }
        settle { api.listCalls > before }
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-result:$qId") }
        api.listGate = null
        gate.complete(Unit)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
        compose.waitForIdle()
        assertTrue(exists("home-progress-ask-result:$qId"))
        assertFalse(exists(homeOption(qId, DONE)))
    }

    @Test
    fun 首頁回答逾時照實說可重試_離線時選項停用() {
        val qId = createAsk("rec_home_fail")
        show()
        settle { exists(homeOption(qId, DONE)) }
        api.failNextAnswerTimeout = true
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-notice") && count("回應逾時") > 0 }
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-result:$qId") }
        assertEquals(api.answerMutationIds[0], api.answerMutationIds[1])
        assertFalse(exists("home-progress-ask-notice"))

        network.set(false)
        settle { !ui().home.progressAsks.canAct }
        compose.onNodeWithTag("home-progress-ask-undo:$qId").assertIsNotEnabled()
    }

    @Test
    fun 依據只有對得到本機逐字稿才標原話() {
        // 同一位講者連著兩句拼得出來（含空白差異）才算。
        val said = createDraft("rec_said")
        vault.saveDraft(said)
        line(said.recordingId, 0, "A", "方案下週 ")
        line(said.recordingId, 1, "A", "要給林經理看")
        // 兩個人各講半句、拼起來像摘要：不是任何人的原話。
        val split = createDraft("rec_split")
        vault.saveDraft(split)
        line(split.recordingId, 0, "A", "方案下週")
        line(split.recordingId, 1, "B", "要給林經理看")
        show()

        val saidSource = "home-progress-ask-source:ask_${said.draftId}"
        val splitSource = "home-progress-ask-source:ask_${split.draftId}"
        settle { exists(saidSource) && exists(splitSource) }
        assertTrue(labelOf(saidSource).endsWith("原話"))
        assertEquals("看會議", labelOf(splitSource))

        clickTag(splitSource)
        settle { exists("progress-ask-source-sheet") }
        assertEquals("對不到逐字稿就不加引號當原話", 0, count("「方案下週要給林經理看」"))
        assertSays("會議整理")
        assertSays("方案下週要給林經理看")
        compose.onNode(SemanticsMatcher("關閉") { "關閉" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }).performClick()
        settle { !exists("progress-ask-source-sheet") }

        clickTag(saidSource)
        settle { exists("progress-ask-source-sheet") }
        assertSays("「方案下週要給林經理看」")
    }

    /** 送 Tom 看的首頁截圖：加長畫面，上面的錄音入口與下面的「今天先追」一起入鏡。 */
    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun 首頁要你回答各狀態截圖() {
        seedBrief()
        val qId = createAsk("rec_shot")
        show()
        settle { exists(homeOption(qId, DONE)) && count("今天先追") > 0 }
        captureBothScales("home-01-one-open")

        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-result:$qId") }
        captureBothScales("home-03-answered")

        clickTag("home-progress-ask-undo:$qId")
        settle { exists(homeOption(qId, DONE)) && !exists("home-progress-ask-result:$qId") }
        captureBothScales("home-04-undone")
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun 首頁標成成交截圖() {
        seedBrief()
        api.onAutoEvaluate = { draft -> ProgressAskFakeCloud.defaultAskFor(draft, DealStage.DEAL_STAGE_WON) }
        val qId = createAsk("rec_shot_won")
        show()
        settle { exists(homeOption(qId, DONE)) }
        clickTag(homeOption(qId, DONE))
        settle { exists("home-progress-ask-won-gate:$qId") && count("今天先追") > 0 }
        captureBothScales("home-05-won-gate")
    }

    @Test
    @Config(qualifiers = "w412dp-h1500dp-xhdpi")
    fun 首頁兩題待答截圖() {
        captureTwoOpen("home-02-two-open")
    }

    /** 實際手機高度：兩題待答時第一屏看得到多少。 */
    @Test
    fun 首頁兩題待答_手機第一屏截圖() {
        val qId = captureTwoOpen("home-06-two-open-phone")
        val first = compose.onNodeWithTag("brief-card:brief_tea").fetchSemanticsNode()
        val navTop = compose.onNodeWithTag("nav-missy").fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "今天先追第一家要整張看得到：卡底 ${first.positionInRoot.y + first.size.height}，導覽列 $navTop",
            first.positionInRoot.y + first.size.height <= navTop,
        )
        val minTouch = 48 * context.resources.displayMetrics.density
        listOf("home-progress-ask-source:$qId", homeOption(qId, DONE), homeOption("second", DONE)).forEach { tag ->
            val size = compose.onNodeWithTag(tag).fetchSemanticsNode().size
            assertTrue("$tag 可按範圍 $size 小於 48dp", size.width >= minTouch && size.height >= minTouch)
        }
    }

    private fun captureTwoOpen(name: String): String {
        seedBrief()
        val qId = createAsk("rec_shot_two")
        serverSecondAsk()
        show()
        settle { exists(homeOption(qId, DONE)) && exists(homeOption("second", DONE)) }
        captureBothScales(name)
        return qId
    }

    /** 第二題問另一家，看得出兩張卡各在問誰。 */
    private fun serverSecondAsk() {
        api.base.base.brands["brand_web"] = Brand.newBuilder().setBrandId("brand_web").setDisplayName("青田文具").setRevision(1).build()
        api.base.deals["deal_web"] = Deal.newBuilder().setDealId("deal_web").setBrandId("brand_web").setShortName("官網改版").setRevision(1).build()
        api.asks["second"] = ProgressAskFakeCloud.defaultAskFor(
            Draft.newBuilder().setDraftId("draft_second").setDealId("deal_web").setBrandId("brand_web").build(),
        ).toBuilder()
            .setQuestionId("second")
            .setQuestion("合約用印了嗎？")
            .setReason("林經理說下週要簽約，沒用印簽不了")
            .clearOptions()
            .addOptions(ProgressAskOption.newBuilder().setIntent(DONE).setLabel("用印了"))
            .addOptions(ProgressAskOption.newBuilder().setIntent(NOT_YET).setLabel("還沒"))
            .addOptions(ProgressAskOption.newBuilder().setIntent(ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP).setLabel("不用"))
            .setAskedAt(Timestamp.newBuilder().setSeconds(NOW_SECONDS - 60))
            .build()
    }

    private fun seedBrief() {
        val items = listOf(Triple("tea", "山嵐茶飲", "6 天沒有新往來" to "打給陳店長"), Triple("food", "小島餐飲", "沒有下一步" to "約老闆談價格"))
        api.base.base.brief = MorningBrief.newBuilder()
            .setWorkspaceId(WORKSPACE)
            .setDay("2025-12-18")
            .addAllItems(
                items.map { (key, brand, why) ->
                    MorningBriefItem.newBuilder()
                        .setItemId("brief_$key").setDealId("deal_$key").setBrandId("brand_$key")
                        .setBrandName(brand).setDealName("春季合作").setReason(why.first).setNextStep(why.second)
                        .build()
                },
            )
            .build()
        items.forEach { (key, _, _) ->
            vault.saveDeal(
                Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId("deal_$key").setBrandId("brand_$key")
                    .setShortName("春季合作").setRevision(1).build(),
            )
        }
    }

    private fun line(recordingId: String, ordinal: Int, speaker: String, text: String) =
        vault.appendTranscriptLine(recordingId, ordinal, 0, speaker, ordinal * 1_000L, ordinal * 1_000L + 900L, text)

    private fun labelOf(tag: String): String {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString().removePrefix("查看來源：")
    }

    /** [tag] 那一塊裡面有幾段字含 [text]。 */
    private fun countIn(tag: String, text: String): Int = compose.onAllNodes(
        SemanticsMatcher("$tag 裡含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").replace("\u00A0", " ").contains(text) } &&
                generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun top(tag: String): Float = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y

    private fun answered(ask: ProgressAsk, atSeconds: Long): ProgressAsk = ask.toBuilder()
        .setStatus(ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED)
        .setAnswerIntent(DONE)
        .setAnswerText("送了")
        .setAnsweredAt(Timestamp.newBuilder().setSeconds(atSeconds))
        .setCanUndo(true)
        .build()

    /** 直接放一題在雲端（模擬先前幾天累積的題目）。 */
    private fun serverAsk(id: String, askedAt: Long, answeredAt: Long? = null) {
        val base = ProgressAskFakeCloud.defaultAskFor(
            Draft.newBuilder().setDraftId("draft_$id").setDealId(DEAL_ID).setBrandId(BRAND_ID).build(),
        ).toBuilder().setQuestionId(id).setAskedAt(Timestamp.newBuilder().setSeconds(askedAt)).build()
        api.asks[id] = if (answeredAt == null) base else answered(base, answeredAt)
    }

    private fun createDraft(recordingId: String): Draft = runBlocking {
        api.createDraft(
            recordingId = recordingId,
            brandId = BRAND_ID,
            transcript = emptyList(),
            startedAtMs = 1_766_000_000_000L,
            timezone = "Asia/Taipei",
            durationMs = 60_000L,
            segmentCount = 1,
            missingRanges = emptyList(),
            dealId = DEAL_ID,
        )
    }

    private fun createAsk(recordingId: String): String = "ask_${createDraft(recordingId).draftId}"

    private fun homeOption(questionId: String, intent: ProgressAskIntent) = "home-progress-ask-opt:$questionId:${intent.name}"

    private fun closeChat() {
        compose.runOnUiThread { presenter.value.closeMissy() }
        settle { !exists("chat-panel") }
    }

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale.floatValue),
            ) {
                MissyTheme { androidx.compose.runtime.key(presenter.value, scale.floatValue) { T1App(presenter.value) } }
            }
        }
        compose.waitForIdle()
    }

    private fun openChat() {
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }
    }

    private fun clickTag(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue("沒等到條件成立：asks=${ui().missy?.chat?.progressAsks} notice=${ui().missy?.chat?.notice}", predicate())
    }

    private fun ui() = presenter.value.ui.value
    private fun exists(tag: String) = compose.onAllNodes(SemanticsMatcher(tag) { it.config.getOrNull(SemanticsProperties.TestTag) == tag }).fetchSemanticsNodes().isNotEmpty()
    private fun hasTag(prefix: String) = SemanticsMatcher("tag prefix $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }

    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun assertSays(text: String) = assertTrue("畫面沒有：$text", count(text) > 0)

    private fun captureBothScales(prefix: String) {
        val sizes = mutableListOf<Long>()
        for (fontScale in listOf(1f, 1.3f)) {
            setFontScale(fontScale)
            compose.waitForIdle()
            val pct = (fontScale * 100).toInt()
            val sheet = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
                ?: compose.activity.window.decorView
            assertTrue("視窗尺寸為 0", sheet.width > 0 && sheet.height > 0)
            val bitmap = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { sheet.draw(Canvas(bitmap)) }
            val file = File(out, "$prefix-$pct.png")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            sizes += file.length()
        }
        assertTrue("$prefix 的 100% 與 130% 截圖不能一模一樣 ($sizes)", sizes[0] != sizes[1])
        setFontScale(1f)
    }

    private fun setFontScale(fontScale: Float) {
        scale.floatValue = fontScale
        compose.runOnUiThread {
            val config = Configuration(compose.activity.resources.configuration)
            config.fontScale = fontScale
            @Suppress("DEPRECATION")
            compose.activity.resources.updateConfiguration(config, compose.activity.resources.displayMetrics)
            ShadowDialog.getLatestDialog()?.context?.resources?.let { res ->
                val dc = Configuration(res.configuration)
                dc.fontScale = fontScale
                @Suppress("DEPRECATION")
                res.updateConfiguration(dc, res.displayMetrics)
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        compose.waitForIdle()
    }

    private fun buildRepository(target: Vault) = MissyRepository(
        vault = target,
        editor = DraftEditor(target, api, clock, schedule = {}),
        processor = ProcessingCoordinator(
            vault = target,
            api = api,
            uploader = SegmentUploader(api) { emptyList() },
            clock = clock,
            timezone = { "Asia/Taipei" },
            onDraftReady = {},
        ),
        clock = clock,
        appContext = context,
        connectivity = network,
        workspaceId = WORKSPACE,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(dir, target),
        scope = repositoryScope,
        zone = { java.time.ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { Long.MAX_VALUE / 4 },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
    }

    private class FakeOnlineNetwork : NetworkMonitor {
        private val flow = MutableStateFlow(true)
        override val online: Flow<Boolean> = flow
        override fun isOnlineNow(): Boolean = flow.value
        fun set(value: Boolean) { flow.value = value }
    }

    private class FakeAuthSession : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", WORKSPACE)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(pair: SessionPair) { current = pair }
        override fun clear() { current = null }
    }

    private companion object {
        val DONE = ProgressAskIntent.PROGRESS_ASK_INTENT_DONE
        val NOT_YET = ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET
        const val NOW_SECONDS = 1_766_000_000L
        const val WORKSPACE = "ws_pa_543"
        const val BRAND_LINE = "晴禾選品・五店擴點"
        const val BRAND_ID = "brand_qinghe"
        const val DEAL_ID = "deal_wudian"
    }
}
