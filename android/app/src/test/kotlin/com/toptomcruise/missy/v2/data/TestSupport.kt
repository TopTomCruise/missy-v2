package com.toptomcruise.missy.v2.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.LetterBody
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ProtoJson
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

fun testVault(clock: Clock = FixedClock()): Vault = Vault(testDatabase(), clock)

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
        calls.incrementAndGet()
        if (receipt.status == com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED) {
            applyToDraft(mutation)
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
        return receipt
    }

    /** 把已套用的信稿編輯寫進假草稿，模擬雲端補拉會回傳的內容。 */
    private fun applyToDraft(mutation: PendingMutation) {
        val current = draft ?: return
        if (mutation.kind != MutationKind.LETTER_EDIT) return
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

    override suspend fun rewrite(letterId: String, field: String, paragraphIndex: Int, ask: RewriteAsk, askName: String): Suggestion =
        Suggestion.newBuilder().apply {
            workspaceId = "ws_test"
            suggestionId = "sugg_test"
            this.letterId = letterId
            baseRevision = 1
        }.build()
}
