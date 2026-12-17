package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.db.Pending_question as PendingRow
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterAttachment
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.recipient
import com.toptomcruise.missy.v2.snoozedUntilOrNull
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.suggestion
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.AlphaChars
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.StringLength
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
                            kind = MutationRoute.TODO_ACTION,
                            field = "state",
                            baseRevision = 0,
                            bodyJson = api.sentMutations.first { it.clientMutationId == id }.bodyJson,
                            notBefore = clock.now,
                            status = LegacyWriteStatus.PENDING,
                            attempts = 0,
                            lastError = null,
                            // 重放的是「已經生效、回執遺失」的那一筆：preimage 要是現在已確認的內容，
                            // 不能拿首次排隊前的舊卡片，否則 base 會倒退成沒拿過的版本。
                            preImageJson = ProtoJson.write(vault.todo(TODO_ID)!!),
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
            assertQueue(vault, reference, "ops=$ops op=$op")
            assertEquals(reference.state, vault.todo(TODO_ID)!!.state, "todo 狀態不一致，ops=$ops op=$op")
            assertEquals(reference.revision, vault.todo(TODO_ID)!!.revision, "todo 版本不一致，ops=$ops op=$op")
            if (reference.queued == null) {
                assertEquals(0, vault.legacyWrites().size, "佇列應為空，ops=$ops")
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
        @ForAll @Size(min = 1, max = 40) ops: List<@IntRange(min = 0, max = 16) Int>,
    ) {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val cloud = StrictCloud()
        var counter = 0
        fun newEditor() = DraftEditor(vault, cloud, clock, {}) { "cm_${counter++}" }
        var crashOnReject = false
        fun newSender(editor: DraftEditor) = MutationSender(
            vault, cloud, clock,
            onReceipt = { m, r -> editor.applyReceipt(m, r) },
            onRejected = { m, r ->
                if (crashOnReject) {
                    crashOnReject = false
                    throw java.io.EOFException()
                }
                editor.onMutationRejected(m, r)
            },
        )
        var editor = newEditor()
        var sender = newSender(editor)
        fun rebind() {
            editor = newEditor()
            sender = newSender(editor)
        }
        vault.saveDraft(cloud.draft())

        var stopped = false
        val logical = mutableListOf<Logical>()
        val realToLogical = mutableMapOf<String, Int>()

        fun confirmedLetter(): Letter {
            val rows = vault.legacyWritesForSyncEntity(LETTER_ID)
            return if (rows.isEmpty()) vault.letter(LETTER_ID)!!
            else Letter.newBuilder().also { ProtoJson.parseInto(rows.first().preImageJson, it) }.build()
        }

        fun hasConflict(): Boolean = vault.legacyWritesForSyncEntity(LETTER_ID)
            .any { it.status == LegacyWriteStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT }

        fun addLogical(newId: String, entry: Logical) {
            realToLogical[newId] = logical.size
            logical += entry
        }

        fun localAttachments(): Map<String, Boolean> = vault.letter(LETTER_ID)!!.attachmentsList.associate {
            it.attachmentId to (it.state == AttachmentState.ATTACHMENT_STATE_PRESENT)
        }

        fun assertScreen(context: String) {
            val confirmed = confirmedLetter()
            var subject = confirmed.subject
            var cc = confirmed.ccList.map { it.email }
            val attachments = confirmed.attachmentsList.associate {
                it.attachmentId to (it.state == AttachmentState.ATTACHMENT_STATE_PRESENT)
            }.toMutableMap()
            for (row in vault.legacyWritesForSyncEntity(LETTER_ID)) {
                when (row.kind) {
                    MutationRoute.LETTER_EDIT -> {
                        val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                        when (edit.field) {
                            LetterField.LETTER_FIELD_SUBJECT -> subject = edit.text
                            LetterField.LETTER_FIELD_CC -> cc = edit.recipientsList.map { it.email }
                            else -> Unit
                        }
                    }
                    MutationRoute.LETTER_ATTACHMENT -> {
                        val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                        attachments[edit.attachmentId] = edit.action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD
                    }
                    MutationRoute.SUGGESTION_DECISION -> {
                        val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                        if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
                            // 被拒的採用只是「沒送成」的舊本機寫入；後面又有主旨寫入時，畫面以最後那筆為準。
                            val index = realToLogical[row.clientMutationId]
                            val overwritten = index != null && logical.drop(index + 1).any {
                                !it.cancelled && (it.kind == Logical.Kind.SUBJECT || (it.kind == Logical.Kind.SUGGESTION && it.accept))
                            }
                            // 建議只對「產生它的那個版本」有效；信稿版本已經被後面的修改推走就不該套上去。
                            val suggestion = vault.suggestion(decision.suggestionId)
                            if (!overwritten && suggestion != null && suggestion.baseRevision == confirmed.revision) {
                                subject = suggestion.proposedText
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
            assertEquals(
                cloud.versionContent[confirmed.revision],
                cloud.contentOf(confirmed),
                "已確認內容不是雲端那一版：$context rev=${confirmed.revision}",
            )
        }

        /** 被下一筆同欄位修改取代、或已生效而刪列的，從對帳表收掉；消失但沒生效才算取消。 */
        fun reconcile(context: String) {
            val live = vault.legacyWritesForSyncEntity(LETTER_ID).map { it.clientMutationId }.toSet()
            for ((realId, index) in realToLogical.toList()) {
                if (realId in live) continue
                if (logical[index].applied) {
                    realToLogical.remove(realId)
                } else {
                    logical[index].cancelled = true
                    realToLogical.remove(realId)
                }
            }
            if (hasConflict()) stopped = true
            assertScreen(context)
        }

        cloud.beforeSend = { mutation ->
            // 送出的 base 必須是已確認內容的版本，而且那一版內容真的是手機拿到過的那一份。
            val confirmed = confirmedLetter()
            assertEquals(
                confirmed.revision,
                mutation.baseRevision,
                "送出時的 base 不是已確認版本：ops=$ops id=${mutation.clientMutationId}",
            )
            assertEquals(
                cloud.versionContent[confirmed.revision],
                cloud.contentOf(confirmed),
                "送出時的 base 內容不是這支手機拿到過的那一版：ops=$ops id=${mutation.clientMutationId}",
            )
            // 停住後沒有按重試/放棄就送出，就是繞過使用者的決定。
            assertFalse(stopped, "停住後沒按重試就送出：ops=$ops id=${mutation.clientMutationId}")
            val rows = vault.legacyWritesForSyncEntity(LETTER_ID)
            val index = rows.indexOfFirst { it.clientMutationId == mutation.clientMutationId }
            if (index >= 0) {
                assertTrue(
                    rows.take(index).none { it.status == LegacyWriteStatus.PENDING },
                    "後面排的修改搶在前一筆 PENDING 之前送出：ops=$ops",
                )
            }
        }
        cloud.onApplied = { mutation ->
            val index = realToLogical[mutation.clientMutationId] ?: error("生效的修改不在對帳表：${mutation.clientMutationId}")
            val entry = logical[index]
            entry.applied = true
        }
        cloud.onConflict = { mutation ->
            val index = realToLogical[mutation.clientMutationId] ?: error("衝突的修改不在對帳表：${mutation.clientMutationId}")
            stopped = true
            // 遺失回執、或建議產生後信稿又被改過，都會讓決定變舊；這兩種是合法衝突，不是預測版號造成。
            val staleSuggestion = mutation.kind == MutationRoute.SUGGESTION_DECISION &&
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
                    if (vault.legacyWritesForSyncEntity(LETTER_ID).isEmpty() &&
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
                            vault.legacyWrite(it.realId) != null
                    }
                    if (target != null) {
                        val undone = editor.undo(target.realId)
                        if (undone) {
                            target.cancelled = true
                            realToLogical.remove(target.realId)
                        }
                    }
                    stopped = hasConflict()
                    reconcile(context)
                }
                6 -> clock.now += if (step % 3 == 0) 1_000 else 5_000
                7 -> {
                    runBlocking { sender.flush() }
                    reconcile(context)
                }
                8 -> {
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
                        .of(vault.legacyWritesForSyncEntity(LETTER_ID)).clientMutationId
                    if (rejected != null) {
                        val index = realToLogical[rejected]
                        val newId = runBlocking { editor.retry(rejected) }
                        if (newId != null && index != null) {
                            realToLogical.remove(rejected)
                            logical[index].realId = newId
                            realToLogical[newId] = index
                        }
                    }
                    stopped = hasConflict()
                    reconcile(context)
                }
                13 -> {
                    val rejected = com.toptomcruise.missy.v2.data.state.MutationSync
                        .of(vault.legacyWritesForSyncEntity(LETTER_ID)).clientMutationId
                    if (rejected != null) {
                        val doomed = vault.legacyWritesForSyncEntity(LETTER_ID).map { it.clientMutationId }
                        val draftId = editor.discard(rejected)
                        if (draftId != null) {
                            for (id in doomed) {
                                // 回執遺失但雲端已生效的那筆，放棄只是不再留佇列；效果已在雲端，不能算取消。
                                realToLogical.remove(id)?.let { if (!logical[it].applied) logical[it].cancelled = true }
                            }
                            runBlocking { editor.refresh(DRAFT_ID) }
                        }
                    }
                    stopped = hasConflict()
                    reconcile(context)
                }
                14 -> {
                    runBlocking { editor.refresh(DRAFT_ID) }
                    reconcile(context)
                }
                15 -> {
                    rebind()
                    reconcile(context)
                }
                16 -> {
                    // 保留原文：雲端只改建議狀態，回執版號可能是別處早就推到的版本，不能拿來當已確認版本。
                    if (vault.legacyWritesForSyncEntity(LETTER_ID).isEmpty() &&
                        cloud.revision == vault.letter(LETTER_ID)!!.revision
                    ) {
                        val suggestionId = "sugg_keep_$step"
                        val proposal = "保留 $step"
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
                            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL,
                        )!!
                        addLogical(id, Logical(id, Logical.Kind.SUGGESTION, proposal = proposal, accept = false))
                    }
                    reconcile(context)
                }
                else -> error("隨機操作超出範圍：$op")
            }

            for (entry in logical) {
                if (entry.cancelled) {
                    assertFalse(entry.applied, "放棄或復原的修改仍然生效：$context id=${entry.realId}")
                    assertNull(vault.legacyWrite(entry.realId), "放棄或復原的修改還在佇列：$context id=${entry.realId}")
                } else if (!entry.applied) {
                    assertNotNull(vault.legacyWrite(entry.realId), "沒被放棄或復原的修改從佇列消失：$context id=${entry.realId}")
                }
            }
            assertEquals(cloud.appliedIds.size, cloud.applied.size, "同一筆修改生效不只一次：$context")
        }
    }

    /**
     * 佇列清空後，畫面必須等於雲端：遠端在佇列忙碌時改過主旨，重試要先補拉那一版，
     * 不能只把回執版號寫進卡片；佇列一空就沒有理由再顯示沒拿到過的舊內容。
     */
    @Property(tries = 20)
    fun `佇列清空後補拉，畫面等於雲端`(
        @ForAll @AlphaChars @StringLength(min = 1, max = 12) remote: String,
    ) = runBlocking {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val cloud = StrictCloud()
        var counter = 0
        val editor = DraftEditor(vault, cloud, clock, {}) { "cm_empty_${counter++}" }
        val sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = editor::applyReceipt,
            onRejected = editor::onMutationRejected,
            onUnknown = editor::onUnknown,
        )
        vault.saveDraft(cloud.draft())
        cloud.advanceExternally(remote)
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "mine")
        sender.flush()
        val rejected = com.toptomcruise.missy.v2.data.state.MutationSync
            .of(vault.legacyWritesForSyncEntity(LETTER_ID)).clientMutationId
        if (rejected != null) {
            editor.retry(rejected)
            sender.flush()
        }
        assertTrue(vault.legacyWrites().isEmpty(), "佇列應已清空")
        assertEquals(
            cloud.contentOf(cloud.draft().getLetters(0)),
            cloud.contentOf(vault.letter(LETTER_ID)!!),
            "佇列清空後畫面不等於雲端（別處主旨 $remote）",
        )
    }

    /**
     * 三種卡片（信稿、待辦含期限回覆、待查）交錯的隨機序列。兩條永遠成立：
     * 佇列清空而且有網路時，手機每一張卡片的內容與版號都等於雲端；
     * 沒有別處改動時，任何一筆都不會被停住（版本衝突）。
     */
    @Property(tries = 40)
    fun `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(
        @ForAll @Size(min = 1, max = 30) ops: List<@IntRange(min = 0, max = 15) Int>,
    ) = runBlocking {
        val clock = HookClock()
        val vault: Vault = testVault(clock)
        val cloud = StrictCloud()
        var counter = 0
        val editor = DraftEditor(vault, cloud, clock, {}) { "cm_mix_${counter++}" }
        val sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = editor::applyReceipt,
            onRejected = editor::onMutationRejected,
            onUnknown = editor::onUnknown,
        )
        vault.saveDraft(cloud.draft())
        var remoteTouched = false

        fun assertNotStopped(context: String) {
            if (remoteTouched) return
            val stopped = vault.legacyWrites().firstOrNull {
                it.status == LegacyWriteStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT
            }
            assertNull(stopped, "沒有別處改動卻停住：$context id=${stopped?.clientMutationId}")
        }

        fun assertSettled(context: String) {
            // 佇列空掉的那一步（復原、放棄、送達）App 會立刻補拉；記號還在就是有一條路沒接上。
            // 這裡不再主動補拉，否則會蓋掉「復原後畫面還停在舊版」這種錯。
            if (vault.legacyWrites().isEmpty()) {
                assertNull(vault.setting("draft_needs_refresh:$DRAFT_ID"), "佇列空了還留著補拉記號：$context")
            }
            if (vault.legacyWrites().isNotEmpty()) return
            val letter = vault.letter(LETTER_ID)!!
            assertEquals(cloud.content(), cloud.contentOf(letter), "信稿內容與雲端不同：$context")
            assertEquals(cloud.revision, letter.revision, "信稿版號與雲端不同：$context")
            val todo = vault.todo(TODO_ID)!!
            assertEquals(cloud.todoContent(), cloud.todoContentOf(todo), "待辦狀態與雲端不同：$context")
            assertEquals(cloud.todoRevision, todo.revision, "待辦版號與雲端不同：$context")
            val pending = vault.pendingRow(PENDING_ID)!!
            assertEquals(cloud.pendingContent(), cloud.pendingContentOf(pending), "待查狀態與雲端不同：$context")
            assertEquals(cloud.pendingRevision, pending.revision, "待查版號與雲端不同：$context")
        }

        for ((step, op) in ops.withIndex()) {
            val context = "ops=$ops step=$step op=$op"
            when (op) {
                0 -> editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "主旨 $step")
                1 -> editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "正文 $step")
                2 -> editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)
                3 -> editor.todoAction(
                    TODO_ID,
                    TodoActionKind.TODO_ACTION_KIND_SNOOZE,
                    snoozeUntilMs = clock.nowMs() + 60_000,
                )
                4 -> editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                5 -> editor.todoAction(
                    TODO_ID,
                    TodoActionKind.TODO_ACTION_KIND_REPLY,
                    replyText = "12月${step}日",
                )
                6 -> editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "答案 $step")
                7 -> editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, "總部核准")
                8 -> editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED, "")
                9 -> editor.answerPending(
                    PENDING_ID,
                    PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN,
                    "",
                )
                10 -> {
                    // 復原佇列裡最後一筆、還在 4 秒窗內的動作（待辦移除／稍後、待查不用再問）。
                    val target = vault.legacyWrites().lastOrNull { row ->
                        row.notBefore > clock.nowMs() &&
                            vault.legacyWritesForSyncEntity(vault.syncEntityId(row)).lastOrNull()
                                ?.clientMutationId == row.clientMutationId
                    }
                    if (target != null) {
                        editor.undo(target.clientMutationId)
                        // App 的復原：佇列空了、記號還在就立刻補拉（規則 2 的唯一出口）。
                        if (vault.legacyWrites().isEmpty() && editor.needsRefresh(DRAFT_ID)) {
                            assertTrue(
                                runBlocking { editor.refreshIfMarkedAndIdle(DRAFT_ID) },
                                "復原後佇列空了，要立刻補拉清掉記號：$context",
                            )
                        }
                    }
                }
                11 -> runBlocking { sender.flush() }
                12 -> {
                    when (step % 3) {
                        0 -> cloud.advanceExternally("別處 $step")
                        1 -> cloud.advanceTodoExternally()
                        else -> cloud.advancePendingExternally()
                    }
                    remoteTouched = true
                    runBlocking { editor.refresh(DRAFT_ID) }
                }
                13 -> {
                    // 補拉的網路回來了、存檔讀時鐘的那一刻：插入一個正常的使用者動作。
                    val choice = step % 4
                    clock.beforeSave = {
                        when (choice) {
                            0 -> editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "存檔前 $step")
                            1 -> editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "存檔前 $step")
                            2 -> editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000)
                            else -> editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")
                        }
                    }
                    runBlocking { editor.refresh(DRAFT_ID) }
                    when (choice) {
                        0 -> assertEquals(
                            "存檔前 $step",
                            vault.pendingCard(PENDING_ID)!!.answer,
                            "補拉存檔蓋掉剛打的答案：$context",
                        )
                        1 -> assertTrue(
                            vault.letter(LETTER_ID)!!.paragraphsList.joinToString("") { it.text }.contains("存檔前 $step"),
                            "補拉存檔蓋掉剛改的內文：$context",
                        )
                        2 -> assertEquals(
                            TodoState.TODO_STATE_SNOOZED,
                            vault.todo(TODO_ID)!!.state,
                            "補拉存檔蓋掉剛按的稍後：$context",
                        )
                        else -> assertEquals(
                            PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN,
                            vault.pendingCard(PENDING_ID)!!.status,
                            "補拉存檔蓋掉剛按的不用再問：$context",
                        )
                    }
                }
                15 -> editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
                14 -> {
                    // 雲端這次漏給一張卡：這份草稿還有修改時，卡與記號都要留著，重試/放棄才找得到。
                    val victim = vault.legacyWrites().lastOrNull()?.let { vault.syncEntityId(it) }
                    if (victim != null) {
                        cloud.omitNext = victim
                        runBlocking { editor.refresh(DRAFT_ID) }
                        val exists = when (victim) {
                            LETTER_ID -> vault.letter(LETTER_ID) != null
                            TODO_ID -> vault.todo(TODO_ID) != null
                            PENDING_ID -> vault.pendingCard(PENDING_ID) != null
                            else -> true
                        }
                        assertTrue(exists, "雲端漏給還有修改的卡，卡不能消失：$context")
                        assertTrue(editor.needsRefresh(DRAFT_ID), "雲端漏給還有修改的卡，記號不能清：$context")
                    }
                }
                else -> error("隨機操作超出範圍：$op")
            }
            assertNotStopped(context)
            assertSettled(context)
        }

        // 收尾：跨過 4 秒窗、補送、必要時重試衝突，讓「清空後等於雲端」一定被驗到。
        clock.now += 5_000
        for (i in 0 until 3) {
            runBlocking { sender.flush() }
            if (vault.legacyWrites().isEmpty()) break
            val rejected = com.toptomcruise.missy.v2.data.state.MutationSync
                .of(vault.legacyWrites()).clientMutationId ?: continue
            runBlocking { editor.retry(rejected) } ?: continue
        }
        runBlocking { sender.flush() }
        assertNotStopped("收尾")
        assertSettled("收尾")
        assertTrue(vault.legacyWrites().isEmpty(), "收尾後佇列仍非空：$ops")
    }

    @net.jqwik.api.Example
    fun `不用再問後別處改了同一題，復原會立刻補拉（review 固定序列 9,11,12,10）`() {
        `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(listOf(9, 11, 12, 10))
    }

    @net.jqwik.api.Example
    fun `補拉網路回來後才補答，存檔不能蓋掉（review 固定序列 13,11）`() {
        `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(listOf(13, 11))
    }

    @net.jqwik.api.Example
    fun `雲端漏給還有修改的卡，卡與記號都要留著（review 固定序列 6,14）`() {
        `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(listOf(6, 14))
    }

    @net.jqwik.api.Example
    fun `確認原句後補拉，答案仍是空的（review 固定序列 7,12）`() {
        `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(listOf(7, 12))
    }

    @net.jqwik.api.Example
    fun `確認送達後補拉，答案仍是空的（review 固定序列 7,11,11,12）`() {
        `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(listOf(7, 11, 11, 12))
    }

    @net.jqwik.api.Example
    fun `改答再確認，舊答案不會回填（review 固定序列 6,11,7,12,11）`() {
        `三種卡片交錯時，清空後等於雲端，沒有別處改動就不停住`(listOf(6, 11, 7, 12, 11))
    }

    @net.jqwik.api.Example
    fun `較舊的快照在後面才到，較新的答案與版號都留著`() {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val cloud = StrictCloud()
        var counter = 0
        val editor = DraftEditor(vault, cloud, clock, {}) { "cm_stale_${counter++}" }
        vault.saveDraft(cloud.draft())
        val old = cloud.draft()
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")
        cloud.nextDraft = old
        runBlocking { editor.refresh(DRAFT_ID) }
        assertEquals("B", vault.pendingRow(PENDING_ID)!!.local_answer, "舊快照不可蓋掉新答案")
        assertEquals(1L, vault.pendingRow(PENDING_ID)!!.revision)
    }

    /** 存檔讀 fetchedAt 的那一刻插入使用者動作：補拉已拿到網路快照，還沒讀佇列、還沒寫。 */
    private class HookClock(var now: Long = 1_700_000_000_000L) : Clock {
        var beforeSave: (() -> Unit)? = null

        override fun nowMs(): Long {
            val action = beforeSave
            beforeSave = null
            action?.invoke()
            return now
        }
    }

    private fun assertQueue(vault: Vault, reference: Reference, context: String = "") {
        val rows = vault.legacyWrites()
        if (reference.queued == null) {
            assertEquals(emptyList<String>(), rows.map { it.clientMutationId }, "期望空佇列：$context")
        } else {
            assertEquals(1, rows.size, "期望一筆待送：$context")
            assertEquals(reference.queued, rows.single().clientMutationId, "待送 id 不一致：$context")
            assertEquals(reference.notBefore, rows.single().notBefore, "notBefore 不一致：$context")
            assertEquals(LegacyWriteStatus.PENDING, rows.single().status, "狀態不一致：$context")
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
        var todoRevision = 1L
        var todoState = TodoState.TODO_STATE_SUGGESTED
        var todoDueState = TodoDueState.TODO_DUE_STATE_PENDING
        var todoDueSource = TodoDueSource.TODO_DUE_SOURCE_UNSPECIFIED
        var todoDueDate = ""
        var todoSnoozedUntil: Long? = null
        var pendingRevision = 1L
        var pendingStatus = PendingStatus.PENDING_STATUS_OPEN
        var fact = ""
        var typed = ""
        var nextDraft: Draft? = null
        var subject = "original"
        var cc = emptyList<String>()
        var paragraphs = listOf("hello")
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

        data class Content(
            val subject: String,
            val cc: List<String>,
            /** 畫面看到的附件就是「在的那些」；移除的墓碑與不曾存在，對使用者是同一件事。 */
            val attachments: Set<String>,
            val paragraphs: List<String>,
        )

        val versionContent = mutableMapOf<Long, Content>()

        data class TodoContent(
            val state: TodoState,
            val dueState: TodoDueState,
            val dueSource: TodoDueSource,
            val dueDate: String,
            val snoozedUntil: Long?,
            val revision: Long,
        )

        data class PendingContent(val status: PendingStatus, val revision: Long, val answer: String)

        fun todoContent(): TodoContent =
            TodoContent(todoState, todoDueState, todoDueSource, todoDueDate, todoSnoozedUntil, todoRevision)

        fun todoContentOf(todo: TodoCard): TodoContent = TodoContent(
            todo.state,
            todo.due.state,
            todo.due.source,
            todo.due.dueDate,
            todo.snoozedUntilOrNull?.let { it.seconds * 1000 + it.nanos / 1_000_000 },
            todo.revision,
        )

        fun pendingContent(): PendingContent = PendingContent(
            pendingStatus,
            pendingRevision,
            if (pendingStatus == PendingStatus.PENDING_STATUS_ANSWERED) typed else "",
        )

        fun pendingContentOf(row: PendingRow): PendingContent =
            PendingContent(PendingStatus.valueOf(row.status), row.revision, row.local_answer)

        init {
            versionContent[1] = content()
        }

        fun content(): Content = Content(
            subject,
            cc,
            attachments.filterValues { it }.keys,
            paragraphs,
        )

        fun contentOf(letter: Letter): Content = Content(
            letter.subject,
            letter.ccList.map { it.email },
            letter.attachmentsList
                .filter { it.state == AttachmentState.ATTACHMENT_STATE_PRESENT }
                .map { it.attachmentId }
                .toSet(),
            letter.paragraphsList.map { it.text },
        )

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            beforeSend(mutation)
            receipts[mutation.clientMutationId]?.let { return it }
            if (rejectNext) {
                rejectNext = false
                throw ApiException("bad_request", 400, "伺服器看不懂這次內容")
            }
            val receipt = when (mutation.kind) {
                MutationRoute.LETTER_EDIT -> sendLetterEdit(mutation)
                MutationRoute.LETTER_ATTACHMENT -> sendAttachment(mutation)
                MutationRoute.SUGGESTION_DECISION -> sendDecision(mutation)
                MutationRoute.TODO_ACTION -> sendTodo(mutation)
                MutationRoute.PENDING_ANSWER -> sendPendingAnswer(mutation)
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
                LetterField.LETTER_FIELD_BODY -> {
                    if (edit.paragraphIndex == 0) {
                        paragraphs = LetterBody.split(edit.text)
                    } else {
                        paragraphs = paragraphs.toMutableList().also { it[edit.paragraphIndex] = edit.text }
                    }
                }
                else -> error("這個屬性測試只改主旨、副本與正文：${edit.field}")
            }
            revision += 1
            versionContent[revision] = content()
            return applied(mutation)
        }

        private fun sendAttachment(mutation: PendingMutation): Receipt {
            val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != revision) return conflict(mutation)
            attachments[edit.attachmentId] = edit.action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD
            revision += 1
            versionContent[revision] = content()
            return applied(mutation)
        }

        private fun sendDecision(mutation: PendingMutation): Receipt {
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            val suggestion = suggestions[decision.suggestionId] ?: return conflict(mutation)
            if (suggestion.state != "PENDING" || mutation.baseRevision != suggestion.base) {
                return conflict(mutation)
            }
            if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
                if (revision != suggestion.base) return conflict(mutation)
                subject = suggestion.proposal
                revision += 1
                suggestion.state = "ACCEPTED"
                versionContent[revision] = content()
            } else {
                // 保留原文不是自己造成的新版：回執版號就是雲端目前那一版，內容沒有換。
                suggestion.state = "KEPT"
            }
            return applied(mutation)
        }

        private fun sendTodo(mutation: PendingMutation): Receipt {
            val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != todoRevision) return conflict(mutation, todoRevision)
            when (action.kind) {
                TodoActionKind.TODO_ACTION_KIND_REMOVE -> todoState = TodoState.TODO_STATE_DISMISSED
                TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                    todoState = TodoState.TODO_STATE_SNOOZED
                    todoSnoozedUntil = if (action.hasSnoozeUntil()) {
                        action.snoozeUntil.seconds * 1000 + action.snoozeUntil.nanos / 1_000_000
                    } else {
                        null
                    }
                }
                TodoActionKind.TODO_ACTION_KIND_ADD -> {
                    todoState = TodoState.TODO_STATE_ADDED
                    todoSnoozedUntil = null
                }
                TodoActionKind.TODO_ACTION_KIND_COMPLETE -> {
                    todoState = TodoState.TODO_STATE_DONE
                    todoSnoozedUntil = null
                }
                TodoActionKind.TODO_ACTION_KIND_REPLY -> {
                    // 期限由雲端照回覆改；手機收到回執後補拉才看到，跟真的雲端一樣。
                    todoDueState = TodoDueState.TODO_DUE_STATE_FIXED
                    todoDueSource = TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY
                    todoDueDate = "2026-12-19"
                    todoSnoozedUntil = null
                }
                TodoActionKind.TODO_ACTION_KIND_UNSPECIFIED,
                TodoActionKind.UNRECOGNIZED,
                -> error("這個屬性測試不送其他待辦動作：${action.kind}")
            }
            todoRevision += 1
            return applied(mutation, todoRevision)
        }

        private fun sendPendingAnswer(mutation: PendingMutation): Receipt {
            val answer = PendingAnswer.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != pendingRevision) return conflict(mutation, pendingRevision)
            if (answer.kind == PendingAnswerKind.PENDING_ANSWER_KIND_TEXT ||
                answer.kind == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM
            ) {
                // 真的雲端存品牌事實；CONFIRM 的事實就是可確認原句，畫面顯示「你確認這句沒問題」。
                fact = answer.text
                typed = if (answer.kind == PendingAnswerKind.PENDING_ANSWER_KIND_TEXT) answer.text else ""
            }
            pendingStatus = when (answer.kind) {
                PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                -> PendingStatus.PENDING_STATUS_ANSWERED
                PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
                PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
                else -> error("這個屬性測試不送其他補答：${answer.kind}")
            }
            pendingRevision += 1
            return applied(mutation, pendingRevision)
        }

        private fun applied(mutation: PendingMutation, revision: Long = this.revision): Receipt {
            val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, revision)
            receipts[mutation.clientMutationId] = receipt
            applied += mutation
            appliedIds += mutation.clientMutationId
            onApplied(mutation)
            return receipt
        }

        private fun conflict(mutation: PendingMutation, revision: Long = this.revision): Receipt {
            val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, revision)
            receipts[mutation.clientMutationId] = receipt
            onConflict(mutation)
            return receipt
        }

        /** 另一支手機直接改主旨：版本前進，本地完全沒看到。 */
        fun advanceExternally(text: String) {
            subject = text
            revision += 1
            versionContent[revision] = content()
        }

        fun advanceTodoExternally() {
            todoState = TodoState.TODO_STATE_ADDED
            todoSnoozedUntil = null
            todoRevision += 1
        }

        fun advancePendingExternally() {
            pendingStatus = PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            pendingRevision += 1
        }

        /** 下一次補拉故意漏給這張卡（雲端沒有刪卡的程式，但使用者的字不能靠這個假設）。 */
        var omitNext: String? = null

        override suspend fun getDraft(draftId: String): Draft {
            // 可以指定下一次補拉先回一份較舊的快照（別台裝置的回應比較慢）。
            val base = nextDraft?.also { nextDraft = null } ?: draft()
            val omit = omitNext.also { omitNext = null } ?: return base
            return base.toBuilder().apply {
                val letters = lettersList.filter { it.letterId != omit }
                clearLetters()
                addAllLetters(letters)
                val todos = todosList.filter { it.todoId != omit }
                clearTodos()
                addAllTodos(todos)
                val pendings = pendingList.filter { it.pendingId != omit }
                clearPending()
                addAllPending(pendings)
            }.build()
        }

        fun draft(): Draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT_ID)
            .setRecordingId("rec_test")
            .setRevision(1)
            .setSummary(
                com.toptomcruise.missy.v2.summary {
                    points.add(
                        com.toptomcruise.missy.v2.summaryPoint {
                            pendingId = PENDING_ID
                            text = "總部核准"
                            sourceRef = com.toptomcruise.missy.v2.localSourceRef { recordingId = "rec_test" }
                        },
                    )
                },
            )
            .apply {
                if (fact.isNotEmpty()) {
                    addBrandFacts(
                        com.toptomcruise.missy.v2.BrandFact.newBuilder()
                            .setWorkspaceId("ws_test")
                            .setBrandFactId("fact_$PENDING_ID")
                            .setBrandId("brand_test")
                            .setPendingId(PENDING_ID)
                            .setText(fact),
                    )
                }
            }
            .addTodos(
                todoCard {
                    workspaceId = "ws_test"
                    todoId = TODO_ID
                    this.draftId = DRAFT_ID
                    text = "寄出提案"
                    state = this@StrictCloud.todoState
                    revision = this@StrictCloud.todoRevision
                    due = todoDue {
                        state = this@StrictCloud.todoDueState
                        source = this@StrictCloud.todoDueSource
                        dueDate = this@StrictCloud.todoDueDate
                    }
                    this@StrictCloud.todoSnoozedUntil?.let { ms ->
                        snoozedUntil = com.google.protobuf.Timestamp.newBuilder()
                            .setSeconds(ms / 1000)
                            .setNanos(((ms % 1000) * 1_000_000).toInt())
                            .build()
                    }
                },
            )
            .addPending(
                pendingQuestion {
                    workspaceId = "ws_test"
                    pendingId = PENDING_ID
                    this.draftId = DRAFT_ID
                    reason = "總部誰能簽"
                    status = this@StrictCloud.pendingStatus
                    revision = this@StrictCloud.pendingRevision
                    questionKey = "budget_owner"
                    confirmable = true
                },
            )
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
                    for (p in this@StrictCloud.paragraphs) paragraphs.add(letterParagraph { text = p })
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
        const val PENDING_ID = "pending_oracle"
    }
}
