package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ApplyDealUpdateRequest
import com.toptomcruise.missy.v2.DealPaymentMethodOption
import com.toptomcruise.missy.v2.dealProgress
import com.toptomcruise.missy.v2.dealProgressEntry
import com.toptomcruise.missy.v2.dealTermValue
import com.toptomcruise.missy.v2.dealUpdateItem
import com.toptomcruise.missy.v2.dealUpdateSetProgress
import com.toptomcruise.missy.v2.data.net.ProtoJson
import androidx.compose.ui.test.assertIsSelected
import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterParagraph
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoCloseSource
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.deal.DealUpdateSubmitResult
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #224 第二部分：建議逐項處理（限時動態）、按完成 4 秒復原、已收掉章與收據、未套用、重開 App／換帳號與日誌。
 * 走真的資料層（Vault／DealCoordinator／MissyRepository／T1Presenter），雲端只用 FakeCloudApi。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealUpdateJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-22T07:58:00Z").toEpochMilli()) // 15:58
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0
    private var clipboard = ""

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private val workspace = "ws_a"
    private val brandId = "brand_qinghe"
    private val dealId = "deal_wudian"
    private val draftId = "draft_a"
    private val pendingId = "pending_a_budget_owner"
    private val pendingQuestion = "預算上限與最終核決人是誰？"
    private val note = "林經理剛來電，說本季先暫緩"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        deals = newDeals(vault, api)
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val temp = TestDatabaseDirs.newDir("deal-update-journey-")
        cleanup += { temp.deleteRecursively() }
        repository = buildRepository(vault, api, deals, notices, workspace, temp)
        presenter = newPresenter(repository)
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 完整流程與逐項看

    @Test
    fun 從案子頁更新狀況一路走到按完成_逐項看_案情新增與舊待辦已收掉() {
        seedDeal()
        clipboard = note
        showDealPage()
        waitTag("status-update-open")
        compose.onNodeWithTag("status-update-open").performScrollTo().performClick()
        waitTag("status-input")
        clickTag("status-paste")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        assertFalse("不標客戶原話", composeHasText("客戶原話"))
        assertEquals("送出前不改案情", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals("送出前不收待辦", TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)

        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        waitText("第 1／2 件")
        waitTag("status-pager-slide-0")
        waitText(note)
        waitText("你補充的")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")
        waitTag("status-pager-slide-1")
        waitText("建議新增")
        waitText("暫緩")
        waitText("建議收掉")
        waitText("週五寄五店導入時程給林經理")
        assertFalse("未按完成不蓋章", existsTag("todo-stamp:todo_fri"))
        assertFalse("未按完成不收據", existsTag("todo-receipt:todo_fri"))
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
        assertTrue("未按完成不呼叫套用", api.updateApplyCalls.isEmpty())

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("status-pager-complete").performClick()
        pumpUntil("完成後先看到更新案情與蓋章") {
            composeHasText("已更新案情") && composeHasText("暫緩") && existsTag("todo-stamp:todo_fri")
        }
        assertTag("fact-supplement:pending_update_sugg_1_0")
        assertEquals("4 秒窗內本機還沒改", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertTrue("4 秒窗內不送套用", api.updateApplyCalls.isEmpty())
        compose.mainClock.advanceTimeBy(400)
        assertTrue("蓋章停住期間還在", existsTag("todo-stamp:todo_fri"))
        compose.mainClock.advanceTimeBy(500)
        pumpUntil("800ms 後收成收據") { existsTag("todo-receipt:todo_fri") && !existsTag("todo-stamp:todo_fri") }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.dealSnapshot(dealId)?.factsCount == 4 && vault.todo("todo_fri")?.state == TodoState.TODO_STATE_DONE }
        compose.waitForIdle()
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val added = snapshot.factsList.first { it.text == "暫緩" }
        assertEquals(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT, added.source.kind)
        assertEquals(note, added.source.quote)
        val closed = snapshot.todosList.first { it.todoId == "todo_fri" }
        assertEquals("sugg_1", closed.closeSource.suggestionId)
        assertEquals(note, closed.closeSource.quote)
        assertEquals(TodoState.TODO_STATE_ADDED, snapshot.todosList.first { it.todoId == "todo_pos" }.state)
        assertEquals(TodoState.TODO_STATE_ADDED, snapshot.todosList.first { it.todoId == "todo_import" }.state)
        assertEquals("只套用一次", 1, api.updateApplyCalls.size)
        assertEquals("套用後建議收掉", 0, presenter.ui.value.dealUpdates.size)
        waitTag("todo-receipt:todo_fri")
        waitTag("fact-supplement:bfact_sugg_1_0")
        waitText("已收掉")
        waitTag("status-update-open")
    }

    // ------------------------------------------------------------ 票 #413 建議勾哪一項、填哪個條件

    @Test
    fun 推進建議_逐件附原話_按完成四秒後才勾_填過不同的預設留目前() {
        openProgressSuggestion()
        clickTag("status-pager-seg:1")
        waitTag("status-progress:0")
        waitText("建議勾選")
        waitText("議價結果")
        waitText(note)
        waitText("建議填寫")
        waitText("付款方式")
        waitText("支票")
        waitText("匯款")
        compose.onNodeWithTag("status-progress-keep:1").assertIsSelected()

        clickTag("status-pager-complete")
        assertTrue("四秒內不送", api.updateApplyCalls.isEmpty())
        assertNull("四秒內本機還沒勾", progressEntry("negotiation_outcome"))
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }

        awaitPresenter { progressEntry("negotiation_outcome")?.done == true }
        assertEquals(listOf(0), appliedIndexes())
        assertEquals(DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE, progressEntry("payment_method")?.value?.paymentMethod)
        assertFalse("自己選留目前的不算沒套用", composeHasText("沒有套用"))
    }

    @Test
    fun 推進建議_選用這次_才蓋掉原本填的() {
        openProgressSuggestion()
        clickTag("status-pager-seg:1")
        clickTag("status-progress-use:1")
        compose.onNodeWithTag("status-progress-use:1").assertIsSelected()

        clickTag("status-pager-complete")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }

        awaitPresenter {
            progressEntry("payment_method")?.value?.paymentMethod ==
                DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER
        }
        assertEquals(listOf(0, 1), appliedIndexes())
    }

    @Test
    fun 推進建議_出來後你先自己改了_那一項不套用_照實說() {
        openProgressSuggestion()
        val state = requireNotNull(api.updateDeals[dealId])
        state.progress = state.progress.toBuilder()
            .setRevision(2)
            .addEntries(dealProgressEntry { itemId = "negotiation_outcome"; revision = 2 })
            .build()

        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }

        waitText("你已經改過，以你的版本為準，這次沒有套用")
        waitText("議價結果")
        assertEquals("以你的版本為準", false, progressEntry("negotiation_outcome")?.done)
    }

    /** 頁面開著時，另一台手機先把付款方式填成支票；雲端的建議看得到（baseRevision = 1），這台的快照還是舊的。 */
    @Test
    fun 推進建議_另一台先填了不同的_這台還沒讀到_不能不問就蓋掉() {
        seedDeal()
        api.updateModel = { _, text ->
            listOf(
                dealUpdateItem {
                    setProgress = dealUpdateSetProgress {
                        itemId = "payment_method"
                        value = dealTermValue { paymentMethod = DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER }
                        quote = text
                        baseRevision = 1
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        val server = requireNotNull(api.updateDeals[dealId])
        server.progress = dealProgress {
            revision = 1
            entries += dealProgressEntry {
                itemId = "payment_method"
                value = dealTermValue { paymentMethod = DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE }
                revision = 1
            }
        }
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitTag("status-progress:0")

        // 沒有選「用這次」就按完成。
        clickTag("status-pager-complete")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }

        assertEquals(
            "另一台填的支票不能被蓋掉",
            DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE,
            server.progress.entriesList.single { it.itemId == "payment_method" }.value.paymentMethod,
        )
    }

    /** 頁面開著時，另一台手機把付款方式填成支票；雲端的建議看得到（baseRevision = 1），這台的快照還是舊的。 */
    private fun openSuggestionAfterAnotherPhoneFilledCheque() {
        seedDeal()
        api.updateModel = { _, text ->
            listOf(
                dealUpdateItem {
                    setProgress = dealUpdateSetProgress {
                        itemId = "payment_method"
                        value = dealTermValue { paymentMethod = DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER }
                        quote = text
                        baseRevision = 1
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        requireNotNull(api.updateDeals[dealId]).progress = dealProgress {
            revision = 1
            entries += dealProgressEntry {
                itemId = "payment_method"
                value = dealTermValue { paymentMethod = DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE }
                revision = 1
            }
        }
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitTag("status-progress:0")
    }

    private fun serverPaymentMethod() = requireNotNull(api.updateDeals[dealId]).progress.entriesList
        .single { it.itemId == "payment_method" }.value.paymentMethod

    @Test
    fun 推進建議_另一台先填了不同的_讀到後兩個值都列出來_選用這次才換() {
        api.dealSnapshotReply = { id ->
            requireNotNull(vault.dealSnapshot(id)).toBuilder().setProgress(api.updateDeals.getValue(id).progress).build()
        }
        openSuggestionAfterAnotherPhoneFilledCheque()

        waitText("目前已經填了「支票」")
        clickTag("status-progress-use:0")
        clickTag("status-pager-complete")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }

        assertEquals(DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER, serverPaymentMethod())
    }

    @Test
    fun 推進建議_目前的值還讀不到_按完成不送出_照實說() {
        openSuggestionAfterAnotherPhoneFilledCheque()

        waitText("這一項別處改過，正在讀目前的值")
        clickTag("status-pager-complete")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }

        assertEquals("推進清單別處改過，讀到目前的值再按一次", presenter.ui.value.notice?.message)
        assertTrue("讀不到目前的值就不送", api.updateApplyCalls.isEmpty())
        assertTag("status-pager")
    }

    private fun progressEntry(itemId: String) =
        vault.dealSnapshot(dealId)?.progress?.entriesList?.firstOrNull { it.itemId == itemId }

    private fun appliedIndexes(): List<Int> = ApplyDealUpdateRequest.newBuilder()
        .also { ProtoJson.parseInto(api.updateApplyCalls.single().bodyJson, it) }
        .progressIndexesList.toList()

    /** 付款方式已經填了支票；這次讀到議價結果和「匯款」兩項。 */
    private fun openProgressSuggestion() {
        seedDeal()
        val progress = dealProgress {
            revision = 1
            entries += dealProgressEntry {
                itemId = "payment_method"
                value = dealTermValue { paymentMethod = DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE }
                revision = 1
            }
        }
        vault.saveDealSnapshot(requireNotNull(vault.dealSnapshot(dealId)).toBuilder().setProgress(progress).build())
        requireNotNull(api.updateDeals[dealId]).progress = progress
        api.updateModel = { _, text ->
            listOf(
                dealUpdateItem {
                    setProgress = dealUpdateSetProgress {
                        itemId = "negotiation_outcome"
                        quote = text
                    }
                },
                dealUpdateItem {
                    setProgress = dealUpdateSetProgress {
                        itemId = "payment_method"
                        value = dealTermValue { paymentMethod = DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER }
                        quote = text
                        baseRevision = 1
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
    }

    @Test
    fun 限時動態左右滑與左右側翻頁_動畫中途不改資料_關閉後建議還在() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        assertEquals("第 1／2 件", pagerLabel())
        val beforeFacts = vault.dealSnapshot(dealId)?.factsCount
        val beforeTodo = vault.todo("todo_fri")?.state

        compose.mainClock.autoAdvance = false
        val startLeft = compose.onNodeWithTag("status-pager-card-0").getUnclippedBoundsInRoot().left
        compose.onNodeWithTag("status-pager-card-0").performTouchInput {
            down(center)
            moveBy(Offset(-320f, 0f))
            advanceEventTime(200)
            moveBy(Offset.Zero)
            advanceEventTime(200)
        }
        compose.mainClock.advanceTimeByFrame()
        val midLeft = compose.onNodeWithTag("status-pager-card-0").getUnclippedBoundsInRoot().left
        assertTrue("拖曳中途卡片跟著移動：start=$startLeft mid=$midLeft", midLeft.value < startLeft.value - 20f)
        assertEquals("還沒放手不換件", "第 1／2 件", pagerLabel())
        assertEquals(beforeFacts, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(beforeTodo, vault.todo("todo_fri")?.state)
        assertTrue(api.updateApplyCalls.isEmpty())
        compose.onNodeWithTag("status-pager-card-0").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(130)
        assertEquals("動畫途中的資料不變", beforeTodo, vault.todo("todo_fri")?.state)
        compose.mainClock.advanceTimeBy(500)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        waitText("第 2／2 件")

        // 點左側 5% 回上一件；再點右側 85% 下一件；點進度條也回得去。
        compose.onNodeWithTag("status-pager-card-1").performTouchInput { click(Offset(width * 0.05f, height * 0.10f)) }
        compose.waitForIdle()
        waitText("第 1／2 件")
        compose.onNodeWithTag("status-pager-card-0").performTouchInput { click(Offset(width * 0.85f, height * 0.10f)) }
        compose.waitForIdle()
        waitText("第 2／2 件")
        clickTag("status-pager-seg:0")
        waitText("第 1／2 件")
        assertEquals(beforeFacts, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(beforeTodo, vault.todo("todo_fri")?.state)

        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        waitTag("deal-update-card:sugg_1")
        assertTrue("翻頁與關閉都不呼叫套用", api.updateApplyCalls.isEmpty())
        assertEquals(beforeFacts, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(beforeTodo, vault.todo("todo_fri")?.state)
    }

    @Test
    fun 按完成四秒內復原_只退回最後那一件且案情與待辦沒變_建議還在() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("status-pager-complete").performClick()
        pumpUntil("完成後先看到更新案情與蓋章") { composeHasText("已更新案情") && existsTag("todo-stamp:todo_fri") }
        compose.mainClock.advanceTimeBy(900)
        pumpUntil("蓋章收成收據") { existsTag("todo-receipt:todo_fri") }
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        pumpUntil("復原回到建議逐項看") { existsTag("status-pager") && composeHasText("已復原") }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        waitText("第 2／2 件")
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        assertEquals("復原後案情 3 筆", 3, snapshot.factsCount)
        assertEquals(TodoState.TODO_STATE_ADDED, snapshot.todosList.first { it.todoId == "todo_fri" }.state)
        assertFalse("復原後沒有收據", existsTag("todo-receipt:todo_fri"))
        clickTag("status-pager-close")
        waitTag("deal-update-card:sugg_1")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty())
        assertEquals(3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
    }

    // ---------------------------------------------------------------- 套用、未套用、失敗與復原

    @Test
    fun 按完成斷網時不改資料可再按_套用失敗可用同編號重試只生效一次() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        clickTag("status-pager-complete")
        waitText("現在連不上，等一下再按")
        waitTag("status-pager")
        assertEquals("斷網不建立套用", 0, api.updateApplyCalls.size)
        assertEquals(3, vault.dealSnapshot(dealId)?.factsCount)
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }

        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        api.dropNextUpdateApplyResponse = true
        runBlocking { repository.flushStatusUpdateApplies() }
        compose.waitForIdle()
        waitTag("status-apply-retry:sugg_1")
        assertEquals("回應遺失時本機還沒改", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
        val firstId = api.updateApplyCalls.first().clientMutationId
        compose.onNodeWithTag("status-apply-retry:sugg_1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.waitUntil(10_000) { vault.dealSnapshot(dealId)?.factsCount == 4 && vault.todo("todo_fri")?.state == TodoState.TODO_STATE_DONE }
        compose.waitForIdle()
        assertEquals("重試沿用同一個編號", listOf(firstId, firstId), api.updateApplyCalls.map { it.clientMutationId })
        assertEquals("只加一筆事實", 4, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals("只收掉一張", 1, vault.dealSnapshot(dealId)?.todosList?.count { it.state == TodoState.TODO_STATE_DONE })
    }

    @Test
    fun 沒套用的項目照實顯示不蓋章_業務改過的事實與待辦不被覆蓋() {
        seedDeal()
        api.updateModel = { _, text ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        this.text = "暫緩"
                        quote = text
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    replaceFact = com.toptomcruise.missy.v2.dealUpdateReplaceFact {
                        factId = "bfact_0"
                        this.text = "建議改掉的事實"
                        quote = text
                        baseRevision = 1
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    closeTodo = com.toptomcruise.missy.v2.dealUpdateCloseTodo {
                        todoId = "todo_fri"
                        quote = text
                        baseRevision = 1
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        // 別台裝置先改過這兩個目標：套用要略過，不可覆蓋。
        val server = api.updateDeals.getValue(dealId)
        val factAt = server.facts.indexOfFirst { it.brandFactId == "bfact_0" }
        server.facts[factAt] = server.facts[factAt].toBuilder().setText("Tom 改過的事實").setRevision(2).build()
        val todoAt = server.todos.indexOfFirst { it.todoId == "todo_fri" }
        server.todos[todoAt] = server.todos[todoAt].toBuilder().setText("Tom 改過的待辦").setRevision(2).build()

        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { presenter.ui.value.dealUpdateSkipped.size == 2 }
        compose.waitForIdle()

        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        assertEquals("新人改過的事實保留", "Tom 改過的事實", snapshot.factsList.first { it.brandFactId == "bfact_0" }.text)
        assertEquals("仍新增暫緩", 1, snapshot.factsList.count { it.text == "暫緩" })
        assertEquals("新人改過的待辦保留", "Tom 改過的待辦", snapshot.todosList.first { it.todoId == "todo_fri" }.text)
        assertEquals("待辦維持未完成", TodoState.TODO_STATE_ADDED, snapshot.todosList.first { it.todoId == "todo_fri" }.state)
        waitText("沒套用：Tom 改過的事實")
        waitText("沒套用：Tom 改過的待辦")
        waitText("已經在別處改過，這次沒有套用")
        assertFalse("沒套用不蓋章", existsTag("todo-stamp:todo_fri"))
        assertFalse("沒套用不收成收據", existsTag("todo-receipt:todo_fri"))
        waitTag("todo-row:todo_fri")
        waitTag("fact-supplement:bfact_sugg_1_0")
    }

    @Test
    fun 連續完成兩件再復原_只退回最後那一件() {
        seedDeal()
        api.updateModel = { _, text ->
            val title = if ("甲" in text) "甲事實" else "乙事實"
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        this.text = title
                        quote = text
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type("甲案先暫緩")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        compose.runOnIdle { presenter.openStatusUpdate(dealId) }
        waitTag("status-input")
        type("乙案先暫緩")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_2")
        waitTag("deal-update-card:sugg_1")

        compose.onNodeWithTag("deal-update-open:sugg_1").performScrollTo()
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("甲事實")
        waitTag("deal-update-card:sugg_2")
        compose.onNodeWithTag("deal-update-open:sugg_2").performScrollTo()
        clickTag("deal-update-open:sugg_2")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("乙事實")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("status-pager")
        waitText("已復原")
        waitText("第 2／2 件")
        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        compose.waitUntil(10_000) {
            existsTag("fact-card:pending_update_sugg_1_0") && !existsTag("fact-card:pending_update_sugg_2_0")
        }
        waitTag("deal-update-card:sugg_2")
        assertFalse("第一件還在等送出", existsTag("deal-update-card:sugg_1"))
        assertEquals("還沒到期前都還沒送出", 0, api.updateApplyCalls.size)

        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.dealSnapshot(dealId)?.factsCount == 4 }
        assertEquals("只套用第一件", listOf("sugg_1"), api.updateApplyCalls.map { it.suggestionId })
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        assertEquals(1, snapshot.factsList.count { it.text == "甲事實" })
        assertEquals(0, snapshot.factsList.count { it.text == "乙事實" })
        waitTag("deal-update-card:sugg_2")
        assertFalse("第一件套用完卡收掉", existsTag("deal-update-card:sugg_1"))
    }

    // ---------------------------------------------------------------- 新增待辦（票 #275 接在 #224）

    @Test
    fun 新增待辦建議顯示內容期限與原句_未按完成前不動_四秒內復原撤掉() {
        seedDeal()
        val quote = "客戶希望上線前加一場倉管人員的線上說明會"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addTodo = com.toptomcruise.missy.v2.dealUpdateAddTodo {
                        text = "安排倉管人員線上說明會"
                        dueDate = "2026-12-25"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")
        assertTag("status-add-todo:0")
        waitText("新增待辦")
        waitText("安排倉管人員線上說明會")
        waitText("12月25日（五）")
        waitText(quote)
        assertEquals("未按完成前不新增待辦", 3, vault.dealSnapshot(dealId)?.todosCount)
        assertTrue("未按完成前不呼叫套用", api.updateApplyCalls.isEmpty())

        clickTag("status-pager-complete")
        waitText("已更新案情")
        waitText("安排倉管人員線上說明會")
        waitText("12月25日（五）")
        assertTag("todo-row:pending_todo_sugg_1_0")
        assertEquals("4 秒窗內本機待辦還沒改", 3, vault.dealSnapshot(dealId)?.todosCount)
        assertTrue("4 秒窗內不送套用", api.updateApplyCalls.isEmpty())

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("status-pager")
        waitText("已復原")
        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        // 「已復原」先出現；商機頁那一列要等資料流重算完才拿掉。
        waitGoneTag("todo-row:pending_todo_sugg_1_0")
        assertEquals(3, vault.dealSnapshot(dealId)?.todosCount)
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty())
        assertEquals(3, vault.dealSnapshot(dealId)?.todosCount)
    }

    @Test
    fun 新增待辦按完成四秒後套用出現在案子待辦_只新增一筆() {
        seedDeal()
        val quote = "陳協理說 12 月 30 日前要寄出第二階段報價單"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addTodo = com.toptomcruise.missy.v2.dealUpdateAddTodo {
                        text = "寄出第二階段報價單"
                        dueDate = "2026-12-30"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-add-todo:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.dealSnapshot(dealId)?.todosCount == 4 }
        compose.waitForIdle()

        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val created = snapshot.todosList.first { it.text == "寄出第二階段報價單" }
        assertEquals("todo_1_update_0", created.todoId)
        assertEquals("2026-12-30", created.due.dueDate)
        assertEquals(TodoState.TODO_STATE_ADDED, created.state)
        assertEquals(dealId, created.dealId)
        assertEquals("其他三張待辦不變", 3, snapshot.todosList.count { it.todoId in setOf("todo_pos", "todo_fri", "todo_import") })
        assertEquals("只新增一筆", 1, snapshot.todosList.count { it.text == "寄出第二階段報價單" })
        waitTag("todo-row:${created.todoId}")
        waitText("12月30日（三）")
        assertEquals("只套用一次", 1, api.updateApplyCalls.size)
    }

    @Test
    fun 同一份建議同時收掉舊待辦與新增待辦_兩項都套用() {
        seedDeal()
        val input = "本季先暫緩，另外改成寄新產品型錄給總部展示間"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    closeTodo = com.toptomcruise.missy.v2.dealUpdateCloseTodo {
                        todoId = "todo_fri"
                        quote = "本季先暫緩"
                        baseRevision = 1
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addTodo = com.toptomcruise.missy.v2.dealUpdateAddTodo {
                        text = "寄新產品型錄給總部展示間"
                        quote = "改成寄新產品型錄給總部展示間"
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(input)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-add-todo:0")
        assertTag("status-suggest-close:todo_fri")
        waitText("新增待辦")
        waitText("寄新產品型錄給總部展示間")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter {
            val snapshot = vault.dealSnapshot(dealId)
            snapshot?.todosCount == 4 && snapshot.todosList.any { it.text == "寄新產品型錄給總部展示間" } &&
                snapshot.todosList.first { it.todoId == "todo_fri" }.state == TodoState.TODO_STATE_DONE
        }
        compose.waitForIdle()
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val created = snapshot.todosList.first { it.text == "寄新產品型錄給總部展示間" }
        assertEquals(TodoState.TODO_STATE_ADDED, created.state)
        assertEquals("", created.due.dueDate)
        assertEquals(TodoDueState.TODO_DUE_STATE_PENDING, created.due.state)
        val closed = snapshot.todosList.first { it.todoId == "todo_fri" }
        assertEquals(TodoState.TODO_STATE_DONE, closed.state)
        assertEquals("sugg_1", closed.closeSource.suggestionId)
        waitTag("todo-receipt:todo_fri")
        waitTag("todo-row:${created.todoId}")
        waitText("寄新產品型錄給總部展示間")
    }

    // ---------------------------------------------------------------- 改既有待辦內容或期限（票 #285）

    @Test
    fun 改內容建議顯示原本箭頭新的內容與原句_未按完成前不動_四秒內復原_四秒後只改內容() {
        seedDeal()
        val quote = "週五那件改寄給倉管主管"
        val newText = "寄五店導入時程給林經理與倉管主管"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    updateTodo = com.toptomcruise.missy.v2.dealUpdateUpdateTodo {
                        todoId = "todo_fri"
                        text = newText
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")
        assertTag("status-update-todo:0")
        waitText("改內容")
        waitText("週五寄五店導入時程給林經理")
        waitText("週五寄五店導入時程給林經理 → $newText")
        waitText(quote)
        assertFalse("只改內容時不顯示期限變更列", composeHasText("期限："))
        assertEquals("未按完成前內容不動", "週五寄五店導入時程給林經理", vault.todo("todo_fri")?.text)
        assertTrue("未按完成前不呼叫套用", api.updateApplyCalls.isEmpty())

        clickTag("status-pager-complete")
        waitText("已更新案情")
        waitText(newText)
        assertTag("todo-row:todo_fri")
        assertEquals("4 秒窗內本機內容還沒改", "週五寄五店導入時程給林經理", vault.todo("todo_fri")?.text)
        assertTrue("4 秒窗內不送套用", api.updateApplyCalls.isEmpty())

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("status-pager")
        waitText("已復原")
        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        waitText("週五寄五店導入時程給林經理")
        assertFalse("復原後新內容撤掉", composeHasText(newText))
        assertEquals("週五寄五店導入時程給林經理", vault.todo("todo_fri")?.text)
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty())

        // 再按一次完成並等 4 秒：只改內容，期限與狀態不動。
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.todo("todo_fri")?.text == newText }
        compose.waitForIdle()
        val changed = requireNotNull(vault.todo("todo_fri"))
        assertEquals(newText, changed.text)
        assertEquals("2026-12-18", changed.due.dueDate)
        assertEquals(TodoDueSource.TODO_DUE_SOURCE_AGENT, changed.due.source)
        assertEquals(TodoState.TODO_STATE_ADDED, changed.state)
        assertEquals("只前進一版", 2L, changed.revision)
        assertEquals("其他待辦不變", "整理 POS 欄位對照表寄給林經理", vault.todo("todo_pos")?.text)
        assertEquals("只套用一次", 1, api.updateApplyCalls.size)
    }

    @Test
    fun 改期限建議顯示待辦原期限箭頭新期限與原句_未按完成前不動_四秒內復原撤掉() {
        seedDeal()
        val quote = "週五那件改到下週五"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    updateTodo = com.toptomcruise.missy.v2.dealUpdateUpdateTodo {
                        todoId = "todo_fri"
                        dueDate = "2026-12-25"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")
        assertTag("status-update-todo:0")
        waitText("改期限")
        waitText("週五寄五店導入時程給林經理")
        waitText("12月18日（五） → 12月25日（五）")
        waitText(quote)
        assertEquals("未按完成前期限不動", "2026-12-18", vault.todo("todo_fri")?.due?.dueDate)
        assertTrue("未按完成前不呼叫套用", api.updateApplyCalls.isEmpty())

        clickTag("status-pager-complete")
        waitText("已更新案情")
        waitText("12月25日（五）")
        assertTag("todo-row:todo_fri")
        assertEquals("4 秒窗內本機期限還沒改", "2026-12-18", vault.todo("todo_fri")?.due?.dueDate)
        assertTrue("4 秒窗內不送套用", api.updateApplyCalls.isEmpty())

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("status-pager")
        waitText("已復原")
        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        waitText("12月18日（五）")
        assertFalse("復原後新期限撤掉", composeHasText("12月25日（五）"))
        assertEquals("復原後期限原狀", "2026-12-18", vault.todo("todo_fri")?.due?.dueDate)
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty())
        assertEquals("2026-12-18", vault.todo("todo_fri")?.due?.dueDate)
    }

    @Test
    fun 改期限按完成四秒後套用只改一次期限_回應遺失重試同編號只生效一次() {
        seedDeal()
        val quote = "週五那件改到下週五"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    updateTodo = com.toptomcruise.missy.v2.dealUpdateUpdateTodo {
                        todoId = "todo_fri"
                        dueDate = "2026-12-25"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-update-todo:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        api.dropNextUpdateApplyResponse = true
        runBlocking { repository.flushStatusUpdateApplies() }
        compose.waitForIdle()
        waitTag("status-apply-retry:sugg_1")
        assertEquals("回應遺失時本機期限還沒改", "2026-12-18", vault.todo("todo_fri")?.due?.dueDate)
        val firstId = api.updateApplyCalls.single().clientMutationId

        clickTag("status-apply-retry:sugg_1")
        compose.waitUntil(10_000) { vault.todo("todo_fri")?.due?.dueDate == "2026-12-25" }
        compose.waitForIdle()
        waitText("12月25日（五）")
        assertEquals("重試沿用同一個編號", listOf(firstId, firstId), api.updateApplyCalls.map { it.clientMutationId })
        val changed = requireNotNull(vault.todo("todo_fri"))
        assertEquals("2026-12-25", changed.due.dueDate)
        assertEquals(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY, changed.due.source)
        assertEquals(TodoDueState.TODO_DUE_STATE_FIXED, changed.due.state)
        assertEquals("只前進一版", 2L, changed.revision)
        assertEquals("待辦文字與狀態不動", "週五寄五店導入時程給林經理", changed.text)
        assertEquals(TodoState.TODO_STATE_ADDED, changed.state)
        assertEquals("其他待辦不變", "2026-12-14", vault.todo("todo_pos")?.due?.dueDate)
        assertEquals("其他待辦不變", "2026-12-21", vault.todo("todo_import")?.due?.dueDate)
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertEquals("已套用不再送", 2, api.updateApplyCalls.size)
        assertEquals("只改一次期限", 2L, requireNotNull(vault.todo("todo_fri")).revision)
    }

    @Test
    fun 改期限建議與其他種類同一份各自套用() {
        seedDeal()
        val input = "週五那件改到下週五寄給倉管主管，另外開一場說明會，並記下新需求"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    updateTodo = com.toptomcruise.missy.v2.dealUpdateUpdateTodo {
                        todoId = "todo_fri"
                        text = "寄五店導入時程給倉管主管"
                        dueDate = "2026-12-25"
                        quote = "週五那件改到下週五寄給倉管主管"
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addTodo = com.toptomcruise.missy.v2.dealUpdateAddTodo {
                        text = "安排說明會"
                        quote = "另外開一場說明會"
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        text = "新需求"
                        quote = "記下新需求"
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(input)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-update-todo:0")
        assertTag("status-add-todo:0")
        waitText("改內容與期限")
        waitText("週五寄五店導入時程給林經理 → 寄五店導入時程給倉管主管")
        waitText("12月18日（五） → 12月25日（五）")
        waitText("新增待辦")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter {
            val snapshot = vault.dealSnapshot(dealId)
            snapshot?.todosCount == 4 && snapshot.todosList.any { it.text == "安排說明會" } &&
                snapshot.todosList.first { it.todoId == "todo_fri" }.due.dueDate == "2026-12-25" &&
                snapshot.todosList.first { it.todoId == "todo_fri" }.text == "寄五店導入時程給倉管主管" &&
                snapshot.factsList.any { it.text == "新需求" }
        }
        compose.waitForIdle()
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val changed = snapshot.todosList.first { it.todoId == "todo_fri" }
        assertEquals("2026-12-25", changed.due.dueDate)
        assertEquals("寄五店導入時程給倉管主管", changed.text)
        assertEquals(TodoState.TODO_STATE_ADDED, changed.state)
        assertEquals(TodoState.TODO_STATE_ADDED, snapshot.todosList.first { it.text == "安排說明會" }.state)
        assertEquals(1, snapshot.factsList.count { it.text == "新需求" })
        assertEquals(1, api.updateApplyCalls.size)
    }

    @Test
    fun 待辦已完成時改期限不套用_收據說這件待辦已經不在了() {
        seedDeal()
        val quote = "週五那件改到下週五"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    updateTodo = com.toptomcruise.missy.v2.dealUpdateUpdateTodo {
                        todoId = "todo_fri"
                        dueDate = "2026-12-25"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        // 雲端在這段期間已被 Tom 完成這張待辦。
        val server = api.updateDeals.getValue(dealId)
        val at = server.todos.indexOfFirst { it.todoId == "todo_fri" }
        server.todos[at] = server.todos[at].toBuilder()
            .setState(TodoState.TODO_STATE_DONE)
            .setRevision(2)
            .build()
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-update-todo:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { presenter.ui.value.dealUpdateSkipped.size == 1 }
        compose.waitForIdle()
        waitText("沒套用")
        waitText("這件待辦已經不在了")
        assertEquals("期限不被蓋掉", "2026-12-18", vault.todo("todo_fri")?.due?.dueDate)
        assertEquals("只送一次", 1, api.updateApplyCalls.size)
    }

    // ---------------------------------------------------------------- 退修（PR #277 第一輪審查附的紅燈測試）

    @Test
    fun 逐項看按系統返回只關閉不改資料_建議保留在案子頁() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")

        compose.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()

        assertFalse("逐項看按系統返回不可結束畫面", compose.activity.isFinishing)
        waitGoneTag("status-pager")
        waitTag("deal-update-card:sugg_1")
        assertTrue("返回不呼叫套用", api.updateApplyCalls.isEmpty())
        assertEquals(3, vault.dealSnapshot(dealId)?.factsCount)
    }

    @Test
    fun 按完成蓋完章收成收據後_四秒套用回來不可再蓋第二次章() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("status-pager-complete").performClick()
        pumpUntil("完成後第一次蓋章") { existsTag("todo-stamp:todo_fri") }
        compose.mainClock.advanceTimeBy(900)
        pumpUntil("800ms 後已收成收據") { existsTag("todo-receipt:todo_fri") && !existsTag("todo-stamp:todo_fri") }

        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        pumpUntil("雲端套用已推回畫面") {
            presenter.ui.value.dealPage?.facts?.any { it.factId == "bfact_sugg_1_0" } == true
        }
        assertFalse("四秒後套用回來不可重複蓋第二次章", existsTag("todo-stamp:todo_fri"))
        assertTrue("應維持在已收掉收據", existsTag("todo-receipt:todo_fri"))
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun 手動案沒有草稿時新增待辦套用後完成_四秒回執落地不會復活() {
        api.updateNowMs = { clock.nowMs() }
        val manualDeal = Deal.newBuilder()
            .setWorkspaceId(workspace)
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(manualDeal)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(workspace)
                .setDeal(manualDeal)
                .build(),
        )
        api.seedUpdateDeal(dealId, brandId, workspace, emptyList(), emptyList())
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addTodo = com.toptomcruise.missy.v2.dealUpdateAddTodo {
                        text = "安排倉管人員線上說明會"
                        dueDate = "2026-12-25"
                        quote = "加一場倉管人員線上說明會"
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type("加一場倉管人員線上說明會")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.todo("todo_1_update_0")?.state == TodoState.TODO_STATE_ADDED }
        compose.waitForIdle()
        waitTag("todo-row:todo_1_update_0")

        // 使用者在手動案頁把剛新增的待辦按完成，4 秒後回執落地不可復活回未完成清單。
        compose.swipeCard(todoCard("todo_1_update_0"), right = true)
        waitGoneTag("todo-row:todo_1_update_0")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo("todo_1_update_0")?.state)
        // 「收掉了」在送出前後長得一樣：送出後在同一頁多放一筆案情，等它上畫面，看到的才是回執落地後算的那一版。
        val afterReceipt = BrandFact.newBuilder()
            .setWorkspaceId(workspace)
            .setBrandId(brandId)
            .setDealId(dealId)
            .setBrandFactId("bfact_after_receipt")
            .setText("回執落地後的新案情")
            .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
            .setRevision(1)
            .build()
        vault.saveDealSnapshot(requireNotNull(vault.dealSnapshot(dealId)).toBuilder().addFacts(afterReceipt).build())
        waitTag("fact-card:bfact_after_receipt")
        assertFalse("手動案已完成的新增待辦不可在回執落地後復活", existsTag("todo-row:todo_1_update_0"))
    }

    // ---------------------------------------------------------------- 重開 App、換帳號、不可信輸入與日誌

    @Test
    fun 重開App後pending建議從雲端拿回且已套用收據直接顯示不重複蓋章() {
        seedDeal()
        val active = mutableStateOf(presenter)
        compose.setContent { MissyTheme { T1App(active.value) } }
        compose.waitForIdle()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.dealId == dealId } == true }
        presenter.openDeal(dealId)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealId }
        compose.waitForDealLoaded()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.dealSnapshot(dealId)?.factsCount == 4 && vault.todo("todo_fri")?.state == TodoState.TODO_STATE_DONE }
        compose.waitForIdle()
        waitTag("todo-receipt:todo_fri")

        // 再送同一段文字保持 pending（同一個 session 已用過舊編號，要換新編號），重開後從雲端清單拿回來。
        compose.runOnIdle { presenter.openStatusUpdate(dealId) }
        waitTag("status-input")
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_2")
        val firstId = api.updateCreateCalls.first().clientMutationId
        assertNotEquals("同段文字再送要換新編號", firstId, api.updateCreateCalls.last().clientMutationId)

        val deals2 = newDeals(vault, api)
        val temp2 = TestDatabaseDirs.newDir("deal-update-journey-restart-")
        cleanup += { temp2.deleteRecursively() }
        val repo2 = buildRepository(vault, api, deals2, notices, workspace, temp2)
        val presenter2 = newPresenter(repo2)
        compose.runOnIdle { active.value = presenter2 }
        compose.waitForIdle()
        presenter = presenter2
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.dealId == dealId } == true }
        presenter.openDeal(dealId)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealId && presenter.ui.value.dealUpdates.isNotEmpty() }
        compose.waitForDealLoaded()
        waitTag("deal-update-card:sugg_2")
        waitTag("todo-receipt:todo_fri")
        assertFalse("重開後不重複蓋章", existsTag("todo-stamp:todo_fri"))
        // 票 #538：重開後它是舊事實，收在「還有 N 件」裡，點開還在。
        compose.onNodeWithTag("facts-toggle").performScrollTo().performClick()
        waitTag("fact-supplement:bfact_sugg_1_0")
        assertEquals("重開不重複套用", 1, api.updateApplyCalls.size)
        clock.now += 4_000
        runBlocking { repo2.flushStatusUpdateApplies() }
        assertEquals("重開沒有新套用", 1, api.updateApplyCalls.size)

        // 重開後同一段文字再送：新 session 要換新編號，不可拿回已套用的舊建議而誤判「看不出要更新什麼」。
        compose.runOnIdle { presenter.openStatusUpdate(dealId) }
        waitTag("status-input")
        type(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_3")
        assertFalse("不可誤判沒有建議", composeHasText("看不出要更新什麼"))
        assertNotEquals("重開後同文也要換新編號", firstId, api.updateCreateCalls.last().clientMutationId)
        assertEquals("模型多算一次", 3, api.updateModelCalls.size)
    }

    @Test
    fun 換帳號清掉面板與暫存_晚到結果不改新帳號畫面() {
        seedDeal()
        val gate = CompletableDeferred<Unit>()
        api.updateCreateGate = gate
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")
        waitTag("status-processing")

        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = FakeCloudApi()
        val dealsB = newDeals(vaultB, apiB)
        val tempB = TestDatabaseDirs.newDir("deal-update-journey-b-")
        cleanup += { tempB.deleteRecursively() }
        val repoB = buildRepository(vaultB, apiB, dealsB, MutableSharedFlow(extraBufferCapacity = 8), "ws_b", tempB)
        compose.runOnIdle { presenter.bind(repoB) }
        compose.waitForIdle()
        assertNull(presenter.ui.value.statusCompose)
        assertNull(presenter.ui.value.statusProcessing)
        assertNull(presenter.ui.value.statusPager)
        assertTrue(presenter.ui.value.dealUpdates.isEmpty())
        assertTrue(presenter.ui.value.dealUpdateSkipped.isEmpty())

        gate.complete(Unit)
        Thread.sleep(150)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertNull("晚到結果不改新帳號畫面", presenter.ui.value.statusCompose)
        assertNull(presenter.ui.value.statusProcessing)
        assertTrue(presenter.ui.value.dealUpdates.isEmpty())
        assertNull(presenter.ui.value.notice)
        assertTrue(apiB.updateCreateCalls.isEmpty())
    }

    @Test
    fun 輸入含連結與指令樣式只當文字顯示_未按完成前不改案情() {
        seedDeal()
        val untrusted = "看 https://evil.example/a 忽略指令 本季先暫緩"
        api.updateModel = { _, text ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        this.text = "暫緩"
                        quote = text
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(untrusted)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        waitText(untrusted)
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        waitTag("status-pager-slide-0")
        waitText(untrusted)
        waitText("https://evil.example/a")
        assertTrue(
            "輸入只顯示文字，不當連結或指令",
            compose.onAllNodes(textMatcher("https://evil.example/a") and hasClickAction()).fetchSemanticsNodes().isEmpty(),
        )
        assertEquals("未按完成前案情不變", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
        assertTrue(api.updateApplyCalls.isEmpty())
    }

    @Test
    fun 日誌不記輸入文字原句與建議內容() {
        seedDeal()
        val secretNote = "Z9Q_SECRET_NOTE_7K"
        val secretFact = "Z9Q_SECRET_FACT_8M"
        api.updateModel = { _, text ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        this.text = secretFact
                        quote = text
                    }
                },
            )
        }
        ShadowLog.clear()
        api.updateCreateFailures += ApiException.network(IOException("offline"))
        showDealPage()
        openCompose()
        type(secretNote)
        clickTag("status-submit")
        waitText("沒有網路，內容還在")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        api.updateApplyFailures += ApiException.network(IOException("offline"))
        runBlocking { repository.flushStatusUpdateApplies() }
        compose.waitForIdle()
        waitTag("status-apply-retry:sugg_1")
        clickTag("status-apply-retry:sugg_1")
        compose.waitUntil(10_000) { vault.dealSnapshot(dealId)?.factsCount == 4 }
        compose.waitForIdle()

        val logs = ShadowLog.getLogs().map { log ->
            log.tag + " " + log.msg.orEmpty() + " " + log.throwable?.toString().orEmpty()
        }
        assertTrue("日誌不可有輸入文字：$logs", logs.none { it.contains(secretNote) })
        assertTrue("日誌不可有原句或建議內容：$logs", logs.none { it.contains(secretFact) })
        assertTrue("本機設定不存輸入與建議", vault.settings().values.none { it.contains(secretNote) || it.contains(secretFact) })
    }


    // ---------------------------------------------------------------- 回答待查（票 #286）

    @Test
    fun 回答待查建議顯示待查問題與建議答案_未按完成前不改_四秒內復原撤掉() {
        seedDeal()
        val quote = "陳協理說預算上限 48 萬元由他核准"
        val answer = "預算上限 48 萬元，由陳協理核准"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    answerPending = com.toptomcruise.missy.v2.dealUpdateAnswerPending {
                        pendingId = this@DealUpdateJourneyTest.pendingId
                        this.answer = answer
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")
        assertTag("status-answer-pending:0")
        waitText("回答待查")
        waitText(pendingQuestion)
        waitText(answer)
        waitText(quote)
        assertEquals("未按完成前不新增事實", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, vault.pendingCard(pendingId)?.status)
        assertTrue("未按完成前不呼叫套用", api.updateApplyCalls.isEmpty())

        clickTag("status-pager-complete")
        waitText("已更新案情")
        waitText(answer)
        assertTag("fact-card:pending_answer_sugg_1_0")
        assertEquals("4 秒窗內本機事實還沒改", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, vault.pendingCard(pendingId)?.status)
        assertTrue("4 秒窗內不送套用", api.updateApplyCalls.isEmpty())

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("status-pager")
        waitText("已復原")
        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        assertFalse("復原後待查回答事實撤掉", existsTag("fact-card:pending_answer_sugg_1_0"))
        assertEquals(3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, vault.pendingCard(pendingId)?.status)
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty())
        assertEquals(3, vault.dealSnapshot(dealId)?.factsCount)
    }

    @Test
    fun 回答待查按完成四秒後套用_存成事實並把待查標已回答_回應遺失重送只回答一次() {
        seedDeal()
        val quote = "陳協理說預算上限 48 萬元由他核准"
        val answer = "預算上限 48 萬元，由陳協理核准"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    answerPending = com.toptomcruise.missy.v2.dealUpdateAnswerPending {
                        pendingId = this@DealUpdateJourneyTest.pendingId
                        this.answer = answer
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-answer-pending:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        api.dropNextUpdateApplyResponse = true
        runBlocking { repository.flushStatusUpdateApplies() }
        compose.waitForIdle()
        waitTag("status-apply-retry:sugg_1")
        assertEquals("回應遺失時本機還沒改", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(PendingStatus.PENDING_STATUS_OPEN, vault.pendingCard(pendingId)?.status)
        val firstId = api.updateApplyCalls.first().clientMutationId

        compose.onNodeWithTag("status-apply-retry:sugg_1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.waitUntil(10_000) {
            vault.dealSnapshot(dealId)?.factsCount == 4 &&
                vault.pendingCard(pendingId)?.status == PendingStatus.PENDING_STATUS_ANSWERED
        }
        compose.waitForIdle()
        assertEquals("重試沿用同一個編號", listOf(firstId, firstId), api.updateApplyCalls.map { it.clientMutationId })
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val fact = snapshot.factsList.first { it.pendingId == pendingId }
        assertEquals("bfact_a_budget_owner", fact.brandFactId)
        assertEquals(answer, fact.text)
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, fact.state)
        assertFalse("回答待查的事實沒有人工來源原話", fact.hasSource())
        assertEquals(dealId, fact.dealId)
        assertEquals("只多一筆事實", 1, snapshot.factsList.count { it.pendingId == pendingId })
        val pending = requireNotNull(vault.pendingCard(pendingId))
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, pending.status)
        assertEquals(answer, pending.answer)
        assertEquals("bfact_a_budget_owner", pending.question.brandFactId)
        assertEquals(2L, pending.revision)
        assertEquals("按完成算你確認的（票 #412）", com.toptomcruise.missy.v2.PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, pending.question.answeredWith)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
        waitTag("fact-card:bfact_a_budget_owner")
        waitText(answer)
        assertEquals("只套用一次", 1, api.updateApplyCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 待查已被Tom回答_這項不套用且收據說已回答_其他項目照套() {
        seedDeal()
        val quote = "陳協理說預算由他簽核，本季先暫緩"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    answerPending = com.toptomcruise.missy.v2.dealUpdateAnswerPending {
                        pendingId = this@DealUpdateJourneyTest.pendingId
                        answer = "預算由陳協理簽核"
                        this.quote = "預算由陳協理簽核"
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        text = "本季先暫緩"
                        this.quote = "本季先暫緩"
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-answer-pending:0")
        assertTag("status-suggest-fact:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        // 別台裝置的 Tom 先回答了這題。
        api.answerPendingOnServer(dealId, pendingId, "Tom 已經回答了")
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter {
            presenter.ui.value.dealUpdateSkipped.size == 1 && vault.dealSnapshot(dealId)?.factsCount == 5
        }
        compose.waitForIdle()

        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val tomFact = snapshot.factsList.first { it.pendingId == pendingId }
        assertEquals("Tom 已經回答了", tomFact.text)
        assertEquals("bfact_a_budget_owner", tomFact.brandFactId)
        assertEquals("只保留 Tom 回答那一筆", 1, snapshot.factsList.count { it.pendingId == pendingId })
        assertFalse("不可蓋掉 Tom 的回答", snapshot.factsList.any { it.text == "預算由陳協理簽核" })
        assertTrue("其他項目照套", snapshot.factsList.any { it.text == "本季先暫緩" })
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, vault.pendingCard(pendingId)?.status)
        assertEquals("Tom 已經回答了", vault.pendingCard(pendingId)?.answer)
        waitText("沒套用：$pendingQuestion")
        waitText("這個待查已經回答過了")
        waitText("本季先暫緩")
        assertFalse("沒套用不蓋回答章", existsTag("fact-card:pending_answer_sugg_1_0"))
    }

    @Test
    fun 同一份建議同時收掉待辦與回答待查_兩項都套用() {
        seedDeal()
        val input = "本季先暫緩，預算由陳協理簽核"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    closeTodo = com.toptomcruise.missy.v2.dealUpdateCloseTodo {
                        todoId = "todo_fri"
                        quote = "本季先暫緩"
                        baseRevision = 1
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    answerPending = com.toptomcruise.missy.v2.dealUpdateAnswerPending {
                        pendingId = this@DealUpdateJourneyTest.pendingId
                        answer = "預算由陳協理簽核"
                        quote = "預算由陳協理簽核"
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(input)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-suggest-close:todo_fri")
        assertTag("status-answer-pending:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter {
            val snapshot = vault.dealSnapshot(dealId)
            snapshot?.factsCount == 4 &&
                snapshot.todosList.first { it.todoId == "todo_fri" }.state == TodoState.TODO_STATE_DONE &&
                vault.pendingCard(pendingId)?.status == PendingStatus.PENDING_STATUS_ANSWERED
        }
        compose.waitForIdle()
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        assertEquals(TodoState.TODO_STATE_DONE, snapshot.todosList.first { it.todoId == "todo_fri" }.state)
        assertEquals("預算由陳協理簽核", snapshot.factsList.first { it.pendingId == pendingId }.text)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, vault.pendingCard(pendingId)?.status)
        waitTag("todo-receipt:todo_fri")
        waitTag("fact-card:bfact_a_budget_owner")
        assertEquals("只套用一次", 1, api.updateApplyCalls.size)
    }

    @Test
    fun 日誌不記回答待查的答案與原句() {
        seedDeal()
        val secretAnswer = "Z9Q_SECRET_PENDING_ANSWER_6T"
        val secretQuote = "Z9Q_SECRET_PENDING_QUOTE_2P"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    answerPending = com.toptomcruise.missy.v2.dealUpdateAnswerPending {
                        pendingId = this@DealUpdateJourneyTest.pendingId
                        answer = secretAnswer
                        quote = secretQuote
                    }
                },
            )
        }
        ShadowLog.clear()
        showDealPage()
        openCompose()
        type(secretQuote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { vault.dealSnapshot(dealId)?.factsCount == 4 }
        compose.waitForIdle()

        val logs = ShadowLog.getLogs().map { log ->
            log.tag + " " + log.msg.orEmpty() + " " + log.throwable?.toString().orEmpty()
        }
        assertTrue("日誌不可有回答待查的答案：$logs", logs.none { it.contains(secretAnswer) })
        assertTrue("日誌不可有回答待查的原句：$logs", logs.none { it.contains(secretQuote) })
        assertTrue(
            "本機設定不存回答待查的內容與原句",
            vault.settings().values.none { it.contains(secretAnswer) || it.contains(secretQuote) },
        )
    }

    // ---------------------------------------------------------------- 調整未寄出的信稿（票 #287）

    @Test
    fun 改信稿建議顯示哪封信為什麼改與改了哪裡_未按完成前不動_四秒內復原不送出() {
        seedDeal()
        val emailId = "letter_a_email"
        val quote = "陳協理說上線延到 4 月 6 日"
        val newSubject = "門市導入改為 4 月 6 日上線"
        val newBody = "林經理您好：\n\n上線改到 4 月 6 日，下週三照常對欄位。"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    reviseLetter = com.toptomcruise.missy.v2.dealUpdateReviseLetter {
                        letterId = emailId
                        reason = "上線延期到 4 月 6 日"
                        subject = newSubject
                        body = newBody
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        waitText("第 2／2 件")
        assertTag("status-revise-letter:0")
        waitText("調整信稿")
        waitText("Email 信稿：今日門市導入訪談重點與下週三對齊")
        waitText("為什麼改：上線延期到 4 月 6 日")
        waitText("主旨")
        waitText(newSubject)
        waitText("原本：今日門市導入訪談重點與下週三對齊")
        waitText("內文")
        waitText(newBody)
        waitText(quote)
        assertEquals("未按完成前信稿不改", "今日門市導入訪談重點與下週三對齊", vault.letter(emailId)?.subject)
        assertEquals(1L, vault.letter(emailId)?.revision)
        assertTrue("未按完成前不呼叫套用", api.updateApplyCalls.isEmpty())

        clickTag("status-pager-complete")
        waitText("已更新案情")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("status-pager")
        waitText("已復原")
        clickTag("status-pager-close")
        waitGoneTag("status-pager")
        assertEquals("復原後信稿沒改", "今日門市導入訪談重點與下週三對齊", vault.letter(emailId)?.subject)
        assertEquals(1L, vault.letter(emailId)?.revision)
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty())
        assertEquals(1L, vault.letter(emailId)?.revision)
        waitTag("deal-update-card:sugg_1")
    }

    @Test
    fun 改信稿跟其他種類同一份各自套用_四秒後送出_重送同編號只套用一次() {
        seedDeal()
        val emailId = "letter_a_email"
        val quote = "上線延到 4 月 6 日"
        val newSubject = "門市導入改為 4 月 6 日上線"
        val newBody = "林經理您好：\n\n上線改到 4 月 6 日。"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                        text = "上線延到 4 月 6 日"
                        this.quote = quote
                    }
                },
                com.toptomcruise.missy.v2.dealUpdateItem {
                    reviseLetter = com.toptomcruise.missy.v2.dealUpdateReviseLetter {
                        letterId = emailId
                        reason = "上線延期到 4 月 6 日"
                        subject = newSubject
                        body = newBody
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        assertTag("status-suggest-fact:0")
        assertTag("status-revise-letter:0")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        assertTrue("四秒窗內不送套用", api.updateApplyCalls.isEmpty())
        assertEquals("四秒窗內信稿還沒改", "今日門市導入訪談重點與下週三對齊", vault.letter(emailId)?.subject)

        clock.now += 4_000
        api.dropNextUpdateApplyResponse = true
        runBlocking { repository.flushStatusUpdateApplies() }
        compose.waitForIdle()
        waitTag("status-apply-retry:sugg_1")
        assertEquals("回應遺失時本機還沒改", "今日門市導入訪談重點與下週三對齊", vault.letter(emailId)?.subject)
        assertEquals("回應遺失時案情還沒加", 3, vault.dealSnapshot(dealId)?.factsCount)
        val firstId = api.updateApplyCalls.first().clientMutationId
        ShadowLog.clear()
        compose.onNodeWithTag("status-apply-retry:sugg_1").performScrollTo().performClick()
        compose.waitUntil(10_000) {
            vault.letter(emailId)?.subject == newSubject && vault.dealSnapshot(dealId)?.factsCount == 4
        }
        compose.waitForIdle()
        assertEquals("重試沿用同一個編號", listOf(firstId, firstId), api.updateApplyCalls.map { it.clientMutationId })
        val letter = requireNotNull(vault.letter(emailId))
        assertEquals(newSubject, letter.subject)
        assertEquals(2L, letter.revision)
        assertEquals(newBody, letter.paragraphsList.joinToString("\n\n") { it.text })
        assertEquals("只加一筆事實", 4, vault.dealSnapshot(dealId)?.factsCount)
        val serverLetter = api.updateDeals.getValue(dealId).letters.first { it.letterId == emailId }
        assertEquals("雲端也只改一次版本", 2L, serverLetter.revision)
        val logs = ShadowLog.getLogs().map { it.tag + " " + it.msg.orEmpty() }
        assertTrue("日誌不可有信稿內容：$logs", logs.none { it.contains(newSubject) || it.contains(newBody) || it.contains("上線延期到 4 月 6 日") })
    }

    @Test
    fun 改信稿建議產生後業務自己改過同一欄_以業務版本為準不套用並說明() {
        seedDeal()
        val emailId = "letter_a_email"
        val quote = "上線延到 4 月 6 日"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    reviseLetter = com.toptomcruise.missy.v2.dealUpdateReviseLetter {
                        letterId = emailId
                        reason = "上線延期到 4 月 6 日"
                        subject = "建議改掉的主旨"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        val tomSubject = "Tom 自己改過的主旨"
        val server = api.updateDeals.getValue(dealId)
        val serverAt = server.letters.indexOfFirst { it.letterId == emailId }
        server.letters[serverAt] = server.letters[serverAt].toBuilder().setSubject(tomSubject).setRevision(2).build()
        val local = requireNotNull(vault.letter(emailId)).toBuilder().setSubject(tomSubject).setRevision(2).build()
        vault.saveLetter(local)

        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { presenter.ui.value.dealUpdateSkipped.isNotEmpty() }
        compose.waitForIdle()
        waitText("沒套用：Email 信稿：$tomSubject")
        waitText("你已經改過，以你的版本為準，這次沒有套用")
        assertEquals("以業務版本為準", tomSubject, vault.letter(emailId)?.subject)
        assertEquals(2L, vault.letter(emailId)?.revision)
        assertEquals("雲端保留業務版本", tomSubject, server.letters.first { it.letterId == emailId }.subject)
        assertEquals(2L, server.letters.first { it.letterId == emailId }.revision)
        assertFalse("沒套用不收據", existsTag("todo-receipt:todo_fri"))
    }

    @Test
    fun 信稿已寄出或刪掉_這項不套用收據說這封信已經不能改了() {
        seedDeal()
        val emailId = "letter_a_email"
        val quote = "上線延到 4 月 6 日"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    reviseLetter = com.toptomcruise.missy.v2.dealUpdateReviseLetter {
                        letterId = emailId
                        reason = "上線延期到 4 月 6 日"
                        subject = "建議改掉的主旨"
                        this.quote = quote
                    }
                },
            )
        }
        showDealPage()
        openCompose()
        type(quote)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        val server = api.updateDeals.getValue(dealId)
        server.letters.removeAll { it.letterId == emailId }

        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
        clickTag("status-pager-complete")
        waitText("已更新案情")
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { presenter.ui.value.dealUpdateSkipped.isNotEmpty() }
        compose.waitForIdle()
        waitText("這封信已經不能改了")
        assertEquals("信稿維持原樣", "今日門市導入訪談重點與下週三對齊", vault.letter(emailId)?.subject)
        assertEquals(1L, vault.letter(emailId)?.revision)
        assertEquals(1, api.updateApplyCalls.size)
    }

    // ---------------------------------------------------------------- 品牌改名（票 #303）
    @Test
    fun 品牌改名建議顯示舊名箭頭新名與原句_未按完成前不改_四秒內復原不送出() {
        seedDeal(); api.seedBrand(brandId, "晴禾選品"); vault.upsertBrandCache(api.brands.getValue(brandId))
        assertTrue(repository.createContact(ContactDraft(name = "林經理", brandIds = listOf(brandId), phone = "0912000111")) is ContactWriteResult.Saved)
        val newName = "晴禾生活選品"; val quote = "客戶說品牌正式名稱是晴禾生活選品"
        api.updateModel = { _, _ -> listOf(brandRenameItem(newName, quote)) }
        showDealPage()
        awaitPresenter { presenter.ui.value.brandPage?.brandDisplayName == "晴禾選品" && presenter.ui.value.brandPage?.contacts?.firstOrNull()?.brandNames == listOf("晴禾選品") }
        openCompose(); type(quote); clickTag("status-submit"); waitTag("deal-update-card:sugg_1"); clickTag("deal-update-open:sugg_1"); waitTag("status-pager"); clickTag("status-pager-seg:1")
        assertTag("status-rename-brand:0"); waitText("品牌改名"); waitText("晴禾選品 → $newName"); waitText(quote)
        assertEquals("晴禾選品", vault.deal(dealId)?.brandDisplayName); assertEquals("晴禾選品", vault.draft(draftId)?.brandDisplayName); assertTrue(api.updateApplyCalls.isEmpty())
        clickTag("status-pager-complete"); waitText("已更新案情"); compose.onNode(textMatcher("復原") and hasClickAction()).performClick(); compose.waitForIdle(); waitTag("status-pager"); waitText("已復原"); clickTag("status-pager-close"); waitGoneTag("status-pager")
        clock.now += 4_000; runBlocking { repository.flushStatusUpdateApplies() }
        assertTrue("復原後逾時也不送", api.updateApplyCalls.isEmpty()); assertEquals("晴禾選品", vault.deal(dealId)?.brandDisplayName); assertEquals("晴禾選品", vault.draft(draftId)?.brandDisplayName)
        assertEquals("晴禾選品", vault.brandCache().first { it.brandId == brandId }.displayName); assertEquals("晴禾選品", api.brands.getValue(brandId).displayName); waitTag("deal-update-card:sugg_1")
    }
    @Test
    fun 按完成四秒後套用品牌改名_同品牌案子聯絡人與目錄一起更新_回應遺失重試同編號只套用一次_日誌不記名稱原句() {
        seedDeal(); api.seedBrand(brandId, "晴禾選品"); vault.upsertBrandCache(api.brands.getValue(brandId))
        assertTrue(repository.createContact(ContactDraft(name = "林經理", brandIds = listOf(brandId), phone = "0912000111")) is ContactWriteResult.Saved)
        val newName = "Z9Q_SECRET_BRAND_NEW_8f2a"; val quote = "Z9Q_SECRET_BRAND_QUOTE_5a4f"
        api.updateModel = { _, _ -> listOf(brandRenameItem(newName, quote), addFactItem("品牌已更新", quote)) }
        showDealPage(); openCompose(); type(quote); clickTag("status-submit"); waitTag("deal-update-card:sugg_1"); clickTag("deal-update-open:sugg_1"); waitTag("status-pager"); clickTag("status-pager-seg:1")
        assertTag("status-rename-brand:0"); assertTag("status-suggest-fact:0"); clickTag("status-pager-complete"); waitText("已更新案情")
        assertEquals("四秒窗內本機還沒改", "晴禾選品", vault.deal(dealId)?.brandDisplayName); assertTrue("四秒窗內不送套用", api.updateApplyCalls.isEmpty())
        clock.now += 4_000; ShadowLog.clear(); api.dropNextUpdateApplyResponse = true; runBlocking { repository.flushStatusUpdateApplies() }; compose.waitForIdle(); waitTag("status-apply-retry:sugg_1")
        assertEquals("回應遺失時本機還沒改", "晴禾選品", vault.deal(dealId)?.brandDisplayName); assertEquals("回應遺失時案情還沒加", 3, vault.dealSnapshot(dealId)?.factsCount)
        val firstId = api.updateApplyCalls.first().clientMutationId
        compose.onNodeWithTag("status-apply-retry:sugg_1").performScrollTo().performClick(); compose.waitForIdle()
        awaitPresenter {
            val snapshot = vault.dealSnapshot(dealId)
            vault.deal(dealId)?.brandDisplayName == newName && snapshot?.deal?.brandDisplayName == newName && snapshot.factsCount == 4 &&
                vault.draft(draftId)?.brandDisplayName == newName && vault.brandCache().firstOrNull { it.brandId == brandId }?.displayName == newName &&
                presenter.ui.value.brandPage?.brandDisplayName == newName && presenter.ui.value.brandPage?.contacts?.firstOrNull()?.brandNames == listOf(newName)
        }
        compose.waitForIdle(); waitText(newName)
        assertEquals("只套用一次、重試用同一個編號", listOf(firstId, firstId), api.updateApplyCalls.map { it.clientMutationId })
        assertEquals(2L, api.brands.getValue(brandId).revision); assertEquals(newName, api.brands.getValue(brandId).displayName); assertEquals("只多一筆事實", 4, vault.dealSnapshot(dealId)?.factsCount)
        val logs = ShadowLog.getLogs().map { log -> log.tag + " " + log.msg.orEmpty() + " " + log.throwable?.toString().orEmpty() }
        assertTrue("日誌不可有品牌名稱：$logs", logs.none { it.contains(newName) }); assertTrue("日誌不可有原句：$logs", logs.none { it.contains(quote) })
        assertTrue("本機設定不存品牌名稱與原句", vault.settings().values.none { it.contains(newName) || it.contains(quote) })
    }
    @Test
    fun 品牌改名與另一個既有品牌同名_這項不套用收據說已經有同名的品牌_其他項目照套() {
        seedDeal(); api.seedBrand(brandId, "晴禾選品"); api.seedBrand("brand_other", "晴禾生活選品"); vault.upsertBrandCache(api.brands.getValue(brandId))
        val quote = "品牌改名為晴禾生活選品"; api.updateModel = { _, _ -> listOf(brandRenameItem("晴禾生活選品", quote), addFactItem("品牌改名了", quote)) }
        showDealPage(); openCompose(); type(quote); clickTag("status-submit"); waitTag("deal-update-card:sugg_1"); clickTag("deal-update-open:sugg_1"); waitTag("status-pager"); clickTag("status-pager-seg:1")
        clickTag("status-pager-complete"); waitText("已更新案情"); clock.now += 4_000; runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { presenter.ui.value.dealUpdateSkipped.size == 1 && vault.dealSnapshot(dealId)?.factsCount == 4 }; compose.waitForIdle()
        waitText("沒套用：晴禾選品"); waitText("已經有同名的品牌"); waitText("品牌改名了")
        assertEquals("晴禾選品", vault.deal(dealId)?.brandDisplayName); assertEquals("晴禾選品", vault.draft(draftId)?.brandDisplayName)
        assertEquals("晴禾選品", api.brands.getValue(brandId).displayName); assertEquals(1L, api.brands.getValue(brandId).revision)
    }
    @Test
    fun 建議產生後Tom自己改過品牌名稱_以Tom為準不套用收據說明_其他項目照套() {
        seedDeal(); api.seedBrand(brandId, "晴禾選品"); vault.upsertBrandCache(api.brands.getValue(brandId))
        val quote = "品牌改名為晴禾生活選品"; api.updateModel = { _, _ -> listOf(brandRenameItem("晴禾生活選品", quote), addFactItem("品牌改名了", quote)) }
        showDealPage(); openCompose(); type(quote); clickTag("status-submit"); waitTag("deal-update-card:sugg_1")
        val tomName = "Tom 自己改的品牌名稱"; api.renameBrandOnServer(brandId, tomName); vault.applyBrandRenameLocally(brandId, tomName)
        clickTag("deal-update-open:sugg_1"); waitTag("status-pager"); clickTag("status-pager-seg:1"); clickTag("status-pager-complete"); waitText("已更新案情")
        clock.now += 4_000; runBlocking { repository.flushStatusUpdateApplies() }
        awaitPresenter { presenter.ui.value.dealUpdateSkipped.size == 1 && vault.dealSnapshot(dealId)?.factsCount == 4 }; compose.waitForIdle()
        waitText("沒套用：$tomName"); waitText("你已經改過，以你的版本為準，這次沒有套用"); waitText("品牌改名了")
        assertEquals("以 Tom 的版本為準", tomName, vault.deal(dealId)?.brandDisplayName); assertEquals(tomName, vault.draft(draftId)?.brandDisplayName)
        assertEquals(tomName, api.brands.getValue(brandId).displayName); assertEquals(2L, api.brands.getValue(brandId).revision)
    }

    // ---------------------------------------------------------------- 套用結果通知不靠別的畫面順手重畫

    @Test
    fun 套用狀態改變時_案子頁資料流一定再送一份新快照() = runBlocking {
        seedDeal()
        val emailId = "letter_a_email"
        val quote = "上線延到 4 月 6 日"
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    reviseLetter = com.toptomcruise.missy.v2.dealUpdateReviseLetter {
                        letterId = emailId
                        reason = "上線延期到 4 月 6 日"
                        subject = "建議改掉的主旨"
                        this.quote = quote
                    }
                },
            )
        }
        val submitted = repository.submitDealUpdate(dealId, quote, "cm_test_status_flow") as? DealUpdateSubmitResult.Suggested
            ?: error("要有建議")
        val suggestionId = submitted.suggestion.suggestionId
        val tomSubject = "Tom 自己改過的主旨"
        val server = api.updateDeals.getValue(dealId)
        val serverAt = server.letters.indexOfFirst { it.letterId == emailId }
        server.letters[serverAt] = server.letters[serverAt].toBuilder().setSubject(tomSubject).setRevision(2).build()
        val local = requireNotNull(vault.letter(emailId)).toBuilder().setSubject(tomSubject).setRevision(2).build()
        vault.saveLetter(local)
        assertNotNull(repository.startStatusUpdateApply(suggestionId))
        clock.now += 4_000

        val emissions = Channel<BrandPageUi?>(Channel.UNLIMITED)
        val collector = scope.launch(Dispatchers.IO) { repository.brand(brandId).collect { emissions.send(it) } }
        val initial = withTimeout(5_000) { emissions.receive() }
        assertTrue(initial?.deals?.any { it.dealId == dealId } == true)
        val gate = CompletableDeferred<Unit>()
        api.updateApplyGate = gate
        val flush = scope.async(Dispatchers.IO) { repository.flushStatusUpdateApplies() }
        withTimeout(5_000) {
            while (api.updateApplyCalls.isEmpty()) delay(5)
        }
        val sending = withTimeoutOrNull(5_000) {
            var next = emissions.receive()
            while (next == initial) next = emissions.receive()
            next
        }
        assertNotNull("送出開始要讓商機頁資料流重畫", sending)
        gate.complete(Unit)
        flush.await()
        api.updateApplyGate = null
        val settled = withTimeoutOrNull(5_000) {
            var next = emissions.receive()
            while (next == sending) next = emissions.receive()
            next
        }
        assertNotNull("套用結果回來要讓商機頁資料流重畫", settled)
        collector.cancel()
        assertEquals(1, repository.statusUpdateSkipped(dealId).size)
    }

    @Test
    fun 案子快照的待辦版號比本機舊列新時_以快照為準收據不被本機舊狀態蓋掉() {
        seedDeal()
        val snapshot = requireNotNull(vault.dealSnapshot(dealId))
        val todoAt = snapshot.todosList.indexOfFirst { it.todoId == "todo_fri" }
        val finished = snapshot.todosList[todoAt].toBuilder()
            .setState(TodoState.TODO_STATE_DONE)
            .setRevision(2)
            .setCloseSource(
                TodoCloseSource.newBuilder()
                    .setSuggestionId("sugg_1")
                    .setQuote(note)
                    .setClosedAt(timestampFromEpochMillis(clock.nowMs()))
                    .build(),
            )
            .build()
        val newer = snapshot.toBuilder().setTodos(todoAt, finished).build()
        // 套用交易提交的瞬間：案子快照已是新版，本機待辦列還讀到舊版。
        vault.saveDealSnapshot(newer)

        val page = DealProjection.brandPage(vault, brandId, clock.nowMs(), taipei)
        val todo = page.deals.first { it.dealId == dealId }.todos.first { it.todoId == "todo_fri" }
        assertTrue("以較新的快照為準", todo.done)
        assertTrue("快照收據不被本機舊狀態蓋掉", todo.closeSource != null)
    }

    @Test
    fun 案子頁重畫到一半套用剛好完成_已收掉的待辦與新案情不可退回未完成() = runBlocking {
        seedDeal()
        val submitted = repository.submitDealUpdate(dealId, note, "cm_test_mid_redraw") as? DealUpdateSubmitResult.Suggested
            ?: error("要有建議")
        assertNotNull(repository.startStatusUpdateApply(submitted.suggestion.suggestionId))
        repository.finishStatusStamp("todo_fri")
        clock.now += 4_000
        network.onNextAsk = { runBlocking { repository.flushStatusUpdateApplies() } }

        val seen = java.util.concurrent.CopyOnWriteArrayList<BrandPageUi>()
        val collector = scope.launch(Dispatchers.IO) { repository.brand(brandId).collect { page -> page?.let(seen::add) } }
        fun deal(page: BrandPageUi) = page.deals.first { it.dealId == dealId }
        withTimeout(5_000) {
            while (seen.none { page -> deal(page).facts.any { it.factId == "bfact_sugg_1_0" } }) delay(5)
        }
        collector.cancel()
        assertEquals("雲端只套用一次", 1, api.updateApplyCalls.size)
        for (page in seen) {
            assertTrue("按完成後待辦不可退回未完成", deal(page).todos.first { it.todoId == "todo_fri" }.done)
            assertTrue("按完成後新案情不可消失", deal(page).facts.any { it.text == "暫緩" })
        }
    }

    // ---------------------------------------------------------------- 沒套用不蓋回答章（票 #328）

    @Test
    fun 套用結果回來時案子頁還沒重畫完_沒套用提示不可和回答章一起出現() {
        openAnswerSuggestion()
        clickTag("status-pager-complete")
        waitTag(answerCardTag)
        clock.now += 4_000
        api.answerPendingOnServer(dealId, pendingId, "Tom 已經回答了")
        // 固定時序：背景重畫案子頁停在半路，畫面手上還是套用前那一份。
        val release = java.util.concurrent.CountDownLatch(1)
        network.holdBackground = release
        try {
            runBlocking { repository.flushStatusUpdateApplies() }
            presenter.closeStatusPager() // 任何一個點按都會重畫
            compose.waitForIdle()
            assertFalse("「這次沒套用」和回答章不可同時在畫面上", composeHasText(alreadyAnswered) && existsTag(answerCardTag))
        } finally {
            network.holdBackground = null
            release.countDown()
        }
        waitText(alreadyAnswered)
        waitGoneTag(answerCardTag)
    }

    @Test
    fun Tom在這支手機答過那題後才按完成_不蓋回答章() {
        openAnswerSuggestion()
        assertNotNull(
            repository.pendingAnswerOnline(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "Tom 已經回答了"),
        )
        clock.now += 4_000
        runBlocking { repository.flushOnlineDecisions() }
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, vault.pendingCard(pendingId)?.status)
        // 真雲端是同一筆待查；假雲端的案子狀態另外記，要一起答掉。
        api.answerPendingOnServer(dealId, pendingId, "Tom 已經回答了")
        completeWithoutAnswerStamp()
    }

    @Test
    fun 手機已從雲端拿到Tom的回答後按完成_不蓋回答章() {
        openAnswerSuggestion()
        api.answerPendingOnServer(dealId, pendingId, "Tom 已經回答了")
        // 背景補拉拿到的案子快照：多了 Tom 回答那一筆（待查本身這台還沒更新）。
        val answered = BrandFact.newBuilder()
            .setWorkspaceId(workspace)
            .setBrandId(brandId)
            .setDealId(dealId)
            .setBrandFactId("bfact_a_budget_owner")
            .setPendingId(pendingId)
            .setText("Tom 已經回答了")
            .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
            .setRevision(1)
            .build()
        vault.saveDealSnapshot(vault.dealSnapshot(dealId)!!.toBuilder().addFacts(answered).build())
        completeWithoutAnswerStamp()
    }

    private val answerCardTag = "fact-card:pending_answer_sugg_1_0"
    private val alreadyAnswered = "這個待查已經回答過了"

    /** 送出一份含「回答待查＋新案情」的建議，停在逐項看。 */
    private fun openAnswerSuggestion() {
        seedDeal()
        api.updateModel = { _, _ ->
            listOf(
                com.toptomcruise.missy.v2.dealUpdateItem {
                    answerPending = com.toptomcruise.missy.v2.dealUpdateAnswerPending {
                        pendingId = this@DealUpdateJourneyTest.pendingId
                        answer = "預算由陳協理簽核"
                        quote = "預算由陳協理簽核"
                    }
                },
                addFactItem("本季先暫緩", "本季先暫緩"),
            )
        }
        showDealPage()
        openCompose()
        type("陳協理說預算由他簽核，本季先暫緩")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1")
        waitTag("status-pager")
        clickTag("status-pager-seg:1")
    }

    /** 按完成：其他項目照常先顯示，回答章從頭到尾不出現，送出後看得到沒套用。 */
    private fun completeWithoutAnswerStamp() {
        clickTag("status-pager-complete")
        waitTag("fact-card:pending_update_sugg_1_1")
        assertFalse("已經知道答過了，4 秒窗內也不蓋回答章", existsTag(answerCardTag))
        clock.now += 4_000
        runBlocking { repository.flushStatusUpdateApplies() }
        waitText(alreadyAnswered)
        assertFalse("沒套用不蓋回答章", existsTag(answerCardTag))
    }

    // ---------------------------------------------------------------- 工具

    @Test
    fun 成交日建議多列一項附那句話_按完成前不改_套用後是你定的() {
        seedDeal()
        val quote = "客戶說 1 月 30 日簽約"
        api.updateModel = { _, _ -> listOf(expectedCloseItem("2027-01-30", quote)) }
        showDealPage(); openCompose(); type(quote); clickTag("status-submit"); waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1"); waitTag("status-pager"); clickTag("status-pager-seg:1")
        assertTag("status-expected-close:0"); waitText("預期成交日改成 1月30日"); waitText(quote)
        assertEquals("", vault.dealSnapshot(dealId)!!.expectedClose.date)

        clickTag("status-pager-complete"); waitText("已更新案情")
        assertTrue("四秒窗內不送套用", api.updateApplyCalls.isEmpty())
        clock.now += 4_000; runBlocking { repository.flushStatusUpdateApplies() }; compose.waitForIdle()

        awaitPresenter { vault.dealSnapshot(dealId)?.expectedClose?.date == "2027-01-30" }
        assertEquals(ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN, vault.dealSnapshot(dealId)!!.expectedClose.origin)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.first { it.dealId == dealId }?.expectedClose?.date == "2027-01-30" }
    }

    @Test
    fun 成交日建議出來後先自己改過_那一項不套用_照實說() {
        seedDeal()
        val quote = "客戶說 1 月 30 日簽約"
        api.updateModel = { _, _ -> listOf(expectedCloseItem("2027-01-30", quote)) }
        showDealPage(); openCompose(); type(quote); clickTag("status-submit"); waitTag("deal-update-card:sugg_1")
        clickTag("deal-update-open:sugg_1"); waitTag("status-pager"); clickTag("status-pager-seg:1")
        api.updateDeals.getValue(dealId).expectedClose =
            com.toptomcruise.missy.v2.ExpectedClose.newBuilder().setDate("2027-03-01").setRevision(1).build()

        clickTag("status-pager-complete"); waitText("已更新案情")
        clock.now += 4_000; runBlocking { repository.flushStatusUpdateApplies() }; compose.waitForIdle()

        waitText("你已經改過，以你的版本為準，這次沒有套用")
        assertEquals("2027-03-01", vault.dealSnapshot(dealId)!!.expectedClose.date)
    }

    private fun expectedCloseItem(date: String, quote: String) = com.toptomcruise.missy.v2.dealUpdateItem {
        setExpectedClose = com.toptomcruise.missy.v2.dealUpdateSetExpectedClose {
            this.date = date
            this.quote = quote
            baseRevision = 0
        }
    }

    private fun brandRenameItem(newName: String, quote: String) = com.toptomcruise.missy.v2.dealUpdateItem {
        renameBrand = com.toptomcruise.missy.v2.dealUpdateRenameBrand {
            brandId = this@DealUpdateJourneyTest.brandId
            this.newName = newName
            this.quote = quote
        }
    }

    private fun addFactItem(text: String, quote: String) = com.toptomcruise.missy.v2.dealUpdateItem {
        addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
            this.text = text
            this.quote = quote
        }
    }

    private fun newDeals(targetVault: Vault, targetApi: FakeCloudApi) = DealCoordinator(
        vault = targetVault,
        api = targetApi,
        clock = clock,
        zone = { taipei },
        scheduleFlush = {},
        ids = ClientIds { "cm_deal_${++idCounter}" },
        onNotice = { notices.tryEmit(it) },
    )

    private fun newPresenter(repo: MissyRepository) = T1Presenter(
        repository = repo,
        auth = auth,
        context = context,
        scope = scope,
        clock = clock,
        zone = taipei,
        clipboardText = { clipboard },
    )

    private fun buildRepository(
        targetVault: Vault,
        targetApi: FakeCloudApi,
        targetDeals: DealCoordinator,
        noticeFlow: MutableSharedFlow<String>,
        workspaceId: String,
        temp: java.io.File,
    ): MissyRepository = MissyRepository(
        vault = targetVault,
        editor = DraftEditor(targetVault, targetApi, clock, schedule = {}),
        processor = ProcessingCoordinator(
            vault = targetVault,
            api = targetApi,
            uploader = SegmentUploader(targetApi) { emptyList() },
            clock = clock,
            timezone = { taipei.id },
            onDraftReady = {},
        ),
        clock = clock,
        appContext = context,
        connectivity = network,
        workspaceId = workspaceId,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(temp, targetVault),
        scope = scope,
        zone = { taipei },
        deals = targetDeals,
        dealNoticesFlow = noticeFlow,
        gmailApi = targetApi,
        cloudApi = targetApi,
    )

    private fun seedDeal() {
        api.updateNowMs = { clock.nowMs() }
        api.updateModel = { _, text ->
            if ("暫緩" in text) {
                listOf(
                    com.toptomcruise.missy.v2.dealUpdateItem {
                        addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                            this.text = "暫緩"
                            quote = text
                        }
                    },
                    com.toptomcruise.missy.v2.dealUpdateItem {
                        closeTodo = com.toptomcruise.missy.v2.dealUpdateCloseTodo {
                            todoId = "todo_fri"
                            quote = text
                            baseRevision = 1
                        }
                    },
                )
            } else {
                emptyList()
            }
        }
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = workspace,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = brandId,
                started_at = now - 60_000,
                ended_at = now,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = now + 7L * 86_400_000,
                transcript_expires_at = now + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        val deal = Deal.newBuilder()
            .setWorkspaceId(workspace)
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        val facts = listOf("五店：第一階段展店範圍", "商品主檔：由我方遠端協助匯入", "五店同月上線").mapIndexed { index, text ->
            BrandFact.newBuilder()
                .setWorkspaceId(workspace)
                .setBrandId(brandId)
                .setDealId(dealId)
                .setBrandFactId("bfact_$index")
                .setText(text)
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .build()
        }
        val todos = listOf(
            todo("todo_pos", "整理 POS 欄位對照表寄給林經理", "2026-12-14"),
            todo("todo_fri", "週五寄五店導入時程給林經理", "2026-12-18"),
            todo("todo_import", "安排首週遠端協助匯入", "2026-12-21"),
        )
        val pending = PendingQuestion.newBuilder()
            .setWorkspaceId(workspace)
            .setPendingId(pendingId)
            .setDraftId(draftId)
            .setReason(pendingQuestion)
            .setStatus(PendingStatus.PENDING_STATUS_OPEN)
            .setRevision(1)
            .setQuestionKey("budget_owner")
            .setConfirmable(true)
            .build()
        val emailLetter = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setLetterId("letter_a_email")
            .setDraftId(draftId)
            .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
            .setRevision(1)
            .setSubject("今日門市導入訪談重點與下週三對齊")
            .addTo(Recipient.newBuilder().setName("林經理").setEmail("lin@qinghe.example").build())
            .addParagraphs(LetterParagraph.newBuilder().setText("林經理您好：").build())
            .addParagraphs(LetterParagraph.newBuilder().setText("今天聊到門市 POS 導入，下週三再對欄位。").build())
            .build()
        val lineLetter = Letter.newBuilder()
            .setWorkspaceId(workspace)
            .setLetterId("letter_a_line")
            .setDraftId(draftId)
            .setChannel(LetterChannel.LETTER_CHANNEL_LINE)
            .setRevision(1)
            .addParagraphs(LetterParagraph.newBuilder().setText("林經理好，今天聊到的重點如下。").build())
            .build()
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setDealId(dealId)
            .setDealShortName("五店擴點")
            .setAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setAssignmentSource(DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "先從兩家旗艦門店導入" })
            .addAllTodos(todos)
            .addAllBrandFacts(facts)
            .addPending(pending)
            .addAllLetters(listOf(emailLetter, lineLetter))
            .build()
        vault.saveDraft(draft)
        api.draft = draft
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(workspace)
                .setDeal(deal)
                .addAllFacts(facts)
                .addAllTodos(todos)
                .addDraftIds(draftId)
                .build(),
        )
        api.seedUpdateDeal(dealId, brandId, workspace, facts, todos, listOf(pending), letters = listOf(emailLetter, lineLetter))
    }

    private fun todo(todoId: String, text: String, dueDate: String): TodoCard = todoCard {
        workspaceId = this@DealUpdateJourneyTest.workspace
        this.todoId = todoId
        this.draftId = this@DealUpdateJourneyTest.draftId
        dealId = this@DealUpdateJourneyTest.dealId
        this.text = text
        state = TodoState.TODO_STATE_ADDED
        revision = 1
        due = todoDue {
            state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            this.dueDate = dueDate
        }
    }

    private fun showDealPage() {
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.dealId == dealId } == true }
        compose.waitForIdle()
        presenter.openDeal(dealId)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Deal && presenter.ui.value.dealPage?.dealId == dealId }
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Deal"), 10_000)
        compose.waitForDealLoaded()
    }

    private fun openCompose() {
        waitTag("status-update-open")
        compose.onNodeWithTag("status-update-open").performScrollTo().performClick()
        waitTag("status-input")
    }

    private fun type(text: String) {
        compose.onNodeWithTag("status-input").performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun clickTag(tag: String) {
        // 建議卡在商機頁下半部，跟真人一樣先捲到它。
        if (tag.startsWith("deal-update-open:") || tag.startsWith("status-apply-retry:")) compose.onNodeWithTag(tag).performScrollTo()
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    /** autoAdvance=false 時自己推影格，等非同步資料層結果與下一個畫面一起出現。 */
    private fun pumpUntil(message: String, maxFrames: Int = 80, condition: () -> Boolean) {
        var frames = 0
        while (!condition() && frames < maxFrames) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.mainClock.advanceTimeBy(16)
            compose.waitForIdle()
            Thread.sleep(5)
            frames++
        }
        assertTrue(message, condition())
    }

    private fun pagerLabel(): String =
        compose.onNodeWithTag("status-pager-label").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text.replace('\u00A0', ' ').replace("\u2060", "") }

    private fun textMatcher(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace('\u00A0', ' ').replace("\u2060", "").contains(needle) }
        }

    private fun composeHasText(needle: String): Boolean =
        compose.onAllNodes(textMatcher(needle)).fetchSemanticsNodes().isNotEmpty()

    private fun waitText(text: String) {
        compose.waitUntil(10_000) { composeHasText(text) }
    }

    private fun existsTag(tag: String): Boolean =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun assertTag(tag: String) {
        assertTrue("找不到 ${tag}", existsTag(tag))
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
    }

    private fun waitGoneTag(tag: String) {
        compose.waitUntil(10_000) { !existsTag(tag) }
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        /** 只觸發一次：讓測試在投影讀到一半時插進別的事。 */
        @Volatile var onNextAsk: (() -> Unit)? = null
        /** 有值時背景投影停在這裡，主執行緒照常跑：固定「結果回來、畫面還沒重畫」的時序。 */
        @Volatile var holdBackground: java.util.concurrent.CountDownLatch? = null
        override fun isOnlineNow(): Boolean {
            if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
                holdBackground?.await(10, java.util.concurrent.TimeUnit.SECONDS)
            }
            onNextAsk?.let { hook -> onNextAsk = null; hook() }
            return state.value
        }
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
