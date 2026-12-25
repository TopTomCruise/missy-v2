package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.GmailConnection
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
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
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #60 手機半：Gmail 連接狀態、連接、中斷都只走 MissyRepository 的對外介面與假雲端。
 * 假雲端與正式雲端同一個冪等語義：同一個 client_mutation_id 回同一個結果、授權碼只用一次。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class GmailConnectionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-17T01:30:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val tempDirs = mutableListOf<java.io.File>()

    private lateinit var vault: Vault
    private lateinit var cloud: FakeCloudApi
    private lateinit var auth: AuthRepository
    private lateinit var session: FakeSession
    private lateinit var repository: MissyRepository

    private val workspace = "ws_test"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = testVault(clock, taipei)
        cloud = FakeCloudApi()
        session = FakeSession(workspace)
        auth = AuthRepository(cloud, session, { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(cloud, auth)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDirs.forEach { it.deleteRecursively() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ------------------------------------------------------------ 狀態

    @Test
    fun `別支手機中斷後，這支查到未連接就清掉快取的來信；授權過期不清`() = runBlocking {
        val deal = com.toptomcruise.missy.v2.Deal.newBuilder()
            .setWorkspaceId(workspace).setDealId("deal_1").setBrandId("brand_1").setShortName("五店擴點").setRevision(1).build()
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            com.toptomcruise.missy.v2.DealSnapshot.newBuilder()
                .setWorkspaceId(workspace)
                .setDeal(deal)
                .addMails(com.toptomcruise.missy.v2.MailRecord.newBuilder().setMailId("mail_1").setReceivedOn("2026-12-12"))
                .build(),
        )

        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, "tom@qinghe.example")
        repository.refreshGmailConnection()
        assertEquals("授權過期只是要重新連接", 1, vault.dealSnapshot("deal_1")!!.mailsCount)

        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED, "")
        repository.refreshGmailConnection()
        assertEquals(0, vault.dealSnapshot("deal_1")!!.mailsCount)
    }

    @Test
    fun `狀態端點三態照雲端顯示，未連接不帶 email`() = runBlocking {
        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED, "")
        assertTrue(repository.refreshGmailConnection())
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
        assertEquals("", repository.gmailConnection.value.email)

        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        assertTrue(repository.refreshGmailConnection())
        assertEquals(GmailConnectionStateUi.CONNECTED, repository.gmailConnection.value.state)
        assertEquals("tom@qinghe.example", repository.gmailConnection.value.email)

        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, "tom@qinghe.example")
        assertTrue(repository.refreshGmailConnection())
        assertEquals(GmailConnectionStateUi.EXPIRED, repository.gmailConnection.value.state)
        assertEquals("tom@qinghe.example", repository.gmailConnection.value.email)
        assertEquals("讀狀態不打連接端點", 0, cloud.gmailConnectCalls.size)
    }

    @Test
    fun `連線成功以雲端回傳為準，送出 client_mutation_id 與授權碼，不把授權碼寫進本機`() = runBlocking {
        cloud.gmailConnectedEmail = "tom@qinghe.example"
        val result = repository.connectGmail("4/server-auth-code-secret")
        assertTrue(result is GmailConnectResult.Connected)
        assertEquals("tom@qinghe.example", (result as GmailConnectResult.Connected).email)
        assertEquals(GmailConnectionStateUi.CONNECTED, repository.gmailConnection.value.state)
        assertEquals("tom@qinghe.example", repository.gmailConnection.value.email)

        val call = cloud.gmailConnectCalls.single()
        assertTrue("client_mutation_id 不可空白", call.clientMutationId.isNotBlank())
        assertEquals("4/server-auth-code-secret", call.serverAuthCode)
        assertTrue("授權碼只放記憶體，不寫進資料庫", vault.settings().values.none { "4/server-auth-code-secret" in it })
        assertTrue("連接不進離線佇列", vault.legacyWrites().isEmpty())
        assertFalse(repository.hasGmailRetry())
    }

    // ------------------------------------------------------------ 同一個 id 重送

    @Test
    fun `回應遺失重試同一個 client_mutation_id 與授權碼，雲端只生效一次`() = runBlocking {
        cloud.gmailLoseNextConnectResponse = true
        val first = repository.connectGmail("4/code-one")
        assertTrue(first is GmailConnectResult.Failed)
        assertEquals(GmailConnectFailure.NETWORK, (first as GmailConnectResult.Failed).failure)
        assertTrue("斷線可原碼重試", first.retryable)
        assertEquals("回應遺失時畫面不改成本地已連接", GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
        assertEquals("雲端其實已生效", 1, cloud.gmailAppliedCount)
        assertTrue(repository.hasGmailRetry())

        val retried = repository.retryGmailConnect()
        assertTrue(retried is GmailConnectResult.Connected)
        assertEquals(2, cloud.gmailConnectCalls.size)
        assertEquals("重送用同一個 client_mutation_id", cloud.gmailConnectCalls[0].clientMutationId, cloud.gmailConnectCalls[1].clientMutationId)
        assertEquals("重送用同一個授權碼，不再向 Google 要第二個", cloud.gmailConnectCalls[0].serverAuthCode, cloud.gmailConnectCalls[1].serverAuthCode)
        assertEquals("雲端只生效一次", 1, cloud.gmailAppliedCount)
        assertEquals(GmailConnectionStateUi.CONNECTED, repository.gmailConnection.value.state)
        assertFalse(repository.hasGmailRetry())
    }

    @Test
    fun `授權碼已被雲端用掉回 400，顯示授權碼無效且不再自動重試`() = runBlocking {
        cloud.gmailLoseConnectAfterCodeUse = true
        val first = repository.connectGmail("4/code-used")
        assertEquals(GmailConnectFailure.NETWORK, (first as GmailConnectResult.Failed).failure)
        assertTrue(repository.hasGmailRetry())

        val retried = repository.retryGmailConnect()
        assertTrue(retried is GmailConnectResult.Failed)
        assertEquals(GmailConnectFailure.INVALID_CODE, (retried as GmailConnectResult.Failed).failure)
        assertFalse("授權碼無效用完就收，不自動再送", retried.retryable)
        assertEquals(2, cloud.gmailConnectCalls.size)
        assertFalse(repository.hasGmailRetry())
        assertNull("放棄後沒有第三個授權碼可重試", repository.retryGmailConnect())
        assertEquals("不自動再打第三次", 2, cloud.gmailConnectCalls.size)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
    }

    // ------------------------------------------------------------ 拒絕與失敗

    @Test
    fun `少勾讀信權限雲端回未連接，不當成已連接`() = runBlocking {
        cloud.gmailReadScope = false
        val result = repository.connectGmail("4/code-no-scope")
        assertTrue(result is GmailConnectResult.Failed)
        val failed = result as GmailConnectResult.Failed
        assertEquals(GmailConnectFailure.MISSING_READ_SCOPE, failed.failure)
        assertFalse(failed.retryable)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
        assertEquals("", repository.gmailConnection.value.email)
        assertFalse(repository.hasGmailRetry())
    }

    @Test
    fun `不同 Google 帳號回 403，連線狀態不變`() = runBlocking {
        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, "tom@qinghe.example")
        assertTrue(repository.refreshGmailConnection())
        cloud.gmailConnectFailure = ApiException("forbidden", 403, "連接的 Google 帳號必須和登入 Missy 的是同一個")

        val result = repository.connectGmail("4/other-account")
        assertTrue(result is GmailConnectResult.Failed)
        val failed = result as GmailConnectResult.Failed
        assertEquals(GmailConnectFailure.WRONG_ACCOUNT, failed.failure)
        assertFalse(failed.retryable)
        assertEquals(GmailConnectionStateUi.EXPIRED, repository.gmailConnection.value.state)
        assertEquals("tom@qinghe.example", repository.gmailConnection.value.email)
        assertFalse(repository.hasGmailRetry())
    }

    // ------------------------------------------------------------ 中斷

    @Test
    fun `中斷打雲端 DELETE 並以雲端回傳為準，重送結果一致`() = runBlocking {
        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        assertTrue(repository.refreshGmailConnection())

        val result = repository.disconnectGmail()
        assertEquals(GmailDisconnectResult.Disconnected, result)
        assertEquals(1, cloud.gmailDisconnectCalls)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
        assertEquals("", repository.gmailConnection.value.email)
        assertTrue("中斷不進離線佇列", vault.legacyWrites().isEmpty())

        // 重送：雲端已經沒有憑證也回未連接，手機結果一致。
        assertEquals(GmailDisconnectResult.Disconnected, repository.disconnectGmail())
        assertEquals(2, cloud.gmailDisconnectCalls)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
    }

    @Test
    fun `中斷失敗保留已連接狀態可再試`() = runBlocking {
        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        assertTrue(repository.refreshGmailConnection())
        cloud.gmailDisconnectFailure = ApiException("upstream_unavailable", 502, "還連不到 Google，憑證先保留，請再試一次中斷連接")

        val failed = repository.disconnectGmail()
        assertTrue(failed is GmailDisconnectResult.Failed)
        assertEquals(GmailConnectionStateUi.CONNECTED, repository.gmailConnection.value.state)
        assertEquals("tom@qinghe.example", repository.gmailConnection.value.email)
        assertEquals(1, cloud.gmailDisconnectCalls)

        cloud.gmailDisconnectFailure = null
        assertEquals(GmailDisconnectResult.Disconnected, repository.disconnectGmail())
        assertEquals(2, cloud.gmailDisconnectCalls)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
    }

    // ------------------------------------------------------------ 競態、別台、401

    @Test
    fun `晚到的背景查詢不蓋掉剛完成的連接`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var getCalls = 0
        val staleGet = object : CloudApi by cloud {
            override suspend fun gmailConnection(): GmailConnection {
                getCalls++
                gate.await()
                return GmailConnection.newBuilder()
                    .setState(GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED)
                    .build()
            }
        }
        val repo = buildRepository(staleGet, auth)
        cloud.gmailConnectedEmail = "tom@qinghe.example"

        val refresh = async(Dispatchers.IO) { repo.refreshGmailConnection() }
        while (getCalls == 0) Thread.sleep(5)
        val connected = repo.connectGmail("4/code-race")
        assertTrue(connected is GmailConnectResult.Connected)
        gate.complete(Unit)
        assertFalse("舊的查詢結果不採用", refresh.await())
        assertEquals(GmailConnectionStateUi.CONNECTED, repo.gmailConnection.value.state)
        assertEquals("tom@qinghe.example", repo.gmailConnection.value.email)
    }

    @Test
    fun `別台裝置先改了，重新查詢以雲端為準`() = runBlocking {
        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        assertTrue(repository.refreshGmailConnection())
        assertEquals(GmailConnectionStateUi.CONNECTED, repository.gmailConnection.value.state)

        cloud.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED, "")
        assertTrue(repository.refreshGmailConnection())
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repository.gmailConnection.value.state)
        assertEquals("不在本機留舊 email", "", repository.gmailConnection.value.email)
    }

    @Test
    fun `已撤銷的登入回 401，走既有過期登入流程且狀態不變`() = runBlocking {
        cloud.expiredSession = true
        val watched = object : CloudApi by cloud {
            override suspend fun gmailConnection(): GmailConnection = observed { cloud.gmailConnection() }
            override suspend fun connectGmail(clientMutationId: String, serverAuthCode: String): GmailConnection =
                observed { cloud.connectGmail(clientMutationId, serverAuthCode) }
            override suspend fun disconnectGmail(): GmailConnection = observed { cloud.disconnectGmail() }
            private suspend fun <T> observed(block: suspend () -> T): T = try {
                block()
            } catch (error: ApiException) {
                auth.observed("tok", error.status, null)
                throw error
            }
        }
        val repo = buildRepository(watched, auth)

        val result = repo.connectGmail("4/code-revoked")
        assertTrue(result is GmailConnectResult.Failed)
        assertEquals(GmailConnectFailure.UNAUTHORIZED, (result as GmailConnectResult.Failed).failure)
        assertFalse(result.retryable)
        assertTrue("既有過期記號", auth.state.value.expired)
        assertTrue("過期不是登出", auth.state.value.signedIn)
        assertEquals(workspace, auth.state.value.workspaceId)
        assertEquals(GmailConnectionStateUi.NOT_CONNECTED, repo.gmailConnection.value.state)
        assertEquals("被撤銷的登入連雲端都不算連上", 0, cloud.gmailConnectCalls.size)
    }

    // ------------------------------------------------------------ 測試底座

    private fun buildRepository(api: CloudApi, authRepo: AuthRepository): MissyRepository {
        val dir = TestDatabaseDirs.newDir("gmail-data-")
        tempDirs += dir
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
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = authRepo,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            gmailApi = api,
        )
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
        var markedExpired = false
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }

        override fun markExpired() {
            markedExpired = true
        }

        override fun expired(): Boolean = markedExpired
    }
}
