package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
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
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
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
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.IOException

/**
 * Oracle 屬性測試：待決佇列的隨機操作序列（排隊／復原／推進時鐘／送出／重放）
 * 在 SQLite 實作與純記憶體參考模型上必須逐步一致。參考模型刻意寫得笨，
 * 只保留「什麼時候可以送、復原後還在不在、版本何時前進」三件事。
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
                            baseRevision = reference.revision,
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
     * A8／B4 的屬性：離線連改、別處插入新版本、回執遺失、拒絕、重試、放棄、復原、採用建議任意交錯。
     * 兩個永遠成立的條件：
     * 1. 別處插入新版本時已經在佇列裡的修改，在使用者按重試或自己重新改字之前，
     *    不會有任何一筆被雲端套用（也就是不會沒看過就蓋掉別處的版本）。
     * 2. 使用者打過的字：還在佇列（等待或被拒）時畫面一定看得到；離開佇列一定是已生效；
     *    只有自己放棄或復原、或被下一筆同欄位修改取代才算改掉。
     */
    @Property(tries = 120)
    fun `衝突與重試交錯時不自動蓋掉別處，也不弄丟打的字`(
        @ForAll @Size(min = 1, max = 30) ops: List<@IntRange(min = 0, max = 11) Int>,
    ) {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val cloud = LetterCloud()
        var counter = 0
        val editor = DraftEditor(vault, cloud, clock, {}) { "cm_conflict_${counter++}" }
        val sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        vault.saveDraft(cloud.draft())

        var typedSubject: String? = null
        var typedSubjectId: String? = null
        var typedCc: String? = null
        var typedCcId: String? = null
        var awaitingConsent = false
        var staleIds = emptySet<String>()
        var appliedAtRemote = 0
        var accepted: AcceptedSuggestion? = null

        for ((step, op) in ops.withIndex()) {
            val context = "ops=$ops step=$step"
            when (op) {
                0 -> {
                    typedSubject = "主旨 $step"
                    typedSubjectId = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, typedSubject)
                    accepted = null
                }
                1 -> {
                    typedCc = "cc$step@example.com"
                    typedCcId = editor.editLetterField(
                        LETTER_ID,
                        LetterField.LETTER_FIELD_CC,
                        recipients = listOf(recipient { email = typedCc }),
                    )
                }
                2 -> clock.now += 5_000
                3 -> runBlocking { sender.flush() }
                4 -> {
                    // 另一支手機直接改掉主旨：伺服器版本前進，本地完全沒看到。
                    // 採用建議還沒送出時信稿版本是「預測」的（決定屬另一個實體）；那個跨實體組合由
                    // B4 的固定測試守，這裡不把它混進來，才測得到 A8 這條「同一實體排好的修改」。
                    val awaitingSuggestion = vault.mutations().any {
                        it.kind == MutationKind.SUGGESTION_DECISION && it.status == MutationStatus.PENDING
                    }
                    if (!awaitingSuggestion) {
                        cloud.advanceExternally("別處 $step")
                        awaitingConsent = true
                        staleIds = vault.mutations()
                            .filter { it.entityId == LETTER_ID }
                            .map { it.clientMutationId }
                            .toSet()
                        appliedAtRemote = cloud.applied.size
                    }
                }
                5 -> cloud.loseNextResponse = true
                6 -> cloud.rejectNext = true
                7 -> {
                    // 重試＝看過並同意用最新版本；被擋下的那一筆要找最早撞版本的那一筆當起點。
                    val rejected = vault.mutationsForEntity(LETTER_ID).lastOrNull { it.status == MutationStatus.REJECTED }
                    if (rejected != null) {
                        val retried = editor.retry(rejected.clientMutationId)
                        if (retried != null) {
                            awaitingConsent = false
                            // 重試的是最早撞版本的那一筆（可能不是使用者按的那一筆），追蹤要照實際那一筆。
                            val retriedRow = vault.mutation(retried)!!
                            if (retriedRow.field == "subject" && retriedRow.kind == MutationKind.LETTER_EDIT) typedSubjectId = retried
                            if (retriedRow.field == "cc" && retriedRow.kind == MutationKind.LETTER_EDIT) typedCcId = retried
                        }
                    }
                }
                8 -> {
                    val rejected = vault.mutationsForEntity(LETTER_ID).lastOrNull { it.status == MutationStatus.REJECTED }
                    if (rejected != null) {
                        editor.discard(rejected.clientMutationId)
                        awaitingConsent = false
                        // 放棄是使用者自己決定的：整封信稿回到 preimage，被放棄的字不再算「打的字」。
                        typedSubject = null
                        typedCc = null
                        accepted = null
                    }
                }
                9 -> {
                    val target = accepted
                    val decision = target?.let { vault.mutation(it.decisionId) }
                    if (target != null && decision != null && decision.notBefore > clock.now) {
                        val current = vault.letter(LETTER_ID)!!.subject
                        val undoable = current == target.proposal
                        assertEquals(undoable, editor.undo(target.decisionId), "復原採用建議只看內容：$context")
                        if (undoable) {
                            assertEquals(target.preAcceptSubject, vault.letter(LETTER_ID)!!.subject, "只還原建議動到的那個欄位：$context")
                        } else {
                            assertEquals(current, vault.letter(LETTER_ID)!!.subject, "不能蓋掉後打的字：$context")
                        }
                        accepted = null
                    } else {
                        if (target != null && decision == null) accepted = null
                        val last = vault.mutationsForEntity(LETTER_ID).lastOrNull { it.status == MutationStatus.PENDING }
                        if (last != null && editor.undo(last.clientMutationId)) {
                            if (last.field == "subject") typedSubject = null
                            if (last.field == "cc") typedCc = null
                        }
                    }
                }
                10 -> {
                    // 採用一條以目前信稿版本為基礎的建議；採用的內容不是使用者打的字。
                    val proposal = "建議 $step"
                    val suggestionId = "sugg_$step"
                    vault.saveSuggestion(
                        suggestion {
                            workspaceId = "ws_test"
                            letterId = LETTER_ID
                            this.suggestionId = suggestionId
                            field = LetterField.LETTER_FIELD_SUBJECT
                            baseRevision = vault.letter(LETTER_ID)!!.revision
                            proposedText = proposal
                            state = SuggestionState.SUGGESTION_STATE_PENDING
                        },
                    )
                    cloud.proposals[suggestionId] = proposal
                    val before = vault.letter(LETTER_ID)!!.subject
                    val decision = editor.decideSuggestion(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT)
                    if (decision != null) {
                        typedSubject = null
                        typedSubjectId = null
                        accepted = AcceptedSuggestion(decision, proposal, before)
                    }
                }
                11 -> runBlocking { editor.refresh(DRAFT_ID) }
                else -> error("隨機操作超出範圍：$op")
            }

            if (awaitingConsent) {
                val applied = cloud.applied.drop(appliedAtRemote).map { it.clientMutationId }
                assertTrue(
                    applied.none { it in staleIds },
                    "使用者沒同意就套用了撞到別處版本的舊修改：$context applied=$applied stale=$staleIds",
                )
            }
            typedSubject?.let { typed ->
                val row = typedSubjectId?.let { vault.mutation(it) }
                if (row != null) {
                    assertEquals(typed, vault.letter(LETTER_ID)!!.subject, "等待或被拒時畫面上要是打的字：$context")
                } else {
                    assertTrue(
                        typedSubjectId in cloud.appliedIds,
                        "打過的字既不在佇列也沒生效：$context typed=$typed applied=${cloud.appliedIds}",
                    )
                }
            }
            typedCc?.let { typed ->
                val row = typedCcId?.let { vault.mutation(it) }
                if (row != null) {
                    assertEquals(listOf(typed), vault.letter(LETTER_ID)!!.ccList.map { it.email }, "等待或被拒時畫面上要是打的字：$context")
                } else {
                    assertTrue(typedCcId in cloud.appliedIds, "打過的副本既不在佇列也沒生效：$context typed=$typed")
                }
            }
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
            // 樂觀版本先前進，下一次編輯才有正確的 base_revision。
            revision += 1
        }

        fun undo(now: Long): Boolean {
            val id = queued ?: return false
            if (now >= notBefore) return false
            queued = null
            // 復原只取消最後這一次，不會連更早已送出的移除一起取消。
            state = stateBeforeQueued
            revision -= 1
            return true
        }

        fun flush(now: Long): Int {
            val id = queued ?: return 0
            if (notBefore > now) return 0
            queued = null
            receiptCount += 1
            lastApplied = id
            state = TodoState.TODO_STATE_DISMISSED
            return 1
        }
    }

    /** 採用建議當下的狀態：建議文字、採用前的主旨、決定的佇列 id。 */
    private data class AcceptedSuggestion(val decisionId: String, val proposal: String, val preAcceptSubject: String)

    /**
     * 信稿的假雲端：版本鎖、同一個 client_mutation_id 回同一張回執、
     * 別處可以直接插入新版本。只認這個屬性測試會用的信稿修改與建議決定。
     */
    private class LetterCloud : CloudApi by FakeCloudApi() {
        var revision = 4L
        var subject = "原本的主旨"
        var cc = emptyList<String>()
        private var subjectHumanRevision = 3L
        private var ccHumanRevision = 3L
        val receipts = mutableMapOf<String, Receipt>()
        val attempts = mutableListOf<PendingMutation>()

        /** 實際在雲端生效過的 mutation（含重放拿到同一張回執），不是「收到了」。 */
        val applied = mutableListOf<PendingMutation>()
        val appliedIds = mutableSetOf<String>()
        val proposals = mutableMapOf<String, String>()
        var loseNextResponse = false
        var rejectNext = false

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            attempts += mutation
            receipts[mutation.clientMutationId]?.let { return it }
            if (rejectNext) {
                rejectNext = false
                throw ApiException("bad_request", 400, "伺服器看不懂這次內容")
            }
            return when (mutation.kind) {
                MutationKind.LETTER_EDIT -> sendLetterEdit(mutation)
                MutationKind.SUGGESTION_DECISION -> sendSuggestionDecision(mutation)
                else -> error("這個屬性測試不送其他種類：${mutation.kind}")
            }
        }

        private fun sendLetterEdit(mutation: PendingMutation): Receipt {
            val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != revision) return saveConflict(mutation)
            when (edit.field) {
                LetterField.LETTER_FIELD_SUBJECT -> {
                    subject = edit.text
                    subjectHumanRevision = revision + 1
                }
                LetterField.LETTER_FIELD_CC -> {
                    cc = edit.recipientsList.map { it.email }
                    ccHumanRevision = revision + 1
                }
                else -> error("這個屬性測試只改主旨與副本：${edit.field}")
            }
            revision += 1
            return saveApplied(mutation)
        }

        private fun sendSuggestionDecision(mutation: PendingMutation): Receipt {
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != revision) return saveConflict(mutation)
            if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
                proposals[decision.suggestionId]?.let { proposal ->
                    subject = proposal
                    subjectHumanRevision = revision + 1
                }
                revision += 1
            }
            return saveApplied(mutation)
        }

        private fun saveApplied(mutation: PendingMutation): Receipt {
            val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, revision)
            receipts[mutation.clientMutationId] = receipt
            applied += mutation
            appliedIds += mutation.clientMutationId
            if (loseNextResponse) {
                loseNextResponse = false
                throw ApiException.network(IOException("回應在網路途中遺失"))
            }
            return receipt
        }

        private fun saveConflict(mutation: PendingMutation): Receipt {
            val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, revision)
            receipts[mutation.clientMutationId] = receipt
            return receipt
        }

        /** 另一支手機直接改了主旨：版本前進，本地完全沒看到。 */
        fun advanceExternally(text: String) {
            subject = text
            revision += 1
            subjectHumanRevision = revision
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
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    revision = this@LetterCloud.revision
                    subject = this@LetterCloud.subject
                    cc.clear()
                    cc.addAll(this@LetterCloud.cc.map { email -> recipient { this.email = email } })
                    paragraphs.add(letterParagraph { text = "林經理您好：" })
                    ownership.add(
                        fieldOwnership {
                            field = LetterField.LETTER_FIELD_SUBJECT
                            owner = FieldOwner.FIELD_OWNER_HUMAN
                            revision = subjectHumanRevision
                        },
                    )
                    ownership.add(
                        fieldOwnership {
                            field = LetterField.LETTER_FIELD_CC
                            owner = FieldOwner.FIELD_OWNER_HUMAN
                            revision = ccHumanRevision
                        },
                    )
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
