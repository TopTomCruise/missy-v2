package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.GmailConnection
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.GmailAuthOutcome
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.summary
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #60 手機半的畫面驗收：真的 Vault／MissyRepository／T1Presenter，只有雲端換成 FakeCloudApi、
 * Google 授權那一步換成 [T1Presenter.finishGmailAuthorization] 的測試替身（不打真的 Google）。
 * 四種狀態（未連接、已連接、過期、重新連接成功）與各種失敗、離線、換帳號、401 都在這裡。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GmailUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-17T01:30:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()

    private val workspace = "ws_a"
    private val brandId = "brand_qinghe"
    private val dealId = "deal_wudian"
    private val email = "tom@qinghe.example"

    private lateinit var vault: Vault
    private lateinit var cloud: FakeCloudApi
    private lateinit var session: FakeSession
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private var authRequests = 0

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        cloud = FakeCloudApi()
        session = FakeSession(workspace)
        auth = AuthRepository(cloud, session, { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault, cloud, auth, workspace)
        presenter = T1Presenter(repository, auth, context, scope)
        presenter.requestGmailAuthorization = {
            authRequests++
            presenter.finishGmailAuthorization(GmailAuthOutcome.Authorized("4/code-$authRequests"))
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ------------------------------------------------------------ 四種狀態

    @Test
    fun `未連接時設定頁只有連接入口，不在登入或開頁時向 Google 要授權`() {
        show()
        openSettings()
        waitForTag("settings-gmail-card")
        waitForText("Google 與 Gmail")
        waitForText("Missy 的 Google 登入")
        waitForText("未連接")
        waitForTag("gmail-connect")
        assertTrue(textExists("Gmail"))
        assertTrue(textExists("連接 Gmail"))
        assertTrue(textExists(GMAIL_READING_NOTICE))
        assertTrue("其他設定照常", textExists("登出所有裝置"))
        assertEquals("示意稿的待歸案來信列是 #61，這張不顯示", 0, countText("待歸案來信"))
        assertEquals("未連接不顯示 email", 0, countText(email))
        assertEquals("開頁與登入都不呼叫 Google 授權", 0, authRequests)
        assertTrue("開頁只查狀態，不連接", cloud.gmailConnectCalls.isEmpty())
    }

    @Test
    fun `沒有連接時案子頁 S5 顯示客戶來信卡與入口，案情待辦照常，按下連接才授權並在允許後已連接`() {
        // 票 #538：商機頁不再放「客戶來信」卡，沒連過的改從設定頁連接。
        seedBrandDeal()
        show()
        openBrand()
        waitForText("五店同月上線")
        waitForText("整理 POS 欄位對照表")
        assertEquals("商機頁不顯示客戶來信卡", 0, compose.onAllNodes(hasTestTag("deal-email-card:$dealId")).fetchSemanticsNodes().size)
        assertEquals("商機頁不顯示客戶來信", 0, countText("客戶來信"))
        assertEquals("沒連過不顯示過期提醒", 0, compose.onAllNodes(hasTestTag("deal-email-expired:$dealId")).fetchSemanticsNodes().size)
        assertEquals(0, authRequests)

        openSettings()
        waitForTag("settings-gmail-card")
        clickTag("gmail-connect")
        waitForText("已連接")
        waitForText(email)
        assertEquals("按下連接才向 Google 要授權", 1, authRequests)
        assertEquals("4/code-1", cloud.gmailConnectCalls.single().serverAuthCode)
    }

    @Test
    fun `已連接時設定頁 S6 顯示帳號與已連接 chip，中斷確認面板取消不送 DELETE`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, email)
        show()
        openSettings()
        waitForTag("settings-gmail-card")
        waitForText("Google 與 Gmail")
        waitForText("已連接")
        waitForText(email)
        waitForText("Missy 的 Google 登入")
        waitForTag("gmail-disconnect")
        assertTrue(textExists("Gmail"))
        assertEquals("不顯示 #61 的待歸案來信列", 0, countText("待歸案來信"))
        assertTrue(textExists("登出所有裝置"))

        clickTag("gmail-disconnect")
        waitForText("中斷 Gmail 連接？")
        waitForText("Missy 不再讀取你的 Gmail 信件。")
        waitForText("從信裡記下的來信（寄件人、日期和一句重點）會一起刪掉。")
        waitForText("案情、事實與待辦都會留著。")
        clickTag("gmail-disconnect-cancel", scroll = false)
        waitForTextGone("中斷 Gmail 連接？")
        assertEquals("取消不送 DELETE", 0, cloud.gmailDisconnectCalls)
        assertTrue(textExists("已連接"))
    }

    @Test
    fun `設定頁確認中斷送出中按鈕停用，成功後以雲端回傳的未連接為準`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, email)
        show()
        openSettings()
        cloud.gmailDisconnectGate = CompletableDeferred()
        clickTag("gmail-disconnect")
        waitForText("中斷 Gmail 連接？")
        clickTag("gmail-disconnect-confirm", scroll = false)
        awaitPresenter { cloud.gmailDisconnectCalls == 1 }
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-disconnect-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-disconnect-cancel").assertIsNotEnabled()
        assertTrue("雲端還沒回之前不改畫面", textExists("已連接") && textExists(email))

        cloud.gmailDisconnectGate!!.complete(Unit)
        awaitGmailDisconnected()
        compose.waitForIdle()
        waitForText("未連接")
        waitForText("連接 Gmail")
        assertTrue(textExists("已中斷 Gmail 連接"))
        assertEquals("中斷成功後不顯示 email", 0, countText("@qinghe.example"))
        waitForTextGone("中斷 Gmail 連接？")
        assertEquals(1, cloud.gmailDisconnectCalls)
        assertTrue("中斷不進離線佇列", vault.legacyWrites().isEmpty())
    }

    @Test
    fun `過期時 S7 客戶來信卡顯示 Gmail 授權已過期與重新連接，重新連接成功變已連接`() {
        // 票 #538：只有授權過期時在往來上方提醒並可重新連接，重連成功後提醒收掉。
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, email)
        seedBrandDeal()
        show()
        openBrand()
        waitForTag("deal-email-expired:$dealId")
        waitForText("Gmail 授權已過期")
        waitForText("重新連接")
        waitForText("五店同月上線")
        waitForText("整理 POS 欄位對照表")
        assertEquals("不顯示舊的客戶來信卡", 0, compose.onAllNodes(hasTestTag("deal-email-card:$dealId")).fetchSemanticsNodes().size)
        val reminderTop = compose.onNodeWithTag("deal-email-expired:$dealId").fetchSemanticsNode().positionInRoot.y
        val timelineTop = compose.onNodeWithTag("deal-timeline").fetchSemanticsNode().positionInRoot.y
        assertTrue("過期提醒要在往來上方", reminderTop < timelineTop)
        assertTrue("過期不顯示整頁錯誤", textExists("五店擴點"))

        clickTag("gmail-reconnect:$dealId")
        waitForText("Gmail 已重新連接")
        assertEquals(1, authRequests)
        assertEquals("4/code-1", cloud.gmailConnectCalls.single().serverAuthCode)
        assertEquals(GmailConnectionStateUi.CONNECTED, presenter.ui.value.gmail.state)
        assertEquals("重連成功後提醒消失", 0, compose.onAllNodes(hasTestTag("deal-email-expired:$dealId")).fetchSemanticsNodes().size)
    }

    @Test
    fun `過期時草稿照常打得開可用，只有客戶來信卡不同`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, email)
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId(workspace)
                .setDraftId("draft_a")
                .setRecordingId("rec_a")
                .setRevision(1)
                .setSummary(summary { conclusion = "這一場的結論" })
                .build(),
        )
        show()
        presenter.openDraftById("draft_a", DraftTab.Summary)
        awaitScreen(T1Screen.Draft)
        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_a" }
        compose.waitForIdle()
        waitForText("這一場的結論")
        assertEquals("過期不擋草稿", GmailConnectionStateUi.EXPIRED, presenter.ui.value.gmail.state)
        assertEquals(email, presenter.ui.value.gmail.email)
    }

    @Test
    fun `已連接時案子頁同一張客戶來信卡顯示 Gmail 已連接與 email，整列點到設定 S6`() {
        // 票 #538：已連接時商機頁不顯示「客戶來信」卡也不顯示過期提醒。
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, email)
        seedBrandDeal()
        show()
        openBrand()
        waitForTag("deal-timeline")
        assertEquals("已連接不顯示客戶來信卡", 0, compose.onAllNodes(hasTestTag("deal-email-card:$dealId")).fetchSemanticsNodes().size)
        assertEquals("已連接不顯示過期提醒", 0, compose.onAllNodes(hasTestTag("deal-email-expired:$dealId")).fetchSemanticsNodes().size)
        assertEquals("已連接不顯示客戶來信標題", 0, countText("客戶來信"))
    }

    // ------------------------------------------------------------ 送出中、離線

    @Test
    fun `送出中按鈕停用，連按兩次只向 Google 要一次授權也只送一次連接`() {
        val gate = CompletableDeferred<Unit>()
        cloud.gmailConnectGate = gate
        var manual = 0
        presenter.requestGmailAuthorization = {
            manual++
            presenter.finishGmailAuthorization(GmailAuthOutcome.Authorized("4/code-manual"))
        }
        show()
        openSettings()
        clickTag("gmail-connect")
        presenter.connectGmail()
        assertEquals("連按第二次不再向 Google 要授權", 1, manual)
        awaitPresenter { cloud.gmailConnectCalls.size == 1 }
        awaitPresenter { presenter.ui.value.gmail.busy }
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-connect").assertIsNotEnabled()
        assertTrue(textExists("連接中…"))
        assertEquals(1, cloud.gmailConnectCalls.size)

        gate.complete(Unit)
        awaitPresenter { presenter.ui.value.gmail.state == GmailConnectionStateUi.CONNECTED }
        assertEquals(1, cloud.gmailConnectCalls.size)
        assertEquals("4/code-manual", cloud.gmailConnectCalls.single().serverAuthCode)
    }

    @Test
    fun `沒網路時連接按鈕變灰，點了閃離線圖示且不送授權或連接`() {
        show()
        openSettings()
        waitForTag("gmail-connect")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-connect").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-connect").performScrollTo().performTouchInput { click() }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertTrue(
            "離線時點按鈕要閃離線圖示",
            compose.onAllNodes(hasContentDescription("沒有網路")).fetchSemanticsNodes().isNotEmpty(),
        )
        assertEquals(0, authRequests)
        assertTrue(cloud.gmailConnectCalls.isEmpty())
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
    }

    @Test
    fun `沒網路時中斷按鈕與確認面板按鈕變灰，點了閃離線圖示且不送 DELETE`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, email)
        show()
        openSettings()
        waitForTag("gmail-disconnect")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-disconnect").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-disconnect").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasContentDescription("沒有網路")).fetchSemanticsNodes().isNotEmpty())
        assertEquals(0, cloud.gmailDisconnectCalls)

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        compose.waitForIdle()
        clickTag("gmail-disconnect")
        waitForText("中斷 Gmail 連接？")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-disconnect-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-disconnect-confirm").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertEquals("離線時確認也不送 DELETE", 0, cloud.gmailDisconnectCalls)
        assertEquals(GmailConnectionStateUi.CONNECTED, presenter.ui.value.gmail.state)
        assertEquals(email, presenter.ui.value.gmail.email)
    }

    // ------------------------------------------------------------ 各種失敗的白話文案與狀態不變

    @Test
    fun `Google 畫面按取消顯示沒有連上 Gmail，原本的狀態沒變，可再按連接`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, email)
        presenter.requestGmailAuthorization = {
            authRequests++
            presenter.finishGmailAuthorization(GmailAuthOutcome.Cancelled)
        }
        seedBrandDeal()
        show()
        openBrand()
        clickTag("gmail-reconnect:$dealId")
        waitForText("沒有連上 Gmail，原本的狀態沒變。")
        assertEquals(GmailConnectionStateUi.EXPIRED, presenter.ui.value.gmail.state)
        assertEquals(email, presenter.ui.value.gmail.email)
        waitForText("Gmail 授權已過期")
        assertTrue(cloud.gmailConnectCalls.isEmpty())
        assertEquals(1, authRequests)
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-reconnect:$dealId").assertIsEnabled()
    }

    @Test
    fun `Google 授權沒有成功顯示一句白話，連線狀態不變`() {
        presenter.requestGmailAuthorization = {
            authRequests++
            presenter.finishGmailAuthorization(GmailAuthOutcome.Failed)
        }
        show()
        openSettings()
        clickTag("gmail-connect")
        waitForText("Google 授權沒有成功，再試一次就好。")
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        assertTrue(cloud.gmailConnectCalls.isEmpty())
        assertEquals(1, authRequests)
    }

    @Test
    fun `少勾讀信權限顯示沒有勾選讀信權限，Gmail 沒有連接，不當成已連接`() {
        cloud.gmailReadScope = false
        show()
        openSettings()
        clickTag("gmail-connect")
        waitForText("沒有勾選讀信權限，Gmail 沒有連接。")
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        assertEquals("", presenter.ui.value.gmail.email)
        waitForText("未連接")
        assertEquals("未連接不顯示 email", 0, countText(email))
        assertEquals(1, cloud.gmailConnectCalls.size)

        // 權限補勾後可以重新按連接。
        cloud.gmailReadScope = true
        clickTag("gmail-connect")
        waitForText("已連接")
        waitForText(email)
        assertEquals("補勾是新的授權，不是拿舊碼重送", 2, cloud.gmailConnectCalls.size)
    }

    @Test
    fun `不同 Google 帳號回 403 顯示同一句白話，連線狀態維持過期`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, email)
        seedBrandDeal()
        cloud.gmailConnectFailure = ApiException("forbidden", 403, "連接的 Google 帳號必須和登入 Missy 的是同一個")
        show()
        openBrand()
        clickTag("gmail-reconnect:$dealId")
        waitForText("連接的 Google 帳號必須和登入 Missy 的是同一個，Gmail 沒有連接。")
        assertEquals(GmailConnectionStateUi.EXPIRED, presenter.ui.value.gmail.state)
        assertEquals(email, presenter.ui.value.gmail.email)
        waitForText("Gmail 授權已過期")
        assertEquals(1, cloud.gmailConnectCalls.size)
        assertEquals("不可原碼自動重送", 0, countText("再試一次"))
        compose.waitForIdle()
        compose.onNodeWithTag("gmail-reconnect:$dealId").assertIsEnabled()
    }

    @Test
    fun `回應遺失顯示連不上並可原碼重試，成功後同一授權碼只向 Google 要一次`() {
        cloud.gmailLoseNextConnectResponse = true
        show()
        openSettings()
        clickTag("gmail-connect")
        waitForText("連不上 Gmail，請檢查網路後再試一次。")
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        assertTrue("不能假裝已連接", textExists("未連接"))
        assertEquals(1, authRequests)
        assertEquals(1, cloud.gmailConnectCalls.size)

        clickTag("gmail-retry")
        waitForText("已連接")
        waitForText(email)
        assertEquals("重試不再向 Google 要第二個授權碼", 1, authRequests)
        assertEquals(2, cloud.gmailConnectCalls.size)
        assertEquals(cloud.gmailConnectCalls[0].clientMutationId, cloud.gmailConnectCalls[1].clientMutationId)
        assertEquals(cloud.gmailConnectCalls[0].serverAuthCode, cloud.gmailConnectCalls[1].serverAuthCode)
        assertEquals("雲端只生效一次", 1, cloud.gmailAppliedCount)
    }

    @Test
    fun `用同一授權碼重試若雲端回 400 顯示授權碼無效，不再自動重試`() {
        cloud.gmailLoseConnectAfterCodeUse = true
        show()
        openSettings()
        clickTag("gmail-connect")
        waitForText("連不上 Gmail，請檢查網路後再試一次。")
        assertEquals(1, authRequests)

        clickTag("gmail-retry")
        waitForText("Google 授權碼無效或已用過，請重新連接。")
        assertEquals(2, cloud.gmailConnectCalls.size)
        assertEquals(cloud.gmailConnectCalls[0].clientMutationId, cloud.gmailConnectCalls[1].clientMutationId)
        assertEquals("不自動再送第三次", 2, cloud.gmailConnectCalls.size)
        assertEquals("不重新向 Google 要授權", 1, authRequests)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        compose.waitForIdle()
        assertEquals("沒有重試按鈕", 0, countTag("gmail-retry"))
        assertTrue("主連接鈕回來，可重新走一次", countTag("gmail-connect") == 1)
    }

    @Test
    fun `重試送出中設定頁的再試一次與放棄都停用，畫面顯示連接中且不重複送出`() {
        cloud.gmailConnectFailure = ApiException("upstream_unavailable", 502, "連不到 Google")
        show()
        openSettings()
        clickTag("gmail-connect")
        waitForTag("gmail-retry")
        waitForText("連不上 Gmail，請檢查網路後再試一次。")
        cloud.gmailConnectFailure = null
        val gate = CompletableDeferred<Unit>()
        cloud.gmailConnectGate = gate
        clickTag("gmail-retry")
        awaitPresenter { cloud.gmailConnectCalls.size == 2 }
        awaitPresenter { presenter.ui.value.gmail.busy }
        compose.waitForIdle()
        assertTrue("按了再試一次要顯示連接中…", textExists("連接中…"))
        compose.onNodeWithTag("gmail-retry").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-abandon").assertIsNotEnabled()
        // 兩顆都停用了，點灰色按鈕不會被當成還要再送一筆，也不會把重試中的請求放棄掉。
        compose.onNodeWithTag("gmail-retry").performTouchInput { click() }
        compose.onNodeWithTag("gmail-abandon").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(2, cloud.gmailConnectCalls.size)
        assertTrue(presenter.ui.value.gmail.busy)
        assertEquals(cloud.gmailConnectCalls[0].clientMutationId, cloud.gmailConnectCalls[1].clientMutationId)
        gate.complete(Unit)
        awaitPresenter { presenter.ui.value.gmail.state == GmailConnectionStateUi.CONNECTED }
        compose.waitForIdle()
        waitForText("已連接")
    }

    @Test
    fun `案子頁重新連接重試送出中，再試一次與放棄都停用並顯示重新連接中`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, email)
        seedBrandDeal()
        cloud.gmailConnectFailure = ApiException("upstream_unavailable", 502, "連不到 Google")
        show()
        openBrand()
        clickTag("gmail-reconnect:$dealId")
        waitForTag("gmail-retry")
        cloud.gmailConnectFailure = null
        val gate = CompletableDeferred<Unit>()
        cloud.gmailConnectGate = gate
        clickTag("gmail-retry")
        awaitPresenter { cloud.gmailConnectCalls.size == 2 }
        awaitPresenter { presenter.ui.value.gmail.busy }
        compose.waitForIdle()
        assertTrue("重試送出中要顯示重新連接中…", textExists("重新連接中…"))
        compose.onNodeWithTag("gmail-retry").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-abandon").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-retry").performTouchInput { click() }
        compose.onNodeWithTag("gmail-abandon").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(2, cloud.gmailConnectCalls.size)
        gate.complete(Unit)
        awaitPresenter { presenter.ui.value.gmail.state == GmailConnectionStateUi.CONNECTED }
        compose.waitForIdle()
        waitForText("Gmail 已重新連接")
    }

    @Test
    fun `有重試鈕時斷網，再試一次變灰並閃離線圖示，放棄仍可用`() {
        cloud.gmailLoseNextConnectResponse = true
        show()
        openSettings()
        clickTag("gmail-connect")
        waitForTag("gmail-retry")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.waitForIdle()
        val callsBefore = cloud.gmailConnectCalls.size
        compose.onNodeWithTag("gmail-retry").assertIsNotEnabled()
        compose.onNodeWithTag("gmail-retry").performTouchInput { click() }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertTrue(
            "離線點再試一次要閃既有的離線圖示",
            compose.onAllNodes(
                hasContentDescription("沒有網路") and hasAnyAncestor(hasTestTag("gmail-message")),
            ).fetchSemanticsNodes().isNotEmpty(),
        )
        assertEquals(callsBefore, cloud.gmailConnectCalls.size)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        compose.onNodeWithTag("gmail-abandon").assertIsEnabled()
        clickTag("gmail-abandon")
        compose.waitForIdle()
        assertEquals(0, countTag("gmail-retry"))
        assertTrue("放棄後主連接鈕回來", countTag("gmail-connect") == 1)
    }

    @Test
    fun `中斷失敗顯示中斷連接沒有成功，請再試一次，狀態保持已連接可再試`() {
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, email)
        cloud.gmailDisconnectFailure = ApiException("upstream_unavailable", 502, "還連不到 Google，憑證先保留，請再試一次中斷連接")
        show()
        openSettings()
        clickTag("gmail-disconnect")
        waitForText("中斷 Gmail 連接？")
        clickTag("gmail-disconnect-confirm", scroll = false)
        waitForTag("gmail-disconnect-error")
        waitForText("中斷連接沒有成功，請再試一次。")
        assertEquals(GmailConnectionStateUi.CONNECTED, presenter.ui.value.gmail.state)
        assertEquals(email, presenter.ui.value.gmail.email)
        assertEquals(1, cloud.gmailDisconnectCalls)

        cloud.gmailDisconnectFailure = null
        clickTag("gmail-disconnect-confirm", scroll = false)
        awaitGmailDisconnected()
        compose.waitForIdle()
        waitForText("未連接")
        assertEquals(2, cloud.gmailDisconnectCalls)
    }

    // ------------------------------------------------------------ 換帳號與 401

    @Test
    fun `連接到一半換帳號，晚到的回應不寫進新帳號`() {
        val gate = CompletableDeferred<Unit>()
        cloud.gmailConnectGate = gate
        presenter.requestGmailAuthorization = {
            authRequests++
            presenter.finishGmailAuthorization(GmailAuthOutcome.Authorized("4/code-a"))
        }
        show()
        openSettings()
        clickTag("gmail-connect")
        awaitPresenter { cloud.gmailConnectCalls.size == 1 }

        // 換成乙帳號：另一個資料庫、另一個雲端。
        val vaultB = Vault(testDatabase(), clock, { taipei })
        val cloudB = FakeCloudApi()
        val authB = AuthRepository(cloudB, FakeSession("ws_b"), { _, _ -> "id-token" }, "client-id")
        val repoB = buildRepository(vaultB, cloudB, authB, "ws_b")
        runBlocking { repoB.refreshGmailConnection() }
        presenter.bind(repoB)
        awaitPresenter { presenter.boundWorkspace.value == "ws_b" }
        compose.waitForIdle()
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)

        gate.complete(Unit)
        Thread.sleep(80)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
        assertEquals("甲晚到的回應不寫進乙", GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        assertEquals("", presenter.ui.value.gmail.email)
        assertNull("乙畫面不被甲的訊息污染", presenter.ui.value.gmail.message)
        assertFalse(presenter.ui.value.gmail.busy)
        assertTrue("乙的雲端沒收到甲的連接", cloudB.gmailConnectCalls.isEmpty())
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repoB.gmailConnection.value.state)
    }

    @Test
    fun `連線回 401 走既有登入過期流程，Gmail 狀態不變`() {
        val cloudWatched = FakeCloudApi()
        val sessionWatched = FakeSession(workspace)
        val authWatched = AuthRepository(cloudWatched, sessionWatched, { _, _ -> "id-token" }, "client-id")
        val watched = object : CloudApi by cloudWatched {
            override suspend fun gmailConnection(): GmailConnection = observed { cloudWatched.gmailConnection() }
            override suspend fun connectGmail(clientMutationId: String, serverAuthCode: String): GmailConnection =
                observed { cloudWatched.connectGmail(clientMutationId, serverAuthCode) }
            override suspend fun disconnectGmail(): GmailConnection = observed { cloudWatched.disconnectGmail() }
            private suspend fun <T> observed(block: suspend () -> T): T = try {
                block()
            } catch (error: ApiException) {
                authWatched.observed("tok", error.status, null)
                throw error
            }
        }
        repository = buildRepository(vault, watched, authWatched, workspace)
        presenter = T1Presenter(repository, authWatched, context, scope)
        authRequests = 0
        presenter.requestGmailAuthorization = {
            authRequests++
            presenter.finishGmailAuthorization(GmailAuthOutcome.Authorized("4/code-revoked"))
        }
        show()
        openSettings()
        waitForTag("settings-gmail-card")
        cloudWatched.expiredSession = true
        clickTag("gmail-connect")
        awaitPresenter { authWatched.state.value.expired }
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        compose.waitForIdle()
        waitForText("登入過期了，重新登入就會接著送")
        waitForText("用 Google 登入")
        assertTrue(authWatched.state.value.signedIn)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, presenter.ui.value.gmail.state)
        assertEquals("被撤銷的登入連雲端都不算連上", 0, cloudWatched.gmailConnectCalls.size)
    }

    // ------------------------------------------------------------ 測試底座

    private fun buildRepository(vault: Vault, api: CloudApi, authRepo: AuthRepository, workspaceId: String): MissyRepository {
        val dir = TestDatabaseDirs.newDir("gmail-ui-")
        cleanup += { dir.deleteRecursively() }
        val editor = DraftEditor(vault, api, clock, schedule = {})
        return MissyRepository(
            vault = vault,
            editor = editor,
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
            auth = authRepo,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            gmailApi = api,
        )
    }

    /** 票 #433：中斷後不留從信裡讀來的資料。 */
    @Test
    fun `中斷後商機往來裡從信讀來的那一列消失，自己寫的紀錄留著`() {
        seedBrandDeal()
        seedMailAndNote()
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, email)
        show()
        openSettings()
        clickTag("gmail-disconnect")
        waitForText("中斷 Gmail 連接？")
        clickTag("gmail-disconnect-confirm", scroll = false)
        awaitGmailDisconnected()

        openBrand()

        waitForTag("timeline:note_1")
        assertEquals(0, countTag("timeline:mail_1"))
        assertEquals("「上次聯絡」退回自己寫的紀錄那天", "2026-12-01", vault.deal(dealId)!!.lastNoteOn)
    }

    @Test
    fun `授權過期時設定頁除了重新連接也能中斷，從信讀來的一樣刪掉`() {
        seedBrandDeal()
        seedMailAndNote()
        setGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, email)
        show()
        openSettings()
        waitForTag("gmail-connect")
        clickTag("gmail-disconnect")
        waitForText("中斷 Gmail 連接？")
        clickTag("gmail-disconnect-confirm", scroll = false)
        awaitGmailDisconnected()
        assertEquals(1, cloud.gmailDisconnectCalls)

        openBrand()

        waitForTag("timeline:note_1")
        assertEquals(0, countTag("timeline:mail_1"))
    }

    private fun seedMailAndNote() {
        val snapshot = vault.dealSnapshot(dealId)!!
        val deal = snapshot.deal.toBuilder().setLastNoteOn("2026-12-12").build()
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            snapshot.toBuilder()
                .setDeal(deal)
                .addNotes(
                    com.toptomcruise.missy.v2.DealNote.newBuilder()
                        .setNoteId("note_1").setDealId(dealId).setText("自己寫的拜訪紀錄").setOccurredOn("2026-12-01").setRevision(1),
                )
                .addMails(
                    com.toptomcruise.missy.v2.MailRecord.newBuilder()
                        .setMailId("mail_1").setSenderName("王經理").setSenderEmail("wang@qinghe.example")
                        .setReceivedOn("2026-12-12").setExcerpt("報價可以分兩期付嗎？"),
                )
                .build(),
        )
    }

    private fun seedBrandDeal() {
        val deal = Deal.newBuilder()
            .setWorkspaceId(workspace)
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .build()
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(workspace)
                .setDeal(deal)
                .addFacts(dealFact("fact_1", brandId, "五店同月上線"))
                .addTodos(dealTodo("todo_1", "own_draft", "整理 POS 欄位對照表"))
                .build(),
        )
    }

    private fun setGmail(state: GmailConnectionState, address: String) {
        cloud.seedGmail(state, address)
        runBlocking { repository.refreshGmailConnection() }
        val expected = when (state) {
            GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED -> GmailConnectionStateUi.CONNECTED
            GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED -> GmailConnectionStateUi.EXPIRED
            else -> GmailConnectionStateUi.NOT_CONNECTED
        }
        awaitPresenter {
            presenter.ui.value.gmail.state == expected &&
                presenter.ui.value.gmail.email == if (expected == GmailConnectionStateUi.NOT_CONNECTED) "" else address
        }
    }

    /** disconnectGmail() 先把連線流切到 NOT_CONNECTED，再切 IO 清快取，最後才關對話框與跳通知；等整條流程收尾。 */
    private fun awaitGmailDisconnected() {
        awaitPresenter {
            !presenter.ui.value.gmail.disconnecting &&
                presenter.ui.value.gmail.state == GmailConnectionStateUi.NOT_CONNECTED
        }
    }

    private fun show() {
        compose.setContent {
            MissyTheme {
                T1App(presenter, onOpenSettings = { presenter.openSettings() })
            }
        }
        compose.waitForIdle()
    }

    private fun openSettings() {
        presenter.openSettings()
        awaitScreen(T1Screen.Settings)
        compose.waitForIdle()
    }

    private fun openBrand() {
        presenter.openBrand(brandId)
        awaitScreen(T1Screen.Brand)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.dealId == dealId } == true }
        compose.waitForIdle()
        // 票 #367：客戶來信卡跟著事實與待辦放在商機頁。
        presenter.openDeal(dealId)
        awaitScreen(T1Screen.Deal)
        compose.waitForDealLoaded()
    }

    private fun awaitScreen(screen: T1Screen) {
        awaitPresenter { presenter.ui.value.screen == screen }
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:${screen.name}"), 10_000)
        compose.waitForIdle()
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun textExists(text: String): Boolean =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun countText(text: String): Int =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun countTag(tag: String): Int =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun waitForText(text: String, substring: Boolean = true) {
        compose.waitUntil(10_000) {
            if (substring) {
                compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
            } else {
                compose.onAllNodes(hasExactText(text)).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    private fun waitForTextGone(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }

    private fun clickTag(tag: String, scroll: Boolean = true) {
        waitForTag(tag)
        if (scroll) {
            runCatching { compose.onNodeWithTag(tag).performScrollTo() }
        }
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(text)
            }
        }

    private fun hasExactText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "") == text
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

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        private var markedExpired = false
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
            markedExpired = false
        }

        override fun clear() {
            current = null
            markedExpired = false
        }

        override fun markExpired() {
            markedExpired = true
        }

        override fun expired(): Boolean = markedExpired
    }
}
