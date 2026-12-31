package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.TodoMutationResult
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.MorningBriefAction
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.CreateTodoRequest
import com.toptomcruise.missy.v2.BrandMutationResult
import com.toptomcruise.missy.v2.RenameBrand
import com.toptomcruise.missy.v2.WorkspaceDeals
import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import android.os.Handler
import android.os.Looper
import app.cash.sqldelight.Query
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.SetBrandNote
import com.toptomcruise.missy.v2.CreateBrandRequest
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandList
import com.toptomcruise.missy.v2.ContactList
import com.toptomcruise.missy.v2.ContactMutationResult
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.CreateContact
import com.toptomcruise.missy.v2.DeleteContact
import com.toptomcruise.missy.v2.UpdateContact
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.CalendarEventJudgementRequest
import com.toptomcruise.missy.v2.CalendarEventJudgementResponse
import com.toptomcruise.missy.v2.CalendarEventJudgementResult
import com.toptomcruise.missy.v2.ApplyDealUpdateRequest
import com.toptomcruise.missy.v2.BrandFactSource
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.CalendarEventVerdict
import com.toptomcruise.missy.v2.CreateDealUpdateRequest
import com.toptomcruise.missy.v2.DealUpdateApplyItemResult
import com.toptomcruise.missy.v2.DealUpdateApplyResult
import com.toptomcruise.missy.v2.DealUpdateApplySkipReason
import com.toptomcruise.missy.v2.DealUpdateItem
import com.toptomcruise.missy.v2.DealUpdateStatus
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.DealUpdateSuggestionList
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoCloseSource
import com.toptomcruise.missy.v2.GmailConnection
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.ConfirmTranscriptionResponse
import com.toptomcruise.missy.v2.RegisterPushDeviceResponse
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.TranscriptionPullResponse
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.draft.LetterBody
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.GoogleSession
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException
import java.nio.file.Files
import java.sql.Connection
import java.sql.SQLException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/**
 * 把測試資料庫倒回 3.sqm 之前的形狀：舊版佇列叫 `mutation`（票 #112 之前的表名）。
 * 升級測試要從真的舊表跑 3.sqm，不是從改名後的表假裝。
 */
const val LEGACY_MUTATION_TABLE_SQL = """CREATE TABLE mutation (
  client_mutation_id TEXT NOT NULL PRIMARY KEY,
  entity_id TEXT NOT NULL,
  kind TEXT NOT NULL,
  field TEXT NOT NULL,
  base_revision INTEGER NOT NULL,
  body_json TEXT NOT NULL,
  not_before INTEGER NOT NULL,
  status TEXT NOT NULL,
  attempts INTEGER NOT NULL,
  last_error TEXT,
  pre_image_json TEXT NOT NULL,
  created_at INTEGER NOT NULL
)"""

fun app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.resetLegacyWriteToMutationTable() {
    execute(null, "DROP TABLE IF EXISTS legacy_write", 0)
    execute(null, LEGACY_MUTATION_TABLE_SQL, 0)
}

/** 20.sqm 才加的通話預填本機欄：拿最新 schema 模擬第 20 版以前的資料庫時要先拿掉。 */
fun app.cash.sqldelight.db.SqlDriver.dropCallPrefillColumns() {
    listOf(
        "prefill_state",
        "brand_auto_prefilled",
        "suggested_name",
        "suggested_options",
        "candidate_contact_ids",
        "contact_initial_name",
        "contact_initial_hash",
    ).forEach { column ->
        execute(null, "ALTER TABLE local_call_match DROP COLUMN $column", 0)
    }
}

/** 後來的 .sqm 才加的欄位（15、16 的商機欄、17 與 19 的刪除記號、20 的通話預填）：拿最新 schema 模擬更舊的資料庫時要一起拿掉。 */
fun app.cash.sqldelight.db.SqlDriver.dropDealStageColumns() {
    execute(null, "ALTER TABLE deal DROP COLUMN stage", 0)
    execute(null, "ALTER TABLE deal DROP COLUMN stage_history_json", 0)
    execute(null, "ALTER TABLE deal DROP COLUMN notes_revision", 0)
    execute(null, "ALTER TABLE deal DROP COLUMN last_note_on", 0)
    execute(null, "ALTER TABLE deleted_draft DROP COLUMN cloud_state", 0)
    execute(null, "ALTER TABLE deleted_draft DROP COLUMN deletion_kind", 0)
    dropCallPrefillColumns()
}

/** 測試資料庫與它的 driver：模擬舊列時要直接寫 legacy_write（見 [seedLegacyWrite]）。 */
private val testDrivers = java.util.Collections.synchronizedMap(java.util.WeakHashMap<MissyDatabase, app.cash.sqldelight.db.SqlDriver>())
private val testVaultDatabases = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Vault, MissyDatabase>())

/** [onRelease]：某條執行緒剛把資料庫連線還回去（一筆交易做完，或交易外的一次讀寫做完）。 */
fun testDatabase(onRelease: () -> Unit = {}): MissyDatabase {
    // Robolectric 的 sandbox classloader 不一定會觸發 JDBC ServiceLoader；明確載入一次。
    Class.forName("org.sqlite.JDBC")
    val driver = PhoneLikeDriver(onRelease)
    MissyDatabase.Schema.create(driver).value
    return MissyDatabase(driver.guardingLockOrder()).also { testDrivers[it] = driver }
}

/**
 * 檔案型測試資料庫，排隊方式照手機的 AndroidSqliteDriver（票 #319／#469）：
 * 整個庫共用一條連線，借出去就鎖住、還回來才放行。不能直接用 `JdbcSqliteDriver("jdbc:sqlite:...")`：
 * 它在檔案模式下每個執行緒各開一條連線，DEFERRED 交易讀升級成寫會繞過 `busy_timeout`
 * 直接丟 `SQLITE_BUSY`，`close()` 也關不掉背景執行緒那一條。
 */
fun testFileDriver(file: java.io.File, onRelease: () -> Unit = {}): app.cash.sqldelight.db.SqlDriver {
    // Robolectric 的 sandbox classloader 不一定會觸發 JDBC ServiceLoader；明確載入一次。
    Class.forName("org.sqlite.JDBC")
    file.parentFile?.mkdirs()
    return PhoneLikeDriver(
        onRelease = onRelease,
        source = SingleFileConnection("jdbc:sqlite:${file.absolutePath}"),
    )
}

private const val LOCK_WAIT_SECONDS = 30L

/**
 * 測試資料庫驅動，排隊方式照手機的 AndroidSqliteDriver（票 #319／#469）：整個庫一條連線，借出去就鎖住、
 * 還回來才放行。不能直接用 `JdbcSqliteDriver(IN_MEMORY)` 或檔案模式的 `JdbcSqliteDriver`：
 * 前者讓所有執行緒共用「目前交易」，後者每個執行緒各開一條連線而互鎖出 `SQLITE_BUSY`。
 *
 * 別的執行緒丟的資料庫例外常被正式程式的 `runCatching` 吃掉，所以另外丟到主 looper 讓那條測試紅；
 * 沒有 looper 的純 JVM 測試，改在建庫執行緒下一次借連線時丟。
 */
private sealed interface ConnectionSource {
    fun get(): Connection
    fun addListener(vararg queryKeys: String, listener: Query.Listener)
    fun removeListener(vararg queryKeys: String, listener: Query.Listener)
    fun notifyListeners(vararg queryKeys: String)
    fun close()
}

private class MemoryConnection(
    private val memory: JdbcSqliteDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY),
) : ConnectionSource {
    override fun get(): Connection = memory.getConnection()
    override fun addListener(vararg queryKeys: String, listener: Query.Listener) =
        memory.addListener(*queryKeys, listener = listener)
    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) =
        memory.removeListener(*queryKeys, listener = listener)
    override fun notifyListeners(vararg queryKeys: String) = memory.notifyListeners(*queryKeys)
    override fun close() = memory.close()
}

private class SingleFileConnection(
    private val url: String,
    private val properties: java.util.Properties = java.util.Properties().apply {
        setProperty("busy_timeout", "10000")
    },
) : ConnectionSource {
    private var connection: Connection? = null
    private var closed = false
    private val listeners = linkedMapOf<String, MutableSet<Query.Listener>>()

    @Synchronized
    override fun get(): Connection {
        check(!closed) { "資料庫連線已關閉：$url" }
        return connection ?: java.sql.DriverManager.getConnection(url, properties).also { connection = it }
    }

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) {
        synchronized(listeners) {
            queryKeys.forEach { key ->
                listeners.getOrPut(key) { linkedSetOf() }.add(listener)
            }
        }
    }

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) {
        synchronized(listeners) {
            queryKeys.forEach { key ->
                listeners[key]?.remove(listener)
            }
        }
    }

    override fun notifyListeners(vararg queryKeys: String) {
        val targets = synchronized(listeners) {
            buildSet {
                queryKeys.forEach { key -> listeners[key]?.let(::addAll) }
            }
        }
        targets.forEach { it.queryResultsChanged() }
    }

    @Synchronized
    override fun close() {
        closed = true
        val current = connection
        connection = null
        current?.close()
    }
}

private class PhoneLikeDriver(
    private val onRelease: () -> Unit,
    private val source: ConnectionSource = MemoryConnection(),
) : JdbcDriver() {
    // Robolectric 下以主 looper 執行緒為準（帳號切換可能在背景開庫）；純 JVM 沒 looper 才退回建庫執行緒。
    private val mainThread = runCatching { Looper.getMainLooper().thread }.getOrNull() ?: Thread.currentThread()
    private val lock = object : ReentrantLock(true) {
        fun holder(): Thread? = owner
    }

    @Volatile private var backgroundFailure: AssertionError? = null

    override fun getConnection(): Connection {
        if (Thread.currentThread() === mainThread) backgroundFailure?.let { throw it }
        // 手機上也會互等的寫法，這裡要紅在原地，不要讓整套測試掛到 CI 逾時。
        if (!lock.tryLock(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
            val holder = lock.holder()
            throw AssertionError(
                "等資料庫連線超過 $LOCK_WAIT_SECONDS 秒，拿著的是「${holder?.name}」：\n" +
                    holder?.stackTrace.orEmpty().joinToString("\n") { "  at $it" },
            )
        }
        return try {
            source.get()
        } catch (error: Throwable) {
            lock.unlock()
            throw error
        }
    }

    override fun closeConnection(connection: Connection) {
        lock.unlock()
        if (!lock.isHeldByCurrentThread) onRelease()
    }

    override fun Connection.beginTransaction() {
        try {
            reporting { send("BEGIN TRANSACTION") }
        } catch (error: Throwable) {
            closeConnection(this)
            throw error
        }
    }

    override fun Connection.endTransaction() = finishWith("END TRANSACTION")

    override fun Connection.rollbackTransaction() = finishWith("ROLLBACK TRANSACTION")

    private fun Connection.finishWith(sql: String) =
        try { reporting { send(sql) } } finally { closeConnection(this) }

    private fun Connection.send(sql: String) {
        prepareStatement(sql).use { it.execute() }
    }

    override fun execute(identifier: Int?, sql: String, parameters: Int, binders: (SqlPreparedStatement.() -> Unit)?) =
        reporting { super.execute(identifier, sql, parameters, binders) }

    override fun <R> executeQuery(
        identifier: Int?,
        sql: String,
        mapper: (SqlCursor) -> QueryResult<R>,
        parameters: Int,
        binders: (SqlPreparedStatement.() -> Unit)?,
    ) = reporting { super.executeQuery(identifier, sql, mapper, parameters, binders) }

    private inline fun <T> reporting(block: () -> T): T = try {
        block()
    } catch (error: SQLException) {
        if (Thread.currentThread() !== mainThread) report(error)
        throw error
    }

    private fun report(error: SQLException) {
        val failure = AssertionError("背景執行緒「${Thread.currentThread().name}」的資料庫例外：$error", error)
        failure.printStackTrace()
        backgroundFailure = failure
        // 沒跑 Robolectric 時 android.jar 的 Looper 一呼叫就丟例外。
        runCatching { Handler(Looper.getMainLooper()).post { throw failure } }
    }

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) =
        source.addListener(*queryKeys, listener = listener)

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) =
        source.removeListener(*queryKeys, listener = listener)

    override fun notifyListeners(vararg queryKeys: String) = source.notifyListeners(*queryKeys)

    override fun close() {
        // 等正在執行 SQL 的執行緒把鎖還回來才關連線，避免把原生 stmt 抽走；逾時也不強關使用中的連線。
        if (!lock.tryLock(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)) {
            val holder = lock.holder()
            throw AssertionError(
                "關資料庫連線等超過 $LOCK_WAIT_SECONDS 秒，拿著的是「${holder?.name}」：\n" +
                    holder?.stackTrace.orEmpty().joinToString("\n") { "  at $it" },
            )
        }
        try {
            source.close()
        } finally {
            lock.unlock()
        }
    }
}

