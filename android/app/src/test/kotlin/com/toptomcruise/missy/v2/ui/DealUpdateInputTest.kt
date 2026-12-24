package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #224 第一部分：案子頁「更新狀況」輸入、送出、沒有建議、錯誤、重試與編號規則。
 * 走真的資料層（Vault／DealCoordinator／MissyRepository／T1Presenter），雲端只用 FakeCloudApi。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealUpdateInputTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-22T07:58:00Z").toEpochMilli()) // 12月22日（二）15:58
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0
    private var clipboardReads = 0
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
    private val note = "林經理剛來電，說本季先暫緩"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        deals = newDeals(api)
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val temp = TestDatabaseDirs.newDir("deal-update-input-")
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

    // ---------------------------------------------------------------- 票 #224：輸入與送出

    @Test
    fun 從案子頁按更新狀況_輸入送出先整理中_回來出現建議卡且案情待辦都沒變() {
        seedDeal()
        api.updateModel = { _, text ->
            if ("暫緩" in text) {
                listOf(
                    com.toptomcruise.missy.v2.dealUpdateItem {
                        addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                            this.text = "暫緩"
                            quote = text
                        }
                    },
                )
            } else {
                emptyList()
            }
        }
        val gate = CompletableDeferred<Unit>()
        api.updateCreateGate = gate
        showDealPage()
        waitTag("status-update-open")
        compose.onNodeWithTag("status-update-open").performScrollTo().assertIsDisplayed().performClick()
        waitTag("status-input")
        type(note)
        clickTag("status-submit")

        waitTag("status-processing")
        waitText("整理中…")
        assertEquals("整理中不可改案情", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
        assertTrue("閘門還沒放行前模型還沒跑", api.updateModelCalls.isEmpty())

        gate.complete(Unit)
        waitTag("deal-update-card:sugg_1")
        waitText("暫緩")
        waitText(note)
        waitText("你補充的")
        assertEquals("只算一次", 1, api.updateModelCalls.size)
        assertEquals("建議回來前不改案情", 3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals("建議回來前不收待辦", TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
    }

    @Test
    fun 斷網與逾時保留原文字可重試_同段文字用同一個編號且只算一次() {
        seedDeal()
        api.updateCreateFailures += ApiException.network(IOException("offline"))
        api.updateCreateFailures += ApiException.timeout(IOException("timeout"))
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")

        waitText("沒有網路，內容還在")
        waitText("重試")
        assertInputText(note)
        clickTag("status-submit")
        waitText("沒有網路，內容還在")
        assertInputText(note)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")

        assertEquals("三次送出都用同一段文字", 3, api.updateCreateCalls.size)
        assertEquals(setOf(api.updateCreateCalls.first().clientMutationId), api.updateCreateCalls.map { it.clientMutationId }.toSet())
        assertEquals("模型只算一次", 1, api.updateModelCalls.size)
    }

    @Test
    fun 沒有建議照實說_文字留著可改_改字再送一定換新編號() {
        seedDeal()
        var modelCall = 0
        api.updateModel = { _, text ->
            modelCall++
            if (modelCall == 1) {
                emptyList()
            } else {
                listOf(
                    com.toptomcruise.missy.v2.dealUpdateItem {
                        addFact = com.toptomcruise.missy.v2.dealUpdateAddFact {
                            this.text = "已改的內容"
                            quote = text
                        }
                    },
                )
            }
        }
        showDealPage()
        openCompose()
        type("今天聊了一下")
        clickTag("status-submit")

        waitText("看不出要更新什麼")
        assertInputText("今天聊了一下")
        waitText("送出")
        assertFalse("沒有建議時不出現建議卡", existsTag("deal-update-card:sugg_1"))
        assertEquals(3, vault.dealSnapshot(dealId)?.factsCount)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_fri")?.state)
        val firstId = api.updateCreateCalls.single().clientMutationId

        compose.onNodeWithTag("status-input").performTextReplacement("改過的文字，本季先暫緩")
        waitText("送出")
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_2")
        waitText("已改的內容")
        val secondId = api.updateCreateCalls.last().clientMutationId
        assertNotEquals("改字一定要換新編號", firstId, secondId)
    }

    @Test
    fun 連按送出同段文字只算一次_回應遺失同編號重送拿回同一份建議() {
        seedDeal()
        val gate = CompletableDeferred<Unit>()
        api.updateCreateGate = gate
        showDealPage()
        openCompose()
        type(note)
        compose.runOnIdle {
            presenter.submitStatusUpdate()
            presenter.submitStatusUpdate()
        }
        waitTag("status-processing")
        gate.complete(Unit)
        waitTag("deal-update-card:sugg_1")
        assertEquals("連按只送一次", 1, api.updateCreateCalls.size)
        assertEquals("模型只算一次", 1, api.updateModelCalls.size)

        // 第二段：雲端已建立建議但回應在途中掉了，使用者按重試拿回同一份。
        api.updateCreateGate = null
        api.dropNextUpdateCreateResponse = true
        compose.runOnIdle { presenter.openStatusUpdate(dealId) }
        waitTag("status-input")
        type("第二次：本季先暫緩，請先停匯入")
        val before = api.updateCreateCalls.size
        clickTag("status-submit")
        waitText("沒有網路，內容還在")
        assertInputText("第二次：本季先暫緩，請先停匯入")
        val lostId = api.updateCreateCalls.last().clientMutationId
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_2")
        assertEquals("重送同一個編號", listOf(lostId, lostId), api.updateCreateCalls.drop(before).map { it.clientMutationId })
        assertEquals("同一段文字模型只算一次", 1, api.updateModelCalls.count { it.text == "第二次：本季先暫緩，請先停匯入" })
        assertEquals("建議只有一份", 1, presenter.ui.value.dealUpdates.count { it.items.any { item -> item.title == "暫緩" } && it.quotes.any { q -> q.contains("第二次") } })
    }

    @Test
    fun 已過期保留文字_用新編號重送() {
        seedDeal()
        api.expireNextCreate = true
        showDealPage()
        openCompose()
        type(note)
        clickTag("status-submit")

        waitText("已過期，請重新送出")
        assertInputText(note)
        waitText("重試")
        val expiredId = api.updateCreateCalls.single().clientMutationId
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        val retriedId = api.updateCreateCalls.last().clientMutationId
        assertNotEquals("過期後要用新編號重送", expiredId, retriedId)
        assertEquals("只有成功那次算模型", 1, api.updateModelCalls.size)
    }

    @Test
    fun 離開輸入畫面有內容先確認_繼續編輯文字還在_放棄才清掉() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        clickBack()
        waitText("要放棄這段內容嗎？")
        waitText("內容還沒送出，離開後不會保留。")
        clickTag("status-keep")
        waitGoneText("要放棄這段內容嗎？")
        assertInputText(note)

        clickBack()
        waitText("要放棄這段內容嗎？")
        clickTag("status-discard")
        waitTag("status-update-open")
        assertFalse("放棄後離開輸入面板", existsTag("status-input"))
        assertTrue("放棄不送出", api.updateCreateCalls.isEmpty())
        assertFalse("放棄不建建議", existsTag("deal-update-card:sugg_1"))

        compose.onNodeWithTag("status-update-open").performScrollTo().performClick()
        waitTag("status-input")
        assertInputText("")
    }

    @Test
    fun 輸入內容後按系統返回先跳放棄確認_繼續編輯文字還在() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)

        compose.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()

        assertFalse("按系統返回不可直接結束畫面", compose.activity.isFinishing)
        waitText("要放棄這段內容嗎？")
        clickTag("status-keep")
        waitGoneText("要放棄這段內容嗎？")
        assertInputText(note)
    }

    @Test
    fun 按貼上才讀剪貼簿並帶入輸入框() {
        seedDeal()
        clipboard = "貼上的內容：本季先暫緩"
        showDealPage()
        openCompose()
        assertEquals("開啟與聚焦都不讀剪貼簿", 0, clipboardReads)
        clickTag("status-paste")
        assertEquals(1, clipboardReads)
        assertInputText(clipboard)
        clickTag("status-submit")
        waitTag("deal-update-card:sugg_1")
        waitText("暫緩")
    }

    @Test
    fun 字數超過四千被擋下不送出_文字留著() {
        seedDeal()
        showDealPage()
        openCompose()
        val longText = "長".repeat(4001)
        compose.onNodeWithTag("status-input").performTextReplacement(longText)
        clickTag("status-submit")
        waitText("內容最多 4000 字，請縮短再送")
        assertInputText(longText)
        assertTrue("不合法不送雲端", api.updateCreateCalls.isEmpty())
    }

    @Test
    fun 換帳號時面板與暫存清掉_不帶到新帳號() {
        seedDeal()
        showDealPage()
        openCompose()
        type(note)
        waitTag("status-input")

        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = FakeCloudApi()
        val dealsB = DealCoordinator(
            vault = vaultB,
            api = apiB,
            clock = clock,
            zone = { taipei },
            scheduleFlush = {},
            ids = ClientIds { "cm_deal_b_${++idCounter}" },
            onNotice = {},
        )
        val tempB = TestDatabaseDirs.newDir("deal-update-input-b-")
        cleanup += { tempB.deleteRecursively() }
        val repoB = buildRepository(vaultB, apiB, dealsB, MutableSharedFlow(extraBufferCapacity = 8), "ws_b", tempB)
        compose.runOnIdle { presenter.bind(repoB) }
        compose.waitForIdle()
        assertNull("換帳號後面版清掉", presenter.ui.value.statusCompose)
        assertNull(presenter.ui.value.statusProcessing)
        assertTrue(presenter.ui.value.dealUpdates.isEmpty())
        assertTrue(presenter.ui.value.dealPage == null)
        assertEquals("新帳號沒收到舊帳號請求", 0, apiB.updateCreateCalls.size)
    }

    // ---------------------------------------------------------------- 工具

    private fun newDeals(api: FakeCloudApi) = DealCoordinator(
        vault = vault,
        api = api,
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
        clipboardText = { clipboardReads++; clipboard },
    )

    private fun buildRepository(
        vault: Vault,
        api: FakeCloudApi,
        deals: DealCoordinator,
        notices: MutableSharedFlow<String>,
        workspaceId: String,
        temp: java.io.File,
    ): MissyRepository = MissyRepository(
        vault = vault,
        editor = DraftEditor(vault, api, clock, schedule = {}),
        processor = ProcessingCoordinator(
            vault = vault,
            api = api,
            uploader = SegmentUploader(api) { emptyList() },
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
        recovery = RecordingRecovery(temp, vault),
        scope = scope,
        zone = { taipei },
        deals = deals,
        dealNoticesFlow = notices,
        gmailApi = api,
        cloudApi = api,
    )

    private fun seedDeal() {
        api.updateNowMs = { clock.nowMs() }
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
        api.seedUpdateDeal(dealId, brandId, workspace, facts, todos)
    }

    private fun todo(todoId: String, text: String, dueDate: String): TodoCard = todoCard {
        workspaceId = this@DealUpdateInputTest.workspace
        this.todoId = todoId
        this.draftId = this@DealUpdateInputTest.draftId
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
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun clickBack() {
        compose.onNode(SemanticsMatcher("返回") {
            it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { d -> d == "返回" }
        }).performClick()
        compose.waitForIdle()
    }

    private fun assertInputText(text: String) {
        val node = compose.onNodeWithTag("status-input").fetchSemanticsNode()
        val actual = node.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()
        assertEquals(text, actual)
    }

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

    private fun waitGoneText(text: String) {
        compose.waitUntil(10_000) { !composeHasText(text) }
    }

    private fun existsTag(tag: String): Boolean =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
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
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
