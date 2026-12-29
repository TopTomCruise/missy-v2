package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatBrandCreate
import com.toptomcruise.missy.v2.ChatDealCreate
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #375 第 2 個 PR：跟 Missy 說一句就開好商機。走真的資料層（Vault／MissyRepository／T1Presenter），
 * 雲端只用案子替身 [DealFakeCloud]；模型「聽懂什麼」由每一條測試自己決定。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatDealJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val api = DealFakeCloud()
    private val dir = TestDatabaseDirs.newDir("chat-deal-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSession(), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault, WORKSPACE)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        repositoryScope.cancel()
        dir.deleteRecursively()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 建立與顯示

    @Test
    fun 說出品牌和商機_出現商機那一列和階段() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        show()
        openChat()

        say("山霧美業新增一個商機：週年慶")
        val dealId = createdDeal()

        assertSays("加好了。")
        assertEquals(1, api.dealCreateCalls.size)
        compose.onNodeWithTag("chat-deal:$dealId").assertExists()
        assertSays("潛在")
        assertEquals("週年慶", api.serverDeals.getValue(dealId).shortName)
    }

    @Test
    fun 一句建品牌和商機_品牌卡在前_商機開在那一家() {
        api.fallback.chatModel = { plan(create("山霧美業"), dealInNewBrand("週年慶", 0)) }
        show()
        openChat()

        say("新增山霧美業，開一個週年慶的商機")
        val dealId = createdDeal()

        val brandId = api.brands.values.single().brandId
        assertEquals(brandId, api.serverDeals.getValue(dealId).brandId)
        val brandTop = compose.onNodeWithTag("chat-brand:$brandId").fetchSemanticsNode().positionInRoot.y
        val dealTop = compose.onNodeWithTag("chat-deal:$dealId").fetchSemanticsNode().positionInRoot.y
        assertTrue("品牌列在商機列上面", brandTop < dealTop)
        compose.onAllNodes(SemanticsMatcher("寫加好了") { node -> node.text().startsWith("加好了") }).assertCountEquals(1)
    }

    @Test
    fun 點商機名稱改名_卡片和商機頁一起變_反過來也是() {
        val dealId = addedDeal()
        compose.onNodeWithTag("chat-deal-name:$dealId", useUnmergedTree = true).performScrollTo().performClick()
        settle { exists("deal-name-input") }
        renameTo("週年慶加碼")
        settle { count("週年慶加碼") > 0 && !exists("deal-name-input") }
        assertEquals("週年慶加碼", api.serverDeals.getValue(dealId).shortName)

        closeChat()
        // 商機頁只能從品牌頁進去。
        compose.runOnUiThread { presenter.value.openBrand(api.serverDeals.getValue(dealId).brandId) }
        settle { exists("deal-open-card:$dealId") }
        compose.onNodeWithTag("deal-open-card:$dealId").performScrollTo().performClick()
        settle { exists("deal-title") && !exists("deal-data-loading") }
        assertSays("週年慶加碼")
        compose.onNodeWithTag("deal-title").performClick()
        settle { exists("deal-name-input") }
        renameTo("週年慶檔期")
        settle { api.serverDeals.getValue(dealId).shortName == "週年慶檔期" && !exists("deal-name-input") }

        openChat()
        assertSays("週年慶檔期")
    }

    @Test
    fun 點商機那一列_進商機頁() {
        val dealId = addedDeal()

        compose.onNodeWithTag("chat-deal:$dealId").performScrollTo().performClick()

        settle { ui().screen == T1Screen.Deal && ui().dealPage?.dealId == dealId }
    }

    @Test
    fun 重開App_卡片還在() {
        val dealId = addedDeal()

        rebuildPresenter()
        openChat()

        compose.onNodeWithTag("chat-deal:$dealId").assertExists()
    }

    // ---------------------------------------------------------------- 沒做成、重送、同名

    @Test
    fun 商機沒建成_照實說_再試一次只建一個() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        api.offline = true
        show()
        openChat()
        say("山霧美業新增一個商機：週年慶")
        settle { count("「週年慶」還沒加：") > 0 }

        api.offline = false
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        createdDeal()

        assertEquals(1, api.serverDeals.size)
        assertNever("還沒加")
    }

    @Test
    fun 回應遺失_重開補拉後再試_不說已經有_只有一個() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        api.dropNextDealResponse = true
        show()
        openChat()
        say("山霧美業新增一個商機：週年慶")
        settle { count("「週年慶」還沒加：") > 0 }

        rebuildPresenter()
        runBlocking { repository.refreshBrandList() }
        settle { repository.brandList().isNotEmpty() && vault.allDeals().size == 1 }
        openChat()
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        createdDeal()

        assertNever("已經有「週年慶」")
        assertEquals(1, api.serverDeals.size)
        assertEquals(1, api.dealCreateCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 送出中被關掉_雲端已收下_重開再送只有一個() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        api.dealCreateGate = CompletableDeferred()
        show()
        openChat()
        say("山霧美業新增一個商機：週年慶")
        settle { api.dealCreateCalls.size == 1 }
        val first = api.dealCreateCalls.single()
        api.dealCreateGate = null

        rebuildPresenter()
        openChat()
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        createdDeal()

        assertNever("已經有「週年慶」")
        assertEquals(1, api.serverDeals.size)
        assertEquals(setOf(first.clientMutationId), api.dealCreateCalls.map { it.clientMutationId }.toSet())
    }

    @Test
    fun 已有同名商機_先列出那一案_按另外開一個才建() {
        val dealId = addedDeal()

        say("山霧美業再開一個週年慶")
        settle { count("要另外開一個嗎？") > 0 }
        assertEquals(1, api.serverDeals.size)
        compose.onAllNodes(hasTestTag("chat-deal:$dealId")).assertCountEquals(2)

        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { api.serverDeals.size == 2 }
        compose.waitForIdle()
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 加商機途中換帳號_不寫進新帳號() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        val gate = CompletableDeferred<Unit>()
        api.dealCreateGate = gate
        show()
        openChat()
        say("山霧美業新增一個商機：週年慶")
        settle { api.dealCreateCalls.size == 1 }

        val other = buildRepository(testVault(clock), "ws_other")
        compose.runOnUiThread { presenter.value.bind(other) }
        api.dealCreateGate = null
        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Any>(), other.chat.log.entries())
        assertNull(ui().notice)
    }

    // ---------------------------------------------------------------- 先建品牌再開商機

    @Test
    fun 品牌沒建成_商機標成沒做成_再試一次兩個都補上() {
        api.fallback.chatModel = { plan(create("山霧美業"), dealInNewBrand("週年慶", 0)) }
        api.brandCreateFailures += ApiException("upstream_unavailable", 503, "暫時連不上")
        show()
        openChat()
        say("新增山霧美業，開一個週年慶的商機")
        settle { count("「週年慶」還沒加：品牌還沒建好") > 0 }
        assertEquals(0, api.dealCreateCalls.size)

        compose.onNode(retryEndingWith(":1")).performScrollTo().performClick()
        createdDeal()

        assertEquals(1, api.brands.size)
        assertEquals(1, api.serverDeals.size)
    }

    @Test
    fun 品牌撞到同名_商機先等著_可開在原本那一家() {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(create("山霧美業"), dealInNewBrand("週年慶", 0)) }
        show()
        openChat()
        say("新增山霧美業，開一個週年慶的商機")
        settle { count("要開在原本那一家嗎？") > 0 }
        assertEquals(0, api.dealCreateCalls.size)

        val pick = SemanticsMatcher("可選的品牌卡") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == "chat-brand:$brand" &&
                node.config.getOrNull(SemanticsActions.OnClick)?.label != null
        }
        compose.onNode(pick).performScrollTo().performClick()
        val dealId = createdDeal()

        assertEquals(brand, api.serverDeals.getValue(dealId).brandId)
    }

    /** 品牌建好、商機那一步遇到 503；雲端沒有建。 */
    private fun newBrandButDealFailed(): String {
        api.fallback.chatModel = { plan(create("山霧美業"), dealInNewBrand("週年慶", 0)) }
        api.dealCreateGate = CompletableDeferred<Unit>().apply { completeExceptionally(ApiException("upstream_unavailable", 503, "暫時連不上")) }
        show()
        openChat()
        say("新增山霧美業，開一個週年慶的商機")
        settle { count("「週年慶」還沒加：") > 0 }
        api.dealCreateGate = null
        assertEquals(0, api.serverDeals.size)
        return api.brands.values.single().brandId
    }

    @Test
    fun 新品牌的商機沒建成_改用說的開好後_舊的再試一次要收掉() {
        val brandId = newBrandButDealFailed()
        api.fallback.chatModel = { plan(deal("週年慶", brandId)) }
        say("山霧美業新增一個商機：週年慶")
        createdDeal()

        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 新品牌的商機沒建成_改用說的開好後_再按舊的鈕不會變兩個() {
        val brandId = newBrandButDealFailed()
        api.fallback.chatModel = { plan(deal("週年慶", brandId)) }
        say("山霧美業新增一個商機：週年慶")
        createdDeal()

        if (compose.onAllNodes(hasTag("chat-retry:")).fetchSemanticsNodes().isNotEmpty()) {
            compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
            compose.waitForIdle()
            runCatching { compose.waitUntil(3_000) { api.serverDeals.size > 1 } }
        }
        assertEquals(1, api.serverDeals.size)
    }

    // ---------------------------------------------------------------- 復原

    @Test
    fun 復原收回這一案_品牌接著也能復原() {
        api.fallback.chatModel = { plan(create("山霧美業"), dealInNewBrand("週年慶", 0)) }
        show()
        openChat()
        say("新增山霧美業，開一個週年慶的商機")
        val dealId = createdDeal()

        compose.onNode(undoEndingWith(":1")).performScrollTo().performClick()
        settle { count("已復原") > 0 }

        assertEquals(listOf(dealId), api.dealUndoCalls)
        assertTrue(api.serverDeals.isEmpty())
        assertTrue(vault.allDeals().isEmpty())
        compose.onNode(undoEndingWith(":0")).assertExists()
    }

    @Test
    fun 改過名的商機按復原_不收回並寫明留下哪一案() {
        val dealId = addedDeal()
        compose.onNodeWithTag("chat-deal-name:$dealId", useUnmergedTree = true).performScrollTo().performClick()
        settle { exists("deal-name-input") }
        renameTo("週年慶加碼")
        settle { count("週年慶加碼") > 0 && !exists("deal-name-input") }

        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { count("你改過「週年慶加碼」了，留著沒收回。") > 0 }

        assertTrue(api.dealUndoCalls.isEmpty())
        assertEquals(1, api.serverDeals.size)
    }

    @Test
    fun 別處已經用過的商機按復原_不收回並寫明() {
        val dealId = addedDeal()
        api.serverDeals[dealId] = api.changedStage(api.serverDeals.getValue(dealId), com.toptomcruise.missy.v2.DealStage.DEAL_STAGE_PROPOSAL)

        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { count("「週年慶」已經用過了，留著沒收回。") > 0 }

        assertEquals(1, api.serverDeals.size)
        assertEquals(1, vault.allDeals().size)
    }

    @Test
    fun 寫過往來紀錄的商機按復原_不收回並寫明() {
        val dealId = addedDeal()
        closeChat()
        compose.runOnUiThread { presenter.value.openBrand(api.serverDeals.getValue(dealId).brandId) }
        settle { exists("deal-open-card:$dealId") }
        compose.onNodeWithTag("deal-open-card:$dealId").performScrollTo().performClick()
        settle { exists("deal-title") && !exists("deal-data-loading") }
        compose.runOnUiThread { presenter.value.openNote(null) }
        compose.waitForIdle()
        compose.runOnUiThread { presenter.value.submitNote("電話裡說下週三看報價", java.time.LocalDate.of(2025, 12, 17)) }
        settle { vault.deal(dealId)?.notesRevision?.let { it > 0 } == true }

        openChat()
        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { count("「週年慶」已經用過了，留著沒收回。") > 0 }

        assertTrue(api.dealUndoCalls.isEmpty())
        assertEquals(1, api.serverDeals.size)
    }

    @Test
    fun 斷網按復原_說沒有復原_連上再按才收回() {
        addedDeal()
        api.offline = true
        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { count("沒有復原，請連上網路後再按一次。") > 0 }
        assertEquals(1, vault.allDeals().size)

        api.offline = false
        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { count("已復原") > 0 }

        assertTrue(api.serverDeals.isEmpty())
        assertTrue(vault.allDeals().isEmpty())
    }

    // ---------------------------------------------------------------- 小工具

    private fun addedDeal(): String {
        val brand = knownBrand("山霧美業")
        api.fallback.chatModel = { plan(deal("週年慶", brand)) }
        show()
        openChat()
        say("山霧美業新增一個商機：週年慶")
        return createdDeal()
    }

    /** 等到雲端建好、卡片畫出來。 */
    private fun createdDeal(): String {
        settle { api.serverDeals.keys.singleOrNull()?.let { exists("chat-deal:$it") } == true }
        return api.serverDeals.keys.single()
    }

    private fun knownBrand(name: String): String = runBlocking {
        val brandId = api.createBrand("seed_$name", name).brandId
        repository.refreshBrandCatalog()
        brandId
    }

    private fun renameTo(name: String) {
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("deal-name-input"))).performTextReplacement(name)
        compose.waitForIdle()
        compose.onNodeWithTag("deal-name-submit").performClick()
        compose.waitForIdle()
    }

    private fun plan(vararg actions: ChatAction): ChatTurnResponse =
        ChatTurnResponse.newBuilder().addAllActions(actions.asList()).build()

    private fun create(name: String): ChatAction = ChatAction.newBuilder()
        .setAction("brand.create")
        .setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName(name))
        .build()

    private fun deal(name: String, brandId: String): ChatAction = ChatAction.newBuilder()
        .setAction("deal.create")
        .setDealCreate(ChatDealCreate.newBuilder().setShortName(name).setBrandId(brandId))
        .build()

    private fun dealInNewBrand(name: String, index: Int): ChatAction = ChatAction.newBuilder()
        .setAction("deal.create")
        .setDealCreate(ChatDealCreate.newBuilder().setShortName(name).setBrandActionIndex(index))
        .build()

    private fun show() {
        presenter = mutableStateOf(newPresenter())
        compose.setContent {
            MissyTheme { androidx.compose.runtime.key(presenter.value) { T1App(presenter.value) } }
        }
        compose.waitForIdle()
    }

    /** App 被關掉再開：同一份本機資料，換一個全新的畫面狀態。 */
    private fun rebuildPresenter() {
        val next = newPresenter()
        compose.runOnUiThread { presenter.value = next }
        compose.waitForIdle()
    }

    private fun ui() = presenter.value.ui.value

    private fun settle(predicate: () -> Boolean) {
        runCatching {
            compose.waitUntil(10_000) {
                compose.waitForIdle()
                predicate()
            }
        }
        compose.waitForIdle()
        assertTrue("沒等到：screen=${ui().screen} chat=${ui().missy?.chat} notice=${ui().notice?.message}", predicate())
    }

    private fun openChat() {
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }
    }

    private fun closeChat() {
        compose.onNodeWithTag("chat-close").performClick()
        settle { !exists("chat-panel") }
    }

    private fun say(text: String) {
        compose.onNodeWithTag("chat-input").performTextInput(text)
        compose.onNodeWithTag("chat-send").performClick()
        compose.waitForIdle()
    }

    private fun exists(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun hasTag(prefix: String) = SemanticsMatcher("testTag 開頭 $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
    }

    private fun retryEndingWith(suffix: String) = SemanticsMatcher("chat-retry 結尾 $suffix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.let { it.startsWith("chat-retry:") && it.endsWith(suffix) } == true
    }

    private fun undoEndingWith(suffix: String) = SemanticsMatcher("chat-undo 結尾 $suffix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.let { it.startsWith("chat-undo:") && it.endsWith(suffix) } == true
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.text(): String =
        config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }.replace("\u2060", "")

    /** 畫面上（含輸入框）看得到幾處這段字；排版用的不斷行字元不算。 */
    private fun count(text: String): Int = compose.onAllNodes(
        SemanticsMatcher("含 $text") { node ->
            val shown = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            shown.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    private fun assertSays(text: String) = assertTrue("畫面沒有：$text", count(text) > 0)

    private fun assertNever(text: String) = assertFalse("不該出現：$text", count(text) > 0)

    private fun buildRepository(target: Vault, workspaceId: String) = MissyRepository(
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
        connectivity = FakeNetwork(),
        workspaceId = workspaceId,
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

    private class FakeSession : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", WORKSPACE)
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
    }

    private companion object {
        /** 案子替身回的商機都寫這個帳號。 */
        const val WORKSPACE = "ws_test"
    }
}