fun testVault(clock: Clock = FixedClock(), zone: java.time.ZoneId = java.time.ZoneId.of("Asia/Taipei")): Vault {
    val database = testDatabase()
    return Vault(database, clock, { zone }).also { testVaultDatabases[it] = database }
}

/**
 * 測試專用：模擬 3.sqm 之前留在 `mutation` 表的舊列。
 * main 沒有任何寫 `legacy_write` 的 INSERT（票 #112），這裡直接對測試資料庫下 SQL。
 */
fun MissyDatabase.seedLegacyWrite(
    clientMutationId: String,
    entityId: String,
    route: MutationRoute,
    bodyJson: String,
    preImageJson: String = "{}",
    field: String = "",
    status: String = "PENDING",
    lastError: String? = null,
    notBefore: Long = 0,
    attempts: Long = 0,
    createdAt: Long = 0,
) {
    val driver = checkNotNull(testDrivers[this]) { "這個資料庫不是 testDatabase() 建的" }
    driver.execute(
        identifier = null,
        sql = """INSERT INTO legacy_write(client_mutation_id, entity_id, kind, field, base_revision, body_json,
            not_before, status, attempts, last_error, pre_image_json, created_at)
            VALUES (?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)""",
        parameters = 11,
    ) {
        bindString(0, clientMutationId)
        bindString(1, entityId)
        bindString(2, route.name)
        bindString(3, field)
        bindString(4, bodyJson)
        bindLong(5, notBefore)
        bindString(6, status)
        bindLong(7, attempts)
        bindString(8, lastError)
        bindString(9, preImageJson)
        bindLong(10, createdAt)
    }
}

fun MissyDatabase.seedLegacyWrite(write: LegacyWrite) = seedLegacyWrite(
    clientMutationId = write.clientMutationId,
    entityId = write.entityId,
    route = write.route,
    bodyJson = write.bodyJson,
    preImageJson = write.preImageJson,
    field = write.field,
    status = write.status.name,
    lastError = write.lastError,
    attempts = write.attempts.toLong(),
    createdAt = write.createdAt,
)

/** 測試專用：讓不是 [testVault] 建的 Vault 也能寫舊列（記憶體資料庫的 driver 由測試自己留著）。 */
fun MissyDatabase.registerTestDriver(driver: app.cash.sqldelight.db.SqlDriver) {
    testDrivers[this] = driver
}

fun Vault.registerTestDatabase(database: MissyDatabase) {
    testVaultDatabases[this] = database
}

/** 升級前的舊列帶著當時那一張卡的快照：送出的版本照快照，不另外猜。 */
fun Vault.seedLegacyWrite(write: PendingMutation, preImageJson: String, field: String = "", status: LegacyWriteStatus = LegacyWriteStatus.PENDING, lastError: String? = null) =
    seedLegacyWrite(
        LegacyWrite(
            clientMutationId = write.clientMutationId,
            entityId = write.entityId,
            route = write.route,
            field = field,
            bodyJson = write.bodyJson,
            preImageJson = preImageJson,
            status = status,
            lastError = lastError,
            attempts = 0,
            createdAt = 0,
        ),
    )

fun Vault.seedLegacyWrite(write: PendingMutation) = seedLegacyWrite(
    clientMutationId = write.clientMutationId,
    entityId = write.entityId,
    route = write.route,
    bodyJson = write.bodyJson,
)

fun Vault.seedLegacyWrite(write: LegacyWrite) = seedLegacyWrite(
    clientMutationId = write.clientMutationId,
    entityId = write.entityId,
    route = write.route,
    bodyJson = write.bodyJson,
    preImageJson = write.preImageJson,
    field = write.field,
    status = write.status.name,
    lastError = write.lastError,
    attempts = write.attempts.toLong(),
    createdAt = write.createdAt,
)

fun Vault.seedLegacyWrite(
    clientMutationId: String,
    entityId: String,
    route: MutationRoute,
    bodyJson: String,
    preImageJson: String = "{}",
    field: String = "",
    status: String = "PENDING",
    lastError: String? = null,
    notBefore: Long = 0,
    attempts: Long = 0,
    createdAt: Long = 0,
) {
    val database = checkNotNull(testVaultDatabases[this]) { "這個 Vault 不是 testVault() 建的；請先用 rememberTestDatabase 登記它的資料庫，或留下 testDatabase() 回傳值直接呼叫 MissyDatabase.seedLegacyWrite" }
    database.seedLegacyWrite(clientMutationId, entityId, route, bodyJson, preImageJson, field, status, lastError, notBefore, attempts, createdAt)
}

/**
 * 測試自己建 Vault（例如注入故障的 Proxy 連線）時登記它的資料庫：
 * 只有登記過的 Vault 能用 [seedLegacyWrite]，正式程式沒有這種入口。
 */
fun Vault.rememberTestDatabase(database: MissyDatabase) {
    testVaultDatabases[this] = database
}

/** 測試用：直接在這個 Vault 的 SQLite 連線執行 SQL（例如建立觸發器驗交易回滾）。 */
fun MissyDatabase.executeSqlForTest(sql: String) {
    checkNotNull(testDrivers[this]) { "這個資料庫不是 testDatabase() 建的" }.execute(null, sql, 0)
}

fun tempDir(): java.io.File = TestDatabaseDirs.newDir("tmp-")

class FixedClock(var now: Long = 1_700_000_000_000L) : Clock {
    override fun nowMs(): Long = now
}

private const val GMAIL_READ_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"

/**
 * 假的雲端：只實作 T1 會用到的行為。同一個 client_mutation_id 重放回同一張回執、
 * 版本只前進一次（mutation-replay 的伺服器語義）。
 */
class FakeCloudApi : CloudApi {
    val uploads = mutableListOf<UploadCall>()
    val sentMutations = mutableListOf<PendingMutation>()
    val draftCalls = mutableListOf<DraftCall>()
    data class JudgementCall(val recordingId: String, val audio: ByteArray)
    val judgementCalls = mutableListOf<JudgementCall>()

