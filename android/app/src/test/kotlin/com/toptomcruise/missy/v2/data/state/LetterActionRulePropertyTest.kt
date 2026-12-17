package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LetterActionAvailability
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.letterAttachment
import com.toptomcruise.missy.v2.letterParagraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 通則（票 #110）：信稿的改字、上傳附件、移除附件，畫面「亮著」時按下去一定要能成立；
 * 不能成立時畫面就不能亮。隨機產生信稿狀態、佇列舊列、記憶體連網動作與網路，
 * 逐一對照 [DraftEditor.letterActionAvailability] 與 [DraftEditor.startOnlineLetterAction]，
 * 檢查本身是共用的 [assertAvailabilityMatchesStart]。
 *
 * 固定 seed，紅燈可重現。
 */
class LetterActionRulePropertyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val vault: Vault = testVault(clock, taipei)
    private val cloud = RuleCloud()
    private val editor = DraftEditor(vault, cloud, clock, schedule = {})
    private var seq = 0

    private val draftId = "draft_rule"
    private val workspace = "ws_rule"
    private val attachmentId = "att_rule"

    @Property(tries = 64, seed = "20261218")
    fun `信稿畫面亮著與 start 收下必須是同一個答案`(
        @ForAll @IntRange(min = 0, max = 1) shapeCode: Int,
        @ForAll @IntRange(min = 0, max = 3) queueCode: Int,
        @ForAll @IntRange(min = 0, max = 4) memoryCode: Int,
        @ForAll @IntRange(min = 0, max = 6) setupKindCode: Int,
        @ForAll online: Boolean,
    ) {
        val id = "letter_rule_${seq++}"
        vault.saveLetter(letter(id, withAttachment = shapeCode == 0))
        // 每一次都有一封對得上的草稿；缺信稿的情況由 shapeCode=2 另外給。
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId(workspace)
                .setDraftId("draft_rule_$id")
                .setRecordingId("rec_rule_$id")
                .setRevision(1)
                .build(),
        )
        val rows = queueRows(id, queueCode)
        rows.forEach({ write -> vault.seedLegacyWrite(write) })
        cloud.reset()

        val setupKind = LetterActionKind.entries[setupKindCode]
        val started = if (memoryCode == 0) null else start(id, setupKind, online)
        when {
            started != null && memoryCode == 2 -> failAction(started, id, online)
            started != null && memoryCode == 3 -> succeedAction(id, online)
            started != null && memoryCode == 4 -> sendingAction(id, online) { assertSameAnswer(id, online) }
            else -> assertSameAnswer(id, online)
        }
        if (started != null && memoryCode == 1) {
            assertTrue(editor.undoOnlineLetterAction(started), "等復原的那一筆要能收回")
        }
    }

    /** 資料層的唯一答案；每一個動作都用同一個函式對照 start（檢查本身是共用的那一份）。 */
    private fun assertSameAnswer(letterId: String, online: Boolean) {
        val availability = availability(letterId, online)
        assertAvailabilityMatchesStart(
            kinds = LetterActionKind.entries,
            allows = { kind -> availability.allows(kind, attachmentId) },
            start = { kind -> start(letterId, kind, online) },
            label = { kind -> "letter=$letterId kind=$kind online=$online" },
            undo = { id -> editor.undoOnlineLetterAction(id) || editor.discardOnlineLetterAction(id) != null },
        )
    }

    private fun availability(letterId: String, online: Boolean): LetterActionAvailability =
        editor.letterActionAvailability(letterId, online)

    private fun start(letterId: String, kind: LetterActionKind, online: Boolean): String? =
        editor.startOnlineLetterAction(
            letterId = letterId,
            kind = kind,
            text = "新內容",
            attachmentId = if (kind.isAttachment) attachmentId else "",
            fileName = "新檔.pdf",
            sizeBytes = 10,
            onlineNow = online,
        )

    private fun failAction(clientMutationId: String, letterId: String, online: Boolean) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = true
        runBlocking { editor.flushOnlineLetterActions() }
        cloud.fail = false
        assertEquals(OnlineActionPhase.FAILED, editor.onlineLetterActionById(clientMutationId)?.phase)
        assertSameAnswer(letterId, online)
    }

    private fun succeedAction(letterId: String, online: Boolean) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = false
        runBlocking { editor.flushOnlineLetterActions() }
        assertSameAnswer(letterId, online)
    }

    private fun sendingAction(letterId: String, online: Boolean, check: () -> Unit) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = false
        // 同一個版本只會收下一次：第一筆直接成功，第二筆送到一半卡住。
        runBlocking { editor.flushOnlineLetterActions() }
        val started = start(letterId, LetterActionKind.SUBJECT, online)
        if (started == null) {
            // 這一輪沒有可排的動作（例如被舊列擋住）：照常對答案。
            check()
            return
        }
        clock.now += UndoWindow.WINDOW_MS
        val gate = CompletableDeferred<Unit>()
        cloud.gate = gate
        cloud.entered = CompletableDeferred()
        val job = CoroutineScope(Dispatchers.Default).async { editor.flushOnlineLetterActions() }
        runBlocking { cloud.entered!!.await() }
        assertEquals(OnlineActionPhase.SENDING, editor.onlineLetterAction(letterId)?.phase)
        check()
        gate.complete(Unit)
        runBlocking { job.await() }
    }

    private fun letter(letterId: String, withAttachment: Boolean): Letter = Letter.newBuilder()
        .setWorkspaceId(workspace)
        .setDraftId("draft_rule_$letterId")
        .setLetterId(letterId)
        .setChannel(LetterChannel.LETTER_CHANNEL_EMAIL)
        .setSubject("原本的主旨")
        .setRevision(1)
        .addParagraphs(letterParagraph { text = "原本的內文" })
        .apply {
            if (withAttachment) {
                addAttachments(
                    letterAttachment {
                        this.attachmentId = this@LetterActionRulePropertyTest.attachmentId
                        fileName = "舊檔.pdf"
                        sizeBytes = 10
                        state = AttachmentState.ATTACHMENT_STATE_PRESENT
                    },
                )
            }
        }
        .build()

    private fun queueRows(letterId: String, code: Int): List<LegacyWrite> {
        if (code == 0) return emptyList()
        val (status, error) = when (code) {
            1 -> LegacyWriteStatus.PENDING to null
            2 -> LegacyWriteStatus.REJECTED to "bad_request"
            else -> LegacyWriteStatus.REJECTED to MutationRejection.CODE_CONFLICT
        }
        val body = ProtoJson.write(
            LetterEdit.newBuilder()
                .setField(LetterField.LETTER_FIELD_SUBJECT)
                .setText("舊列主旨")
                .build(),
        )
        return listOf(
            LegacyWrite(
                clientMutationId = "cm_${letterId}_$code",
                entityId = letterId,
                route = MutationRoute.LETTER_EDIT,
                field = "subject",
                bodyJson = body,
                status = status,
                attempts = 1,
                lastError = error,
                preImageJson = ProtoJson.write(letter(letterId, withAttachment = true)),
                createdAt = clock.nowMs() + code,
            ),
        )
    }

    private class RuleCloud : CloudApi by FakeCloudApi() {
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        var entered: CompletableDeferred<Unit>? = null
        private val revisions = mutableMapOf<String, Long>()

        fun reset() {
            fail = false
            gate = null
            entered = null
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            entered?.complete(Unit)
            gate?.await()
            if (fail) throw ApiException.network(IOException("offline"))
            val next = (revisions[mutation.entityId] ?: mutation.baseRevision) + 1
            revisions[mutation.entityId] = next
            return Receipt.newBuilder().apply {
                workspaceId = mutation.entityId
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = mutation.entityId
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = ReceiptStatus.RECEIPT_STATUS_APPLIED
                revision = next
            }.build()
        }
    }
}
