package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterAttachment
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.recipient
import com.toptomcruise.missy.v2.suggestion
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.IOException

/**
 * Oracle 屬性測試：待決佇列的隨機操作序列在真的 Vault 上跑，對照一份只保留規則的參考模型。
 * 佇列不存預測版號；卡片版本＝已確認的雲端版本，base 在送出那一刻才填。
 */
class MutationQueueOraclePropertyTest {
    @Property(tries = 40)
    fun `隨機操作序列與參考模型一致`(
        @ForAll @Size(min = 0, max = 30) ops: List<@IntRange(min = 0, max = 4) Int>,
    ) {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val api = FakeCloudApi().apply { revision = 3 }
        var counter = 0
        val editor = DraftEditor(vault, api, clock, {}) { "cm_${counter++}" }
        val sender = MutationSender(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
        )
        val todo = todoCard {
            workspaceId = "ws_test"
            todoId = TODO_ID
            draftId = DRAFT_ID
            text = "整理 POS 欄位對照表"
            state = TodoState.TODO_STATE_SUGGESTED
            revision = 3
        }
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(DRAFT_ID)
                .setRecordingId("rec_test")
                .setRevision(1)
                .addTodos(todo)
                .build(),
        )
        val reference = Reference()

        for (op in ops) {
            when (op) {
                0 -> if (reference.queued == null) {
                    val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
                    reference.enqueue(id, clock.now)
                }
                1 -> {
                    val id = reference.queued
                    val actual = if (id == null) false else editor.undo(id)
                    assertEquals(reference.undo(clock.now), actual, "undo 結果不一致")
                }
                2 -> clock.now += nextAdvance(clock.now)
                3 -> {
                    val sent = runBlocking { sender.flush().sent }
                    assertEquals(reference.flush(clock.now), sent, "送出筆數不一致")
                }
                4 -> if (reference.lastApplied != null && reference.queued == null) {
                    val id = reference.lastApplied!!
                    val revisionBefore = reference.revision
                    val receiptCountBefore = reference.receiptCount
                    vault.insertMutation(
                        PendingMutation(
                            clientMutationId = id,
                            entityId = TODO_ID,
                            kind = MutationKind.TODO_ACTION,
                            field = "state",
                            baseRevision = 0,
                            bodyJson = "{}",
                            notBefore = clock.now,
                            status = MutationStatus.PENDING,
                            attempts = 0,
                            lastError = null,
                            preImageJson = ProtoJson.write(todo),
                            createdAt = clock.now,
                        ),
                    )
                    val sent = runBlocking { sender.flush().sent }
                    assertEquals(1, sent, "重放應該重送一次")
                    assertEquals(revisionBefore, reference.revision)
                    assertEquals(receiptCountBefore, reference.receiptCount)
                }
                else -> error("隨機操作超出範圍，這一步不會測到任何東西：$op")
            }
            assertQueue(vault, reference)
            assertEquals(reference.state, vault.todo(TODO_ID)!!.state, "todo 狀態不一致，ops=$ops")
            assertEquals(reference.revision, vault.todo(TODO_ID)!!.revision, "todo 版本不一致，ops=$ops")
            if (reference.queued == null) {
                assertEquals(0, vault.mutations().size, "佇列應為空，ops=$ops")
            }
        }
    }

    /**
     * 新規則的屬性：隨機交錯欄位修改、附件加減、採用建議、4 秒復原、遠端推版、遺失回執、
     * 4xx、中斷重開、重試、放棄、補拉。每一步都驗：
     * a. 送出時的 base 一定是當下卡片已確認的版本；衝突只可能是雲端真的比較新（含自己遺失的回執）。
     * b. 遠端推版時已在佇列裡的修改，使用者按重試前不會被任何一次送出套用。
     * c. 沒被放棄或復原的修改，不是還在佇列就是剛好生效一次；送出的順序不超車。
     * d. 畫面＝使用者已確認的內容＋佇列裡還沒送的修改。
     */
    @Property(tries = 100)
    fun `遠端推版與重試放棄復原交錯也不蓋掉別處或弄丟字`(
        @ForAll @Size(min = 1, max = 40) ops: List<@IntRange(min = 0, max = 15) Int>,
    ) {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val cloud = StrictCloud()
        var counter = 0
        fun newEditor() = DraftEditor(vault, cloud, clock, {}) { "cm_${counter++}" }
        var crashOnReject = false
        fun newSender(editor: DraftEditor) = MutationSender(vault, cloud, clock, editor::applyReceipt) { m, r ->
            if (crashOnReject) {
                crashOnReject = false
                throw java.io.EOFException()
            }
            editor.onMutationRejected(m, r)
        }
        var editor = newEditor()
        var sender = newSender(editor)
        fun rebind() {
            editor = newEditor()
            sender = newSender(editor)
        }
        vault.saveDraft(cloud.draft())

        var confirmedSubject = "original"
        var confirmedCc = emptyList<String>()
        var confirmedAttachments = emptyMap<String, Boolean>()
        val staleIds = mutableSetOf<String>()
        val logical = mutableListOf<Logical>()
        val realToLogical = mutableMapOf<String, Int>()

        fun applyEffect(entry: Logical) {
            when (entry.kind) {
                Logical.Kind.SUBJECT -> confirmedSubject = entry.text
                Logical.Kind.CC -> confirmedCc = entry.emails
                Logical.Kind.ATTACHMENT -> confirmedAttachments = confirmedAttachments + (entry.attachmentId to entry.present)
                Logical.Kind.SUGGESTION -> if (entry.accept) confirmedSubject = entry.proposal
            }
        }

        fun addLogical(newId: String, entry: Logical) {
            realToLogical[newId] = logical.size
            logical += entry
        }

        fun localAttachments(): Map<String, Boolean> = vault.letter(LETTER_ID)!!.attachmentsList.associate {
            it.attachmentId to (it.state == AttachmentState.ATTACHMENT_STATE_PRESENT)
        }

        fun assertScreen(context: String) {
            var subject = confirmedSubject
            var cc = confirmedCc
            val attachments = confirmedAttachments.toMutableMap()
            for (row in vault.mutationsForSyncEntity(LETTER_ID)) {
                when (row.kind) {
                    MutationKind.LETTER_EDIT -> {
                        val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                        when (edit.field) {
                            LetterField.LETTER_FIELD_SUBJECT -> subject = edit.text
                            LetterField.LETTER_FIELD_CC -> cc = edit.recipientsList.map { it.email }
                            else -> Unit
                        }
                    }
                    MutationKind.LETTER_ATTACHMENT -> {
                        val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                        attachments[edit.attachmentId] = edit.action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD
                    }
                    MutationKind.SUGGESTION_DECISION -> {
                        val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                        if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
                            // 被拒的採用只是「沒送成」的舊本機寫入；後面又有主旨寫入時，畫面以最後那筆為準。
                            val index = realToLogical[row.clientMutationId]
                            val overwritten = index != null && logical.drop(index + 1).any {
                                !it.cancelled && (it.kind == Logical.Kind.SUBJECT || (it.kind == Logical.Kind.SUGGESTION && it.accept))
                            }
                            if (!overwritten) {
                                val proposal = vault.suggestion(decision.suggestionId)?.proposedText
                                if (proposal != null) subject = proposal
                            }
                        }
                    }
                    else -> Unit
                }
            }
            val letter = vault.letter(LETTER_ID)!!
            assertEquals(subject, letter.subject, "畫面主旨不等於已確認內容＋佇列：$context")
            assertEquals(cc, letter.ccList.map { it.email }, "畫面副本不等於已確認內容＋佇列：$context")
            assertEquals(attachments, localAttachments(), "畫面附件不等於已確認內容＋佇列：$context")
        }

        /** 被下一筆同欄位修改取代、或已生效而刪列的，從對帳表收掉；消失但沒生效才算取消。 */
        fun reconcile(context: String) {
            val live = vault.mutationsForSyncEntity(LETTER_ID).map { it.clientMutationId }.toSet()
            for ((realId, index) in realToLogical.toList()) {
                if (realId in live) continue
                if (logical[index].applied) {
                    realToLogical.remove(realId)
                } else {
                    logical[index].cancelled = true
                    realToLogical.remove(realId)
                }
            }
            assertScreen(context)
        }

        cloud.beforeSend = { mutation ->
            // 建議決定的 base 是建議自己的版本；其他修改是信稿卡片已確認的版本。
            val expectedBase = if (mutation.kind == MutationKind.SUGGESTION_DECISION) {
                vault.suggestion(mutation.entityId)?.baseRevision
            } else {
                vault.letter(LETTER_ID)!!.revision
            }
            assertEquals(
                expectedBase,
                mutation.baseRevision,
                "送出時的 base 不是已確認版本：ops=$ops id=${mutation.clientMutationId}",
            )
            val rows = vault.mutationsForSyncEntity(LETTER_ID)
            val index = rows.indexOfFirst { it.clientMutationId == mutation.clientMutationId }
            if (index >= 0) {
                assertTrue(
                    rows.take(index).none { it.status == MutationStatus.PENDING },
                    "後面排的修改搶在前一筆 PENDING 之前送出：ops=$ops",
                )
            }
        }
        cloud.onApplied = { mutation ->
            val index = realToLogical[mutation.clientMutationId] ?: error("生效的修改不在對帳表：${mutation.clientMutationId}")
            val entry = logical[index]
            if (!entry.applied) {
                entry.applied = true
                applyEffect(entry)
            }
        }
        cloud.onConflict = { mutation ->
            val index = realToLogical[mutation.clientMutationId] ?: error("衝突的修改不在對帳表：${mutation.clientMutationId}")
            // 遺失回執、或建議產生後信稿又被改過，都會讓決定變舊；這兩種是合法衝突，不是預測版號造成。
            val staleSuggestion = mutation.kind == MutationKind.SUGGESTION_DECISION &&
                vault.suggestion(mutation.entityId)?.baseRevision != vault.letter(LETTER_ID)!!.revision
            assertTrue(
                cloud.revision > vault.letter(LETTER_ID)!!.revision || staleSuggestion,
                "雲端沒有比卡片新卻回衝突：ops=$ops id=${mutation.clientMutationId} " +
                    "cloud=${cloud.revision} card=${vault.letter(LETTER_ID)!!.revision}",
            )
        }

        for ((step, op) in ops.withIndex()) {
            val context = "ops=$ops step=$step"
            when (op) {
                0 -> {
                    val text = "主旨 $step"
                    val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, text)!!
                    addLogical(id, Logical(id, Logical.Kind.SUBJECT, text = text))
                    reconcile(context)
                }
                1 -> {
                    val email = "cc$step@example.com"
                    val id = editor.editLetterField(
                        LETTER_ID,
                        LetterField.LETTER_FIELD_CC,
                        recipients = listOf(recipient { this.email = email }),
                    )!!
                    addLogical(id, Logical(id, Logical.Kind.CC, emails = listOf(email)))
                    reconcile(context)
                }
                2 -> {
                    val attachmentId = "att_$step"
                    if (localAttachments()[attachmentId] != true) {
                        val id = editor.editAttachment(
                            LETTER_ID,
                            attachmentId,
                            AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD,
                            attachmentId,
                            10,
                        )!!
                        addLogical(
                            id,
                            Logical(id, Logical.Kind.ATTACHMENT, attachmentId = attachmentId, present = true),
                        )
                    }
                    reconcile(context)
                }
                3 -> {
                    val attachmentId = localAttachments().filterValues { it }.keys.firstOrNull()
                    if (attachmentId != null) {
                        val id = editor.editAttachment(LETTER_ID, attachmentId, AttachmentEditAction.ATTACHMENT_EDIT_ACTION_REMOVE)!!
                        addLogical(
                            id,
                            Logical(id, Logical.Kind.ATTACHMENT, attachmentId = attachmentId, present = false),
                        )
                    }
                    reconcile(context)
                }
                4 -> {
                    // 使用者看著已確認的版本請 AI 改寫，並立刻採用；有佇列時 UI 不會給這條路。
                    if (vault.mutationsForSyncEntity(LETTER_ID).isEmpty() &&
                        cloud.revision == vault.letter(LETTER_ID)!!.revision
                    ) {
                        val suggestionId = "sugg_$step"
                        val proposal = "建議 $step"
                        val base = vault.letter(LETTER_ID)!!.revision
                        vault.saveSuggestion(
                            suggestion {
                                workspaceId = "ws_test"
                                letterId = LETTER_ID
                                this.suggestionId = suggestionId
                                field = LetterField.LETTER_FIELD_SUBJECT
                                baseRevision = base
                                proposedText = proposal
                                state = SuggestionState.SUGGESTION_STATE_PENDING
                            },
                        )
                        cloud.suggestions[suggestionId] = CloudSuggestion(base, proposal)
                        val id = editor.decideSuggestion(
                            suggestionId,
                            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT,
                        )!!
                        addLogical(
                            id,
                            Logical(
                                id,
                                Logical.Kind.SUGGESTION,
                                proposal = proposal,
                                accept = true,
                            ),
                        )
                    }
                    reconcile(context)
                }
                5 -> {
                    // 4 秒內復原最後一個還沒送出的採用；內容已經被改掉或窗過了就照實回 false。
                    val target = logical.lastOrNull {
                        it.kind == Logical.Kind.SUGGESTION && !it.cancelled && !it.applied &&
                            vault.mutation(it.realId) != null
                    }
                    if (target != null) {
                        val undone = editor.undo(target.realId)
                        if (undone) {
                            target.cancelled = true
                            realToLogical.remove(target.realId)
                        }
                    }
                    reconcile(context)
                }
                6 -> clock.now += if (step % 3 == 0) 1_000 else 5_000
                7 -> {
                    runBlocking { sender.flush() }
                    reconcile(context)
                }
                8 -> {
                    // 已經在雲端生效的（含回執遺失、本機還留著的那筆）不算「推版後才送出去的舊修改」。
                    staleIds += vault.mutationsForSyncEntity(LETTER_ID)
                        .map { it.clientMutationId }
                        .filter { it !in cloud.appliedIds }
                    cloud.advanceExternally("別處 $step")
                    reconcile(context)
                }
                9 -> {
                    cloud.loseNextResponse = true
                    runBlocking { sender.flush() }
                    reconcile(context)
                }
                10 -> {
                    cloud.rejectNext = true
                    runBlocking { sender.flush() }
                    reconcile(context)
                }
                11 -> {
                    crashOnReject = true
                    try {
                        runBlocking { sender.flush() }
                    } catch (_: java.io.EOFException) {
                        rebind()
                    } finally {
                        crashOnReject = false
                    }
                    reconcile(context)
                }
                12 -> {
                    val rejected = com.toptomcruise.missy.v2.data.state.MutationSync
                        .of(vault.mutationsForSyncEntity(LETTER_ID)).clientMutationId
                    if (rejected != null) {
                        val index = realToLogical[rejected]
                        val newId = editor.retry(rejected)
                        if (newId != null && index != null) {
                            realToLogical.remove(rejected)
                            logical[index].realId = newId
                            realToLogical[newId] = index
                            // 使用者按了重試：整個實體目前排隊的內容都算同意送出，不再算「偷送」。
                            staleIds.removeAll(vault.mutationsForSyncEntity(LETTER_ID).map { it.clientMutationId }.toSet())
                        }
                    }
                    reconcile(context)
                }
                13 -> {
                    val rejected = com.toptomcruise.missy.v2.data.state.MutationSync
                        .of(vault.mutationsForSyncEntity(LETTER_ID)).clientMutationId
                    if (rejected != null) {
                        val doomed = vault.mutationsForSyncEntity(LETTER_ID).map { it.clientMutationId }
                        val draftId = editor.discard(rejected)
                        if (draftId != null) {
                            for (id in doomed) {
                                // 回執遺失但雲端已生效的那筆，放棄只是不再留佇列；效果已在雲端，不能算取消。
                                realToLogical.remove(id)?.let { if (!logical[it].applied) logical[it].cancelled = true }
                            }
                            runBlocking { editor.refresh(DRAFT_ID) }
                            confirmedSubject = cloud.subject
                            confirmedCc = cloud.cc
                            confirmedAttachments = cloud.attachments.toMap()
                        }
                    }
                    reconcile(context)
                }
                14 -> {
                    runBlocking { editor.refresh(DRAFT_ID) }
                    if (vault.mutationsForSyncEntity(LETTER_ID).isEmpty()) {
                        confirmedSubject = cloud.subject
                        confirmedCc = cloud.cc
                        confirmedAttachments = cloud.attachments.toMap()
                    }
                    reconcile(context)
                }
                15 -> {
                    rebind()
                    reconcile(context)
                }
                else -> error("隨機操作超出範圍：$op")
            }

            assertTrue(
                cloud.appliedIds.none { it in staleIds },
                "使用者沒按重試就套用了遠端推版前已在佇列的修改：$context",
            )
            for (entry in logical) {
                if (entry.cancelled) {
                    assertFalse(entry.applied, "放棄或復原的修改仍然生效：$context id=${entry.realId}")
                    assertNull(vault.mutation(entry.realId), "放棄或復原的修改還在佇列：$context id=${entry.realId}")
                } else if (!entry.applied) {
                    assertNotNull(vault.mutation(entry.realId), "沒被放棄或復原的修改從佇列消失：$context id=${entry.realId}")
                }
            }
            assertEquals(cloud.appliedIds.size, cloud.applied.size, "同一筆修改生效不只一次：$context")
        }
    }

    private fun assertQueue(vault: Vault, reference: Reference) {
        val rows = vault.mutations()
        if (reference.queued == null) {
            assertEquals(emptyList<String>(), rows.map { it.clientMutationId })
        } else {
            assertEquals(1, rows.size)
            assertEquals(reference.queued, rows.single().clientMutationId)
            assertEquals(reference.notBefore, rows.single().notBefore)
            assertEquals(MutationStatus.PENDING, rows.single().status)
        }
    }

    /** 讓時鐘跨過 4 秒窗與不過窗兩種情形都出現，但不依賴亂數。 */
    private fun nextAdvance(now: Long): Long = if (now % 3 == 0L) 1_000 else if (now % 3 == 1L) 3_500 else 5_000

    private class Reference {
        var revision = 3L
        var state = TodoState.TODO_STATE_SUGGESTED
        var queued: String? = null
        var notBefore = 0L
        private var stateBeforeQueued = state
        var receiptCount = 0
        var lastApplied: String? = null

        fun enqueue(id: String, now: Long) {
            queued = id
            notBefore = now + UndoWindow.WINDOW_MS
            stateBeforeQueued = state
            state = TodoState.TODO_STATE_DISMISSED
            // 本機版本不推進：送出的 base 是送出那一刻已確認的版本。
        }

        fun undo(now: Long): Boolean {
            val id = queued ?: return false
            if (now >= notBefore) return false
            queued = null
            state = stateBeforeQueued
            return true
        }

        fun flush(now: Long): Int {
            val id = queued ?: return 0
            if (notBefore > now) return 0
            queued = null
            receiptCount += 1
            lastApplied = id
            state = TodoState.TODO_STATE_DISMISSED
            revision += 1
            return 1
        }
    }

    private data class Logical(
        var realId: String,
        val kind: Kind,
        val text: String = "",
        val emails: List<String> = emptyList(),
        val attachmentId: String = "",
        val present: Boolean = false,
        val proposal: String = "",
        val accept: Boolean = true,
        var applied: Boolean = false,
        var cancelled: Boolean = false,
    ) {
        enum class Kind { SUBJECT, CC, ATTACHMENT, SUGGESTION }
    }

    private data class CloudSuggestion(val base: Long, val proposal: String, var state: String = "PENDING")

    /** 嚴格比版本的假雲端：先查回執（同 id 重送回同一張），再比版本；只認信稿與建議決定。 */
    private class StrictCloud : CloudApi by FakeCloudApi() {
        var revision = 1L
        var subject = "original"
        var cc = emptyList<String>()
        val attachments = linkedMapOf<String, Boolean>()
        val suggestions = mutableMapOf<String, CloudSuggestion>()
        val receipts = mutableMapOf<String, Receipt>()
        val applied = mutableListOf<PendingMutation>()
        val appliedIds = mutableSetOf<String>()
        var loseNextResponse = false
        var rejectNext = false
        var beforeSend: (PendingMutation) -> Unit = {}
        var onApplied: (PendingMutation) -> Unit = {}
        var onConflict: (PendingMutation) -> Unit = {}

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            beforeSend(mutation)
            receipts[mutation.clientMutationId]?.let { return it }
            if (rejectNext) {
                rejectNext = false
                throw ApiException("bad_request", 400, "伺服器看不懂這次內容")
            }
            val receipt = when (mutation.kind) {
                MutationKind.LETTER_EDIT -> sendLetterEdit(mutation)
                MutationKind.LETTER_ATTACHMENT -> sendAttachment(mutation)
                MutationKind.SUGGESTION_DECISION -> sendDecision(mutation)
                else -> error("這個屬性測試不送其他種類：${mutation.kind}")
            }
            if (receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED && loseNextResponse) {
                loseNextResponse = false
                throw ApiException.network(IOException("回應在網路途中遺失"))
            }
            return receipt
        }

        private fun sendLetterEdit(mutation: PendingMutation): Receipt {
            val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != revision) return conflict(mutation)
            when (edit.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = edit.text
                LetterField.LETTER_FIELD_CC -> cc = edit.recipientsList.map { it.email }
                else -> error("這個屬性測試只改主旨與副本：${edit.field}")
            }
            revision += 1
            return applied(mutation)
        }

        private fun sendAttachment(mutation: PendingMutation): Receipt {
            val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != revision) return conflict(mutation)
            attachments[edit.attachmentId] = edit.action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD
            revision += 1
            return applied(mutation)
        }

        private fun sendDecision(mutation: PendingMutation): Receipt {
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            val suggestion = suggestions[decision.suggestionId] ?: return conflict(mutation)
            if (suggestion.state != "PENDING" || mutation.baseRevision != suggestion.base || revision != suggestion.base) {
                return conflict(mutation)
            }
            if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
                subject = suggestion.proposal
                revision += 1
                suggestion.state = "ACCEPTED"
            } else {
                suggestion.state = "KEPT"
            }
            return applied(mutation)
        }

        private fun applied(mutation: PendingMutation): Receipt {
            val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, revision)
            receipts[mutation.clientMutationId] = receipt
            applied += mutation
            appliedIds += mutation.clientMutationId
            onApplied(mutation)
            return receipt
        }

        private fun conflict(mutation: PendingMutation): Receipt {
            val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, revision)
            receipts[mutation.clientMutationId] = receipt
            onConflict(mutation)
            return receipt
        }

        /** 另一支手機直接改主旨：版本前進，本地完全沒看到。 */
        fun advanceExternally(text: String) {
            subject = text
            revision += 1
        }

        override suspend fun getDraft(draftId: String): Draft = draft()

        fun draft(): Draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT_ID)
            .setRecordingId("rec_test")
            .setRevision(1)
            .addLetters(
                letter {
                    workspaceId = "ws_test"
                    letterId = LETTER_ID
                    this.draftId = DRAFT_ID
                    revision = this@StrictCloud.revision
                    subject = this@StrictCloud.subject
                    cc.clear()
                    cc.addAll(this@StrictCloud.cc.map { email -> recipient { this.email = email } })
                    for ((id, present) in this@StrictCloud.attachments) {
                        attachments.add(
                            letterAttachment {
                                attachmentId = id
                                fileName = id
                                sizeBytes = 10
                                state = if (present) AttachmentState.ATTACHMENT_STATE_PRESENT else AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN
                            },
                        )
                    }
                    paragraphs.add(letterParagraph { text = "hello" })
                },
            )
            .build()

        private fun receipt(mutation: PendingMutation, status: ReceiptStatus, revision: Long): Receipt =
            Receipt.newBuilder().apply {
                workspaceId = "ws_test"
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = "ws_test"
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                this.status = status
                this.revision = revision
            }.build()
    }

    private companion object {
        const val DRAFT_ID = "draft_oracle"
        const val TODO_ID = "todo_oracle"
        const val LETTER_ID = "letter_oracle"
    }
}
