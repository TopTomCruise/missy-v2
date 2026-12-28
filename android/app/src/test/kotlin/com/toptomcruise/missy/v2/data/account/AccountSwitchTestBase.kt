package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.guardingLockOrder
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.editLetterField
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.upload.ProcessingWorker
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.auth.SessionWatch
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.GoogleSession
import com.toptomcruise.missy.v2.data.net.TokenProvider
import kotlinx.coroutines.cancelAndJoin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 換帳號的共同測試大廳：真的 AppContainer／Accounts／Vault／DraftEditor／LegacyWriteDrain，
 * 只有三個 Android 邊界換成測試替身：session 儲存、雲端（[ReferenceCloud]）、SQLite 驅動。
 *
 * 驗收只從兩邊看：Repository 對外讀寫（首頁／草稿／佇列），以及雲端實際收到的請求（身分與 id）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
abstract class AccountSwitchTestBase {
    protected val context: Application = ApplicationProvider.getApplicationContext()
    protected val clock = FixedClock(1_766_000_000_000L)
    protected val session = TestSession()

    /** 同一個帳號的雲端跨登出／登入都留著：回執與事實是伺服器端的東西。 */
    private val clouds = mutableMapOf<String, RecordingCloud>()

    /** 斷線：雲端直接回網路錯誤，佇列留著等下一次連線。 */
    protected var offline: Boolean = false

    /** 送出佇列什麼時候要跑（正式路徑是 WorkManager）；測試只記下來，需要時自己叫。 */
    protected val flushRequests = mutableListOf<Long>()

    /** 登入生命週期叫醒背景同步的原因（正式路徑排真的 WorkManager）：測試記下來驗「保留還是重排、為什麼」。 */
    protected val wakeRequests = mutableListOf<SyncWake>()

    /** 同一個資料庫檔在同一個測試裡只建一次表；跨 AppContainer 沿用同一個檔案。 */
    private val created: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    /** 每個測試自己的資料庫目錄：Robolectric 同一個 JVM 的資料目錄是共用的。 */
    protected val databaseDir: java.io.File = TestDatabaseDirs.newDir("account-")

    /** 正式路徑用系統時鐘與時區；要驗提醒時間的測試換成固定的，其他測試不受影響。 */
    protected open val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = com.toptomcruise.missy.v2.data.time.Clock.System
    protected open val appZone: java.time.ZoneId get() = java.time.ZoneId.systemDefault()
    /** 票 #339：預設跟正式 App 一樣；驗「只標記」行為的測試換掉。 */
    protected open val appCallSkipMode: com.toptomcruise.missy.v2.data.judgement.CallSkipMode
        get() = com.toptomcruise.missy.v2.data.judgement.CallSkipMode.CURRENT

    /** 對照表也每個測試從乾淨的開始。 */
    protected val accountPrefs by lazy {
        context.getSharedPreferences("missy_accounts_test", android.content.Context.MODE_PRIVATE).also {
            it.edit().clear().commit()
        }
    }

    /** 手機上通知是誰的：跟帳號對照表一樣，每個測試從乾淨的開始。 */
    protected val surfacePrefs by lazy {
        context.getSharedPreferences("missy_surfaces_test", android.content.Context.MODE_PRIVATE).also {
            it.edit().clear().commit()
        }
    }

    /** 「上一次切換做到一半」＝紀錄停在切換中（模擬收完之前被系統殺掉）。 */
    protected fun simulateKilledMidSwitch() {
        com.toptomcruise.missy.v2.data.platform.SurfaceOwnership(surfacePrefs).markSwitching()
    }

    protected class TestSession(var saved: SessionPair? = null) : SessionAccess {
        /** 過期只是記號，跟真的 [com.toptomcruise.missy.v2.data.auth.SessionStore] 一樣配著登入換。 */
        var markedExpired = false
        val pendingRevocations = mutableMapOf<String, String>()
        val activeRevokeCredentials = mutableMapOf<String, String>()
        val pendingRevokeCredentials = mutableMapOf<String, String>()

        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
            markedExpired = false
        }

        override fun clear() {
            saved = null
            markedExpired = false
        }

        override fun markExpired() {
            markedExpired = true
        }

