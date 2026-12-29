package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatBrandCreate
import com.toptomcruise.missy.v2.ChatBrandRename
import com.toptomcruise.missy.v2.ChatDealUpdateSubmit
import com.toptomcruise.missy.v2.ChatPoint
import com.toptomcruise.missy.v2.ChatRole
import com.toptomcruise.missy.v2.ChatSource
import com.toptomcruise.missy.v2.ChatSourceBasis
import com.toptomcruise.missy.v2.ChatSourceKind
import com.toptomcruise.missy.v2.ChatRecordingStart
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.recording.RecordingService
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import androidx.compose.ui.test.performScrollTo
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.ChatContactCreate
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #374：按 Missy 打開對話，說一句就做事。走真的資料層（Vault／MissyRepository／T1Presenter），
 * 雲端只用 FakeCloudApi；模型「聽懂什麼」由每一條測試自己決定。#342 兩個選項的行為也在這裡，改成用說的。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val clock = FixedClock(1_766_000_000_000L)
    private val network = FakeNetwork()
    private val api = FakeCloudApi()
    private val dir = TestDatabaseDirs.newDir("chat-journey-")
    private val repositoryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var storageBytes = Long.MAX_VALUE / 4
    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: MutableState<T1Presenter>

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock)
        auth = AuthRepository(api, FakeSession(WORKSPACE), { _, _ -> "id-token" }, "client-id")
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

    // ---------------------------------------------------------------- 對話與品牌卡

    @Test
    fun 空白時只有一句招呼與輸入框() {
        show()
        openChat()

        assertSays(MISSY_IDLE_LINE)
        compose.onNodeWithTag("chat-input").assertExists()
        compose.onNodeWithTag("chat-send").assertIsNotEnabled()
        compose.onAllNodes(hasTestTag("missy-record")).assertCountEquals(0)
    }

    @Test
    fun 說一句就建好品牌_卡片點下去進品牌頁() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()

        say("新增山霧美業")

        val brand = api.brands.values.single()
        assertEquals("山霧美業", brand.displayName)
        assertSays("加好了。")
        compose.onNodeWithTag("chat-brand:${brand.brandId}").performClick()
        settle { ui().screen == T1Screen.Brand && ui().brandPage?.brandId == brand.brandId }
        compose.onAllNodes(hasTestTag("chat-panel")).assertCountEquals(0)
    }

    @Test
    fun 離開再回來對話還在() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")

        rebuildPresenter()
        openChat()

        assertSays("新增山霧美業")
        assertSays("加好了。")
        compose.onNodeWithTag("chat-brand:${api.brands.keys.single()}").assertExists()
    }

    @Test
    fun 按復原品牌就消失_卡片寫已復原() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        val brandId = api.brands.keys.single()

        compose.onNode(hasTag("chat-undo:")).performClick()
        settle { count("已復原") > 0 }

        assertEquals(listOf(brandId), api.undoBrandCalls)
        assertTrue(repository.brandList().none { it.brandId == brandId })
        compose.onAllNodes(hasTestTag("chat-brand:$brandId")).assertCountEquals(0)
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)
    }

    @Test
    fun 用過的品牌不放復原() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        seedDeal("deal_used", api.brands.keys.single(), "山霧美業")

        rebuildPresenter()
        openChat()

        compose.onNodeWithTag("chat-brand:${api.brands.keys.single()}").assertExists()
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)
    }

    @Test
    fun 卡片指的品牌已不在就寫已刪除_不能按() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        val brandId = api.brands.keys.single()
        api.brands.clear()
        kotlinx.coroutines.runBlocking { repository.refreshBrandCatalog() }

        rebuildPresenter()
        openChat()

        settle { count("已刪除") > 0 }
        compose.onAllNodes(hasTestTag("chat-brand:$brandId")).assertCountEquals(0)
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)
    }

    @Test
    fun 已有同名品牌就不建_列出那家並問_回還是要才建() {
        api.seedBrand("brand_old", "山霧美業")
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()

        say("新增山霧美業")

        assertEquals(0, api.brandCreateCalls.size)
        assertSays("已經有「山霧美業」了。要另外建一個嗎？")
        compose.onNodeWithTag("chat-brand:brand_old").assertExists()
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)

        api.chatModel = { plan(create("山霧美業", duplicate = true)) }
        say("還是要")

        assertEquals(1, api.brandCreateCalls.size)
        assertEquals(2, api.brands.size)
        // 模型要看得到 Missy 問過什麼，「還是要」才接得上。
        assertTrue(api.chatCalls.last().messagesList.any { it.text.startsWith("已經有「山霧美業」了") })
    }

    @Test
    fun 對話開著時別處新增的同名品牌也算數() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        settle { repository.brandListRead.value.brandsReady }
        api.seedBrand("brand_elsewhere", "山霧美業")

        say("新增山霧美業")

        assertEquals(0, api.brandCreateCalls.size)
        assertSays("已經有「山霧美業」了。要另外建一個嗎？")
        compose.onNodeWithTag("chat-brand:brand_elsewhere").assertExists()
    }

    @Test
    fun 說得不清楚就只問一句_什麼都不建() {
        api.chatModel = { ChatTurnResponse.newBuilder().setReply("你要新增的品牌叫什麼？").build() }
        show()
        openChat()

        say("幫我新增")

        assertSays("你要新增的品牌叫什麼？")
        assertEquals(0, api.brandCreateCalls.size)
        assertNever("加好了。")
        compose.onAllNodes(hasTag("chat-brand:")).assertCountEquals(0)
    }

    @Test
    fun 送出去的內容沒有電話號碼_畫面上換回原文() {
        api.chatModel = { plan(create("王經理〔電話1〕"), reply = "收到〔電話1〕。") }
        show()
        openChat()

        say("新增王經理0912-345-678")
        say("他市話 02-2712-3456")

        val sent = api.chatCalls.flatMap { call -> call.messagesList.map { it.text } }
        assertTrue(sent.toString(), sent.none { it.contains("0912") || it.contains("2712") })
        assertSays("收到0912-345-678。")
        assertEquals("王經理0912-345-678", api.brandCreateCalls.first().displayName)
    }

    @Test
    fun 模型沒給動作就不會出現成功的話() {
        api.chatModel = { ChatTurnResponse.getDefaultInstance() }
        show()
        openChat()

        say("新增山霧美業")

        assertNever("加好了。")
        assertNever("已新增")
        assertEquals(0, api.brandCreateCalls.size)
    }

    // ---------------------------------------------------------------- 離線、失敗、額度、重送

    @Test
    fun 沒網路看得到舊對話_送出鍵不能按_打的字留著() {
        api.chatModel = { ChatTurnResponse.newBuilder().setReply("做不到寄信。").build() }
        show()
        openChat()
        say("幫我寄信")

        network.setOnline(false)
        settle { count("沒有網路，連上後再試") > 0 }
        compose.onNodeWithTag("chat-input").performTextInput("新增山霧美業")

        assertSays("幫我寄信")
        assertSays("做不到寄信。")
        compose.onNodeWithTag("chat-send").assertIsNotEnabled()
        assertSays("新增山霧美業")

        network.setOnline(true)
        settle { count("沒有網路，連上後再試") == 0 }
        compose.onNodeWithTag("chat-send").assertIsEnabled()
    }

    @Test
    fun 模型失敗那句話留著_再送一次用同一個編號() {
        api.chatFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()

        say("新增山霧美業")
        assertSays("沒送成功")
        assertNever("加好了。")

        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("加好了。") > 0 }

        assertEquals(2, api.chatCalls.size)
        assertEquals(api.chatCalls[0].requestId, api.chatCalls[1].requestId)
        assertEquals(1, api.brands.size)
        assertNever("沒送成功")
    }

    @Test
    fun 建品牌斷網_顯示沒建成與再試一次_不出現卡片() {
        api.createBrandFailure = ApiException.network(java.io.IOException("offline"))
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()

        say("新增山霧美業")

        assertSays("沒建成「山霧美業」")
        assertNever("加好了。")
        compose.onAllNodes(hasTag("chat-brand:")).assertCountEquals(0)

        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("加好了。") > 0 }

        assertEquals(api.brandCreateCalls[0].requestId, api.brandCreateCalls[1].requestId)
        assertEquals(1, api.brands.size)
        assertNever("沒建成")
    }

    @Test
    fun 回應掉在半路_再試一次不會多建() {
        api.dropNextCreateBrandResponse = true
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()

        say("新增山霧美業")
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("加好了。") > 0 }

        assertEquals(1, api.brands.size)
        compose.onAllNodes(hasTag("chat-brand:")).assertCountEquals(1)
    }

    @Test
    fun 建到一半App被關掉_重開再送一次不再問模型也不多建() {
        val gate = CompletableDeferred<Unit>()
        api.createBrandGate = gate
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        settle { api.brandCreateCalls.size == 1 }

        rebuildPresenter()
        api.createBrandGate = null
        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("加好了。") > 0 }

        assertEquals("照上次聽懂的做", 1, api.chatCalls.size)
        assertEquals(api.brandCreateCalls[0].requestId, api.brandCreateCalls[1].requestId)
        assertEquals(1, api.brands.size)
    }

    @Test
    fun 每日額度用完_顯示額度提示_打的字留著() {
        api.chatFailure = ApiException("quota_exceeded", 429, "今日額度已用完")
        show()
        openChat()

        say("新增山霧美業")

        assertSays("今日額度已用完")
        assertSays("新增山霧美業")
        compose.onNodeWithTag("chat-send").assertIsEnabled()
        assertNever("沒送成功")
    }

    @Test
    fun 連按兩次送出只送一次() {
        api.chatGate = CompletableDeferred()
        show()
        openChat()
        compose.onNodeWithTag("chat-input").performTextInput("新增山霧美業")

        compose.runOnUiThread {
            presenter.value.sendChat("新增山霧美業")
            presenter.value.sendChat("新增山霧美業")
        }
        compose.waitForIdle()

        assertEquals(1, api.chatCalls.size)
        compose.onNodeWithTag("chat-waiting").assertExists()
    }

    // ---------------------------------------------------------------- 等待中離開、換帳號

    @Test
    fun 等待中關掉對話_回來看得到結果() {
        val gate = CompletableDeferred<Unit>()
        api.chatGate = gate
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        closeChat()

        gate.complete(Unit)
        settle { api.brands.size == 1 }
        openChat()

        settle { count("加好了。") > 0 }
    }

    @Test
    fun 等待中離開_回來不替你開麥克風_按再送一次才開始() {
        grantMicrophone()
        val gate = CompletableDeferred<Unit>()
        api.chatGate = gate
        api.chatModel = { plan(record()) }
        show()
        openChat()
        say("開始錄音")
        closeChat()

        gate.complete(Unit)
        compose.waitForIdle()
        assertEquals(0, startedRecordings())
        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { ui().screen == T1Screen.Recording }

        assertEquals(1, startedRecordings())
        assertEquals(1, api.chatCalls.size)
    }

    @Test
    fun App在背景時回應到了_不開麥克風() {
        grantMicrophone()
        val gate = CompletableDeferred<Unit>()
        api.chatGate = gate
        api.chatModel = { plan(record()) }
        show()
        openChat()
        say("開始錄音")
        presenter.value.setForeground(false)

        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(0, startedRecordings())
        assertSays("沒送成功")
    }

    @Test
    fun 等待中換帳號_結果丟掉不寫進新帳號() {
        val gate = CompletableDeferred<Unit>()
        api.chatGate = gate
        api.chatModel = { plan(create("山霧美業"), reply = "舊帳號的回覆") }
        show()
        openChat()
        say("新增山霧美業")

        val otherVault = testVault(clock)
        val other = buildRepository(otherVault, "ws_other")
        compose.runOnUiThread { presenter.value.bind(other) }
        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Any>(), other.chat.log.entries())
        assertEquals(listOf("新增山霧美業"), repository.chat.log.entries().map { it.text })
        assertEquals(0, api.brandCreateCalls.size)
    }

    // ---------------------------------------------------------------- #342 原本兩個選項，改成用說的

    @Test
    fun 說開始錄音就開始_跟首頁那顆一樣() {
        grantMicrophone()
        api.chatModel = { plan(record()) }
        show()
        openChat()

        say("開始錄音")
        settle { ui().screen == T1Screen.Recording }

        assertEquals(1, startedRecordings())
        compose.onAllNodes(hasTestTag("chat-panel")).assertCountEquals(0)
    }

    @Test
    fun 一次說兩件事_先建品牌再開始錄音() {
        grantMicrophone()
        api.chatModel = { plan(create("山霧美業"), record()) }
        show()
        openChat()

        say("新增山霧美業，然後開始錄音")
        settle { ui().screen == T1Screen.Recording }

        assertEquals(1, api.brands.size)
        assertEquals(1, startedRecordings())
    }

    @Test
    fun 空間不夠時說開始錄音_照樣提醒() {
        grantMicrophone()
        storageBytes = 0
        api.chatModel = { plan(record()) }
        show()
        openChat()

        say("開始錄音")

        settle { count("手機空間不太夠") > 0 }
        assertEquals(0, startedRecordings())
    }

    @Test
    fun 錄音中說開始錄音是回到那一場() {
        grantMicrophone()
        startLiveRecording()
        api.chatModel = { plan(record()) }
        show()
        settle { ui().screen == T1Screen.Recording }
        compose.runOnUiThread { presenter.value.goBack() }
        settle { ui().screen == T1Screen.Home }
        openChat()

        say("開始錄音")
        settle { ui().screen == T1Screen.Recording }

        assertEquals("沒有開第二場", 0, startedRecordings())
    }

    @Test
    fun 上一場中斷時說開始錄音是接著錄那一場() {
        grantMicrophone()
        vault.saveSession(session("rec_interrupted", interruptedAt = null))
        api.chatModel = { plan(record()) }
        show()
        settle { ui().home.interrupted != null }
        openChat()

        say("開始錄音")
        settle { ui().screen == T1Screen.Recording }

        val app = shadowOf(context)
        val started = generateSequence { app.nextStartedService }
            .filter { it.action == RecordingService.ACTION_START }
            .map { it.getStringExtra(RecordingService.EXTRA_RECORDING_ID) }
            .toList()
        assertEquals(listOf("rec_interrupted"), started)
    }

    @Test
    fun 沒登入按Missy_說明要先登入() {
        show()
        compose.runOnUiThread { presenter.value.bind(null) }
        compose.waitForIdle()

        compose.runOnUiThread { presenter.value.openMissy() }
        compose.waitForIdle()

        assertNotNull(ui().notice)
        compose.onAllNodes(hasTestTag("chat-panel")).assertCountEquals(0)
    }

    @Test
    fun 在別頁說更新狀況_挑商機後打開輸入畫面_返回回原頁() {
        seedDeal(DEAL, BRAND, "返回測試品牌")
        api.chatModel = { plan(updateStatus()) }
        show()
        compose.runOnUiThread { presenter.value.openBrand(BRAND) }
        settle { ui().brandPage?.brandId == BRAND }
        openChat()

        say("更新狀況")
        settle { exists("deal-pick-row:$DEAL") }
        compose.onNodeWithTag("deal-pick-row:$DEAL").performClick()
        settle { ui().statusCompose?.dealId == DEAL && ui().dealPage != null }

        assertEquals(T1Screen.Deal, ui().screen)
        // 第一次返回收掉「更新狀況」，第二次回原本那一頁。
        pressSystemBack()
        assertEquals(T1Screen.Deal, ui().screen)
        pressSystemBack()
        settle { ui().screen == T1Screen.Brand }
    }

    @Test
    fun 在商機頁說更新狀況直接打開那一筆() {
        seedDeal(DEAL, BRAND, "返回測試品牌")
        api.chatModel = { plan(updateStatus()) }
        show()
        compose.runOnUiThread { presenter.value.openBrand(BRAND) }
        settle { ui().brandPage?.brandId == BRAND }
        compose.runOnUiThread { presenter.value.openDeal(DEAL) }
        settle { ui().dealPage?.dealId == DEAL }
        compose.runOnUiThread { presenter.value.openMissy() }
        settle { exists("chat-panel") }

        say("更新狀況")
        settle { ui().statusCompose?.dealId == DEAL }

        compose.onAllNodes(hasTestTag("brand-picker-dismiss")).assertCountEquals(0)
        compose.onAllNodes(hasTestTag("chat-panel")).assertCountEquals(0)
    }

    @Test
    fun 還沒有商機時說更新狀況_直說沒有() {
        api.chatModel = { plan(updateStatus()) }
        show()
        openChat()

        say("更新狀況")

        assertSays("還沒有商機可以更新。")
        assertEquals(T1Screen.Home, ui().screen)
    }

    // ---------------------------------------------------------------- 審查退修（PR #397）

    @Test
    fun 對話變長後_送出的話與等待與回覆都看得到() {
        show()
        openChat()
        repeat(12) { at ->
            api.chatModel = { ChatTurnResponse.newBuilder().setReply("回覆$at。").build() }
            say("前面第${at}句")
        }
        val gate = CompletableDeferred<Unit>()
        api.chatGate = gate
        api.chatModel = { ChatTurnResponse.newBuilder().setReply("最新的回覆。").build() }

        say("最新的一句")

        assertSays("最新的一句")
        compose.onNodeWithTag("chat-waiting").assertExists()
        gate.complete(Unit)
        compose.waitForIdle()
        assertSays("最新的回覆。")
    }

    @Test
    fun 在商機頁一次說更新狀況和開始錄音_錄音不能被吞掉() {
        grantMicrophone()
        seedDeal(DEAL, BRAND, "返回測試品牌")
        api.chatModel = { plan(updateStatus(), record()) }
        show()
        compose.runOnUiThread { presenter.value.openBrand(BRAND) }
        settle { ui().brandPage?.brandId == BRAND }
        compose.runOnUiThread { presenter.value.openDeal(DEAL) }
        settle { ui().dealPage?.dealId == DEAL }
        openChat()

        say("更新狀況，然後開始錄音")

        assertEquals("說了開始錄音就要開始", 1, startedRecordings())
    }

    @Test
    fun 在別頁一次說更新狀況和開始錄音_更新狀況不能無聲消失() {
        grantMicrophone()
        seedDeal(DEAL, BRAND, "返回測試品牌")
        api.chatModel = { plan(updateStatus(), record()) }
        show()
        openChat()

        say("更新狀況，然後開始錄音")

        assertEquals(1, startedRecordings())
        val told = repository.chat.log.entries().any { it.kind != com.toptomcruise.missy.v2.data.chat.ChatKind.USER && it.text.contains("更新狀況") }
        assertTrue("選商機的面板還在，或對話裡交代一句", exists("deal-pick-row:$DEAL") || told)
    }

    @Test
    fun 等待回覆時_復原不是按了沒反應() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        api.chatGate = CompletableDeferred()
        say("我有哪些品牌")

        val undo = compose.onNode(hasTag("chat-undo:"))
        val enabled = !undo.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        undo.performClick()
        compose.waitForIdle()

        assertTrue("按得下去就要有動作", !enabled || api.undoBrandCalls.size == 1)
    }

    @Test
    fun 雲端已建好但App被關掉_重開再送一次是同一家不是同名() {
        api.createBrandGate = CompletableDeferred()
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        settle { api.brandCreateCalls.size == 1 }
        rebuildPresenter()
        api.createBrandGate = null
        // 請求其實到了雲端，只是手機沒等到回應。
        kotlinx.coroutines.runBlocking { api.createBrand(api.brandCreateCalls[0].requestId, "山霧美業") }

        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("加好了。") > 0 }

        assertEquals(1, api.brands.size)
        assertNever("已經有「山霧美業」了")
    }

    /** 兩件都會離開對話時只做錄音（錯過補不回來），另一件請他錄完再說；每一頁都一樣。 */
    @Test
    fun 一次說更新狀況和開始錄音_每一頁都只開始錄音並留一句() {
        grantMicrophone()
        seedDeal(DEAL, BRAND, "返回測試品牌")
        show()
        val both = "更新狀況，然後開始錄音"
        val later = "先開始錄音了。更新狀況等錄完再跟我說。"

        fun check(page: String, said: String, vararg actions: ChatAction, expected: List<String>, open: () -> Unit = {}) {
            // 每一頁用全新的畫面狀態：測試裡沒有真的錄音服務回報，上一次的「正在開始」不會自己消掉。
            rebuildPresenter()
            open()
            repository.chat.log.entries().forEach { repository.chat.log.remove(it.id) }
            api.chatModel = { plan(*actions) }
            openChat()
            say(said)

            assertEquals("$page：錄音要開始", 1, startedRecordings())
            assertEquals("$page：原本那句和交代都留著", expected, repository.chat.log.entries().map { it.text })
            assertFalse("$page：不開選商機的面板", exists("deal-pick-row:$DEAL"))
            assertEquals("$page：不打開更新狀況", null, ui().statusCompose)
        }

        val brandPage = {
            compose.runOnUiThread { presenter.value.openBrand(BRAND) }
            settle { ui().brandPage?.brandId == BRAND }
        }
        val dealPage = {
            brandPage()
            compose.runOnUiThread { presenter.value.openDeal(DEAL) }
            settle { ui().dealPage?.dealId == DEAL }
        }

        check("首頁", both, updateStatus(), record(), expected = listOf(both, later))
        check("品牌頁", both, updateStatus(), record(), expected = listOf(both, later), open = brandPage)
        check("商機頁", both, updateStatus(), record(), expected = listOf(both, later), open = dealPage)
        check("只說錄音", "開始錄音", record(), expected = listOf("開始錄音"))
    }

    @Test
    fun 等待回覆時_再送一次與再試一次都不能按() {
        api.createBrandFailure = ApiException.network(java.io.IOException("offline"))
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        api.chatFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        say("新增晴禾選品")
        api.chatGate = CompletableDeferred()

        say("我有哪些品牌")

        val retries = compose.onAllNodes(hasTag("chat-retry:"))
        retries.assertCountEquals(2)
        retries[0].assertIsNotEnabled()
        retries[1].assertIsNotEnabled()
    }

    @Test
    fun 復原還沒做完時_送出鍵不能按_打的字留著() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        api.undoBrandGate = CompletableDeferred()
        compose.onNode(hasTag("chat-undo:")).performClick()

        compose.onNodeWithTag("chat-input").performTextInput("新增晴禾選品")

        compose.onNodeWithTag("chat-send").assertIsNotEnabled()
        assertSays("新增晴禾選品")
    }

    @Test
    fun 從首頁說更新狀況_挑商機後返回回首頁() {
        seedDeal(DEAL, BRAND, "返回測試品牌")
        api.chatModel = { plan(updateStatus()) }
        show()
        openChat()

        say("更新狀況")
        settle { exists("deal-pick-row:$DEAL") }
        compose.onNodeWithTag("deal-pick-row:$DEAL").performClick()
        settle { ui().statusCompose?.dealId == DEAL && ui().dealPage != null }

        pressSystemBack()
        pressSystemBack()
        settle { ui().screen == T1Screen.Home }
    }

    @Test
    fun 指著某個商機說有新進度_直接開那一個_不用再挑() {
        seedDeal(DEAL, BRAND, "返回測試品牌")
        seedDeal("deal_other", "brand_other", "另一個品牌")
        api.chatModel = { plan(updateStatus("deal_other")) }
        show()
        openChat()

        say("剛剛那家有新進度")

        settle { ui().statusCompose?.dealId == "deal_other" && ui().dealPage != null }
    }

    @Test
    fun 在品牌頁挑別的品牌的商機_返回回原本那個品牌() {
        seedDeal(DEAL, BRAND, "返回測試品牌")
        seedDeal("deal_other", "brand_other", "另一個品牌")
        api.chatModel = { plan(updateStatus()) }
        show()
        compose.runOnUiThread { presenter.value.openBrand(BRAND) }
        settle { ui().brandPage?.brandId == BRAND }
        openChat()

        say("更新狀況")
        settle { exists("deal-pick-row:deal_other") }
        compose.onNodeWithTag("deal-pick-row:deal_other").performClick()
        settle { ui().statusCompose?.dealId == "deal_other" && ui().dealPage != null }

        pressSystemBack()
        pressSystemBack()
        settle { ui().screen == T1Screen.Brand && ui().brandPage?.brandId == BRAND }
    }

    // ---------------------------------------------------------------- 截圖（不比對像素，給人看）

    // ---------------------------------------------------------------- 改名（票 #380）

    @Test
    fun 說改名就改_卡片與品牌頁都是新名稱_附復原() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        show()
        openChat()

        say("把山霧美業改名成山霧髮藝")

        assertEquals("山霧髮藝", api.brands.getValue("brand_a").displayName)
        assertEquals("山霧髮藝", cardName("brand_a"))
        assertSays("改好了。")
        compose.onNode(hasTag("chat-undo:")).assertIsEnabled()
        compose.onNodeWithTag("chat-brand:brand_a").performClick()
        settle { ui().brandPage?.brandId == "brand_a" }
        assertEquals("山霧髮藝", ui().brandPage?.brandDisplayName)
    }

    @Test
    fun 復原用同一個改名動作改回原名_用另一個固定編號() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        show()
        openChat()
        say("把山霧美業改名成山霧髮藝")

        compose.onNode(hasTag("chat-undo:")).performClick()
        settle { count("已復原") > 0 }

        assertEquals("山霧美業", api.brands.getValue("brand_a").displayName)
        assertEquals("山霧美業", cardName("brand_a"))
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)
        assertEquals(2, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 之後又被改過就不放復原_改回同一個名字也一樣() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        show()
        openChat()
        say("把山霧美業改名成山霧髮藝")

        api.renameBrandOnServer("brand_a", "山霧國際")
        api.renameBrandOnServer("brand_a", "山霧髮藝")
        kotlinx.coroutines.runBlocking { repository.refreshBrandCatalog() }
        closeChat()
        openChat()

        assertEquals("山霧髮藝", cardName("brand_a"))
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)
    }

    @Test
    fun 剛新增又改名的品牌不能再復原新增() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        val id = api.brands.values.single().brandId
        api.chatModel = { plan(rename("山霧髮藝", id)) }

        say("改名成山霧髮藝")

        // 剩下的那一顆是改名的復原。
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(1)
        compose.onNode(hasTag("chat-undo:")).performClick()
        settle { count("已復原") > 0 }
        assertEquals("山霧美業", api.brands.getValue(id).displayName)
        assertTrue(api.undoBrandCalls.isEmpty())
    }

    @Test
    fun 卡片上點名稱開同一個改名面板_改完卡片跟著變() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        val id = api.brands.values.single().brandId

        compose.onNodeWithTag("chat-brand-name:$id", useUnmergedTree = true)
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        settle { exists("brand-name-input") }
        brandNameInput().performTextReplacement("山霧髮藝")
        compose.onNodeWithTag("brand-name-submit").performClick()
        settle { !exists("brand-name-input") }

        compose.onNodeWithTag("chat-panel").assertExists()
        assertEquals("山霧髮藝", cardName(id))
    }

    @Test
    fun 卡片改名撞到同名_面板照品牌頁先列出那一家() {
        knownBrand("brand_b", "晴禾選品")
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        val id = api.brands.values.single { it.displayName == "山霧美業" }.brandId

        compose.onNodeWithTag("chat-brand-name:$id", useUnmergedTree = true).performClick()
        settle { exists("brand-name-input") }
        brandNameInput().performTextReplacement("晴禾選品")

        compose.onNodeWithTag("brand-name-same:brand_b").assertExists()
        assertSays("還是用這個名稱")
        assertTrue(api.brandRenameCalls.isEmpty())
    }

    @Test
    fun 在品牌頁改名_對話裡的卡片跟著變() {
        api.chatModel = { plan(create("山霧美業")) }
        show()
        openChat()
        say("新增山霧美業")
        val id = api.brands.values.single().brandId
        compose.onNodeWithTag("chat-brand:$id").performClick()
        settle { ui().brandPage?.brandId == id }

        compose.runOnUiThread { presenter.value.openRenameBrand() }
        settle { exists("brand-name-input") }
        brandNameInput().performTextReplacement("山霧髮藝")
        compose.onNodeWithTag("brand-name-submit").performClick()
        settle { !exists("brand-name-input") && ui().brandPage?.brandDisplayName == "山霧髮藝" }
        openChat()

        assertEquals("山霧髮藝", cardName(id))
    }

    @Test
    fun 對到兩家_列出兩張卡_點了才改() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "山霧美學")
        api.chatModel = { plan(rename("霧光髮藝", "brand_a", "brand_b")) }
        show()
        openChat()

        say("把山霧改名成霧光髮藝")

        assertSays("要改哪一個？")
        assertEquals("山霧美業", cardName("brand_a"))
        assertEquals("山霧美學", cardName("brand_b"))
        assertTrue(api.brandRenameCalls.isEmpty())
        // 卡片本身就是選項，不再多一顆重複的按鈕。
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
        compose.onNodeWithTag("chat-brand:brand_b").performClick()
        settle { count("改好了。") > 0 }

        assertEquals("山霧美業", api.brands.getValue("brand_a").displayName)
        assertEquals("霧光髮藝", api.brands.getValue("brand_b").displayName)
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 改成和別家同名_先列出那一家_按了才改() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "晴禾選品")
        api.chatModel = { plan(rename("晴禾選品", "brand_a")) }
        show()
        openChat()

        say("把山霧美業改名成晴禾選品")

        assertSays("已經有「晴禾選品」了。還是要用這個名稱嗎？")
        assertEquals("晴禾選品", cardName("brand_b"))
        assertTrue(api.brandRenameCalls.isEmpty())

        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("改好了。") > 0 }

        assertEquals("晴禾選品", api.brands.getValue("brand_a").displayName)
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 兩家裡挑了一家_新名稱撞到第三家_一樣先問() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "山霧美學")
        knownBrand("brand_c", "晴禾選品")
        api.chatModel = { plan(rename("晴禾選品", "brand_a", "brand_b")) }
        show()
        openChat()
        say("把山霧改名成晴禾選品")

        compose.onNodeWithTag("chat-brand:brand_a").performClick()
        settle { count("還是要用這個名稱嗎") > 0 }

        assertTrue(api.brandRenameCalls.isEmpty())
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(1)
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("改好了。") > 0 }
        assertEquals("晴禾選品", api.brands.getValue("brand_a").displayName)
        assertEquals("山霧美學", api.brands.getValue("brand_b").displayName)
    }

    @Test
    fun 同名時用打字回還是要_也改_先前那顆鈕收掉() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "晴禾選品")
        api.chatModel = { plan(rename("晴禾選品", "brand_a")) }
        show()
        openChat()
        say("把山霧美業改名成晴禾選品")
        api.chatModel = { plan(rename("晴禾選品", "brand_a", allowDuplicate = true)) }

        say("還是要")

        assertEquals("晴禾選品", api.brands.getValue("brand_a").displayName)
        assertEquals(1, api.brandRenameCalls.size)
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 結果晚到不蓋掉打到一半的字() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        val gate = CompletableDeferred<Unit>()
        api.chatGate = gate
        show()
        openChat()
        say("把山霧美業改名成山霧髮藝")
        compose.onNodeWithTag("chat-input").performTextInput("下一句打到一半")

        gate.complete(Unit)
        settle { count("改好了。") > 0 }

        assertSays("下一句打到一半")
    }

    @Test
    fun 別處已改過_顯示最新名稱_讓使用者決定_不自動重送() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        show()
        openChat()
        // 手機啟動同步完之後，別處才改名。
        api.renameBrandOnServer("brand_a", "山霧國際")

        say("把山霧美業改名成山霧髮藝")

        assertSays("這個品牌剛在別處改成「山霧國際」。")
        assertEquals("山霧國際", cardName("brand_a"))
        assertEquals(1, api.brandRenameCalls.size)
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(0)

        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("改好了。") > 0 }

        assertEquals("山霧髮藝", api.brands.getValue("brand_a").displayName)
        assertEquals(2, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
    }

    @Test
    fun 回應遺失再試一次是同一個編號_不會改兩次() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        api.dropNextRenameBrandResponse = true
        show()
        openChat()
        say("把山霧美業改名成山霧髮藝")
        assertSays("沒改成「山霧髮藝」")
        rebuildPresenter()
        openChat()

        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { count("改好了。") > 0 }

        assertEquals(1, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(2L, api.brands.getValue("brand_a").revision)
    }

    @Test
    fun 改到一半App被關掉_重開再試是同一個編號() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        api.renameBrandGate = CompletableDeferred()
        show()
        openChat()
        say("把山霧美業改名成山霧髮藝")
        settle { api.brandRenameCalls.size == 1 }
        rebuildPresenter()
        api.renameBrandGate = null
        openChat()

        // 使用者那句也能「再送一次」；這裡按卡片下面那顆。
        compose.onNode(retryEndingWith(":0")).performClick()
        settle { count("改好了。") > 0 }

        assertEquals(1, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
        assertEquals("山霧髮藝", api.brands.getValue("brand_a").displayName)
    }

    @Test
    fun 有商機的品牌_對話卡片和清單那一列一樣帶階段點() {
        knownBrand("brand_a", "山霧美業")
        seedDeal(DEAL, "brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        show()
        openChat()

        say("把山霧美業改名成山霧髮藝")

        compose.onNodeWithTag("brand-stage-dots:brand_a", useUnmergedTree = true).assertExists()
    }

    @Test
    fun 對到兩家_用打字回答哪一家_另一張的鈕也收掉() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "山霧美學")
        api.chatModel = { plan(rename("霧光髮藝", "brand_a", "brand_b")) }
        show()
        openChat()
        say("把山霧改名成霧光髮藝")
        api.chatModel = { plan(rename("霧光髮藝", "brand_a")) }

        say("山霧美業")

        assertEquals("霧光髮藝", api.brands.getValue("brand_a").displayName)
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 改名途中換帳號_結果不寫進新帳號_換回來再試仍是同一個編號() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
        val gate = CompletableDeferred<Unit>()
        api.renameBrandGate = gate
        show()
        openChat()
        say("把山霧美業改名成山霧髮藝")
        settle { api.brandRenameCalls.size == 1 }

        val other = buildRepository(testVault(clock), "ws_other")
        compose.runOnUiThread { presenter.value.bind(other) }
        api.renameBrandGate = null
        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Any>(), other.chat.log.entries())
        assertNull("換帳號不跳提示", ui().notice)

        compose.runOnUiThread { presenter.value.bind(repository) }
        openChat()
        compose.onNode(retryEndingWith(":0")).performClick()
        settle { count("改好了。") > 0 }

        assertEquals(1, api.brandRenameCalls.map { it.clientMutationId }.distinct().size)
        assertEquals("山霧髮藝", api.brands.getValue("brand_a").displayName)
    }

    @Test
    fun 一句話改兩家_各一張卡_各自成功或失敗() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "晴禾選品")
        api.chatModel = { plan(rename("山霧髮藝", "brand_a"), rename("晴禾生活", "brand_b")) }
        api.renameBrandFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        show()
        openChat()

        say("山霧美業改成山霧髮藝，晴禾選品改成晴禾生活")

        assertEquals("山霧美業", cardName("brand_a"))
        assertEquals("晴禾生活", cardName("brand_b"))
        assertSays("沒改成「山霧髮藝」")
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(1)
        compose.onAllNodes(hasTag("chat-undo:")).assertCountEquals(1)
    }

    // ---------------------------------------------------------------- 錄音沒開始（票 #380 順手補）

    @Test
    fun 沒開麥克風權限時不寫先開始錄音了() = notStarted {}

    @Test
    fun 空間不足時不寫先開始錄音了() = notStarted {
        grantMicrophone()
        storageBytes = 1024 * 1024
    }

    private fun notStarted(arrange: () -> Unit) {
        arrange()
        api.chatModel = { plan(updateStatus(), record()) }
        show()
        openChat()

        say("更新狀況，順便開始錄音")
        settle { repository.chat.log.entries().none { it.state == ChatState.SENDING } }

        val said = repository.chat.log.entries().map { it.text }
        assertTrue("不該說已經開始：$said", said.none { it.contains("先開始錄音了") })
        assertTrue("更新狀況那件事要留話：$said", "錄音還沒開始。更新狀況晚點再跟我說。" in said)
        assertEquals(0, startedRecordings())
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
    fun 截圖_每個狀態_360寬_100字級() = screenshots(1f)

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
    fun 截圖_每個狀態_360寬_130字級() = screenshots(1.3f)

    /** 對話面板是另一個視窗，字級要設在系統上；改字級會重建 Activity，所以先設再畫。 */
    private fun screenshots(scale: Float) {
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val out = java.io.File("build/reports/chat-374").apply { mkdirs() }
        show()
        val suffix = (scale * 100).toInt()
        shot(out, "empty-$suffix") {}
        shot(out, "turn-$suffix") {
            api.chatModel = { plan(create("山霧美業")) }
            say("新增山霧美業")
        }
        val gate = CompletableDeferred<Unit>()
        shot(out, "waiting-$suffix") {
            api.chatGate = gate
            say("新增山霧美業")
        }
        gate.complete(Unit)
        compose.waitForIdle()
        shot(out, "failed-$suffix") {
            api.chatFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
            say("新增山霧美業")
        }
        shot(out, "offline-$suffix") {
            api.chatModel = { plan(create("山霧美業")) }
            say("新增山霧美業")
            network.setOnline(false)
            settle { count("沒有網路，連上後再試") > 0 }
            compose.onNodeWithTag("chat-input").performTextInput("新增晴禾選品")
        }
        shot(out, "same-name-$suffix") {
            api.seedBrand("brand_old", "山霧美業")
            api.chatModel = { plan(create("山霧美業")) }
            say("新增山霧美業")
        }
        shot(out, "undone-$suffix") {
            api.chatModel = { plan(create("山霧美業")) }
            say("新增山霧美業")
            compose.onNode(hasTag("chat-undo:")).performClick()
            settle { count("已復原") > 0 }
        }
        shot(out, "renamed-$suffix") {
            knownBrand("brand_a", "山霧美業")
            api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
            say("把山霧美業改名成山霧髮藝")
        }
        shot(out, "candidates-$suffix") {
            knownBrand("brand_a", "山霧美業")
            knownBrand("brand_b", "山霧美學")
            api.chatModel = { plan(rename("霧光髮藝", "brand_a", "brand_b")) }
            say("把山霧改名成霧光髮藝")
        }
        shot(out, "rename-same-$suffix") {
            knownBrand("brand_a", "山霧美業")
            knownBrand("brand_b", "晴禾選品")
            api.chatModel = { plan(rename("晴禾選品", "brand_a")) }
            say("把山霧美業改名成晴禾選品")
        }
        shot(out, "conflict-$suffix") {
            knownBrand("brand_a", "山霧美業")
            api.renameBrandOnServer("brand_a", "山霧國際")
            api.chatModel = { plan(rename("山霧髮藝", "brand_a")) }
            say("把山霧美業改名成山霧髮藝")
        }
        assertEquals(scale, compose.activity.resources.configuration.fontScale)
    }

    /** 每張從乾淨的對話開始。 */
    private fun shot(out: java.io.File, name: String, act: () -> Unit) {
        compose.runOnUiThread { presenter.value.closeMissy() }
        network.setOnline(true)
        api.chatGate = null
        api.chatModel = { ChatTurnResponse.getDefaultInstance() }
        api.brands.clear()
        repository.chat.log.entries().forEach { repository.chat.log.remove(it.id) }
        kotlinx.coroutines.runBlocking { repository.refreshBrandCatalog() }
        compose.runOnUiThread { presenter.value.setChatDraft("") }
        compose.waitForIdle()
        openChat()
        act()
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = android.graphics.Canvas(bitmap)
            view.draw(canvas)
            dialog.draw(canvas)
        }
        java.io.File(out, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    // ---------------------------------------------------------------- 票 #421：來龍去脈與出處

    @Test
    fun 重點附出處_點往來紀錄打開那一則() {
        noteDeal("note_quote" to "吳店長說報價要壓到 390 元")
        api.chatModel = { history("「山霧美業」的紀錄整理如下。", point("對方希望壓到 390 元", noteSource("note_quote"))) }
        show()
        openChat()

        say("上次跟山霧談到哪")

        assertSays("對方希望壓到 390 元")
        assertNever("12月10日（三） 往來紀錄")
        assertTrue(api.chatCalls.single().acceptsPoints)
        expandSources()
        assertSays("12月10日（三） 往來紀錄")
        source(0, 0).performClick()
        settle { exists("note-input") }
        compose.onAllNodes(hasTestTag("chat-panel")).assertCountEquals(0)
        assertEquals(DEAL, ui().dealPage?.dealId)
        assertSays("吳店長說報價要壓到 390 元")
    }

    @Test
    fun 出處那一筆後來被刪_點了寫已刪除_留在對話() {
        noteDeal("note_quote" to "吳店長說報價要壓到 390 元")
        api.chatModel = { history("整理如下。", point("對方希望壓到 390 元", noteSource("note_quote"))) }
        show()
        openChat()
        say("上次跟山霧談到哪")
        noteDeal()
        expandSources()

        source(0, 0).performClick()
        settle { count("已刪除") > 0 }

        compose.onNodeWithTag("chat-panel").assertExists()
        source(0, 0).assertIsNotEnabled()
    }

    @Test
    fun 出處那一場雲端說沒有了_點了寫已刪除() {
        meeting("draft_gone", "rec_gone")
        api.chatModel = { history("整理如下。", point("預算由總部核准", meetingSource("draft_gone", "rec_gone"))) }
        show()
        openChat()
        say("山霧誰能決定")
        api.getDraftFailureStatus = 404
        expandSources()

        source(0, 0).performClick()
        settle { count("已刪除") > 0 }

        assertTrue(ui().screen != T1Screen.Draft)
    }

    @Test
    fun 會議出處打開那一場_沒網路時開手機上那一份() {
        meeting("draft_price", "rec_price")
        api.chatModel = { history("整理如下。", point("預算由總部核准", meetingSource("draft_price", "rec_price"))) }
        show()
        openChat()
        say("山霧誰能決定")
        network.setOnline(false)
        expandSources()

        source(0, 0).performClick()
        settle { ui().screen == T1Screen.Draft }

        assertEquals("draft_price", ui().draft?.draftId)
        compose.onAllNodes(hasTestTag("chat-panel")).assertCountEquals(0)
    }

    @Test
    fun 沒網路手機上又沒有那一場_寫現在讀不到_可以再按() {
        knownBrand(BRAND, "山霧美業")
        api.chatModel = { history("整理如下。", point("預算由總部核准", meetingSource("draft_far", "rec_far"))) }
        show()
        openChat()
        say("山霧誰能決定")
        network.setOnline(false)
        expandSources()

        source(0, 0).performClick()
        settle { count("現在讀不到") > 0 }

        assertNever("已刪除")
        source(0, 0).assertIsEnabled()
    }

    @Test
    fun 出處還在讀取就把對話收掉_讀完不替他換畫面() {
        meeting("draft_price", "rec_price")
        api.chatModel = { history("整理如下。", point("預算由總部核准", meetingSource("draft_price", "rec_price"))) }
        show()
        openChat()
        say("山霧誰能決定")
        val gate = CompletableDeferred<Unit>()
        api.getDraftGate = gate
        expandSources()
        source(0, 0).performClick()
        settle { count("正在讀取") > 0 }

        closeChat()
        gate.complete(Unit)
        compose.waitForIdle()

        assertTrue(ui().screen != T1Screen.Draft)
    }

    @Test
    fun 接著問_上一輪的重點跟著送_重開對話出處還在() {
        noteDeal("note_quote" to "吳店長說報價要壓到 390 元")
        api.chatModel = { history("「山霧美業」的紀錄整理如下。", point("對方希望壓到 390 元", noteSource("note_quote"))) }
        show()
        openChat()
        say("上次跟山霧談到哪")
        rebuildPresenter()
        openChat()

        assertNever("12月10日（三） 往來紀錄")
        expandSources()
        assertSays("12月10日（三） 往來紀錄")
        say("那報價呢")

        val before = api.chatCalls.last().messagesList.first { it.role == ChatRole.CHAT_ROLE_MISSY }.text
        assertTrue(before, "「山霧美業」的紀錄整理如下。" in before && "對方希望壓到 390 元" in before)
    }

    @Test
    fun 手機上標成私人的那一場_整句不顯示_也不再送出去() {
        meeting("draft_private", "rec_private")
        meeting("draft_open", "rec_open")
        api.chatModel = {
            history(
                "整理如下。",
                point("私下聊的價格是 350 元", meetingSource("draft_private", "rec_private")),
                point("預算由總部核准", meetingSource("draft_open", "rec_open")),
            )
        }
        show()
        openChat()
        say("上次跟山霧談到哪")
        vault.callSkips.skip("rec_private", clock.nowMs())
        rebuildPresenter()
        openChat()

        assertNever("350 元")
        assertSays("預算由總部核准")
        say("那報價呢")

        assertFalse(api.chatCalls.last().messagesList.any { "350 元" in it.text })
    }

    @Test
    fun 出處寫得出是估的還是你確認過的() {
        noteDeal()
        api.chatModel = {
            history(
                "整理如下。",
                point(
                    "我估 1 月 15 日成交",
                    noteSource("deal", ChatSourceKind.CHAT_SOURCE_KIND_DEAL, ChatSourceBasis.CHAT_SOURCE_BASIS_MISSY_ESTIMATE),
                ),
            )
        }
        show()
        openChat()

        say("山霧什麼時候成交")
        expandSources()

        assertSays("商機（Missy 估）")
    }

    @Test
    fun 出處預設收成一顆_點開才展開_同一筆只列一次() {
        meeting("draft_price", "rec_price", "e_buyer" to "E")
        noteDeal("note_quote" to "吳店長說報價要壓到 390 元")
        api.chatModel = {
            history(
                "「山霧美業」的紀錄整理如下，點出處看原本那一筆。",
                point("目前在議價階段。", meetingSource("draft_price", "rec_price"), noteSource("note_quote")),
                point("報價每盒 420 元，對方希望壓到 390 元。", meetingSource("draft_price", "rec_price"), noteSource("note_quote")),
                point(
                    "超過 12 萬要老闆娘許小姐簽核。",
                    meetingSource("draft_price", "rec_price"),
                    meddicSource("draft_price", "rec_price", "e_buyer", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                ),
            )
        }
        show()
        openChat()

        say("給我看山霧的進度")

        assertSays("目前在議價階段。")
        assertSays("報價每盒 420 元，對方希望壓到 390 元。")
        assertSays("超過 12 萬要老闆娘許小姐簽核。")
        assertSays("看出處（3 筆）")
        assertEquals(0, sourceNodes().size)

        expandSources()

        assertSays("收起出處")
        assertEquals(3, sourceNodes().size)
        assertSays("12月5日（五） 會議")
        assertSays("12月10日（三） 往來紀錄")
        assertSays("12月5日（五） 決策者（待確認）")
        assertNever("小蛇卡")

        source(0, 0).performClick()
        settle { ui().screen == T1Screen.Draft }
        assertEquals("draft_price", ui().draft?.draftId)
    }

    @Test
    fun MEDDIC出處顯示欄位名稱_不出現小蛇卡() {
        meeting("draft_price", "rec_price", "e_buyer" to "E", "e_pain" to "I", "e_champ" to "C")
        api.chatModel = {
            history(
                "「山霧美業」的紀錄整理如下。",
                point(
                    "決策者、痛點與支持者都還待確認。",
                    meddicSource("draft_price", "rec_price", "e_buyer", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                    meddicSource("draft_price", "rec_price", "e_pain", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                    meddicSource("draft_price", "rec_price", "e_champ", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                    meddicSource("draft_unknown", "rec_unknown", "e_missing", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                ),
            )
        }
        show()
        openChat()

        say("山霧現在的狀況")
        expandSources()

        assertNever("小蛇卡")
        assertSays("12月5日（五） 決策者（待確認）")
        assertSays("12月5日（五） 痛點（待確認）")
        assertSays("12月5日（五） 支持者（待確認）")
        assertSays("12月5日（五） MEDDIC（待確認）")

        source(0, 0).performClick()
        settle { ui().screen == T1Screen.Draft }
        assertEquals("draft_price", ui().draft?.draftId)
        assertEquals(DraftTab.Summary, ui().tab)
    }

    @Test
    fun 舊回答存進對話紀錄後_出處一樣收成一顆並去重() {
        meeting("draft_price", "rec_price", "e_buyer" to "E")
        val oldResponse = history(
            "「山霧美業」的紀錄整理如下。",
            point("第一句重點。", meetingSource("draft_price", "rec_price")),
            point(
                "第二句重點。",
                meetingSource("draft_price", "rec_price"),
                meddicSource("draft_price", "rec_price", "e_buyer", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
            ),
        )
        val savedJson = com.toptomcruise.missy.v2.data.net.ProtoJson.write(oldResponse)
        repository.chat.log.add(
            com.toptomcruise.missy.v2.data.chat.ChatEntry(
                id = "old_1",
                kind = com.toptomcruise.missy.v2.data.chat.ChatKind.MISSY,
                text = oldResponse.reply,
                state = com.toptomcruise.missy.v2.data.chat.ChatState.DONE,
                card = null,
                actions = savedJson,
                createdAtMs = clock.nowMs(),
            ),
        )
        show()
        openChat()

        assertSays("看出處（2 筆）")
        assertEquals(0, sourceNodes().size)
        expandSources()
        assertEquals(2, sourceNodes().size)
        assertNever("小蛇卡")
        assertSays("12月5日（五） 決策者（待確認）")
    }

    @Test
    fun 截圖_來龍去脈_360寬_100字級() = historyScreenshots(1f)

    @Test
    fun 截圖_來龍去脈_360寬_130字級() = historyScreenshots(1.3f)

    private fun historyScreenshots(scale: Float) {
        org.robolectric.RuntimeEnvironment.setFontScale(scale)
        val out = java.io.File("build/reports/chat-progress-540").apply { mkdirs() }
        meeting("draft_price", "rec_price", "e_buyer" to "E", "e_pain" to "I", "e_champ" to "C")
        noteDeal("note_quote" to "吳店長說報價要壓到 390 元", "note_gone" to "寄了兩款內盒樣品")
        show()
        val suffix = (scale * 100).toInt()
        val answer = history(
            "「山霧美業」的紀錄整理如下，點出處看原本那一筆。",
            point(
                "目前在議價階段，我估 1 月 15 日成交。",
                noteSource("deal", ChatSourceKind.CHAT_SOURCE_KIND_DEAL, ChatSourceBasis.CHAT_SOURCE_BASIS_MISSY_ESTIMATE),
            ),
            point(
                "上次談到報價每盒 420 元，吳店長希望壓到 390 元。",
                meetingSource("draft_price", "rec_price"),
                noteSource("note_quote"),
            ),
            point(
                "超過 12 萬要老闆娘許小姐簽核，還沒確認。",
                meetingSource("draft_price", "rec_price"),
                meddicSource("draft_price", "rec_price", "e_buyer", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                meddicSource("draft_price", "rec_price", "e_pain", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
                meddicSource("draft_price", "rec_price", "e_champ", ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED),
            ),
        )
        shot(out, "folded-$suffix") {
            api.chatModel = { answer }
            say("給我看山霧的進度")
        }
        shot(out, "expanded-$suffix") {
            api.chatModel = { answer }
            say("給我看山霧的進度")
            expandSources()
        }
        shot(out, "deleted-$suffix") {
            api.chatModel = { answer }
            say("給我看山霧的進度")
            noteDeal()
            expandSources()
            source(1, 1).performClick()
            settle { count("已刪除") > 0 }
        }
        shot(out, "no-records-$suffix") {
            api.chatModel = { history("「北川貿易」還沒有紀錄。") }
            say("北川上次談到哪")
        }
        // 點出處之後：原本那一則往來紀錄。
        noteDeal("note_quote" to "吳店長說報價要壓到 390 元")
        repository.chat.log.entries().forEach { repository.chat.log.remove(it.id) }
        rebuildPresenter()
        openChat()
        api.chatModel = { answer }
        say("給我看山霧的進度")
        expandSources()
        source(1, 1).performClick()
        settle { exists("note-input") }
        val view = compose.activity.window.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(android.graphics.Canvas(bitmap)) }
        java.io.File(out, "opened-$suffix.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 雲端和手機上這一案現在有哪幾則往來紀錄（id to 內容）。 */
    private fun noteDeal(vararg notes: Pair<String, String>) {
        if (BRAND !in api.brands) knownBrand(BRAND, "山霧美業")
        val deal = com.toptomcruise.missy.v2.Deal.newBuilder()
            .setWorkspaceId(WORKSPACE).setDealId(DEAL).setBrandId(BRAND).setBrandDisplayName("山霧美業")
            .setShortName("中秋禮盒").setRevision(1).build()
        val snapshot = com.toptomcruise.missy.v2.DealSnapshot.newBuilder().setWorkspaceId(WORKSPACE).setDeal(deal)
            .addAllNotes(
                notes.map { (id, text) ->
                    com.toptomcruise.missy.v2.DealNote.newBuilder()
                        .setNoteId(id).setDealId(DEAL).setText(text).setOccurredOn("2025-12-10").setRevision(1).build()
                },
            ).build()
        api.dealSnapshotReply = { snapshot }
        if (vault.dealSnapshot(DEAL) == null) {
            vault.saveDeal(deal)
            vault.saveDealSnapshot(snapshot)
        }
    }

    /** 手機上有這一場的整理，雲端也讀得到。 */
    private fun meeting(draftId: String, recordingId: String, vararg evidenceFacets: Pair<String, String>) {
        if (BRAND !in api.brands) knownBrand(BRAND, "山霧美業")
        val draft = com.toptomcruise.missy.v2.Draft.newBuilder()
            .setWorkspaceId(WORKSPACE).setDraftId(draftId).setRecordingId(recordingId).setBrandId(BRAND)
            .setBrandDisplayName("山霧美業").setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.Summary.newBuilder().setConclusion("報價每盒 420 元，超過 12 萬要許小姐簽核。"))
            .addAllEvidence(
                evidenceFacets.map { (evidenceId, facetKey) ->
                    com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                        .setWorkspaceId(WORKSPACE).setEvidenceId(evidenceId).setDraftId(draftId)
                        .setFacetKey(facetKey).setStatus(com.toptomcruise.missy.v2.FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING)
                        .setPoint("待確認的內容").setRevision(1).build()
                },
            )
            .build()
        vault.saveDraft(draft)
        api.draft = draft
    }

    private fun expandSources() {
        settle { compose.onAllNodes(hasTag("chat-sources-toggle:")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(
            SemanticsMatcher("看出處按鈕") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("chat-sources-toggle:") == true
            },
        ).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun sourceNodes() = compose.onAllNodes(
        SemanticsMatcher("所有出處") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("chat-source:") == true
        },
    ).fetchSemanticsNodes()

    private fun source(point: Int, index: Int) = compose.onNode(
        SemanticsMatcher("出處 $point:$index") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.let { it.startsWith("chat-source:") && it.endsWith(":$point:$index") } == true
        },
    )

    private fun meddicSource(
        draftId: String,
        recordingId: String,
        evidenceId: String,
        basis: ChatSourceBasis = ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED,
    ): ChatSource = ChatSource.newBuilder().setKind(ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC).setId(evidenceId)
        .setDate("2025-12-05").setDraftId(draftId).setRecordingId(recordingId).setBrandId(BRAND).setBasis(basis).build()

    private fun noteSource(
        id: String,
        kind: ChatSourceKind = ChatSourceKind.CHAT_SOURCE_KIND_NOTE,
        basis: ChatSourceBasis = ChatSourceBasis.CHAT_SOURCE_BASIS_UNSPECIFIED,
    ): ChatSource = ChatSource.newBuilder().setKind(kind).setId(if (id == "deal") DEAL else id).setDate("2025-12-10")
        .setDealId(DEAL).setBrandId(BRAND).setBasis(basis).build()

    private fun meetingSource(
        draftId: String,
        recordingId: String,
        kind: ChatSourceKind = ChatSourceKind.CHAT_SOURCE_KIND_MEETING,
        basis: ChatSourceBasis = ChatSourceBasis.CHAT_SOURCE_BASIS_UNSPECIFIED,
    ): ChatSource = ChatSource.newBuilder().setKind(kind).setId(if (kind == ChatSourceKind.CHAT_SOURCE_KIND_MEETING) draftId else "e_$draftId")
        .setDate("2025-12-05").setDraftId(draftId).setRecordingId(recordingId).setBrandId(BRAND).setBasis(basis).build()

    private fun point(text: String, vararg sources: ChatSource): ChatPoint =
        ChatPoint.newBuilder().setText(text).addAllSources(sources.asList()).build()

    private fun history(reply: String, vararg points: ChatPoint): ChatTurnResponse =
        ChatTurnResponse.newBuilder().setReply(reply).addAllPoints(points.asList()).build()

    // ---------------------------------------------------------------- 小工具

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
        connectivity = network,
        workspaceId = workspaceId,
        deviceId = { "dev_test" },
        auth = auth,
        recovery = RecordingRecovery(dir, target),
        scope = repositoryScope,
        zone = { java.time.ZoneId.of("Asia/Taipei") },
        storageAvailableBytes = { storageBytes },
        cloudApi = api,
        deals = DealCoordinator(vault = target, api = api, clock = clock),
    )

    private fun newPresenter(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope, clock = clock)
    }

    // ---------------------------------------------------------------- 票 #375 聯絡人

    @Test
    fun 說出窗口_電話和信箱_卡片出現_電話只在手機() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(contact("林經理", "brand_a", phones = listOf("〔電話1〕"), email = "lin@shanwu.example")) }
        show()
        openChat()

        say("山霧美業的窗口是林經理，0912-345-678，信箱 lin@shanwu.example")
        settle { savedContacts().size == 1 }

        val id = savedContacts().single().id
        assertSays("加好了。")
        assertEquals("林經理", shownValue(id, ContactField.NAME))
        assertEquals("0912-345-678", shownValue(id, ContactField.PHONE))
        assertEquals("lin@shanwu.example", shownValue(id, ContactField.EMAIL))
        assertFalse(api.chatCalls.last().messagesList.any { "0912" in it.text })
        assertFalse("0912" in api.contactCreateCalls.single().request.toString())
    }

    @Test
    fun 一句建品牌和窗口_品牌卡在前_聯絡人加在那一家() {
        api.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0)) }
        show()
        openChat()

        say("新增山霧美業，窗口林經理")
        settle { savedContacts().size == 1 }

        val brandId = api.brands.values.single().brandId
        assertEquals(listOf(brandId), savedContacts().single().brandIds)
        val brandTop = compose.onNodeWithTag("chat-brand:$brandId").fetchSemanticsNode().positionInRoot.y
        val contactTop = compose.onNodeWithTag("contact-fields:${savedContacts().single().id}").fetchSemanticsNode().positionInRoot.y
        assertTrue(brandTop < contactTop)
        assertEquals(1, count("加好了。"))
    }

    @Test
    fun 卡片點字就改_離開那一欄就存_聯絡人頁跟著變_反過來也是() {
        val id = addedContact()

        type(id, ContactField.TITLE, "採購主任")
        // 點另一欄＝離開這一欄。
        tapValue(id, ContactField.NAME)
        settle { savedContacts().single().title == "採購主任" }
        assertEquals("採購主任", api.contacts.values.single().title)

        closeChat()
        compose.runOnUiThread { presenter.value.openEditContact(id) }
        settle { exists("contact-editor") }
        assertEquals("採購主任", shownValue(id, ContactField.TITLE))
        type(id, ContactField.PHONE, "0922-000-111")
        compose.onNodeWithTag("contact-field-done:$id:PHONE").performScrollTo().performClick()
        settle { savedContacts().single().phone == "0922-000-111" }

        pressSystemBack()
        openChat()
        assertEquals("0922-000-111", shownValue(id, ContactField.PHONE))
        assertEquals("電話只改手機這一份", 1, api.contactUpdateCalls.size)
    }

    @Test
    fun 斷網改名字_打的字還在_照實說_連網後再試存成() {
        val id = addedContact()
        network.setOnline(false)
        settle { count("沒有網路，連上後再試") > 0 }

        type(id, ContactField.NAME, "林副理")
        compose.onNodeWithTag("contact-field-done:$id:NAME").performScrollTo().performClick()
        settle { exists("contact-error:$id:NAME") }

        assertEquals("林經理", savedContacts().single().name)
        assertSays("林副理")
        network.setOnline(true)
        compose.onNodeWithTag("contact-field-done:$id:NAME").performScrollTo().performClick()
        settle { savedContacts().single().name == "林副理" }
        compose.onAllNodes(hasTestTag("contact-input:$id:NAME")).assertCountEquals(0)
    }

    @Test
    fun 改欄位時別台先改了_先讓他看到_再按一次才蓋過去() {
        val id = addedContact()
        val cloudId = savedContacts().single().cloudContactId!!
        api.editContactElsewhere(cloudId) { setTitle("別台的職稱") }

        type(id, ContactField.TITLE, "採購主任")
        compose.onNodeWithTag("contact-field-done:$id:TITLE").performScrollTo().performClick()
        settle { count("剛在別處改成「別台的職稱」") > 0 }
        assertEquals("別台的字還沒被蓋掉", "別台的職稱", api.contacts.getValue(cloudId).title)

        compose.onNodeWithTag("contact-field-done:$id:TITLE").performScrollTo().performClick()
        settle { api.contacts.getValue(cloudId).title == "採購主任" }
        settle { savedContacts().single().title == "採購主任" }
    }

    @Test
    fun 改欄位時別台把人刪了_卡片照實說已刪除() {
        val id = addedContact()
        val cloudId = savedContacts().single().cloudContactId!!
        api.editContactElsewhere(cloudId) { setState(com.toptomcruise.missy.v2.ContactState.CONTACT_STATE_DELETED) }

        type(id, ContactField.NAME, "林副理")
        compose.onNodeWithTag("contact-field-done:$id:NAME").performScrollTo().performClick()
        settle { savedContacts().isEmpty() }

        assertSays("已刪除")
        compose.onAllNodes(hasTestTag("contact-input:$id:NAME")).assertCountEquals(0)
    }

    @Test
    fun 欄位改到一半App被關掉_重開那一欄還開著字還在() {
        val id = addedContact()
        type(id, ContactField.TITLE, "採購主")

        rebuildPresenter()
        openChat()

        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("contact-input:$id:TITLE")))
            .assert(hasText("採購主"))
        assertEquals("還沒離開那一欄，不寫進聯絡人", "", savedContacts().single().title.orEmpty())
    }

    @Test
    fun 聯絡人沒加成_品牌卡留著_再試一次只補聯絡人() {
        api.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0)) }
        api.contactCreateFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        show()
        openChat()

        say("新增山霧美業，窗口林經理")
        settle { count("「林經理」還沒加") > 0 }
        assertEquals("山霧美業", cardName(api.brands.values.single().brandId))

        compose.onNode(retryEndingWith(":1")).performClick()
        settle { savedContacts().size == 1 }

        assertEquals(1, api.brandCreateCalls.size)
        assertEquals(1, api.contacts.size)
        assertNever("還沒加")
    }

    @Test
    fun 品牌沒建成_聯絡人標成沒做成_再試一次兩個都補上() {
        api.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0)) }
        api.createBrandFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        show()
        openChat()

        say("新增山霧美業，窗口林經理")
        settle { count("「林經理」還沒加") > 0 }
        assertEquals(0, api.contactCreateCalls.size)

        api.createBrandFailure = null
        compose.onNode(retryEndingWith(":1")).performClick()
        settle { savedContacts().size == 1 }

        assertEquals(1, api.brands.size)
        assertEquals(listOf(api.brands.values.single().brandId), savedContacts().single().brandIds)
    }

    @Test
    fun 品牌撞到同名_聯絡人先等著_可加到原本那一家() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0)) }
        show()
        openChat()

        say("新增山霧美業，窗口林經理")
        assertEquals(0, api.contactCreateCalls.size)

        val pick = SemanticsMatcher("可選的品牌卡") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == "chat-brand:brand_a" &&
                node.config.getOrNull(SemanticsActions.OnClick)?.label != null
        }
        compose.onNode(pick).performClick()
        settle { savedContacts().size == 1 }

        assertEquals(listOf("brand_a"), savedContacts().single().brandIds)
        assertEquals(1, api.brands.size)
    }

    @Test
    fun 已有同名聯絡人_先列出那一位_按另外加一位才建() {
        val first = addedContact()
        api.chatModel = { plan(contact("林經理", "brand_a")) }

        say("山霧美業的窗口還有林經理")

        assertSays("已經有「林經理」了。要另外加一位嗎？")
        assertEquals(1, savedContacts().size)
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { savedContacts().size == 2 }
        assertTrue(savedContacts().any { it.id == first })
    }

    @Test
    fun 電話已經是別人的_列出那一位不新增() {
        addedContact(phones = listOf("〔電話1〕"), said = "山霧美業的窗口是林經理，0912-345-678")
        api.chatModel = { plan(contact("陳店長", "brand_a", phones = listOf("〔電話1〕"))) }

        say("山霧美業還有陳店長，0912-345-678")

        assertSays("這個手機已經有聯絡人了。")
        assertEquals(listOf("林經理"), savedContacts().map { it.name })
    }

    @Test
    fun 送出中App被關掉_重開再試只有一位() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(contact("林經理", "brand_a")) }
        api.contactCreateGate = CompletableDeferred()
        show()
        openChat()
        say("山霧美業的窗口是林經理")
        settle { api.contactCreateCalls.size == 1 }

        rebuildPresenter()
        api.contactCreateGate = null
        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { savedContacts().size == 1 }

        assertEquals(1, api.contactCreateCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(1, api.contacts.size)
    }

    @Test
    fun 加聯絡人途中換帳號_不寫進新帳號() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(contact("林經理", "brand_a")) }
        val gate = CompletableDeferred<Unit>()
        api.contactCreateGate = gate
        show()
        openChat()
        say("山霧美業的窗口是林經理")
        settle { api.contactCreateCalls.size == 1 }

        val other = buildRepository(testVault(clock), "ws_other")
        compose.runOnUiThread { presenter.value.bind(other) }
        api.contactCreateGate = null
        gate.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Any>(), other.chat.log.entries())
        assertEquals(emptyList<Any>(), other.allContacts())
        assertNull(ui().notice)
    }

    @Test
    fun 復原收回這一位_品牌接著也能復原() {
        api.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0)) }
        show()
        openChat()
        say("新增山霧美業，窗口林經理")
        settle { savedContacts().size == 1 }

        compose.onNode(undoEndingWith(":1")).performScrollTo().performClick()
        settle { savedContacts().isEmpty() }
        assertEquals(ContactState.CONTACT_STATE_DELETED, api.contacts.values.single().state)
        assertSays("已復原")

        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { api.brands.isEmpty() }
    }

    @Test
    fun 改過的聯絡人按復原_不收回並寫明留下哪一位() {
        val id = addedContact()
        type(id, ContactField.TITLE, "採購主任")
        compose.onNodeWithTag("contact-field-done:$id:TITLE").performScrollTo().performClick()
        settle { savedContacts().single().title == "採購主任" }

        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        compose.waitForIdle()

        assertSays("你改過「林經理」了，留著沒收回。")
        assertEquals(1, savedContacts().size)
        assertEquals(0, api.contactDeleteCalls.size)
    }

    @Test
    fun 同一位有兩張卡_點第一個節點的名字打得開() = twoCardsStayOpen(0)

    @Test
    fun 同一位有兩張卡_點第二個節點的名字打得開() = twoCardsStayOpen(1)

    private fun twoCardsStayOpen(which: Int) {
        val id = addedContact()
        say("山霧美業的窗口還有林經理")
        assertSays("已經有「林經理」了。要另外加一位嗎？")
        val names = compose.onAllNodes(hasTestTag("contact-value:$id:NAME"))
        names.assertCountEquals(2)

        // 兩張卡不一定同時在畫面裡：先捲到看得到才點。
        names[which].performScrollTo().performClick()
        compose.waitForIdle()

        assertTrue("點了名字，輸入框要留著讓他打字", exists("contact-input:$id:NAME"))
    }

    @Test
    fun 名字改到一半就按復原_不收回那一位() {
        val id = addedContact()
        type(id, ContactField.NAME, "林美玉")

        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("人改過的不收回", 0, api.contactDeleteCalls.size)
        assertEquals(1, savedContacts().size)
    }

    @Test
    fun 加聯絡人回應遺失_重開自動補拉後再試_電話還在() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(contact("林經理", "brand_a", phones = listOf("〔電話1〕"), email = "lin@shanwu.example")) }
        api.loseNextContactResponse = true
        show()
        openChat()
        say("山霧美業的窗口是林經理，0912-345-678，信箱 lin@shanwu.example")
        settle { count("「林經理」還沒加") > 0 }

        rebuildPresenter()
        settle { savedContacts().size == 1 }
        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        // 補拉回來的那一位沒有電話；有電話＝再試那一次做完了（在背景執行緒，waitForIdle 等不到）。
        settle { savedContacts().single().phone != null }

        assertEquals(1, savedContacts().size)
        assertEquals("0912-345-678", savedContacts().single().phone)
    }

    @Test
    fun 送出中被關掉_雲端已收下_重開再送不說已經有() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(contact("林經理", "brand_a", phones = listOf("〔電話1〕"))) }
        api.contactCreateGate = CompletableDeferred()
        show()
        openChat()
        say("山霧美業的窗口是林經理，0912-345-678")
        settle { api.contactCreateCalls.size == 1 }
        api.contactCreateGate = null
        kotlinx.coroutines.runBlocking { api.createContact(api.contactCreateCalls.single().request) }

        rebuildPresenter()
        settle { savedContacts().size == 1 }
        openChat()
        compose.onNode(hasTag("chat-retry:")).performClick()
        settle { savedContacts().single().phone != null }

        assertNever("已經有「林經理」了")
        assertEquals("0912-345-678", savedContacts().single().phone)
    }

    @Test
    fun 在品牌頁打開對話_送出時帶著那一家() {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { ChatTurnResponse.getDefaultInstance() }
        show()
        compose.runOnUiThread { presenter.value.openBrand("brand_a") }
        settle { ui().screen == T1Screen.Brand }
        openChat()
        say("新增窗口林經理")
        settle { api.chatCalls.isNotEmpty() }
        assertEquals("brand_a", api.chatCalls.last().currentBrandId)
    }

    @Test
    fun 一句兩家同名窗口_一家失敗_那一家還能再試() {
        knownBrand("brand_a", "山霧美業")
        knownBrand("brand_b", "晴禾選品")
        api.chatModel = { plan(contact("林經理", "brand_a"), contact("林經理", "brand_b")) }
        api.contactCreateFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        show()
        openChat()
        say("山霧美業和晴禾選品的窗口都是林經理")
        settle { savedContacts().size == 1 }
        compose.onAllNodes(retryEndingWith(":0")).assertCountEquals(1)
    }

    @Test
    fun 聯絡人頁斷網改名字就按返回_沒存成要讓他知道() = leavePageUnsaved(offline = true, ContactField.NAME, "林美玉")

    @Test
    fun 聯絡人頁Email打錯就按返回_沒存成要讓他知道() = leavePageUnsaved(offline = false, ContactField.EMAIL, "lin@")

    private fun leavePageUnsaved(offline: Boolean, field: ContactField, text: String) {
        val id = addedContact()
        closeChat()
        compose.runOnUiThread { presenter.value.openEditContact(id) }
        settle { exists("contact-editor") }
        if (offline) network.setOnline(false)
        type(id, field, text)

        pressSystemBack()
        compose.waitForIdle()

        assertEquals("林經理", savedContacts().single().name)
        assertEquals("", savedContacts().single().email.orEmpty())
        assertTrue(
            "沒存成卻什麼都沒說：notice=${ui().notice} editor=${ui().contactEditor != null}",
            ui().notice != null || ui().contactEditor != null,
        )
    }

    // ---- 票 #409 第二輪複審附的 ----

    private fun pageOf(id: String) {
        closeChat()
        compose.runOnUiThread { presenter.value.openEditContact(id) }
        settle { exists("contact-editor") }
    }

    @Test
    fun 頁面改名字按返回_存成就離開() {
        val id = addedContact()
        pageOf(id)
        type(id, ContactField.NAME, "林美玉")
        pressSystemBack()
        settle { ui().contactEditor == null }
        assertEquals("林美玉", savedContacts().single().name)
        assertEquals("林美玉", api.contacts.values.single().name)
        assertEquals(1, api.contactUpdateCalls.size)
    }

    @Test
    fun 沒存成再按返回問一次_放棄就真的清掉() {
        val id = addedContact()
        pageOf(id)
        type(id, ContactField.EMAIL, "lin@")
        pressSystemBack()
        settle { exists("contact-error:$id:EMAIL") }
        pressSystemBack()
        settle { exists("contact-leave-discard") }
        compose.onNodeWithTag("contact-leave-discard").performClick()
        settle { ui().contactEditor == null }
        compose.runOnUiThread { presenter.value.openEditContact(id) }
        settle { exists("contact-editor") }
        assertFalse(exists("contact-input:$id:EMAIL"))
        assertEquals("", savedContacts().single().email.orEmpty())
    }

    @Test
    fun 沒存成再按返回_繼續編輯字還在() {
        val id = addedContact()
        pageOf(id)
        type(id, ContactField.EMAIL, "lin@")
        pressSystemBack()
        settle { exists("contact-error:$id:EMAIL") }
        pressSystemBack()
        settle { exists("contact-leave-continue") }
        compose.onNodeWithTag("contact-leave-continue").performClick()
        settle { !exists("contact-leave-continue") }
        assertSays("lin@")
    }

    @Test
    fun 兩張卡_打到一半點另一張_字還在_完成只存一次() {
        val id = addedContact()
        say("山霧美業的窗口還有林經理")
        val names = compose.onAllNodes(hasTestTag("contact-value:$id:NAME"))
        names[0].performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("contact-input:$id:NAME"))).performTextReplacement("林美玉")
        compose.waitForIdle()
        compose.onNodeWithTag("contact-value:$id:NAME").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("contact-input:$id:NAME"))).assert(hasText("林美玉"))
        assertEquals(0, api.contactUpdateCalls.size)
        compose.onNodeWithTag("contact-field-done:$id:NAME").performScrollTo().performClick()
        settle { savedContacts().single().name == "林美玉" }
        assertEquals(1, api.contactUpdateCalls.size)
    }

    @Test
    fun 另外加一位回應遺失_重開再試_總共只有兩位() {
        addedContact()
        api.chatModel = { plan(contact("林經理", "brand_a", phones = listOf("〔電話1〕"))) }
        say("山霧美業的窗口還有林經理，0922-000-111")
        api.loseNextContactResponse = true
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("「林經理」還沒加：") > 0 }
        rebuildPresenter()
        settle { savedContacts().size == 2 }
        openChat()
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { savedContacts().any { it.phone == "0922-000-111" } }
        assertEquals(2, savedContacts().size)
        assertEquals(2, api.contacts.size)
        compose.waitForIdle()
        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    @Test
    fun 按另外加一位_電話是別人的照樣擋() {
        addedContact(phones = listOf("〔電話1〕"), said = "山霧美業的窗口是林經理，0912-345-678")
        say("山霧美業的窗口還有林經理，0912-345-678")
        compose.onNode(hasTag("chat-retry:")).performScrollTo().performClick()
        settle { count("這個手機已經有聯絡人了。") > 0 }
        assertEquals(1, savedContacts().size)
        assertEquals(1, api.contactCreateCalls.size)
    }

    @Test
    fun 沒改字的復原照舊收回() {
        val id = addedContact()
        tapValue(id, ContactField.NAME)
        compose.onNode(undoEndingWith(":0")).performScrollTo().performClick()
        settle { savedContacts().isEmpty() }
        assertSays("已復原")
    }

    @Test
    fun 新品牌的聯絡人沒加成_改用說的加好後_舊的再試一次要收掉() {
        api.chatModel = { plan(create("山霧美業"), contactInNewBrand("林經理", 0)) }
        api.contactCreateFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        show()
        openChat()
        say("新增山霧美業，窗口林經理")
        settle { count("「林經理」還沒加") > 0 }

        val brandId = api.brands.values.single().brandId
        api.chatModel = { plan(contact("林經理", brandId)) }
        say("山霧美業的窗口是林經理")
        settle { savedContacts().size == 1 }

        compose.onAllNodes(hasTag("chat-retry:")).assertCountEquals(0)
    }

    private fun contact(
        name: String,
        brandId: String,
        phones: List<String> = emptyList(),
        email: String = "",
    ): ChatAction = ChatAction.newBuilder()
        .setAction("contact.create")
        .setContactCreate(ChatContactCreate.newBuilder().setName(name).setBrandId(brandId).addAllPhones(phones).setEmail(email))
        .build()

    private fun contactInNewBrand(name: String, actionIndex: Int): ChatAction = ChatAction.newBuilder()
        .setAction("contact.create")
        .setContactCreate(ChatContactCreate.newBuilder().setName(name).setBrandActionIndex(actionIndex))
        .build()

    /** 對話裡加好一位「山霧美業／林經理」，回傳他的 id。 */
    private fun addedContact(phones: List<String> = emptyList(), said: String = "山霧美業的窗口是林經理"): String {
        knownBrand("brand_a", "山霧美業")
        api.chatModel = { plan(contact("林經理", "brand_a", phones = phones)) }
        show()
        openChat()
        say(said)
        settle { savedContacts().size == 1 }
        return savedContacts().single().id
    }

    private fun savedContacts() = repository.allContacts()

    private fun tapValue(id: String, field: ContactField) {
        compose.onNodeWithTag("contact-value:$id:${field.name}").performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun type(id: String, field: ContactField, text: String) {
        if (field !in BASIC && !exists("contact-value:$id:${field.name}")) {
            compose.onNodeWithTag("contact-card-more:$id").performScrollTo().performClick()
        }
        tapValue(id, field)
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("contact-input:$id:${field.name}"))).performTextReplacement(text)
        compose.waitForIdle()
    }

    /** 卡片上那一欄顯示的值（不含欄名）。 */
    private fun shownValue(id: String, field: ContactField): String {
        if (field !in BASIC && !exists("contact-value:$id:${field.name}")) {
            compose.onNodeWithTag("contact-card-more:$id").performScrollTo().performClick()
        }
        val texts = compose.onNodeWithTag("contact-value:$id:${field.name}").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text.replace("\u2060", "").replace("\u00A0", " ") }
        return texts.last()
    }

    private fun undoEndingWith(suffix: String) = SemanticsMatcher("chat-undo 結尾 $suffix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.let { it.startsWith("chat-undo:") && it.endsWith(suffix) } == true
    }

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

    private fun pressSystemBack() {
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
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

    private fun create(name: String, duplicate: Boolean = false): ChatAction = ChatAction.newBuilder()
        .setAction("brand.create")
        .setBrandCreate(ChatBrandCreate.newBuilder().setDisplayName(name).setCreateDuplicate(duplicate))
        .build()

    private fun record(): ChatAction = ChatAction.newBuilder()
        .setAction("recording.start")
        .setRecordingStart(ChatRecordingStart.getDefaultInstance())
        .build()

    private fun updateStatus(dealId: String = ""): ChatAction = ChatAction.newBuilder()
        .setAction("dealUpdate.submit")
        .setDealUpdateSubmit(ChatDealUpdateSubmit.newBuilder().setDealId(dealId))
        .build()

    private fun rename(name: String, vararg brandIds: String, allowDuplicate: Boolean = false): ChatAction = ChatAction.newBuilder()
        .setAction("brand.rename")
        .setBrandRename(
            ChatBrandRename.newBuilder().addAllBrandIds(brandIds.asList()).setDisplayName(name).setAllowDuplicate(allowDuplicate),
        )
        .build()

    /** 這支手機已經知道的品牌（雲端有、本機清單也讀過）。 */
    private fun knownBrand(brandId: String, name: String) {
        api.seedBrand(brandId, name)
        kotlinx.coroutines.runBlocking { repository.refreshBrandCatalog() }
    }

    /** 對話裡那張卡上寫的名稱（同一家有多張時取最後畫的那一張）。 */
    private fun cardName(brandId: String): String = compose.onAllNodes(hasTestTag("chat-brand-name:$brandId"), useUnmergedTree = true)
        .fetchSemanticsNodes().first().config.getOrNull(SemanticsProperties.Text).orEmpty()
        .joinToString("") { it.text }.replace("\u2060", "")

    private fun retryEndingWith(suffix: String) = SemanticsMatcher("chat-retry 結尾 $suffix") { node ->
        node.config.getOrNull(SemanticsProperties.TestTag)?.let { it.startsWith("chat-retry:") && it.endsWith(suffix) } == true
    }

    private fun brandNameInput() = compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("brand-name-input")))

    private fun plan(vararg actions: ChatAction, reply: String = ""): ChatTurnResponse =
        ChatTurnResponse.newBuilder().setReply(reply).addAllActions(actions.asList()).build()

    private fun seedDeal(dealId: String, brandId: String, brandName: String) = vault.saveDeal(
        com.toptomcruise.missy.v2.Deal.newBuilder()
            .setWorkspaceId(WORKSPACE)
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName("返回測試案")
            .setRevision(1)
            .build(),
    )

    private fun session(recordingId: String, interruptedAt: Long?) = Recording_session(
        recording_id = recordingId,
        workspace_id = WORKSPACE,
        device_id = "dev_test",
        meeting_id = "",
        brand_id = "",
        started_at = clock.nowMs() - 97_610,
        ended_at = null,
        duration_ms = 97_610,
        segment_count = 1,
        consent_version = 3,
        audio_expires_at = clock.nowMs() + 7L * 24 * 60 * 60_000,
        transcript_expires_at = clock.nowMs() + 30L * 24 * 60 * 60_000,
        interrupted_at = interruptedAt,
    )

    private fun startLiveRecording() {
        vault.saveSession(session("rec_live", interruptedAt = null))
        RecorderState.capturing = true
        RecordingRuntime.begin("rec_live")
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = "rec_live",
                workspaceId = WORKSPACE,
                startedAtMs = clock.nowMs() - 97_610,
                elapsedMs = 97_610,
                segmentsSaved = 1,
                silencedSinceMs = null,
                levels = listOf(0.2f, 0.5f),
                autoStopAtMs = clock.nowMs() + 3 * 60 * 60_000,
            ),
        )
    }

    private fun grantMicrophone() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
    }

    private fun startedRecordings(): Int {
        val app = shadowOf(context)
        return generateSequence { app.nextStartedService }.count { it.action == RecordingService.ACTION_START }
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

    private companion object {
        const val WORKSPACE = "ws_dev_e2e"
        const val BRAND = "brand_back"
        const val DEAL = "deal_back"
        val BASIC = listOf(ContactField.NAME, ContactField.PHONE, ContactField.LINE_NAME, ContactField.EMAIL)
    }
}