    // ---------------------------------------------------------------- 票 #232 通話配對歸品牌（假雲端）
    data class BrandAssignCall(val draftId: String, val clientMutationId: String, val baseRevision: Long, val bodyJson: String)
    val brandAssignCalls = mutableListOf<BrandAssignCall>()
    var brandAssignFailure: ApiException? = null
    var judgementResponse: () -> CallJudgementResponse = {
        CallJudgementResponse.newBuilder().setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS).build()
    }
    data class CalendarJudgementCall(val request: CalendarEventJudgementRequest)
    val calendarJudgementCalls = mutableListOf<CalendarJudgementCall>()
    var calendarJudgementFailure: Exception? = null
    var calendarJudgementActive = 0
    var calendarJudgementMaxActive = 0
    var calendarJudgementResponse: suspend (CalendarEventJudgementRequest) -> CalendarEventJudgementResponse = { request ->
        CalendarEventJudgementResponse.newBuilder()
            .addAllResults(
                request.eventsList.map { event ->
                    CalendarEventJudgementResult.newBuilder()
                        .setOccurrenceKey(event.occurrenceKey)
                        .setVerdict(CalendarEventVerdict.CALENDAR_EVENT_VERDICT_UNCERTAIN)
                        .build()
                },
            )
            .build()
    }
    val receivedIds = mutableListOf<String>()
    var uploadResponse: (UploadCall) -> SegmentUploadResponse = { error("沒有設定上傳回應") }
    var draft: Draft? = null
    /** 票 #421：讀草稿時雲端回這個狀態碼。 */
    var getDraftFailureStatus: Int? = null
    /** 整理草稿要丟的錯；設著就每次都丟。 */
    var draftFailure: ApiException? = null
    var getDraftGate: CompletableDeferred<Unit>? = null
    var getDraftFailure: Boolean = false
    /** 下一次補拉要丟 CancellationException（Worker 被換掉、App 被關）：記號要留著等重開再補。 */
    var getDraftCancels: Boolean = false
    var getDraftCalls: Int = 0
    var meetingPrepHandler: (suspend (com.toptomcruise.missy.v2.MeetingPrepRequest) -> com.toptomcruise.missy.v2.MeetingPrepResponse)? = null
    override suspend fun meetingPrep(request: com.toptomcruise.missy.v2.MeetingPrepRequest): com.toptomcruise.missy.v2.MeetingPrepResponse =
        meetingPrepHandler?.invoke(request) ?: super.meetingPrep(request)

    // ---------------------------------------------------------------- 票 #578 聽錯字判斷（假雲端）
    val judgeCalls = java.util.concurrent.CopyOnWriteArrayList<com.toptomcruise.missy.v2.JudgeTermsRequest>()
    /** 模型「看出」的聽錯字：原詞 to 正確寫法。 */
    @Volatile var judged: (com.toptomcruise.missy.v2.JudgeTermsRequest) -> List<Pair<String, String>> = { emptyList() }
    var judgeGate: CompletableDeferred<Unit>? = null

    override suspend fun judgeTerms(request: com.toptomcruise.missy.v2.JudgeTermsRequest): com.toptomcruise.missy.v2.JudgeTermsResponse {
        failIfExpired()
        judgeCalls += request
        judgeGate?.await()
        val terms = judged(request).map { (from, to) -> com.toptomcruise.missy.v2.rememberedTerm { original = from; replacement = to } }
        return com.toptomcruise.missy.v2.JudgeTermsResponse.newBuilder().addAllTerms(terms).build()
    }
    var googleSessionResult: GoogleSession = GoogleSession("token", "ws_test")
    var logoutAllCalls: Int = 0
    var logoutAllError: ApiException? = null

    // ---------------------------------------------------------------- 票 #431 今天先追（假雲端）

    /** 雲端今天那一份；處理過的那一張照雲端的樣子拿掉。 */
    @Volatile var brief: MorningBrief = MorningBrief.getDefaultInstance()
    var briefActionFailure: ApiException? = null
    val briefActions = mutableListOf<MorningBriefAction>()
    /** `POST /v1/deals/:dealId/todos` 收到的請求；同一個編號拿回同一件。 */
    val createdTodos = mutableListOf<CreateTodoRequest>()
    private val createdByKey = mutableMapOf<String, TodoCard>()

    /** 讀了幾次今天那一份。 */
    @Volatile var briefReads = 0

    /** 票 #433：雲端 `GET /v1/mails/waiting` 現在回的那一份。 */
    @Volatile var watchList: () -> com.toptomcruise.missy.v2.WatchListResponse = { com.toptomcruise.missy.v2.WatchListResponse.getDefaultInstance() }
    @Volatile var watchCreate: ((com.toptomcruise.missy.v2.CreateWatchRequest) -> com.toptomcruise.missy.v2.CreateWatchResponse)? = null
    @Volatile var watchUpdate: ((String, com.toptomcruise.missy.v2.UpdateWatchRequest) -> com.toptomcruise.missy.v2.WatchRule)? = null
    @Volatile var watchStop: ((String) -> com.toptomcruise.missy.v2.WatchRule)? = null
    @Volatile var watchResume: ((String) -> com.toptomcruise.missy.v2.WatchRule)? = null
    @Volatile var watchUndo: ((String) -> com.toptomcruise.missy.v2.WatchRule)? = null

    override suspend fun listWatches(): com.toptomcruise.missy.v2.WatchListResponse {
        failIfExpired()
        return watchList()
    }

    override suspend fun createWatch(request: com.toptomcruise.missy.v2.CreateWatchRequest): com.toptomcruise.missy.v2.CreateWatchResponse {
        failIfExpired()
        return watchCreate?.invoke(request) ?: super.createWatch(request)
    }

    override suspend fun updateWatch(watchId: String, request: com.toptomcruise.missy.v2.UpdateWatchRequest): com.toptomcruise.missy.v2.WatchRule {
        failIfExpired()
        return watchUpdate?.invoke(watchId, request) ?: super.updateWatch(watchId, request)
    }

    override suspend fun stopWatch(watchId: String, request: com.toptomcruise.missy.v2.WatchMutationRequest): com.toptomcruise.missy.v2.WatchRule {
        failIfExpired()
        return watchStop?.invoke(watchId) ?: super.stopWatch(watchId, request)
    }

    override suspend fun resumeWatch(watchId: String, request: com.toptomcruise.missy.v2.WatchMutationRequest): com.toptomcruise.missy.v2.WatchRule {
        failIfExpired()
        return watchResume?.invoke(watchId) ?: super.resumeWatch(watchId, request)
    }

    override suspend fun undoCreateWatch(watchId: String, request: com.toptomcruise.missy.v2.WatchMutationRequest): com.toptomcruise.missy.v2.WatchRule {
        failIfExpired()
        return watchUndo?.invoke(watchId) ?: super.undoCreateWatch(watchId, request)
    }

    @Volatile var waiting: com.toptomcruise.missy.v2.WaitingMailsResponse = com.toptomcruise.missy.v2.WaitingMailsResponse.getDefaultInstance()
    @Volatile var waitingFailure: ApiException? = null

    override suspend fun waitingMails(): com.toptomcruise.missy.v2.WaitingMailsResponse {
        failIfExpired()
        waitingFailure?.let { throw it }
        return waiting
    }

    var mailCircle = com.toptomcruise.missy.v2.MailCircleResponse.getDefaultInstance()
    val doorbellCalls = mutableListOf<Triple<String, String, Boolean>>()
    var doorbellReply: (String, String, Boolean) -> com.toptomcruise.missy.v2.MailDoorbellResponse =
        { _, _, _ -> com.toptomcruise.missy.v2.MailDoorbellResponse.getDefaultInstance() }

    override suspend fun mailCircle(): com.toptomcruise.missy.v2.MailCircleResponse {
        failIfExpired()
        return mailCircle
    }

    override suspend fun checkMailDoorbell(email: String, name: String, stacked: Boolean): com.toptomcruise.missy.v2.MailDoorbellResponse {
        failIfExpired()
        doorbellCalls += Triple(email, name, stacked)
        return doorbellReply(email, name, stacked)
    }

    override suspend fun morningBrief(): MorningBrief {
        failIfExpired()
        briefReads++
        return brief
    }

    val pendingMailActions = mutableListOf<Pair<String, String>>()
    var gmailExpiryAcks = 0

    override suspend fun pendingMailAction(mailId: String, bodyJson: String): Boolean {
        pendingMailActions += mailId to bodyJson
        val action = com.toptomcruise.missy.v2.PendingMailAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        if (action.kind == com.toptomcruise.missy.v2.PendingMailActionKind.PENDING_MAIL_ACTION_KIND_CREATE_BRAND && action.brandName.isNotBlank()) {
            val id = "brand_mail_${brands.size + 1}"
            brands[id] = Brand.newBuilder().setWorkspaceId("ws_test").setBrandId(id).setDisplayName(action.brandName).setRevision(1).build()
        }
        brief = brief.toBuilder().also { next ->
            val kept = next.pendingMailsList.filterNot { it.mailId == mailId }
            next.clearPendingMails().addAllPendingMails(kept)
        }.build()
        return true
    }

    override suspend fun ackGmailExpiryNotice(): Boolean {
        gmailExpiryAcks++
        return true
    }

    override suspend fun morningBriefAction(itemId: String, bodyJson: String): Receipt {
        failIfExpired()
        val action = MorningBriefAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        briefActions += action
        briefActionFailure?.let { throw it }
        dropBriefItem(itemId)
        return Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).build()
    }

    override suspend fun createTodo(dealId: String, bodyJson: String): TodoMutationResult {
        failIfExpired()
        val request = CreateTodoRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        createdTodos += request
        val key = request.mutation.clientMutationId
        val todo = createdByKey.getOrPut(key) {
            TodoCard.newBuilder()
                .setWorkspaceId(request.mutation.workspaceId)
                .setTodoId("todo_made_${createdByKey.size + 1}")
                .setDealId(dealId)
                .setText(request.text)
                .setState(TodoState.TODO_STATE_ADDED)
                .setRevision(1)
                .setDue(
                    TodoDue.newBuilder()
                        .setState(TodoDueState.TODO_DUE_STATE_FIXED)
                        .setDueDate(request.dueDate),
                )
                .build()
        }
        dropBriefItem(key.removePrefix("brief-add:"))
        return TodoMutationResult.newBuilder()
            .setReceipt(Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED))
            .setTodo(todo)
            .build()
    }

    private fun dropBriefItem(itemId: String) {
        brief = brief.toBuilder().clearItems().addAllItems(brief.itemsList.filter { it.itemId != itemId }).build()
    }

    // ---------------------------------------------------------------- 票 #246 品牌目錄（假雲端）
    data class BrandCreateCall(val requestId: String, val displayName: String)
    val brandCreateCalls = mutableListOf<BrandCreateCall>()
    /** 雲端實際存在的品牌（依建立順序）：同一個 request_id 重送回同一個，同名不同 id 各建一個。 */
    val brands = LinkedHashMap<String, Brand>()
    private val brandRequests = mutableMapOf<String, Brand>()
    /** 接下來這幾次建立品牌要先拋的錯（斷線、4xx/5xx）；用完就回到正常行為。 */
    var createBrandFailure: ApiException? = null
    /** 雲端已套用，但回應在網路途中掉了：重送同一個 request_id 拿回同一個品牌。 */
    var dropNextCreateBrandResponse: Boolean = false
    var createBrandGate: CompletableDeferred<Unit>? = null

    fun seedBrand(brandId: String, displayName: String): Brand {
        val brand = com.toptomcruise.missy.v2.brand {
            this.brandId = brandId
            this.displayName = displayName
            revision = 1
            createdAt = timestampFromEpochMillis(1)
            updatedAt = timestampFromEpochMillis(1)
        }
        brands[brandId] = brand
        return brand
    }

    val deals = LinkedHashMap<String, com.toptomcruise.missy.v2.Deal>()
    val dealAssignCalls = mutableListOf<String>()

    fun seedDeal(dealId: String, brandId: String, shortName: String): com.toptomcruise.missy.v2.Deal {
        val brandName = brands[brandId]?.displayName.orEmpty()
        val deal = com.toptomcruise.missy.v2.Deal.newBuilder()
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        deals[dealId] = deal
        return deal
    }

    override suspend fun listDeals(brandId: String): com.toptomcruise.missy.v2.DealList =
        com.toptomcruise.missy.v2.DealList.newBuilder()
            .addAllDeals(deals.values.filter { it.brandId == brandId })
            .build()

    override suspend fun assignDraft(draftId: String, bodyJson: String): com.toptomcruise.missy.v2.DealMutationResult {
        failIfExpired()
        dealAssignCalls += bodyJson
        val body = com.toptomcruise.missy.v2.AssignDraft.newBuilder()
            .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(bodyJson, it) }.build()
        val current = draft ?: throw ApiException("not_found", 404, "找不到草稿")
        val target = when (body.target) {
            com.toptomcruise.missy.v2.DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL -> {
                val createdId = "deal_created_${deals.size + 1}"
                seedDeal(createdId, current.brandId, body.shortName)
            }
            else -> deals[body.dealId] ?: com.toptomcruise.missy.v2.Deal.newBuilder()
                .setDealId(body.dealId).setBrandId(current.brandId).setBrandDisplayName(current.brandDisplayName)
                .setShortName(current.dealShortName).setRevision(1).build()
        }
        val nextRevision = current.revision + 1
        draft = current.toBuilder()
            .setDealId(target.dealId)
            .setDealShortName(target.shortName)
            .setAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setAssignmentSource(com.toptomcruise.missy.v2.DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN)
            .setRevision(nextRevision)
            .build()
        return com.toptomcruise.missy.v2.DealMutationResult.newBuilder()
            .setReceipt(
                com.toptomcruise.missy.v2.Receipt.newBuilder()
                    .setWorkspaceId(current.workspaceId)
                    .setMutation(body.mutation)
                    .setStatus(com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED)
                    .setRevision(nextRevision)
                    .build(),
            )
            .setDeal(target)
            .build()
    }

    // ---------------------------------------------------------------- 票 #374 和 Missy 對話（假雲端）
    val chatCalls = mutableListOf<com.toptomcruise.missy.v2.ChatTurnRequest>()
    /** 模型回什麼由測試決定；預設什麼都不做。 */
    var chatModel: (com.toptomcruise.missy.v2.ChatTurnRequest) -> com.toptomcruise.missy.v2.ChatTurnResponse =
        { com.toptomcruise.missy.v2.ChatTurnResponse.getDefaultInstance() }
    var chatFailure: ApiException? = null
    var chatGate: CompletableDeferred<Unit>? = null
    /** 票 #419：雲端回答之前先回報「正在查什麼」。 */
    var chatProgress: List<String> = emptyList()

    override suspend fun chatTurn(
        request: com.toptomcruise.missy.v2.ChatTurnRequest,
        onProgress: (String) -> Unit,
    ): com.toptomcruise.missy.v2.ChatTurnResponse {
        chatProgress.forEach(onProgress)
        return chatTurn(request)
    }
    // ---------------------------------------------------------------- 票 #527 傳檔案
    /** 帶檔案的那一次先回報的狀態、卡住的閘。 */
    var fileStates: List<com.toptomcruise.missy.v2.ChatFileState> = emptyList()
    var fileGate: CompletableDeferred<Unit>? = null
    /** 前幾個帶檔案的請求先放行（分批讀的中途卡住）。 */
    var fileGateAfter = 0
    var voiceText: String = ""
    var voiceFailure: ApiException? = null
    val voiceCalls = mutableListOf<ByteArray>()

    override suspend fun chatTurn(
        request: com.toptomcruise.missy.v2.ChatTurnRequest,
        onProgress: (String) -> Unit,
        onFileState: (com.toptomcruise.missy.v2.ChatFileState) -> Unit,
    ): com.toptomcruise.missy.v2.ChatTurnResponse {
        if (request.hasFile()) {
            fileStates.forEach(onFileState)
            if (chatCalls.count { it.hasFile() } >= fileGateAfter) fileGate?.await()
        }
        return chatTurn(request, onProgress)
    }

    override suspend fun chatVoice(wav: ByteArray): com.toptomcruise.missy.v2.ChatVoiceResult {
        failIfExpired()
        voiceCalls += wav
        voiceFailure?.let { throw it }
        return com.toptomcruise.missy.v2.ChatVoiceResult.newBuilder().setText(voiceText).build()
    }
    val undoBrandCalls = mutableListOf<String>()
    var undoBrandFailure: ApiException? = null
    var undoBrandGate: CompletableDeferred<Unit>? = null

    override suspend fun chatTurn(request: com.toptomcruise.missy.v2.ChatTurnRequest): com.toptomcruise.missy.v2.ChatTurnResponse {
        failIfExpired()
        chatCalls += request
        chatGate?.await()
        chatFailure?.let { failure ->
            chatFailure = null
            throw failure
        }
        return chatModel(request).toBuilder().setRequestId(request.requestId).build()
    }

    override suspend fun undoCreateBrand(brandId: String) {
        failIfExpired()
        undoBrandCalls += brandId
        undoBrandGate?.await()
        undoBrandFailure?.let { failure ->
            undoBrandFailure = null
            throw failure
        }
        // 底下有聯絡人或改過版本的不能收（雲端的 brandInUse 與版本檢查）。
        val used = contacts.values.any { brandId in it.brandIdsList && it.state == ContactState.CONTACT_STATE_ACTIVE }
        if (used || (brands[brandId]?.revision ?: 1) != 1L) throw ApiException("conflict", 409, "這個品牌已經用過，不能復原")
        brands.remove(brandId)
    }

    // ---------------------------------------------------------------- 票 #442 匯入名單（假雲端）
    val importRequests = mutableListOf<BrandImportRequest>()
    var importAnswer: (BrandImportRequest) -> BrandImportResponse = { BrandImportResponse.getDefaultInstance() }
    var importGate: CompletableDeferred<Unit>? = null
    var importFailure: ApiException? = null
    val importedBrandCalls = mutableListOf<CreateBrandRequest>()
    /** 匯入建立品牌只讓前幾次成功，之後斷線。 */
    var importedBrandLimit = Int.MAX_VALUE
    val brandNoteCalls = mutableListOf<SetBrandNote>()
    /** 匯入建立品牌卡在這裡，模擬加入途中。 */
    var importedBrandGate: CompletableDeferred<Unit>? = null

    override suspend fun analyzeBrandList(request: BrandImportRequest): BrandImportResponse {
        failIfExpired()
        importRequests += request
        importGate?.await()
        importFailure?.let { failure ->
            importFailure = null
            throw failure
        }
        return importAnswer(request)
    }

    override suspend fun createImportedBrand(requestId: String, displayName: String, note: String): Brand {
        importedBrandCalls += CreateBrandRequest.newBuilder().setRequestId(requestId).setDisplayName(displayName).setNote(note).build()
        if (importedBrandCalls.size > importedBrandLimit) throw ApiException.network(java.io.IOException("斷線"))
        importedBrandGate?.await()
        val replay = brandRequests.containsKey(requestId)
        val created = createBrand(requestId, displayName)
        if (!replay && note.isNotEmpty()) brands[created.brandId] = brands.getValue(created.brandId).toBuilder().setNote(note).build()
        return brands.getValue(created.brandId)
    }

    override suspend fun setBrandNote(brandId: String, bodyJson: String): BrandMutationResult {
        failIfExpired()
        val request = SetBrandNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        brandNoteCalls += request
        val current = brands.getValue(brandId)
        val applied = request.mutation.baseRevision == current.revision
        val next = if (applied) current.toBuilder().setNote(request.note).setRevision(current.revision + 1).build() else current
        brands[brandId] = next
        return BrandMutationResult.newBuilder()
            .setReceipt(
                Receipt.newBuilder()
                    .setMutation(request.mutation)
                    .setStatus(if (applied) ReceiptStatus.RECEIPT_STATUS_APPLIED else ReceiptStatus.RECEIPT_STATUS_CONFLICT)
                    .setRevision(next.revision),
            )
            .setBrand(next)
            .build()
    }

    /** 清單讀取：延遲或失敗（品牌目錄與全部商機各自可控）。 */
    var listBrandsGate: CompletableDeferred<Unit>? = null
    var workspaceDealsGate: CompletableDeferred<Unit>? = null
    var workspaceDealsFailure: ApiException? = null

    override suspend fun workspaceDeals(): WorkspaceDeals {
        failIfExpired()
        workspaceDealsGate?.await()
        workspaceDealsFailure?.let { throw it }
        return WorkspaceDeals.getDefaultInstance()
    }

    data class BrandRenameCall(val brandId: String, val clientMutationId: String, val baseRevision: Long, val displayName: String)
    val brandRenameCalls = mutableListOf<BrandRenameCall>()
    private val brandRenameReceipts = mutableMapOf<String, BrandMutationResult>()
    var renameBrandFailure: ApiException? = null
    var renameBrandGate: CompletableDeferred<Unit>? = null
    /** 雲端已改名，但回應在網路途中掉了：重送同一個 client_mutation_id 拿回同一張回執。 */
    var dropNextRenameBrandResponse: Boolean = false

    override suspend fun renameBrand(brandId: String, bodyJson: String): BrandMutationResult {
        failIfExpired()
        val request = RenameBrand.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val mutation = request.mutation
        brandRenameCalls += BrandRenameCall(brandId, mutation.clientMutationId, mutation.baseRevision, request.displayName)
        renameBrandGate?.await()
        renameBrandFailure?.let { failure ->
            renameBrandFailure = null
            throw failure
        }
        brandRenameReceipts[mutation.clientMutationId]?.let { return it }
        val current = brands.getValue(brandId)
        val applied = mutation.baseRevision == current.revision
        val next = if (applied) {
            current.toBuilder().setDisplayName(request.displayName.trim()).setRevision(current.revision + 1).build()
        } else {
            current
        }
        brands[brandId] = next
        val result = BrandMutationResult.newBuilder()
            .setReceipt(
                Receipt.newBuilder()
                    .setMutation(mutation)
                    .setStatus(if (applied) ReceiptStatus.RECEIPT_STATUS_APPLIED else ReceiptStatus.RECEIPT_STATUS_CONFLICT)
                    .setRevision(next.revision),
            )
            .setBrand(next)
            .build()
        brandRenameReceipts[mutation.clientMutationId] = result
        if (dropNextRenameBrandResponse) {
            dropNextRenameBrandResponse = false
            throw ApiException.network(java.io.IOException("回應在網路途中遺失"))
        }
        return result
    }

    override suspend fun listBrands(): BrandList {
        failIfExpired()
        listBrandsGate?.await()
        return BrandList.newBuilder().setWorkspaceId("ws_test").addAllBrands(brands.values).build()
    }

    override suspend fun createBrand(requestId: String, displayName: String): Brand {
        failIfExpired()
        brandCreateCalls += BrandCreateCall(requestId, displayName)
        createBrandGate?.await()
        createBrandFailure?.let { failure ->
            createBrandFailure = null
            throw failure
        }
        brandRequests[requestId]?.let { return it }
        val created = com.toptomcruise.missy.v2.brand {
            brandId = "brand_created_${brands.size + 1}"
            this.displayName = displayName.trim()
            revision = 1
            createdAt = timestampFromEpochMillis(1)
            updatedAt = timestampFromEpochMillis(1)
        }
        brandRequests[requestId] = created
        brands[created.brandId] = created
        if (dropNextCreateBrandResponse) {
            dropNextCreateBrandResponse = false
            throw ApiException.network(java.io.IOException("回應在網路途中遺失"))
        }
        return created
    }

    // ---------------------------------------------------------------- 票 #291 聯絡人上雲（假雲端）
    data class ContactCreateCall(val clientMutationId: String, val request: CreateContact)
    val contactCreateCalls = mutableListOf<ContactCreateCall>()
    /** 雲端實際存在的聯絡人（依建立順序）；測試可先 seed 好模擬另一台手機已有的資料。 */
    val contacts = LinkedHashMap<String, com.toptomcruise.missy.v2.Contact>()
    private val contactReceipts = mutableMapOf<String, ContactMutationResult>()
    var contactListCalls = 0
    var contactCreateGate: CompletableDeferred<Unit>? = null
    /** 雲端收到聯絡人寫入之前要發生的事（別的手機在這一刻改了資料）。 */
    var beforeContactWrite: () -> Unit = {}
    var contactCreateFailure: ApiException? = null
    var loseNextContactResponse = false

    override suspend fun listContacts(): ContactList {
        failIfExpired()
        contactListCalls++
        val snapshot = ContactList.newBuilder()
            .setWorkspaceId("ws_test")
            .addAllContacts(contacts.values.filter { it.state == ContactState.CONTACT_STATE_ACTIVE })
            .build()
        // 回應在路上：內容是按下那一刻的雲端，放行前別的寫入可能已經完成。
        contactListGate?.let { gate -> contactListGate = null; gate.await() }
        return snapshot
    }

    var contactListGate: CompletableDeferred<Unit>? = null
    val contactUpdateCalls = mutableListOf<UpdateContact>()
    val contactDeleteCalls = mutableListOf<DeleteContact>()
    var contactUpdateGate: CompletableDeferred<Unit>? = null
    var contactDeleteFailure: ApiException? = null

    /** 模擬另一台手機改了雲端那一筆：版本加一。 */
    fun editContactElsewhere(contactId: String, change: com.toptomcruise.missy.v2.Contact.Builder.() -> Unit) {
        val next = contacts.getValue(contactId).toBuilder()
        next.change()
        contacts[contactId] = next.setRevision(next.revision + 1).build()
    }

    private fun contactReceipt(
        mutation: com.toptomcruise.missy.v2.MutationRef,
        revision: Long,
        conflictField: String? = null,
    ): Receipt {
        val receipt = Receipt.newBuilder()
            .setWorkspaceId(mutation.workspaceId)
            .setMutation(mutation)
            .setStatus(if (conflictField == null) ReceiptStatus.RECEIPT_STATUS_APPLIED else ReceiptStatus.RECEIPT_STATUS_CONFLICT)
            .setRevision(revision)
            .setAppliedAt(timestampFromEpochMillis(1))
        if (conflictField != null) {
            receipt.addConflicts(
                com.toptomcruise.missy.v2.fieldConflict {
                    field = conflictField
                    baseRevision = mutation.baseRevision
                    serverRevision = revision
                },
            )
        }
        return receipt.build()
    }

    private fun finishContactWrite(clientId: String, result: ContactMutationResult): ContactMutationResult {
        contactReceipts[clientId] = result
        if (loseNextContactResponse) {
            loseNextContactResponse = false
            throw ApiException.network(IOException("回應在網路途中遺失"))
        }
        return result
    }

    override suspend fun updateContact(request: UpdateContact): ContactMutationResult {
        failIfExpired()
        contactUpdateCalls += request
        beforeContactWrite()
        contactUpdateGate?.await()
        val mutation = request.mutation
        contactReceipts[mutation.clientMutationId]?.let { return it }
        val current = contacts[mutation.entityId] ?: throw ApiException("not_found", 404, "找不到這個聯絡人")
        fun conflict(field: String, existing: com.toptomcruise.missy.v2.Contact? = null): ContactMutationResult {
            val result = ContactMutationResult.newBuilder()
                .setReceipt(contactReceipt(mutation, existing?.revision ?: current.revision, field))
                .setContact(current)
            existing?.let { result.existingContact = it }
            return finishContactWrite(mutation.clientMutationId, result.build())
        }
        if (current.state == ContactState.CONTACT_STATE_DELETED) return conflict("state")
        if (current.revision != mutation.baseRevision) return conflict("revision")
        val email = request.email.trim().lowercase()
        contacts.values.firstOrNull {
            email.isNotEmpty() && it.contactId != current.contactId &&
                it.state == ContactState.CONTACT_STATE_ACTIVE && it.email.equals(email, ignoreCase = true)
        }?.let { return conflict("email", it) }
        val next = current.toBuilder()
            .clearBrandIds()
            .addAllBrandIds(request.brandIdsList.distinct().sorted())
            .setName(request.name.trim())
            .setEmail(email)
            .setTitle(request.title.trim())
            .setRevision(current.revision + 1)
            .build()
        contacts[next.contactId] = next
        return finishContactWrite(
            mutation.clientMutationId,
            ContactMutationResult.newBuilder().setReceipt(contactReceipt(mutation, next.revision)).setContact(next).build(),
        )
    }

    override suspend fun deleteContact(request: DeleteContact): ContactMutationResult {
        failIfExpired()
        contactDeleteCalls += request
        contactDeleteFailure?.let { failure -> contactDeleteFailure = null; throw failure }
        val mutation = request.mutation
        contactReceipts[mutation.clientMutationId]?.let { return it }
        val current = contacts[mutation.entityId] ?: throw ApiException("not_found", 404, "找不到這個聯絡人")
        val deleted = current.state == ContactState.CONTACT_STATE_DELETED
        if (!deleted && current.revision != mutation.baseRevision) {
            return finishContactWrite(
                mutation.clientMutationId,
                ContactMutationResult.newBuilder().setReceipt(contactReceipt(mutation, current.revision, "revision")).setContact(current).build(),
            )
        }
        val next = if (deleted) current else current.toBuilder()
            .setState(ContactState.CONTACT_STATE_DELETED)
            .setRevision(current.revision + 1)
            .setDeletedAt(timestampFromEpochMillis(2))
            .build()
        contacts[next.contactId] = next
        return finishContactWrite(
            mutation.clientMutationId,
            ContactMutationResult.newBuilder().setReceipt(contactReceipt(mutation, next.revision)).setContact(next).build(),
        )
    }

    override suspend fun createContact(request: CreateContact): ContactMutationResult {
        failIfExpired()
        val clientId = request.mutation.clientMutationId
        contactCreateCalls += ContactCreateCall(clientId, request)
        beforeContactWrite()
        contactCreateGate?.await()
        contactCreateFailure?.let { failure ->
            contactCreateFailure = null
            throw failure
        }
        contactReceipts[clientId]?.let { return it }
        val name = request.name.trim()
        val email = request.email.trim().lowercase()
        val title = request.title.trim()
        val brandIds = request.brandIdsList.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        if (email.isNotEmpty()) {
            contacts.values.firstOrNull { it.state == ContactState.CONTACT_STATE_ACTIVE && it.email.equals(email, ignoreCase = true) }?.let { existing ->
                val receipt = Receipt.newBuilder()
                    .setWorkspaceId(request.mutation.workspaceId)
                    .setMutation(request.mutation)
                    .setStatus(ReceiptStatus.RECEIPT_STATUS_CONFLICT)
                    .setRevision(existing.revision)
                    .addConflicts(
                        com.toptomcruise.missy.v2.fieldConflict {
                            field = "email"
                            baseRevision = 0
                            serverRevision = existing.revision
                        },
                    )
                    .setAppliedAt(timestampFromEpochMillis(1))
                    .build()
                val result = ContactMutationResult.newBuilder().setReceipt(receipt).setExistingContact(existing).build()
                contactReceipts[clientId] = result
                return result
            }
        }
        val created = com.toptomcruise.missy.v2.Contact.newBuilder()
            .setWorkspaceId(request.mutation.workspaceId)
            .setContactId("contact_fake_${contacts.size + 1}")
            .addAllBrandIds(brandIds)
            .setName(name)
            .setEmail(email)
            .setTitle(title)
            .setRevision(1)
            .setState(ContactState.CONTACT_STATE_ACTIVE)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        contacts[created.contactId] = created
        val receipt = Receipt.newBuilder()
            .setWorkspaceId(request.mutation.workspaceId)
            .setMutation(request.mutation)
            .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
            .setRevision(1)
            .setAppliedAt(timestampFromEpochMillis(1))
            .build()
        val result = ContactMutationResult.newBuilder().setReceipt(receipt).setContact(created).build()
        contactReceipts[clientId] = result
        if (loseNextContactResponse) {
            loseNextContactResponse = false
            throw ApiException.network(IOException("回應在網路途中遺失"))
        }
        return result
    }

    // ---------------------------------------------------------------- 票 #541 撤回自動歸屬（假雲端）
    /** 預設跟舊雲端一樣不收；開了才真的撤回目前這份草稿的自動歸屬。 */
    var autoUndoApplies = false
    var autoUndoCalls = 0

    override suspend fun undoDraftAutoActions(draftId: String, bodyJson: String): com.toptomcruise.missy.v2.UndoDraftAutoActionsResult {
        if (!autoUndoApplies) return super.undoDraftAutoActions(draftId, bodyJson)
        autoUndoCalls++
        val current = checkNotNull(draft)
        val next = current.toBuilder().setRevision(current.revision + 1)
            .setAutoAssignmentState(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE)
            .build()
        draft = next
        return com.toptomcruise.missy.v2.UndoDraftAutoActionsResult.newBuilder().setDraft(next)
            .setReceipt(Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).setRevision(next.revision))
            .build()
    }

    // ---------------------------------------------------------------- 票 #60 Gmail 連接（假雲端）
    data class GmailConnectCall(val clientMutationId: String, val serverAuthCode: String)
    val gmailConnectCalls = mutableListOf<GmailConnectCall>()
    var gmailDisconnectCalls: Int = 0
    var gmailGetCalls: Int = 0
    @Volatile var gmailGetFailure: ApiException? = null
    /** 同一個 client_mutation_id 真的套用幾次（重送回同一結果不算）。 */
    var gmailAppliedCount: Int = 0
    var gmailCurrent: GmailConnection = notConnectedGmail()
    var gmailConnectedEmail: String = "tom@qinghe.example"
    var gmailReadScope: Boolean = true
    var gmailConnectFailure: ApiException? = null
    var gmailDisconnectFailure: ApiException? = null
    var gmailConnectGate: CompletableDeferred<Unit>? = null
    var gmailDisconnectGate: CompletableDeferred<Unit>? = null
    var gmailGetGate: CompletableDeferred<Unit>? = null
    /** 雲端已套用但回應遺失：下一次同一個 id 重送回同一個結果。 */
    var gmailLoseNextConnectResponse: Boolean = false
    /** 授權碼已被 Google 用掉，但雲端在存下結果前就斷線：同一個碼重試會回 400。 */
    var gmailLoseConnectAfterCodeUse: Boolean = false
    private val gmailReceipts = mutableMapOf<String, GmailConnection>()
    private val gmailUsedCodes = mutableSetOf<String>()

    fun seedGmail(state: GmailConnectionState, email: String) {
        gmailCurrent = when (state) {
            GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED,
            GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED,
            -> GmailConnection.newBuilder()
                .setState(state)
                .setGoogleAccountEmail(email)
                .addScopes(GMAIL_READ_SCOPE)
                .build()
            else -> notConnectedGmail()
        }
    }

    private fun notConnectedGmail(): GmailConnection = GmailConnection.newBuilder()
        .setState(GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED)
        .build()

    override suspend fun gmailConnection(): GmailConnection {
        failIfExpired()
        gmailGetCalls++
        gmailGetFailure?.let { throw it }
        gmailGetGate?.await()
        return gmailCurrent
    }

    override suspend fun connectGmail(clientMutationId: String, serverAuthCode: String): GmailConnection {
        failIfExpired()
        gmailConnectCalls += GmailConnectCall(clientMutationId, serverAuthCode)
        gmailConnectGate?.await()
        gmailConnectFailure?.let { throw it }
        gmailReceipts[clientMutationId]?.let { return it }
        if (serverAuthCode in gmailUsedCodes) {
            throw ApiException("bad_request", 400, "Google 授權碼無效或已用過，請重新連接")
        }
        gmailUsedCodes += serverAuthCode
        if (gmailLoseConnectAfterCodeUse) {
            gmailLoseConnectAfterCodeUse = false
            throw ApiException.network(java.io.IOException("回應遺失"))
        }
        val result = if (!gmailReadScope) {
            notConnectedGmail()
        } else {
            GmailConnection.newBuilder()
                .setState(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED)
                .setGoogleAccountEmail(gmailConnectedEmail)
                .addScopes(GMAIL_READ_SCOPE)
                .build()
        }
        gmailReceipts[clientMutationId] = result
        gmailCurrent = result
        gmailAppliedCount++
        if (gmailLoseNextConnectResponse) {
            gmailLoseNextConnectResponse = false
            throw ApiException.network(java.io.IOException("回應遺失"))
        }
        return result
    }

    override suspend fun disconnectGmail(): GmailConnection {
        failIfExpired()
        gmailDisconnectCalls++
        gmailDisconnectGate?.await()
        gmailDisconnectFailure?.let { throw it }
        gmailCurrent = notConnectedGmail()
        return gmailCurrent
    }

    override suspend fun logoutAll() {
        logoutAllCalls++
        failIfExpired()
        logoutAllError?.let { throw it }
        expiredSession = true
    }

    /** 雲端說這個登入過期了：所有帶登入的請求都回 401，什麼都不套用（票 #40）。 */
    var expiredSession = false

    /** 真的套用過的 clientMutationId：同一個 id 重放不會多一筆。 */
    val appliedIds = mutableListOf<String>()
    var revision = 4L
    var conflictEveryThing = false
    var nextConflictField: String = "subject"
    /**
     * 待辦回覆：回傳雲端讀成的日期（ISO）；回 null 代表讀不懂，回 4xx 且期限不變。
     * 沒設定就維持原本語義（回執成功、草稿不動），其他測試不受影響。
     */
    var replyDue: ((String) -> String?)? = null
    /** 下一次待辦回覆要回的 4xx（額度、其他拒絕）；用完就清掉，期限不改。 */
    var replyReject: com.toptomcruise.missy.v2.data.net.ApiException? = null
    /** 下一次待辦動作（稍後／移除等）要回的 4xx；用完就清掉，雲端不套用。 */
    var todoReject: com.toptomcruise.missy.v2.data.net.ApiException? = null
    /** 下一次任何送出要回的失敗（斷線、5xx）；用完就清掉，雲端不套用。 */
    var nextSendFailure: com.toptomcruise.missy.v2.data.net.ApiException? = null
    /**
     * 下一次送出先套用、再把回應丟掉（回程斷線）：同一個 client_mutation_id 重送只拿回同一張回執。
     * 用完就清掉；和 [nextSendFailure] 的差別是雲端真的改了。
     */
    var loseNextSendResponse = false
    private val receipts = mutableMapOf<String, Receipt>()
    private val calls = AtomicInteger()

    data class DraftCall(
        val recordingId: String,
        val brandId: String,
        val transcript: List<TranscriptSegment>,
        val startedAtMs: Long,
        val timezone: String,
        val durationMs: Long,
        val segmentCount: Int,
        val missingRanges: List<TimeRange>,
        val rememberedTerms: List<String> = emptyList(),
        val dealId: String = "",
        val source: String = "",
        val counterpartLineName: String = "",
    )

    data class UploadCall(
        val recordingId: String,
        val index: Int,
        val audio: ByteArray,
        val startMs: Long,
        val endMs: Long,
        val digest: String,
        val termsHeader: String,
    )

    override suspend fun devSession(workspaceId: String): String = "token"

    override suspend fun googleSession(idToken: String): GoogleSession = googleSessionResult

    override suspend fun uploadSegment(
        recordingId: String,
        index: Int,
        audio: ByteArray,
        startMs: Long,
        endMs: Long,
        localDigest: String,
        rememberedTermsHeader: String,
        draftContext: com.toptomcruise.missy.v2.data.net.UploadDraftContext?,
    ): SegmentUploadResponse {
        failIfExpired()
        val call = UploadCall(recordingId, index, audio, startMs, endMs, localDigest, rememberedTermsHeader)
        uploads += call
        return uploadResponse(call)
    }

    var transcriptionResponse: (String) -> TranscriptionJob = { TranscriptionJob.getDefaultInstance() }
    var skipResponse: ((String, Int) -> TranscriptionJob)? = null
    var skipFailure: ApiException? = null
    val skipCalls = mutableListOf<Pair<String, Int>>()
    override suspend fun transcription(recordingId: String): TranscriptionJob {
        failIfExpired()
        return transcriptionResponse(recordingId)
    }
    override suspend fun skipSegment(recordingId: String, index: Int): TranscriptionJob {
        failIfExpired()
        skipCalls += recordingId to index
        skipFailure?.let { throw it }
        return skipResponse?.invoke(recordingId, index) ?: TranscriptionJob.getDefaultInstance()
    }

    // ---------------------------------------------------------------- 票 #486 非同步轉錄拉回
    var pullResponse: (String) -> TranscriptionPullResponse = { TranscriptionPullResponse.getDefaultInstance() }
    /** 票 #486：可依 pull 是否帶重試標頭回不同結果；沒設定就沿用 pullResponse。 */
    var pullResponseWithRetry: ((String, Boolean) -> TranscriptionPullResponse)? = null
    val pullRetries = mutableListOf<Boolean>()
    var confirmFailure: ApiException? = null
    data class ConfirmCall(val recordingId: String, val draftId: String, val segmentIndices: List<Int>)
    val confirmCalls = mutableListOf<ConfirmCall>()

    override suspend fun pullTranscription(recordingId: String, retry: Boolean): TranscriptionPullResponse {
        failIfExpired()
        pullRetries += retry
        return pullResponseWithRetry?.invoke(recordingId, retry) ?: pullResponse(recordingId)
    }

    override suspend fun confirmTranscription(
        recordingId: String,
        draftId: String,
        segmentIndices: List<Int>,
    ): ConfirmTranscriptionResponse {
        failIfExpired()
        confirmCalls += ConfirmCall(recordingId, draftId, segmentIndices)
        confirmFailure?.let { throw it }
        return ConfirmTranscriptionResponse.newBuilder()
            .setRecordingId(recordingId)
            .setClearedSegments(segmentIndices.size)
            .setDraftConfirmed(draftId.isNotEmpty())
            .build()
    }

    // ---------------------------------------------------------------- 票 #487 推播權杖登記
    val pushRegisterCalls = mutableListOf<String>()
    var pushUnregisterCalls = 0
    var pushRegisterFailure: ApiException? = null
    var pushUnregisterFailure: ApiException? = null

    override suspend fun registerPushDevice(token: String): RegisterPushDeviceResponse {
        failIfExpired()
        pushRegisterCalls += token
        pushRegisterFailure?.let { throw it }
        return RegisterPushDeviceResponse.newBuilder()
            .setDevice(com.toptomcruise.missy.v2.pushDeviceRegistration {
                workspaceId = "ws_test"
                deviceId = "device_test"
            })
            .build()
    }

    override suspend fun unregisterPushDevice() {
        failIfExpired()
        pushUnregisterCalls += 1
        pushUnregisterFailure?.let { throw it }
    }

    override suspend fun judgeCall(recordingId: String, audio: ByteArray): CallJudgementResponse {
        failIfExpired()
        judgementCalls += JudgementCall(recordingId, audio)
        return judgementResponse()
    }

    override suspend fun judgeCalendarEvents(request: CalendarEventJudgementRequest): CalendarEventJudgementResponse {
        failIfExpired()
        synchronized(this@FakeCloudApi) {
            calendarJudgementCalls += CalendarJudgementCall(request)
            calendarJudgementActive++
            calendarJudgementMaxActive = maxOf(calendarJudgementMaxActive, calendarJudgementActive)
        }
        try {
            calendarJudgementFailure?.let { throw it }
            return calendarJudgementResponse(request)
        } finally {
            synchronized(this@FakeCloudApi) { calendarJudgementActive-- }
        }
    }

    override suspend fun createDraft(
        recordingId: String,
        brandId: String,
        transcript: List<TranscriptSegment>,
        startedAtMs: Long,
        timezone: String,
        durationMs: Long,
        segmentCount: Int,
        missingRanges: List<TimeRange>,
        rememberedTerms: List<String>,
        revokePrivateDeletionId: String,
        dealId: String,
        source: String,
        counterpartLineName: String,
    ): Draft {
        failIfExpired()
        draftCalls += DraftCall(
            recordingId, brandId, transcript, startedAtMs, timezone, durationMs, segmentCount, missingRanges, rememberedTerms, dealId, source, counterpartLineName,
        )
        draftFailure?.let { throw it }
        return draft ?: error("沒有設定草稿")
    }

    override suspend fun assignDraftBrand(draftId: String, bodyJson: String): com.toptomcruise.missy.v2.BrandAssignmentResult {
        failIfExpired()
        val body = com.toptomcruise.missy.v2.AssignDraftBrand.newBuilder()
            .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        brandAssignCalls += BrandAssignCall(draftId, clientId, body.mutation.baseRevision, bodyJson)
        brandAssignFailure?.let { failure -> brandAssignFailure = null; throw failure }
        val current = draft ?: throw ApiException("not_found", 404, "找不到草稿")
        val isNew = body.target == com.toptomcruise.missy.v2.BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_NEW_BRAND
        if (!isNew && body.target != com.toptomcruise.missy.v2.BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND) {
            throw ApiException("bad_request", 400, "未知的改選品牌方式")
        }
        val previousBrandId = current.brandId
        val previousDealId = current.dealId
        if (body.mutation.baseRevision != current.revision) {
            val revision = current.revision
            return com.toptomcruise.missy.v2.BrandAssignmentResult.newBuilder()
                .setReceipt(
                    com.toptomcruise.missy.v2.Receipt.newBuilder()
                        .setWorkspaceId(current.workspaceId)
                        .setMutation(com.toptomcruise.missy.v2.MutationRef.newBuilder()
                            .setWorkspaceId(current.workspaceId).setClientMutationId(clientId)
                            .setEntityId(draftId).setBaseRevision(body.mutation.baseRevision).build())
                        .setStatus(com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_CONFLICT)
                        .setRevision(revision)
                        .addConflicts(com.toptomcruise.missy.v2.fieldConflict {
                            field = "brand_id"; baseRevision = body.mutation.baseRevision; serverRevision = revision
                        }).build(),
                )
                .setBrand(com.toptomcruise.missy.v2.brand {
                    this.brandId = current.brandId; this.displayName = current.brandDisplayName; this.revision = 1
                    createdAt = timestampFromEpochMillis(1); updatedAt = timestampFromEpochMillis(1)
                })
                .setPreviousBrandId(previousBrandId).setPreviousDealId(previousDealId)
                .build()
        }
        val targetBrandId: String
        val targetBrandName: String
        if (isNew) {
            targetBrandId = "brand_call_${brands.size + 1}"
            targetBrandName = body.displayName
            brands[targetBrandId] = com.toptomcruise.missy.v2.brand {
                this.brandId = targetBrandId; this.displayName = targetBrandName; this.revision = 1
                createdAt = timestampFromEpochMillis(1); updatedAt = timestampFromEpochMillis(1)
            }
        } else {
            targetBrandId = body.brandId
            targetBrandName = brands[targetBrandId]?.displayName?.takeIf { it.isNotBlank() } ?: current.brandDisplayName
        }
        val nextRevision = current.revision + 1
        val brandChanged = targetBrandId != previousBrandId
        val nextDealId = when {
            isNew -> ""
            body.restoreDealId.isNotBlank() -> body.restoreDealId
            brandChanged -> ""
            else -> current.dealId
        }
        val nextDeal = nextDealId.takeIf { it.isNotBlank() }?.let { deals[it] }
        draft = current.toBuilder()
            .setBrandId(targetBrandId)
            .setBrandDisplayName(targetBrandName)
            .setBrandAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setBrandAssignmentSource(com.toptomcruise.missy.v2.DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN)
            .setDealId(nextDealId)
            .setDealShortName(nextDeal?.shortName ?: if (nextDealId.isBlank()) "" else current.dealShortName)
            .setAssignmentStatus(
                when {
                    nextDealId.isBlank() -> com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
                    body.restoreDealId.isNotBlank() || brandChanged -> com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
                    else -> current.assignmentStatus
                },
            )
            .setRevision(nextRevision)
            .build()
        return com.toptomcruise.missy.v2.BrandAssignmentResult.newBuilder()
            .setReceipt(
                com.toptomcruise.missy.v2.Receipt.newBuilder()
                    .setWorkspaceId(current.workspaceId)
                    .setMutation(com.toptomcruise.missy.v2.MutationRef.newBuilder()
                        .setWorkspaceId(current.workspaceId).setClientMutationId(clientId)
                        .setEntityId(draftId).setBaseRevision(body.mutation.baseRevision).build())
                    .setStatus(com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED)
                    .setRevision(nextRevision).build(),
            )
            .setBrand(com.toptomcruise.missy.v2.brand {
                this.brandId = targetBrandId; this.displayName = targetBrandName; this.revision = 1
                createdAt = timestampFromEpochMillis(1); updatedAt = timestampFromEpochMillis(1)
            })
            .setPreviousBrandId(previousBrandId).setPreviousDealId(previousDealId)
            .build()
    }

    override suspend fun getDraft(draftId: String): Draft {
        failIfExpired()
        getDraftCalls++
        getDraftGate?.await()
        if (getDraftCancels) {
            getDraftCancels = false
            throw kotlinx.coroutines.CancellationException("worker replaced")
        }
        if (getDraftFailure) error("getDraft failed")
        getDraftFailureStatus?.let { throw ApiException("not_found", it, "找不到這份草稿") }
        return draft ?: error("沒有設定草稿")
    }

    /** 送出的第幾筆要回 429（1 起算）：整批附件中途被拒的畫面測試用。 */
    var reviewRejectAt: Int = -1
    private val sendAttempts = AtomicInteger()

    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        failIfExpired()
        sentMutations += mutation
        receivedIds += mutation.clientMutationId
        nextSendFailure?.let {
            nextSendFailure = null
            throw it
        }
        if (sendAttempts.incrementAndGet() == reviewRejectAt) {
            throw com.toptomcruise.missy.v2.data.net.ApiException("quota_exceeded", 429, "quota")
        }
        receipts[mutation.clientMutationId]?.let { return it }
        // 待辦動作可以被明確拒絕（4xx）：不套用、不算已生效。
        if (mutation.route == MutationRoute.TODO_ACTION) {
            todoReject?.let {
                todoReject = null
                throw it
            }
            val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
                .also { ProtoJson.parseInto(mutation.bodyJson, it) }
                .build()
            if (action.kind == com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY) {
                replyReject?.let {
                    replyReject = null
                    throw it
                }
                replyDue?.let { resolver ->
                    val date = resolver(action.replyText)
                        ?: throw com.toptomcruise.missy.v2.data.net.ApiException("bad_request", 400, "看不出回覆裡的期限")
                    applyReplyToDraft(mutation.entityId, date)
                }
            }
        }
        val receipt = if (conflictEveryThing) {
            Receipt.newBuilder().apply {
                workspaceId = "ws_test"
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = "ws_test"
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_CONFLICT
                revision = this@FakeCloudApi.revision
                addConflicts(
                    com.toptomcruise.missy.v2.fieldConflict {
                        field = nextConflictField
                        baseRevision = mutation.baseRevision
                        serverRevision = this@FakeCloudApi.revision
                    },
                )
            }.build()
        } else {
            // 版本是「這個實體」的下一版，不是所有實體共用一個全域數字；
            // 卡片送出時的 base 也是該實體的版本，回執必須剛好是 base+1 才會被當成自己造成的新版。
            revision = mutation.baseRevision + 1
            Receipt.newBuilder().apply {
                workspaceId = "ws_test"
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = "ws_test"
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED
                this.revision = this@FakeCloudApi.revision
            }.build()
        }
        receipts[mutation.clientMutationId] = receipt
        if (receipt.status == com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED) {
            appliedIds += mutation.clientMutationId
        }
        calls.incrementAndGet()
        if (receipt.status == com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED) {
            applyToDraft(mutation)
            applyPendingToDraft(mutation)
            // 真的雲端補拉會拿到剛套用的那一版；假雲端把內容套進草稿，補拉才不會把使用者剛送出的字蓋回去。
            draft = draft?.toBuilder()?.apply {
                revision = this@FakeCloudApi.revision
                for (i in lettersList.indices) {
                    setLetters(i, getLetters(i).toBuilder().setRevision(this@FakeCloudApi.revision).build())
                }
                for (i in todosList.indices) {
                    setTodos(i, getTodos(i).toBuilder().setRevision(this@FakeCloudApi.revision).build())
                }
                for (i in pendingList.indices) {
                    setPending(i, getPending(i).toBuilder().setRevision(this@FakeCloudApi.revision).build())
                }
            }?.build()
        }
        if (loseNextSendResponse) {
            loseNextSendResponse = false
            throw com.toptomcruise.missy.v2.data.net.ApiException.network(java.io.IOException("回應在網路途中遺失"))
        }
        return receipt
    }

    /** 雲端讀懂回覆：期限換成讀成的日期，來源標成「照你的回覆改」；其他欄位不動。 */
    private fun applyReplyToDraft(todoId: String, date: String) {
        val current = draft ?: return
        val index = current.todosList.indexOfFirst { it.todoId == todoId }
        if (index < 0) return
        val todo = current.getTodos(index)
        draft = current.toBuilder().setTodos(
            index,
            todo.toBuilder().setDue(
                todo.due.toBuilder()
                    .setState(com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_FIXED)
                    .setSource(com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
                    .setDueDate(date),
            ).build(),
        ).build()
    }

    /** 把已套用的信稿編輯寫進假草稿，模擬雲端補拉會回傳的內容。 */
    private fun applyToDraft(mutation: PendingMutation) {
        val current = draft ?: return
        if (mutation.route == MutationRoute.TODO_ACTION) {
            // 真的雲端會把狀態動作套進草稿：補拉才不會把使用者剛完成的卡片又蓋回待辦。
            val index = current.todosList.indexOfFirst { it.todoId == mutation.entityId }
            if (index < 0) return
            val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
                .also { ProtoJson.parseInto(mutation.bodyJson, it) }
                .build()
            val todo = current.getTodos(index)
            val next = when (action.kind) {
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_COMPLETE ->
                    todo.toBuilder().setState(com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE)
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_SNOOZE ->
                    todo.toBuilder()
                        .setState(
                            if (todo.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED) {
                                todo.state
                            } else {
                                com.toptomcruise.missy.v2.TodoState.TODO_STATE_SNOOZED
                            },
                        )
                        .setSnoozedUntil(action.snoozeUntil)
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REMOVE ->
                    todo.toBuilder().setState(com.toptomcruise.missy.v2.TodoState.TODO_STATE_DISMISSED)
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_ADD ->
                    todo.toBuilder().setState(com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED)
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT ->
                    todo.toBuilder().setText(action.text)
                else -> todo.toBuilder()
            }
            draft = current.toBuilder().setTodos(index, next.build()).build()
            return
        }
        if (mutation.route == MutationRoute.LETTER_ATTACHMENT) {
            // 真雲端一次收一個附件：新增放進清單、人移除的留 tombstone（同 workspace-do.ts）。
            val index = current.lettersList.indexOfFirst { it.letterId == mutation.entityId }
            if (index < 0) return
            val edit = com.toptomcruise.missy.v2.LetterAttachmentEdit.newBuilder()
                .also { ProtoJson.parseInto(mutation.bodyJson, it) }
                .build()
            val before = current.getLetters(index)
            val at = before.attachmentsList.indexOfFirst { it.attachmentId == edit.attachmentId }
            val letter = before.toBuilder().apply {
                if (edit.action == com.toptomcruise.missy.v2.AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD) {
                    val added = edit.attachment.toBuilder().setState(AttachmentState.ATTACHMENT_STATE_PRESENT).build()
                    if (at >= 0) setAttachments(at, added) else addAttachments(added)
                } else if (at >= 0) {
                    setAttachments(
                        at,
                        getAttachments(at).toBuilder().setState(AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN).build(),
                    )
                }
            }.build()
            draft = current.toBuilder().setLetters(index, letter).build()
            return
        }
        if (mutation.route != MutationRoute.LETTER_EDIT) return
        val index = current.lettersList.indexOfFirst { it.letterId == mutation.entityId }
        if (index < 0) return
        val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val before = current.getLetters(index)
        val letter = before.toBuilder().apply {
            when (edit.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = edit.text
                LetterField.LETTER_FIELD_TO -> {
                    clearTo()
                    addAllTo(edit.recipientsList)
                }
                LetterField.LETTER_FIELD_CC -> {
                    clearCc()
                    addAllCc(edit.recipientsList)
                }
                LetterField.LETTER_FIELD_BCC -> {
                    clearBcc()
                    addAllBcc(edit.recipientsList)
                }
                LetterField.LETTER_FIELD_BODY -> {
                    if (edit.paragraphIndex == 0) {
                        clearParagraphs()
                        addAllParagraphs(LetterBody.paragraphs(before.paragraphsList, edit.text))
                    } else if (edit.paragraphIndex < paragraphsCount) {
                        setParagraphs(
                            edit.paragraphIndex,
                            getParagraphs(edit.paragraphIndex).toBuilder().setText(edit.text).build(),
                        )
                    }
                }
                else -> Unit
            }
        }.build()
        draft = current.toBuilder().setLetters(index, letter).build()
    }

    /** 待查也要照真雲端套用：狀態、事實一起換；沒談到／不用再問只改狀態，事實留著。 */
    private fun applyPendingToDraft(mutation: PendingMutation) {
        val current = draft ?: return
        if (mutation.route != MutationRoute.PENDING_ANSWER) return
        val index = current.pendingList.indexOfFirst { it.pendingId == mutation.entityId }
        if (index < 0) return
        val answer = PendingAnswer.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val status = when (answer.kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            -> PendingStatus.PENDING_STATUS_ANSWERED
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
            else -> return
        }
        val next = current.toBuilder()
            .setPending(index, current.getPending(index).toBuilder().setStatus(status).build())
        if (status == PendingStatus.PENDING_STATUS_ANSWERED) {
            val facts = next.brandFactsList.toMutableList()
            val factIndex = facts.indexOfFirst { it.pendingId == mutation.entityId }
            val fact = (if (factIndex >= 0) facts[factIndex] else BrandFact.newBuilder()
                .setWorkspaceId("ws_test")
                .setBrandFactId("fact_${mutation.entityId}")
                .setPendingId(mutation.entityId)
                .build()
                ).toBuilder().setText(answer.text).build()
            if (factIndex >= 0) facts[factIndex] = fact else facts += fact
            next.clearBrandFacts().addAllBrandFacts(facts)
        }
        draft = next.build()
    }

    override suspend fun rewrite(
        letterId: String,
        field: String,
        paragraphIndex: Int,
        ask: RewriteAsk,
        askName: String,
        clientMutationId: String,
    ): Suggestion {
        failIfExpired()
        return Suggestion.newBuilder().apply {
            workspaceId = "ws_test"
            suggestionId = "sugg_test"
            this.letterId = letterId
            baseRevision = 1
        }.build()
    }

    // ---------------------------------------------------------------- 票 #224 更新狀況（假雲端）

    data class UpdateDealState(
        var brandId: String = "brand_test",
        var workspaceId: String = "ws_test",
        val facts: MutableList<BrandFact> = mutableListOf(),
        val todos: MutableList<com.toptomcruise.missy.v2.TodoCard> = mutableListOf(),
        val pendings: MutableList<PendingQuestion> = mutableListOf(),
        val letters: MutableList<com.toptomcruise.missy.v2.Letter> = mutableListOf(),
        /** 票 #412：雲端目前的預期成交日。 */
        var expectedClose: com.toptomcruise.missy.v2.ExpectedClose = com.toptomcruise.missy.v2.ExpectedClose.getDefaultInstance(),
        /** 票 #413：雲端目前的推進清單。 */
        var progress: com.toptomcruise.missy.v2.DealProgress = com.toptomcruise.missy.v2.DealProgress.getDefaultInstance(),
    )

    data class UpdateCreateCall(val dealId: String, val text: String, val clientMutationId: String)
    data class UpdateApplyCall(val dealId: String, val suggestionId: String, val clientMutationId: String, val bodyJson: String)

    val updateDeals = LinkedHashMap<String, UpdateDealState>()
    /** 票 #413：要補讀案子的測試才接上；沒接上照舊回 404。 */
    var dealSnapshotReply: ((String) -> com.toptomcruise.missy.v2.DealSnapshot)? = null
    override suspend fun dealSnapshot(dealId: String): com.toptomcruise.missy.v2.DealSnapshot =
        dealSnapshotReply?.invoke(dealId) ?: super.dealSnapshot(dealId)
    val updateCreateCalls = mutableListOf<UpdateCreateCall>()
    val updateModelCalls = mutableListOf<UpdateCreateCall>()
    val updateSuggestions = LinkedHashMap<String, DealUpdateSuggestion>()
    val updateApplyCalls = mutableListOf<UpdateApplyCall>()
    private val updateSuggestionByMutation = mutableMapOf<String, String>()
    private val updateLetterBaselines = mutableMapOf<String, Map<String, com.toptomcruise.missy.v2.Letter>>()
    private val updateBrandBaselines = mutableMapOf<String, Map<String, Brand>>()
    private val updateApplyReceipts = mutableMapOf<String, com.toptomcruise.missy.v2.DealUpdateApplyResult>()
    private val updateAppliedBySuggestion = mutableMapOf<String, com.toptomcruise.missy.v2.DealUpdateApplyResult>()
    var updateNowMs: () -> Long = { 1_767_000_000_000L }
    /** 模型回什麼建議；只要文字看得出更新就回一項，測試可覆寫成固定內容。 */
    var updateModel: (dealId: String, text: String) -> List<DealUpdateItem> = { _, text ->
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
    var updateCreateFailures = mutableListOf<ApiException>()
    var expireNextCreate = false
    var dropNextUpdateCreateResponse = false
    var updateCreateGate: CompletableDeferred<Unit>? = null
    var updateApplyFailures = mutableListOf<ApiException>()
    var dropNextUpdateApplyResponse = false
    var updateApplyGate: CompletableDeferred<Unit>? = null
    private var updateSuggestionCounter = 0

    fun seedUpdateDeal(
        dealId: String,
        brandId: String,
        workspaceId: String,
        facts: List<BrandFact>,
        todos: List<com.toptomcruise.missy.v2.TodoCard>,
        pendings: List<PendingQuestion> = emptyList(),
        letters: List<com.toptomcruise.missy.v2.Letter> = emptyList(),
    ) {
        updateDeals[dealId] = UpdateDealState(
            brandId,
            workspaceId,
            facts.toMutableList(),
            todos.toMutableList(),
            pendings.toMutableList(),
            letters.toMutableList(),
        )
    }

    /** 模擬 Tom 在別台裝置手動回答待查：雲端已經存好事實、待查也標成已回答。 */
    fun answerPendingOnServer(dealId: String, pendingId: String, answer: String) {
        val state = updateDeals[dealId] ?: return
        answerPendingInState(state, dealId, pendingId, answer, updateNowMs())
    }

    /** 模擬 Tom 在別台裝置手動改名：雲端品牌名稱與版本先推進。 */
    fun renameBrandOnServer(brandId: String, displayName: String) {
        val current = brands[brandId] ?: return
        brands[brandId] = current.toBuilder().setDisplayName(displayName).setRevision(current.revision + 1).build()
    }

    /** 回 null 表示這次真的回答成功；否則回這項不套用的原因（跟雲端狀態機一致）。 */
    private fun answerPendingInState(
        state: UpdateDealState,
        dealId: String,
        pendingId: String,
        answer: String,
        now: Long,
    ): DealUpdateApplySkipReason? {
        val at = state.pendings.indexOfFirst { it.pendingId == pendingId }
        if (at < 0) return DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_NOT_IN_DEAL
        val current = state.pendings[at]
        if (current.status != PendingStatus.PENDING_STATUS_OPEN) {
            return DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_PENDING_ALREADY_ANSWERED
        }
        val factId = "bfact_${pendingId.removePrefix("pending_")}"
        val fact = BrandFact.newBuilder()
            .setWorkspaceId(state.workspaceId)
            .setBrandId(state.brandId)
            .setDealId(dealId)
            .setBrandFactId(factId)
            .setPendingId(pendingId)
            .setText(answer)
            .setState(com.toptomcruise.missy.v2.BrandFactState.BRAND_FACT_STATE_CONFIRMED)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(now))
            .setConfirmedAt(timestampFromEpochMillis(now))
            .build()
        state.facts += fact
        state.pendings[at] = current.toBuilder()
            .setStatus(PendingStatus.PENDING_STATUS_ANSWERED)
            .setBrandFactId(factId)
            .setRevision(current.revision + 1)
            .build()
        return null
    }

    fun seedUpdateSuggestion(suggestion: DealUpdateSuggestion) {
        updateSuggestions[suggestion.suggestionId] = suggestion
    }

    fun expireUpdateSuggestion(suggestionId: String) {
        val current = updateSuggestions[suggestionId] ?: return
        updateSuggestions[suggestionId] = current.toBuilder()
            .setStatus(DealUpdateStatus.DEAL_UPDATE_STATUS_EXPIRED)
            .clearItems()
            .build()
    }

    override suspend fun createDealUpdate(dealId: String, bodyJson: String): DealUpdateSuggestion {
        failIfExpired()
        val body = CreateDealUpdateRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val call = UpdateCreateCall(dealId, body.text, body.clientMutationId)
        updateCreateCalls += call
        updateCreateGate?.await()
        updateCreateFailures.removeFirstOrNull()?.let { throw it }
        if (expireNextCreate) {
            expireNextCreate = false
            throw ApiException("expired", 410, "已過期，請重新送出")
        }
        updateSuggestionByMutation[body.clientMutationId]?.let { id ->
            return updateSuggestions[id] ?: throw ApiException("expired", 410, "已過期，請重新送出")
        }
        val state = updateDeals[dealId] ?: UpdateDealState()
        val items = updateModel(dealId, body.text)
        updateModelCalls += call
        val status = if (items.isEmpty()) DbgStatus.NO_SUGGESTION else DbgStatus.PENDING
        val now = updateNowMs()
        val suggestionId = "sugg_${++updateSuggestionCounter}"
        updateLetterBaselines[suggestionId] = state.letters.associate { it.letterId to it.toBuilder().build() }
        updateBrandBaselines[suggestionId] = brands[state.brandId]?.let { mapOf(it.brandId to it.toBuilder().build()) }.orEmpty()
        val suggestion = DealUpdateSuggestion.newBuilder()
            .setWorkspaceId(state.workspaceId)
            .setSuggestionId(suggestionId)
            .setDealId(dealId)
            .setStatus(status)
            .setSource(com.toptomcruise.missy.v2.BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT)
            .addAllItems(items)
            .setCreatedAt(timestampFromEpochMillis(now))
            .setExpiresAt(timestampFromEpochMillis(now + 30L * 86_400_000))
            .build()
        updateSuggestions[suggestionId] = suggestion
        updateSuggestionByMutation[body.clientMutationId] = suggestionId
        if (dropNextUpdateCreateResponse) {
            dropNextUpdateCreateResponse = false
            throw ApiException.network(java.io.IOException("回應遺失"))
        }
        return suggestion
    }

    private object DbgStatus {
        val PENDING = DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING
        val NO_SUGGESTION = DealUpdateStatus.DEAL_UPDATE_STATUS_NO_SUGGESTION
    }

    override suspend fun listDealUpdates(dealId: String): DealUpdateSuggestionList {
        failIfExpired()
        val now = updateNowMs()
        val list = updateSuggestions.values.filter {
            it.dealId == dealId && it.status == DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING &&
                it.expiresAt.seconds * 1000 > now
        }.sortedByDescending { it.createdAt.seconds * 1000 + it.createdAt.nanos / 1_000_000 }
        return DealUpdateSuggestionList.newBuilder()
            .setWorkspaceId(updateDeals[dealId]?.workspaceId ?: "ws_test")
            .setDealId(dealId)
            .addAllSuggestions(list)
            .build()
    }

    override suspend fun applyDealUpdate(dealId: String, suggestionId: String, bodyJson: String): DealUpdateApplyResult {
        failIfExpired()
        val body = ApplyDealUpdateRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        updateApplyCalls += UpdateApplyCall(dealId, suggestionId, clientId, bodyJson)
        updateApplyGate?.await()
        updateApplyFailures.removeFirstOrNull()?.let { throw it }
        if (body.mutation.entityId != suggestionId) throw ApiException("bad_request", 400, "mutation.entity_id 必須等於 suggestion_id")
        updateApplyReceipts[clientId]?.let { cached ->
            if (dropNextUpdateApplyResponse) {
                dropNextUpdateApplyResponse = false
                throw ApiException.network(java.io.IOException("回應遺失"))
            }
            return cached
        }
        val suggestion = updateSuggestions[suggestionId]
        if (suggestion == null || suggestion.dealId != dealId) throw ApiException("not_found", 404, "找不到這筆更新建議")
        val now = updateNowMs()
        if (suggestion.status == DealUpdateStatus.DEAL_UPDATE_STATUS_EXPIRED) {
            throw ApiException("expired", 410, "已過期，請重新送出")
        }
        if (suggestion.status == DealUpdateStatus.DEAL_UPDATE_STATUS_NO_SUGGESTION) {
            throw ApiException("conflict", 409, "這筆更新沒有建議可套用")
        }
        val state = updateDeals.getOrPut(dealId) { UpdateDealState(workspaceId = suggestion.workspaceId) }
        val existingApplied = updateAppliedBySuggestion[suggestionId]
        val results = mutableListOf<DealUpdateApplyItemResult>()
        val updatedLetters = mutableListOf<com.toptomcruise.missy.v2.Letter>()
        if (existingApplied != null) {
            results += existingApplied.itemsList
            updatedLetters += existingApplied.lettersList
        } else {
            if (suggestion.hasExpiresAt() && suggestion.expiresAt.seconds * 1000 <= now) {
                throw ApiException("expired", 410, "已過期，請重新送出")
            }
            suggestion.itemsList.forEachIndexed { index, item ->
                when {
                    item.hasAddFact() -> {
                        val fact = BrandFact.newBuilder()
                            .setWorkspaceId(state.workspaceId)
                            .setBrandId(state.brandId)
                            .setDealId(dealId)
                            .setBrandFactId("bfact_${suggestionId}_${index}")
                            .setText(item.addFact.text)
                            .setState(com.toptomcruise.missy.v2.BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                            .setRevision(1)
                            .setCreatedAt(timestampFromEpochMillis(now))
                            .setConfirmedAt(timestampFromEpochMillis(now))
                            .setSource(
                                BrandFactSource.newBuilder()
                                    .setKind(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT)
                                    .setQuote(item.addFact.quote)
                                    .setOccurredAt(timestampFromEpochMillis(now)),
                            )
                            .build()
                        state.facts += fact
                        results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true).build()
                    }
                    item.hasReplaceFact() -> {
                        val at = state.facts.indexOfFirst { it.brandFactId == item.replaceFact.factId && it.dealId == dealId }
                        if (at < 0) {
                            results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_NOT_IN_DEAL).build()
                        } else if (state.facts[at].revision != item.replaceFact.baseRevision) {
                            results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED).build()
                        } else {
                            val old = state.facts[at]
                            val updated = old.toBuilder()
                                .setText(item.replaceFact.text)
                                .setSource(
                                    BrandFactSource.newBuilder()
                                        .setKind(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT)
                                        .setQuote(item.replaceFact.quote)
                                        .setOccurredAt(timestampFromEpochMillis(now)),
                                )
                                .setRevision(old.revision + 1)
                                .clearLaterUntil()
                                .build()
                            state.facts[at] = updated
                            results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true)
                                .setPreviousFact(old).build()
                        }
                    }
                    item.hasCloseTodo() -> {
                        val at = state.todos.indexOfFirst { it.todoId == item.closeTodo.todoId && it.dealId == dealId }
                        if (at < 0) {
                            results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_NOT_IN_DEAL).build()
                        } else {
                            val old = state.todos[at]
                            val finished = old.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE ||
                                old.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_DISMISSED
                            if (finished || old.revision != item.closeTodo.baseRevision) {
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                    .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED).build()
                            } else {
                                val updated = old.toBuilder()
                                    .setState(com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE)
                                    .clearSnoozedUntil()
                                    .setRevision(old.revision + 1)
                                    .setCloseSource(
                                        TodoCloseSource.newBuilder()
                                            .setSuggestionId(suggestionId)
                                            .setQuote(item.closeTodo.quote)
                                            .setClosedAt(timestampFromEpochMillis(now)),
                                    )
                                    .build()
                                state.todos[at] = updated
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true).build()
                            }
                        }
                    }
                    item.hasUpdateTodo() -> {
                        val todoId = item.updateTodo.todoId
                        val at = state.todos.indexOfFirst { it.todoId == todoId && it.dealId == dealId }
                        if (at < 0) {
                            results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_NOT_IN_DEAL).build()
                        } else {
                            val old = state.todos[at]
                            val finished = old.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE ||
                                old.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_DISMISSED
                            if (finished) {
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                    .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED).build()
                            } else {
                                val builder = old.toBuilder().setRevision(old.revision + 1)
                                if (item.updateTodo.text.isNotBlank()) builder.setText(item.updateTodo.text)
                                if (item.updateTodo.dueDate.isNotBlank()) {
                                    val raw = item.updateTodo.dueDate
                                    val dueBuilder = com.toptomcruise.missy.v2.TodoDue.newBuilder()
                                        .setState(com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_FIXED)
                                        .setSource(com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
                                    if (raw.contains('T')) {
                                        val local = java.time.LocalDateTime.parse(raw)
                                        val instant = local.atZone(java.time.ZoneId.of("Asia/Taipei")).toInstant()
                                        dueBuilder.setDueAt(timestampFromEpochMillis(instant.toEpochMilli()))
                                    } else {
                                        dueBuilder.setDueDate(raw)
                                    }
                                    builder.setDue(dueBuilder.build())
                                }
                                state.todos[at] = builder.build()
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true).build()
                            }
                        }
                    }
                    item.hasAddTodo() -> {
                        val dueDate = item.addTodo.dueDate.substringBefore('T')
                        val todoId = "todo_${suggestionId.removePrefix("sugg_")}_update_$index"
                        val draftId = state.todos.firstOrNull()?.draftId.orEmpty()
                        val created = com.toptomcruise.missy.v2.TodoCard.newBuilder()
                            .setWorkspaceId(state.workspaceId)
                            .setTodoId(todoId)
                            .setDraftId(draftId)
                            .setText(item.addTodo.text)
                            .setState(com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED)
                            .setAcceptsInput(true)
                            .setRevision(1)
                            .setDealId(dealId)
                            .setDue(
                                com.toptomcruise.missy.v2.TodoDue.newBuilder()
                                    .setState(
                                        if (dueDate.isBlank()) com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_PENDING
                                        else com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_FIXED,
                                    )
                                    .setSource(com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT)
                                    .setDueDate(dueDate)
                                    .build(),
                            )
                            .build()
                        state.todos += created
                        results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true).build()
                    }
                    item.hasSetExpectedClose() -> {
                        val wanted = item.setExpectedClose
                        val changed = state.expectedClose.revision != wanted.baseRevision
                        if (!changed) {
                            state.expectedClose = com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
                                .setDate(wanted.date)
                                .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN)
                                .setBasis(
                                    com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder()
                                        .setSuggestionId(suggestionId)
                                        .setQuote(wanted.quote),
                                )
                                .setRevision(state.expectedClose.revision + 1)
                                .build()
                        }
                        results += DealUpdateApplyItemResult.newBuilder()
                            .setIndex(index)
                            .setItem(item)
                            .setApplied(!changed)
                            .apply { if (changed) setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED) }
                            .build()
                    }
                    item.hasSetProgress() -> {
                        // 照雲端：只套手機點名的那幾項；版本對不上的不蓋。
                        val wanted = item.setProgress
                        val entries = state.progress.entriesList.associateBy { it.itemId }.toMutableMap()
                        val current = entries[wanted.itemId]
                        val skip = when {
                            index !in body.progressIndexesList -> DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_NOT_CHOSEN
                            (current?.revision ?: 0L) != wanted.baseRevision -> DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED
                            else -> null
                        }
                        if (skip == null) {
                            entries[wanted.itemId] = com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                                .setItemId(wanted.itemId)
                                .apply { if (wanted.hasValue()) value = wanted.value else done = true }
                                .setRevision(wanted.baseRevision + 1)
                                .setRecordedAt(timestampFromEpochMillis(now))
                                .build()
                            state.progress = state.progress.toBuilder()
                                .setRevision(state.progress.revision + 1)
                                .clearEntries()
                                .addAllEntries(entries.values)
                                .build()
                        }
                        results += DealUpdateApplyItemResult.newBuilder()
                            .setIndex(index)
                            .setItem(item)
                            .setApplied(skip == null)
                            .apply { if (skip != null) setReason(skip) }
                            .build()
                    }
                    item.hasAnswerPending() -> {
                        val skip = answerPendingInState(
                            state,
                            dealId,
                            item.answerPending.pendingId,
                            item.answerPending.answer,
                            now,
                        )
                        results += DealUpdateApplyItemResult.newBuilder()
                            .setIndex(index)
                            .setItem(item)
                            .setApplied(skip == null)
                            .apply { if (skip != null) setReason(skip) }
                            .build()
                    }
                    item.hasRenameBrand() -> {
                        val rename = item.renameBrand
                        val current = brands[rename.brandId]
                        val baseline = updateBrandBaselines[suggestionId]?.get(rename.brandId)
                        when {
                            current == null || rename.brandId != state.brandId -> results +=
                                DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                    .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_NOT_IN_DEAL).build()
                            baseline == null || current.revision != baseline.revision || current.displayName != baseline.displayName -> results +=
                                DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                    .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED).build()
                            brands.values.any { it.brandId != rename.brandId && BrandNameRules.sameName(it.displayName, rename.newName) } -> results +=
                                DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                    .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_BRAND_NAME_TAKEN).build()
                            else -> {
                                brands[rename.brandId] = current.toBuilder()
                                    .setDisplayName(rename.newName)
                                    .setRevision(current.revision + 1)
                                    .setUpdatedAt(timestampFromEpochMillis(now))
                                    .build()
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true).build()
                            }
                        }
                    }
                    item.hasReviseLetter() -> {
                        val revise = item.reviseLetter
                        val at = state.letters.indexOfFirst { it.letterId == revise.letterId }
                        if (at < 0) {
                            results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_LETTER_UNAVAILABLE).build()
                        } else {
                            val current = state.letters[at]
                            val baseline = updateLetterBaselines[suggestionId]?.get(current.letterId) ?: current
                            val baselineBody = LetterBody.text(baseline.paragraphsList.map { it.text })
                            val currentBody = LetterBody.text(current.paragraphsList.map { it.text })
                            val changedAfterSuggestion = (revise.subject.isNotBlank() && current.subject != baseline.subject) ||
                                (revise.body.isNotBlank() && currentBody != baselineBody)
                            if (changedAfterSuggestion) {
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(false)
                                    .setReason(DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED).build()
                            } else {
                                val nextRevision = current.revision + 1
                                val ownership = current.ownershipList.toMutableList()
                                val builder = current.toBuilder().setRevision(nextRevision)
                                if (revise.subject.isNotBlank()) {
                                    builder.subject = revise.subject
                                    ownership.removeAll { it.field == com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_SUBJECT }
                                    ownership += com.toptomcruise.missy.v2.FieldOwnership.newBuilder()
                                        .setField(com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_SUBJECT)
                                        .setOwner(com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN)
                                        .setRevision(nextRevision).build()
                                }
                                if (revise.body.isNotBlank()) {
                                    builder.clearParagraphs().addAllParagraphs(LetterBody.paragraphs(current.paragraphsList, revise.body))
                                    ownership.removeAll { it.field == com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_BODY }
                                    ownership += com.toptomcruise.missy.v2.FieldOwnership.newBuilder()
                                        .setField(com.toptomcruise.missy.v2.LetterField.LETTER_FIELD_BODY)
                                        .setOwner(com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN)
                                        .setRevision(nextRevision).build()
                                }
                                val updated = builder.clearOwnership().addAllOwnership(ownership).build()
                                state.letters[at] = updated
                                updatedLetters += updated
                                results += DealUpdateApplyItemResult.newBuilder().setIndex(index).setItem(item).setApplied(true).build()
                            }
                        }
                    }
                }
            }
            updateSuggestions[suggestionId] = suggestion.toBuilder().setStatus(DealUpdateStatus.DEAL_UPDATE_STATUS_APPLIED).build()
        }
        val receipt = Receipt.newBuilder()
            .setWorkspaceId(state.workspaceId)
            .setMutation(
                com.toptomcruise.missy.v2.MutationRef.newBuilder()
                    .setWorkspaceId(state.workspaceId)
                    .setClientMutationId(clientId)
                    .setEntityId(suggestionId)
                    .setBaseRevision(0),
            )
            .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
            .setRevision(1)
            .setAppliedAt(timestampFromEpochMillis(now))
            .build()
        val result = DealUpdateApplyResult.newBuilder()
            .setReceipt(receipt)
            .addAllItems(results)
            .addAllFacts(state.facts)
            .addAllTodos(state.todos)
            .addAllLetters(updatedLetters)
            .setExpectedClose(state.expectedClose)
            .apply { if (state.progress.revision > 0) progress = state.progress }
            .build()
        updateAppliedBySuggestion[suggestionId] = result
        updateApplyReceipts[clientId] = result
        if (dropNextUpdateApplyResponse) {
            dropNextUpdateApplyResponse = false
            throw ApiException.network(java.io.IOException("回應遺失"))
        }
        return result
    }

    private fun failIfExpired() {
        if (expiredSession) throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "unauthorized")
    }
}