        override fun expired(): Boolean = markedExpired
        override fun pendingPushRevocations(): Map<String, String> = pendingRevocations.toMap()
        override fun savePendingPushRevocation(workspaceId: String, token: String) {
            pendingRevocations[workspaceId] = token
        }
        override fun clearPendingPushRevocation(workspaceId: String, token: String) {
            if (pendingRevocations[workspaceId] == token) pendingRevocations.remove(workspaceId)
        }
        override fun pushRevokeCredentials(): Map<String, String> = activeRevokeCredentials.toMap()
        override fun savePushRevokeCredential(workspaceId: String, credential: String) {
            activeRevokeCredentials[workspaceId] = credential
        }
        override fun clearPushRevokeCredential(workspaceId: String, credential: String) {
            if (activeRevokeCredentials[workspaceId] == credential) activeRevokeCredentials.remove(workspaceId)
        }
        override fun pendingPushRevokeCredentials(): Map<String, String> = pendingRevokeCredentials.toMap()
        override fun savePendingPushRevokeCredential(workspaceId: String, credential: String) {
            pendingRevokeCredentials[workspaceId] = credential
        }
        override fun clearPendingPushRevokeCredential(workspaceId: String, credential: String) {
            if (pendingRevokeCredentials[workspaceId] == credential) pendingRevokeCredentials.remove(workspaceId)
        }
    }

    /** 雲端收到的每一筆請求都留下「哪一個帳號的連線、帶誰的 token」。 */
    protected data class Received(val workspaceId: String, val token: String?, val clientMutationId: String)

    /** 雲端收到的每一段錄音：帶著誰的身分、哪一場的第幾段。 */
    protected data class Upload(val workspaceId: String, val token: String?, val recordingId: String, val index: Int)

    /** 票 #415：雲端收到的每一次「刪掉這場私人通話」。 */
    protected data class Deletion(
        val token: String,
        val recordingId: String,
        val deletionId: String,
        val workspaceId: String,
        val entityId: String,
        val scope: com.toptomcruise.missy.v2.DraftDeletionScope =
            com.toptomcruise.missy.v2.DraftDeletionScope.DRAFT_DELETION_SCOPE_UNSPECIFIED,
        val path: String = "",
    )

    /** 票 #233：雲端判斷端點收到的第一段音檔與帳號憑證。 */
    protected data class CloudJudgement(val recordingId: String, val token: String, val audio: ByteArray)

    protected inner class RecordingCloud(
        val workspaceId: String,
        private val tokens: TokenProvider,
        /** 真的 ApiClient 在同一個邊界做的事：帶登入的請求回來就回報（延長或 401）。 */
        private val sessions: SessionWatch,
        val reference: ReferenceCloud = ReferenceCloud(),
        val received: MutableList<Received> = mutableListOf(),
        val uploads: MutableList<Upload> = mutableListOf(),
        val drafts: MutableList<Received> = mutableListOf(),
        val judgements: MutableList<CloudJudgement> = mutableListOf(),
        val deletions: MutableList<Deletion> = mutableListOf(),
        /** 每一次整理草稿帶的「撤銷哪一次刪除」（票 #415）；沒帶是空字串。 */
        val revocations: MutableList<String> = mutableListOf(),
    ) : CloudApi by reference {
        /** 下一次刪私人通話要丟的錯（雲端還沒部署、回應不見了）。 */
        var deletionFailure: ApiException? = null

        override suspend fun deletePrivateDraft(recordingId: String, bodyJson: String): Receipt =
            recordDeletion(recordingId, bodyJson, "private-deletion")

        override suspend fun deleteDraft(recordingId: String, bodyJson: String): Receipt =
            recordDeletion(recordingId, bodyJson, "draft-deletion")

        private suspend fun recordDeletion(recordingId: String, bodyJson: String, route: String): Receipt = request { token ->
            val request = com.toptomcruise.missy.v2.DeletePrivateDraft.newBuilder()
                .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(bodyJson, it) }.build()
            val mutation = request.mutation
            deletions += Deletion(
                token, recordingId, mutation.clientMutationId, mutation.workspaceId, mutation.entityId,
                request.scope, "/v1/recordings/$recordingId/$route",
            )
            deletionFailure?.let { throw it }
            Receipt.newBuilder().setWorkspaceId(mutation.workspaceId).setMutation(mutation).build()
        }

        /** 雲端真的套用了變更的 id（待查、信稿、待辦都算）；同一個 id 兩次就是套用兩次。 */
        val applied: List<String> get() = reference.appliedIds

        /** 回應還沒回來的閘門：測試用它把「已送出、還沒回來」的空檔拉長。 */
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        /** 整理草稿的閘門：甲的在路上，換成乙之後才回來（這一段是「回來才貼通知」的關鍵）。 */
        var draftGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        /** 下一次整理草稿要丟的錯（額度用完、模型拒絕）。 */
        var draftFailure: ApiException? = null

        /** 雲端真的開始整理草稿的那一刻：測試用它確認「產生草稿時每一段都已經傳好」。 */
        var beforeDraft: (() -> Unit)? = null

        /** 雲端說這個登入過期了：所有帶登入的請求都回 401（PR #41 之後真的會這樣）。 */
        var expiredSession = false

        /** 登出所有裝置：真的送出幾次、途中閘門、失敗與 401 的假回應。 */
        var logoutAllCalls = 0
        var logoutAllGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var logoutAllFailure: ApiException? = null
        var logoutAllUnauthorized = false

        override suspend fun logoutAll() {
            logoutAllCalls++
            request { token ->
                logoutAllGate?.await()
                if (logoutAllUnauthorized) throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "unauthorized")
                logoutAllFailure?.let { throw it }
                revokeAllSessions()
            }
        }

        /** 另一台裝置按下登出所有裝置：這個帳號先前發出的登入全部失效。 */
        fun revokeAllSessions() {
            expiredSession = true
            reference.fallback.expiredSession = true
        }

        /**
         * 跟真的 [com.toptomcruise.missy.v2.data.net.ApiClient] 同一個邊界：帶登入的請求送出前先拿定
         * 這一次的 token，回應回來就回報（成功＝雲端可能帶新登入，401＝這一個登入過期）；
         * 拿不到這一組的 token 就根本沒送出去，也就沒什麼好回報的。
         */
        private suspend fun <T> request(block: suspend (token: String) -> T): T {
            val token = tokens.sessionToken()
                ?: throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "目前不是這個帳號")
            try {
                if (offline) throw ApiException(ApiException.CODE_NETWORK, 0, "連不上")
                // 雲端說這個登入過期了：帶著它也還是 401，什麼都不套用。
                if (token != "token_$workspaceId" || expiredSession || reference.fallback.expiredSession) {
                    throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "unauthorized")
                }
                val value = block(token)
                sessions.observed(token, 200, null)
                return value
            } catch (failure: ApiException) {
                sessions.observed(token, failure.status, null)
                throw failure
            }
        }

        override suspend fun uploadSegment(
            recordingId: String,
            index: Int,
            audio: ByteArray,
            startMs: Long,
            endMs: Long,
            localDigest: String,
            rememberedTermsHeader: String,
            draftContext: com.toptomcruise.missy.v2.data.net.UploadDraftContext?,
        ): com.toptomcruise.missy.v2.SegmentUploadResponse = request { token ->
            uploads += Upload(workspaceId, token, recordingId, index)
            reference.uploadSegment(recordingId, index, audio, startMs, endMs, localDigest, rememberedTermsHeader, draftContext)
        }

        override suspend fun createDraft(
            recordingId: String,
            brandId: String,
            transcript: List<com.toptomcruise.missy.v2.TranscriptSegment>,
            startedAtMs: Long,
            timezone: String,
            durationMs: Long,
            segmentCount: Int,
            missingRanges: List<com.toptomcruise.missy.v2.TimeRange>,
            rememberedTerms: List<String>,
            revokePrivateDeletionId: String,
            dealId: String,
        ): com.toptomcruise.missy.v2.Draft = request { token ->
            drafts += Received(workspaceId, token, recordingId)
            revocations += revokePrivateDeletionId
            beforeDraft?.invoke()
            draftFailure?.let { throw it }
            draftGate?.await()
            reference.createDraft(
                recordingId, brandId, transcript, startedAtMs, timezone, durationMs, segmentCount, missingRanges,
                rememberedTerms,
            )
        }

        override suspend fun getDraft(draftId: String): com.toptomcruise.missy.v2.Draft = request {
            reference.fallback.getDraftCalls++
            reference.fallback.getDraftGate?.await()
            reference.getDraft(draftId)
        }

        override suspend fun judgeCall(
            recordingId: String,
            audio: ByteArray,
        ): com.toptomcruise.missy.v2.CallJudgementResponse = request { token ->
            judgements += CloudJudgement(recordingId, token, audio)
            reference.judgeCall(recordingId, audio)
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt = request { token ->
            received += Received(workspaceId, token, mutation.clientMutationId)
            gate?.await()
            reference.sendMutation(mutation)
        }

        /** 等到雲端真的開始整理這一場（已在路上）。 */
        fun awaitDraftRequest(recordingId: String) {
            repeat(400) {
                if (drafts.any { it.clientMutationId == recordingId }) return
                Thread.sleep(5)
            }
            error("雲端沒有開始整理 $recordingId")
        }

        /** 等到雲端真的收到這一筆（已在路上）。 */
        fun awaitReceived(clientMutationId: String) {
            repeat(400) {
                if (received.any { it.clientMutationId == clientMutationId }) return
                Thread.sleep(5)
            }
            error("雲端沒有收到 $clientMutationId")
        }
    }

    /** 正式路徑只有 Google 那條；測試用 idToken 決定這次登入換回哪個帳號。 */
    private val loginCloud: CloudApi = object : CloudApi by FakeCloudApi() {
        override suspend fun googleSession(idToken: String): GoogleSession {
            val workspace = idToken.removePrefix("sign:")
            // 重新登入換到的是新的登入：舊登入（含所有裝置撤銷）不再擋這一個新登入。
            clouds[workspace]?.let { cloud ->
                cloud.expiredSession = false
                cloud.reference.fallback.expiredSession = false
            }
            return GoogleSession(token = "token_$workspace", workspaceId = workspace)
        }
    }

    /** 真的 WorkManager 用的執行緒池：測試結束要收掉。 */
    private val realExecutors = mutableListOf<java.util.concurrent.ExecutorService>()

    /** 這次測試開過的資料庫連線：重開 App 時上一個 process 的連線不會還在。 */
    private val openDrivers: MutableList<app.cash.sqldelight.db.SqlDriver> =
        java.util.Collections.synchronizedList(mutableListOf())

    /** 一次「App 啟動」：同一個測試裡再建一個就是重開，session 與資料庫檔都留著。 */
    /** 上一次「App 啟動」的 container：重開與測試結束都要先停掉它的背景協程。 */
    private var running: AppContainer? = null

    protected fun launchApp(): AppContainer = launchApp(
        scheduleFlush = { delayMs -> flushRequests += delayMs },
        wakeSync = { reason -> wakeRequests += reason },
    )

    /**
     * 開一次 App，但背景排程走真的 WorkManager（[com.toptomcruise.missy.v2.data.draft.MutationScheduler]）：
     * 驗「重開不重複排、切回不漏」要看真的佇列（保留還是換掉），不是只看有沒有叫。
     */
    protected fun launchAppWithRealSync(): AppContainer = launchApp(
        scheduleFlush = { delayMs ->
            com.toptomcruise.missy.v2.data.draft.MutationScheduler.schedule(context, delayMs)
        },
        wakeSync = { reason ->
            com.toptomcruise.missy.v2.data.draft.MutationScheduler.wake(context, reason)
        },
    )

    protected fun launchApp(scheduleFlush: (Long) -> Unit, wakeSync: (SyncWake) -> Unit): AppContainer {
        // 重開 App＝上一個 process 真的結束：先停它的 scope，再關連線、刪暫存檔。
        stopRunningApp()
        openDrivers.toList().forEach { runCatching { it.close() } }
        openDrivers.clear()
        return buildApp(scheduleFlush, wakeSync).also { running = it }
    }

    private fun stopRunningApp() {
        val previous = running ?: return
        running = null
        kotlinx.coroutines.runBlocking {
            val job: kotlinx.coroutines.Job? = previous.scope.coroutineContext[kotlinx.coroutines.Job]
            job?.cancelAndJoin()
        }
    }

    private fun buildApp(
        scheduleFlush: (Long) -> Unit,
        wakeSync: (SyncWake) -> Unit,
    ): AppContainer = AppContainer(
        context = context,
        session = session,
        authApi = loginCloud,
        // 每一組拿到的是「帶自己那一組 TokenProvider」的連線；重開時換成新的 provider，
        // 但雲端收到的紀錄與伺服器端事實沿用，所以「換帳號後誰送了什麼」看得到全部。
        apiFor = { workspaceId, tokens, sessions ->
            val previous = clouds[workspaceId]
            RecordingCloud(
                workspaceId = workspaceId,
                tokens = tokens,
                sessions = sessions,
                reference = previous?.reference ?: referenceFor(workspaceId),
                received = previous?.received ?: mutableListOf(),
                uploads = previous?.uploads ?: mutableListOf(),
                drafts = previous?.drafts ?: mutableListOf(),
                judgements = previous?.judgements ?: mutableListOf(),
                deletions = previous?.deletions ?: mutableListOf(),
                revocations = previous?.revocations ?: mutableListOf(),
            ).also { clouds[workspaceId] = it }
        },
        openDatabase = ::openedDatabase,
        openExistingDatabase = ::openedDatabase,
        accountFiles = AccountDatabases(accountPrefs, databaseDir, ::legacyWorkspaceOf),
        scheduleFlush = scheduleFlush,
        wakeSync = wakeSync,
        googleToken = { _, idToken -> idToken },
        clock = appClock,
        zone = { appZone },
        surfaceOwnership = com.toptomcruise.missy.v2.data.platform.SurfaceOwnership(surfacePrefs),
        callSkipMode = appCallSkipMode,
    )

    /**
     * 這個帳號的雲端紀錄。還沒登入過就先用一個拿不到 token 的；第一次啟動那一組時
     * [launchApp] 會換成帶真的 [TokenProvider] 的那一個（紀錄沿用，不會整場鎖在拿不到 token）。
     */
    protected fun cloud(workspaceId: String): RecordingCloud = clouds.getOrPut(workspaceId) {
        RecordingCloud(
            workspaceId,
            TokenProvider { null },
            SessionWatch { _, _, _ -> },
            reference = referenceFor(workspaceId),
        )
    }

    /** 每個帳號的伺服器事實用自己的 id：兩個帳號的模型才不會撞在一起、斷言才有意義。 */
    protected fun referenceFor(workspaceId: String): ReferenceCloud = ReferenceCloud(
        draftId = "draft_$workspaceId",
        pendingId = "pending_$workspaceId",
        letterId = "letter_$workspaceId",
    )

    /** 測試跑完把自己開的暫存資料夾刪掉，不在系統暫存區留下一批 `missy-*`。 */
    /**
     * 每個測試重新初始化一次官方的測試 WorkManager：真的佇列、真的 WorkDatabase，
     * 內部工作都在呼叫執行緒上跑完，查詢不會卡在背景執行緒；工作本身要測試自己叫才會跑。
     */
    @org.junit.Before
    fun startWorkManager() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            androidx.work.Configuration.Builder()
                .setExecutor(androidx.work.testing.SynchronousExecutor())
                .setTaskExecutor(androidx.work.testing.SynchronousExecutor())
                .build(),
        )
    }

    /**
     * 手機覺得自己有網路：連網動作的入口會問這個（票 #107）。要模擬斷線用 [offline]，
     * 那是雲端那一側的失敗注入，跟「手機現在有沒有連線」是兩件事。
     */
    @org.junit.Before
    fun networkOnline() {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        val shadow = org.robolectric.Shadows.shadowOf(manager)
        shadow.setActiveNetworkInfo(
            org.robolectric.shadows.ShadowNetworkInfo.newInstance(
                android.net.NetworkInfo.DetailedState.CONNECTED,
                android.net.ConnectivityManager.TYPE_WIFI,
                0,
                true,
                true,
            ),
        )
        manager.activeNetwork?.let { network ->
            val capabilities = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
            org.robolectric.Shadows.shadowOf(capabilities)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            org.robolectric.Shadows.shadowOf(capabilities)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadow.setNetworkCapabilities(network, capabilities)
        }
    }

    @org.junit.Before
    fun allowNotificationsBeforeEachTest() = allowNotifications()

    @org.junit.After
    fun removeTemporaryDatabases() {
        offline = false
        realExecutors.forEach { runCatching { it.shutdownNow() } }
        realExecutors.clear()
        // 先停掉背景協程（還開著資料庫的就是它們），再關連線、盡量刪掉資料夾。
        stopRunningApp()
        // testFileDriver 全庫共用一條連線，close() 會把背景執行緒用過的那一條也一起關掉。
        openDrivers.toList().forEach { runCatching { it.close() } }
        openDrivers.clear()
        // 盡量刪；Windows 上別的工具還鎖著時刪不掉，下次整套測試開始前會清掉。
        TestDatabaseDirs.release(databaseDir)
    }

    /** 測試自己要先做一份「舊版那一個檔」時也走同一個入口，才不會重複建表。 */
    protected fun database(name: String): MissyDatabase = openedDatabase(name).database

    /** 連線由這個測試統一關（[removeTemporaryDatabases]），所以這裡的 close 是空的。 */
    protected fun openedDatabase(name: String): OpenedDatabase {
        val file = java.io.File(databaseDir, name)
        val driver = com.toptomcruise.missy.v2.data.testFileDriver(file)
        openDrivers += driver
        if (created.add(name)) MissyDatabase.Schema.create(driver).value
        return OpenedDatabase(MissyDatabase(driver.guardingLockOrder())) {}
    }

    /** 走真的登入路徑（AuthRepository → session → Accounts 換組），再等新的一組接上。 */
    protected fun AppContainer.signIn(workspace: String) {
        val failure = kotlinx.coroutines.runBlocking { auth.signInWithGoogle { "sign:$workspace" } }
        assertNull("登入 $workspace 不該失敗：$failure", failure)
        awaitAccount(workspace)
    }

    protected fun AppContainer.awaitAccount(workspace: String?) {
        // 換組是背景流程：冷啟動第一次登入可能要幾秒（開資料庫、建 Repository）。
        // 每次也把主執行緒排隊的工作跑完（Robolectric 的 looper 是暫停的）。
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(1000) {
            main.idle()
            if (account?.workspaceId == workspace) {
                // 換組的尾巴（排重排、重算提醒、收掉舊的通知）在鎖裡；重排是背景的，
                // 要另外等它自己做完，不然測試接著種資料時尾巴才看到、多排一個工作。
                accounts.resync()
                kotlinx.coroutines.runBlocking { account?.awaitResume() }
                return
            }
            Thread.sleep(10)
        }
        assertEquals("目前帳號沒有換過去", workspace, account?.workspaceId)
    }

    protected fun AppContainer.signedOut() {
        auth.signOut()
        awaitAccount(null)
    }

    /** 目前這一組；沒換過去就讓測試紅在那一行，不要後面才炸。 */
    protected fun AppContainer.currentAccount(): AccountData =
        requireNotNull(account) { "目前沒有帳號那一組" }

    /** 一份真的草稿（伺服器版的待查、待辦、信稿各一）寫進這一組的 Vault：走真的 Repository 改它。 */
    protected fun seedServerDraft(account: AccountData): com.toptomcruise.missy.v2.Draft {
        val draft = cloud(account.workspaceId).reference.serverDraft()
        account.vault.saveDraft(draft)
        return draft
    }

    /** 這一組自己的雲端紀錄。 */
    protected fun AccountData.received(): List<Received> = cloud(workspaceId).received

    /** 甲的三種修改動線都走真的 Repository：待查回答、待辦、信稿（都是連網送出，票 #112）。 */
    protected fun editThreeThings(account: AccountData, pendingId: String, todoId: String, letterId: String): List<String> {
        // 直接走資料層的連網入口：按下時判斷得出「現在有網路」，送出時才由雲端決定成功或失敗。
        val ids = listOfNotNull(
            account.draftEditor.startOnlinePendingAnswer(
                pendingId,
                com.toptomcruise.missy.v2.PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                "甲補的內容",
                onlineNow = true,
            ),
            account.draftEditor.startOnlineTodoAction(
                todoId,
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY,
                replyText = "這週五前",
                onlineNow = true,
            ),
            account.draftEditor.startOnlineLetterAction(
                letterId,
                com.toptomcruise.missy.v2.data.draft.LetterActionKind.SUBJECT,
                text = "甲改的主旨",
                onlineNow = true,
            ),
        )
        assertEquals("三種修改都要收得下來", 3, ids.size)
        return ids
    }

    /** 4 秒復原窗過了才輪到送出（正式路徑是 Worker）。 */
    protected fun advanceWindow() {
        clock.now += com.toptomcruise.missy.v2.data.draft.UndoWindow.WINDOW_MS
    }

    /** 這一組的送出工作：三種動作都送一輪（斷線時各自失敗、停在等重試）。 */
    protected suspend fun AccountData.flushEdits() {
        repository.flushOnlineDecisions()
        repository.flushOnlineTodoActions()
        repository.flushOnlineLetterActions()
    }

    /** 還留在記憶體裡的那幾筆（等復原或等重試）：只有記憶體裡有，資料庫沒有佇列列。 */
    protected fun AccountData.heldEdits(ids: Collection<String>): Set<String> = ids.filter { id ->
        draftEditor.onlineTodoActionById(id) != null ||
            draftEditor.onlinePendingAnswer(id) != null ||
            draftEditor.onlineLetterActionById(id) != null
    }.toSet()

    /** 使用者按重試：同一個 client_mutation_id 再送一次（雲端冪等）。 */
    protected suspend fun AccountData.retryHeld(id: String): Boolean = when {
        draftEditor.onlineTodoActionById(id) != null -> draftEditor.retryOnlineTodoAction(id)
        draftEditor.onlinePendingAnswer(id) != null -> draftEditor.retryOnlinePendingAnswer(id)
        draftEditor.onlineLetterActionById(id) != null -> draftEditor.retryOnlineLetterAction(id)
        else -> false
    }

    /** 還停在等重試的那幾筆（畫面看得到重試圖示）：只有記憶體裡有，資料庫沒有佇列列。 */
    protected fun AccountData.heldForRetry(ids: Collection<String>): Set<String> = ids.filter { id ->
        listOfNotNull(
            draftEditor.onlineTodoActionById(id)?.phase,
            draftEditor.onlinePendingAnswer(id)?.phase,
            draftEditor.onlineLetterActionById(id)?.phase,
        ).any { it == com.toptomcruise.missy.v2.data.draft.OnlineActionPhase.FAILED }
    }.toSet()

    /**
     * 測試的 JDBC driver 是每個執行緒各一條連線（正式環境的 AndroidSqliteDriver 共用一條、內部排隊），
     * 背景提醒與測試執行緒同時寫同一個檔時會拿到 SQLITE_BUSY：這不是產品行為，重試到它讓開。
     */
    protected suspend fun <T> retryBusy(block: suspend () -> T): T {
        var last: java.sql.SQLException? = null
        repeat(40) {
            try {
                return block()
            } catch (busy: java.sql.SQLException) {
                if (busy.message?.contains("SQLITE_BUSY") != true) throw busy
                last = busy
                kotlinx.coroutines.delay(50)
            }
        }
        throw last ?: IllegalStateException("retryBusy 沒有結果")
    }

    // ---------------------------------------------------------------- 系統那一側（真的通知、鬧鐘、WorkManager）

    protected val notificationManager: android.app.NotificationManager
        get() = context.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as android.app.NotificationManager

    /** 通知列上現在有哪幾則；換帳號之後只看得到目前帳號的。 */
    protected fun posted(): List<android.app.Notification> =
        org.robolectric.Shadows.shadowOf(notificationManager).allNotifications

    /** 系統裡排著的鬧鐘（整支手機的提醒只有一個）。 */
    protected fun alarms(): List<org.robolectric.shadows.ShadowAlarmManager.ScheduledAlarm> =
        org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms

    /** 貼出的是誰的通知：草稿通知帶 draft_id，到期提醒帶 todo_id。 */
    protected fun android.app.Notification.notificationOwners(): List<String> =
        listOfNotNull(
            org.robolectric.Shadows.shadowOf(contentIntent).savedIntent?.getStringExtra(
                com.toptomcruise.missy.v2.data.platform.DraftNotifier.EXTRA_DRAFT_ID,
            ),
            org.robolectric.Shadows.shadowOf(contentIntent).savedIntent?.getStringExtra(
                com.toptomcruise.missy.v2.data.platform.ReminderNotifier.EXTRA_TODO_ID,
            ),
        )

    protected fun allowNotifications() {
        org.robolectric.Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * 一場結束了、還沒傳完的錄音：每個段各一列，音檔寫在測試資料夾裡。
     * 已轉好的段留一行逐字稿，整理草稿時才有內容；沒傳完的段留在 LOCAL。
     */
    protected fun AccountData.seedRecording(
        recordingId: String,
        localSegments: List<Int>,
        transcribedSegments: List<Int> = emptyList(),
        startedAtMs: Long = clock.nowMs() - 600_000,
    ) {
        val dir = java.io.File(databaseDir, "recordings/$recordingId").apply { mkdirs() }
        val started = startedAtMs
        vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = recordingId,
                workspace_id = workspaceId,
                device_id = "device_test",
                meeting_id = "",
                brand_id = "brand_1",
                started_at = started,
                ended_at = clock.nowMs(),
                duration_ms = 600_000,
                segment_count = (localSegments + transcribedSegments).size.toLong(),
                consent_version = 3,
                audio_expires_at = com.toptomcruise.missy.v2.data.domain.Retention.audioExpiresAt(started),
                transcript_expires_at = com.toptomcruise.missy.v2.data.domain.Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        for ((index, state) in localSegments.map { it to com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator.PHASE_LOCAL } +
            transcribedSegments.map { it to com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator.PHASE_TRANSCRIBED }) {
            val file = java.io.File(dir, "%05d.wav".format(index)).apply { writeBytes(ByteArray(16)) }
            vault.saveSegment(
                com.toptomcruise.missy.v2.data.db.Recording_segment(
                    recording_id = recordingId,
                    idx = index.toLong(),
                    start_ms = index * 60_000L,
                    end_ms = index * 60_000L + 60_000L,
                    file_path = file.absolutePath,
                    local_digest = "sha256:$recordingId:$index",
                    state = state,
                    attempts = 0,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0,
                ),
            )
            if (state == com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator.PHASE_TRANSCRIBED) {
                vault.appendTranscriptLine(recordingId, index, index, "講者 1", index * 60_000L, index * 60_000L + 1_200, "第 $index 段先在這裡")
            }
        }
    }

    /** 這一段的音檔路徑（清理測試要看它有沒有被刪掉）。 */
    protected fun AccountData.audioFileOf(recordingId: String, index: Int): java.io.File =
        java.io.File(vault.segment(recordingId, index)!!.file_path)

    /** 等背景佇列出現這一場的處理工作（換回來之後自己接著傳）。 */
    protected fun awaitQueuedProcessing(recordingId: String, count: Int = 1) {
        repeat(400) {
            if (queuedProcessing(recordingId).size >= count) return
            Thread.sleep(5)
        }
        error("排在 $recordingId 的處理工作不到 $count 個")
    }

    /**
     * 真的 WorkManager：真的執行緒池、真的把工作跑到終態（不是只數佇列裡有幾個）。
     * 工作本體就是產品那條 `processingWork`；`ProcessingWorker` 讀 `MissyApp.container`，
     * 測試裡把它換成目前這個 container，其餘行為與正式路徑相同。
     */
    protected fun startRealProcessingWorker(accounts: () -> Accounts) {
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        realExecutors += executor
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            androidx.work.Configuration.Builder()
                .setExecutor(executor)
                .setTaskExecutor(executor)
                .setWorkerFactory(
                    object : androidx.work.WorkerFactory() {
                        override fun createWorker(
                            appContext: android.content.Context,
                            workerClassName: String,
                            workerParameters: androidx.work.WorkerParameters,
                        ): androidx.work.ListenableWorker? {
                            if (workerClassName != ProcessingWorker::class.java.name) return null
                            return object : androidx.work.CoroutineWorker(appContext, workerParameters) {
                                override suspend fun doWork(): Result {
                                    workerRuns.incrementAndGet()
                                    val recordingId = inputData.getString(ProcessingWorker.KEY_RECORDING_ID)
                                        ?: return Result.success()
                                    return processingWork(
                                        accounts(),
                                        inputData.getString(ProcessingWorker.KEY_WORKSPACE_ID),
                                        recordingId,
                                    )
                                }
                            }
                        }
                    },
                )
                .build(),
        )
    }

    /** 真的跑起來的工作跑了幾次（測試證明「排在後面的那個真的跑了」）。 */
    protected val workerRuns = java.util.concurrent.atomic.AtomicInteger(0)

    protected val testDriver: androidx.work.testing.TestDriver
        get() = requireNotNull(androidx.work.testing.WorkManagerTestInitHelper.getTestDriver(context)) {
            "這一條測試要先呼叫 startRealProcessingWorker"
        }

    /** 等一個「新的」處理工作出現（前一個已經跑完時，APPEND_OR_REPLACE 會把它換掉，不是多一個）。 */
    protected fun awaitNewProcessing(recordingId: String, previous: java.util.UUID): java.util.UUID {
        repeat(1000) {
            queuedProcessing(recordingId).firstOrNull { it.id != previous }?.let { return it.id }
            Thread.sleep(10)
        }
        error("沒有排出新的 $recordingId 處理工作")
    }

    /** 讓真的 WorkManager 把這一個工作跑起來（前一個結束、約束滿足之後才動）。 */
    protected fun runWork(id: java.util.UUID) {
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(1000) {
            main.idle()
            val state = workState(id)
            if (state.isFinished || state == androidx.work.WorkInfo.State.RUNNING) return
            runCatching { testDriver.setAllConstraintsMet(id) }
            Thread.sleep(10)
        }
        error("工作沒有開始跑（停在 ${workState(id)}）")
    }

    protected fun workState(id: java.util.UUID): androidx.work.WorkInfo.State =
        requireNotNull(
            androidx.work.WorkManager.getInstance(context).getWorkInfoById(id).get(10, java.util.concurrent.TimeUnit.SECONDS),
        ) { "沒有這個工作：$id" }.state

    /** 等工作真的走到終態（WorkManager 在背景執行緒跑，不能只看佇列）。 */
    protected fun awaitWorksFinished(vararg ids: java.util.UUID) {
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(1000) {
            main.idle()
            if (ids.all { workState(it).isFinished }) return
            Thread.sleep(10)
        }
        error("工作沒有跑完：" + ids.map { it to workState(it) })
    }

    /** 目前帳號的那一組排著的處理工作（真的 WorkManager 佇列）。 */
    protected fun queuedProcessing(recordingId: String): List<androidx.work.WorkInfo> =
        androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(com.toptomcruise.missy.v2.data.upload.ProcessingScheduler.workName(recordingId))
            .get(10, java.util.concurrent.TimeUnit.SECONDS)

    protected fun assertOnlyOwnIdentity(account: AccountData) {
        val foreign = account.received().filter { it.token != "token_${account.workspaceId}" }
        assertTrue("雲端收到不是這個帳號身分的請求：$foreign", foreign.isEmpty())
    }
}
