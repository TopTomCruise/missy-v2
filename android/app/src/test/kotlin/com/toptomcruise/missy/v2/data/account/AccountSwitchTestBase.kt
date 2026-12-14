package com.toptomcruise.missy.v2.data.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.GoogleSession
import com.toptomcruise.missy.v2.data.net.TokenProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 換帳號的共同測試大廳：真的 AppContainer／Accounts／Vault／DraftEditor／MutationSender，
 * 只有三個 Android 邊界換成測試替身：session 儲存、雲端（[ReferenceCloud]）、SQLite 驅動。
 *
 * 驗收只從兩邊看：Repository 對外讀寫（首頁／草稿／佇列），以及雲端實際收到的請求（身分與 id）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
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

    /** 同一個資料庫檔在同一個測試裡只建一次表；跨 AppContainer 沿用同一個檔案。 */
    private val created = mutableSetOf<String>()

    /** 每個測試自己的資料庫目錄：Robolectric 同一個 JVM 的資料目錄是共用的。 */
    protected val databaseDir: java.io.File = java.nio.file.Files.createTempDirectory("missy-accounts").toFile()

    /** 對照表也每個測試從乾淨的開始。 */
    protected val accountPrefs by lazy {
        context.getSharedPreferences("missy_accounts_test", android.content.Context.MODE_PRIVATE).also {
            it.edit().clear().commit()
        }
    }

    protected class TestSession(var saved: SessionPair? = null) : SessionAccess {
        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
        }

        override fun clear() {
            saved = null
        }
    }

    /** 雲端收到的每一筆請求都留下「哪一個帳號的連線、帶誰的 token」。 */
    protected data class Received(val workspaceId: String, val token: String?, val clientMutationId: String)

    protected inner class RecordingCloud(
        val workspaceId: String,
        private val tokens: TokenProvider,
        val reference: ReferenceCloud = ReferenceCloud(),
        val received: MutableList<Received> = mutableListOf(),
    ) : CloudApi by reference {
        /** 雲端真的新增了事實（＝這一筆生效）的 id；同一個 id 兩次就是生效兩次。 */
        val applied = mutableListOf<String>()

        /** 回應還沒回來的閘門：測試用它把「已送出、還沒回來」的空檔拉長。 */
        var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

        /**
         * 跟真的 ApiClient 同一個邊界：拿不到這一組的 token 就根本沒送出去；
         * 拿到的是別人的 token 才會出門（伺服器再 401，什麼都不套用）。
         */
        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            if (offline) throw ApiException(ApiException.CODE_NETWORK, 0, "連不上")
            val token = tokens.sessionToken()
                ?: throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "目前不是這個帳號")
            received += Received(workspaceId, token, mutation.clientMutationId)
            if (token != "token_$workspaceId") {
                throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "unauthorized")
            }
            gate?.await()
            val factsBefore = reference.facts.size
            val receipt = reference.sendMutation(mutation)
            if (reference.facts.size > factsBefore) applied += mutation.clientMutationId
            return receipt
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
            return GoogleSession(token = "token_$workspace", workspaceId = workspace)
        }
    }

    /** 這次測試開過的資料庫連線：重開 App 時上一個 process 的連線不會還在。 */
    private val openDrivers = mutableListOf<JdbcSqliteDriver>()

    /** 一次「App 啟動」：同一個測試裡再建一個就是重開，session 與資料庫檔都留著。 */
    protected fun launchApp(): AppContainer {
        // 重開 App＝上一個 process 的連線不會還在；先併回主檔再關，Windows 才放掉 -wal/-shm。
        openDrivers.forEach { closeQuietly(it) }
        openDrivers.clear()
        return buildApp()
    }

    private fun closeQuietly(driver: JdbcSqliteDriver) {
        runCatching { driver.execute(null, "PRAGMA wal_checkpoint(TRUNCATE)", 0) }
        runCatching { driver.close() }
    }

    private fun buildApp(): AppContainer = AppContainer(
        context = context,
        session = session,
        authApi = loginCloud,
        // 每一組拿到的是「帶自己那一組 TokenProvider」的連線；重開時換成新的 provider，
        // 但雲端收到的紀錄與伺服器端事實沿用，所以「換帳號後誰送了什麼」看得到全部。
        apiFor = { workspaceId, tokens ->
            val previous = clouds[workspaceId]
            RecordingCloud(workspaceId, tokens, previous?.reference ?: referenceFor(workspaceId), previous?.received ?: mutableListOf())
                .also { clouds[workspaceId] = it }
        },
        openDatabase = ::openDatabase,
        accountFiles = AccountDatabases(accountPrefs, databaseDir, ::legacyWorkspaceOf),
        scheduleFlush = { delayMs -> flushRequests += delayMs },
        googleToken = { _, idToken -> idToken },
    )

    /**
     * 這個帳號的雲端紀錄。還沒登入過就先用一個拿不到 token 的；第一次啟動那一組時
     * [launchApp] 會換成帶真的 [TokenProvider] 的那一個（紀錄沿用，不會整場鎖在拿不到 token）。
     */
    protected fun cloud(workspaceId: String): RecordingCloud = clouds.getOrPut(workspaceId) {
        RecordingCloud(workspaceId, TokenProvider { null }, reference = referenceFor(workspaceId))
    }

    /** 每個帳號的伺服器事實用自己的 id：兩個帳號的模型才不會撞在一起、斷言才有意義。 */
    protected fun referenceFor(workspaceId: String): ReferenceCloud = ReferenceCloud(
        draftId = "draft_$workspaceId",
        pendingId = "pending_$workspaceId",
        letterId = "letter_$workspaceId",
    )

    /** 測試跑完把自己開的暫存資料夾刪掉，不在系統暫存區留下一批 `missy-*`。 */
    @org.junit.After
    fun removeTemporaryDatabases() {
        offline = false
        // Windows 上 WAL 的 -wal／-shm 會跟著連線留著：先併回主檔再關，然後重試刪除。
        openDrivers.forEach { closeQuietly(it) }
        openDrivers.clear()
        repeat(60) {
            if (!databaseDir.exists() || (databaseDir.deleteRecursively() && !databaseDir.exists())) return
            if (it % 10 == 9) {
                System.gc()
                System.runFinalization()
            }
            Thread.sleep(50)
        }
        org.junit.Assert.fail("暫存資料庫資料夾刪不掉：$databaseDir 剩 ${databaseDir.listFiles()?.map { it.name }}")
    }

    /** 測試自己要先做一份「舊版那一個檔」時也走同一個入口，才不會重複建表。 */
    protected fun database(name: String): MissyDatabase = openDatabase(name)

    private fun openDatabase(name: String): MissyDatabase {
        // Robolectric 的 sandbox classloader 不一定會觸發 JDBC ServiceLoader；背景執行緒開檔前明確載入一次。
        Class.forName("org.sqlite.JDBC")
        val file = java.io.File(databaseDir, name)
        file.parentFile?.mkdirs()
        // 重開 App 時舊連線還開著（正式環境是 AndroidSqliteDriver）：給寫入一點等待時間，不要立刻 locked。
        val properties = java.util.Properties().apply { setProperty("busy_timeout", "5000") }
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}?busy_timeout=10000", properties)
        openDrivers += driver
        if (created.add(name)) MissyDatabase.Schema.create(driver).value
        return MissyDatabase(driver)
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
            if (account?.workspaceId == workspace) return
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

    /** 這一組自己的雲端紀錄。 */
    protected fun AccountData.received(): List<Received> = cloud(workspaceId).received

    /** 甲的三種修改動線都走真的 Repository：待查回答、待辦、信稿。 */
    protected fun editThreeThings(account: AccountData, pendingId: String, todoId: String, letterId: String): List<String> {
        val ids = listOfNotNull(
            account.repository.answerPending(pendingId, com.toptomcruise.missy.v2.PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "甲補的內容"),
            account.repository.todoAction(todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前"),
            account.repository.editLetterField(letterId, com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_SUBJECT, "甲改的主旨"),
        )
        assertEquals("三種修改都要進佇列", 3, ids.size)
        return ids
    }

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

    protected fun assertOnlyOwnIdentity(account: AccountData) {
        val foreign = account.received().filter { it.token != "token_${account.workspaceId}" }
        assertTrue("雲端收到不是這個帳號身分的請求：$foreign", foreign.isEmpty())
    }
}
