package com.toptomcruise.missy.v2.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.GoogleSession
import com.toptomcruise.missy.v2.data.time.Clock
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

fun testDatabase(): MissyDatabase {
    // Robolectric 的 sandbox classloader 不一定會觸發 JDBC ServiceLoader；明確載入一次。
    Class.forName("org.sqlite.JDBC")
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    MissyDatabase.Schema.create(driver).value
    return MissyDatabase(driver)
}

fun testVault(clock: Clock = FixedClock(), zone: java.time.ZoneId = java.time.ZoneId.of("Asia/Taipei")): Vault =
    Vault(testDatabase(), clock, { zone })

fun tempDir(): java.io.File = Files.createTempDirectory("missy-test").toFile()

class FixedClock(var now: Long = 1_700_000_000_000L) : Clock {
    override fun nowMs(): Long = now
}

/**
 * 假的雲端：只實作 T1 會用到的行為。同一個 client_mutation_id 重放回同一張回執、
 * 版本只前進一次（mutation-replay 的伺服器語義）。
 */
class FakeCloudApi : CloudApi {
    val uploads = mutableListOf<UploadCall>()
    val sentMutations = mutableListOf<PendingMutation>()
    val draftCalls = mutableListOf<DraftCall>()
    val receivedIds = mutableListOf<String>()
    var uploadResponse: (UploadCall) -> SegmentUploadResponse = { error("沒有設定上傳回應") }
    var draft: Draft? = null
    var googleSessionResult: GoogleSession = GoogleSession("token", "ws_test")
    var revision = 4L
    var conflictEveryThing = false
    var nextConflictField: String = "subject"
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
    ): SegmentUploadResponse {
        val call = UploadCall(recordingId, index, audio, startMs, endMs, localDigest, rememberedTermsHeader)
        uploads += call
        return uploadResponse(call)
    }

    override suspend fun transcription(recordingId: String): TranscriptionJob = TranscriptionJob.getDefaultInstance()

    override suspend fun createDraft(
        recordingId: String,
        brandId: String,
        transcript: List<TranscriptSegment>,
        startedAtMs: Long,
        timezone: String,
        durationMs: Long,
        segmentCount: Int,
        missingRanges: List<TimeRange>,
    ): Draft {
        draftCalls += DraftCall(recordingId, brandId, transcript, startedAtMs, timezone, durationMs, segmentCount, missingRanges)
        return draft ?: error("沒有設定草稿")
    }

    override suspend fun getDraft(draftId: String): Draft = draft ?: error("沒有設定草稿")

    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        sentMutations += mutation
        receivedIds += mutation.clientMutationId
        receipts[mutation.clientMutationId]?.let { return it }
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
            revision = this.revision + 1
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
        calls.incrementAndGet()
        return receipt
    }

    override suspend fun rewrite(letterId: String, field: String, paragraphIndex: Int, ask: RewriteAsk, askName: String): Suggestion =
        Suggestion.newBuilder().apply {
            workspaceId = "ws_test"
            suggestionId = "sugg_test"
            this.letterId = letterId
            baseRevision = 1
        }.build()
}
