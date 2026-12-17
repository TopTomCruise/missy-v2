package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.mutationRef
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.suggestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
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
 * 通則（票 #113／#109）：待查回答的四個入口與建議決定的兩個入口，
 * 畫面上「亮著 ⇔ 按下去會收下」，而且剛亮起的要能立刻收回。
 *
 * 跟 `TodoActionRulePropertyTest` 共用同一個檢查 [assertAvailabilityMatchesStart]：
 * 隨機產生卡片狀態、升級前的舊列、記憶體連網動作與網路，逐一對照
 * [DraftEditor.pendingAnswerAvailability]／[DraftEditor.suggestionDecisionAvailability]
 * 與各自的 start。固定 seed，紅燈可重現。
 */
class DecisionActionRulePropertyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val vault: Vault = testVault(clock, taipei)
    private val cloud = RuleCloud()
    private val editor = DraftEditor(vault, cloud, clock, schedule = {}, timezone = { taipei.id })
    private var seq = 0

    // ------------------------------------------------------------ 待查回答

    @Property(tries = 80, seed = "20261219")
    fun `待查回答_畫面亮著與 start 收下是同一個答案`(
        @ForAll @IntRange(min = 0, max = 3) statusCode: Int,
        @ForAll confirmable: Boolean,
        @ForAll @IntRange(min = 0, max = 2) queueCode: Int,
        @ForAll @IntRange(min = 0, max = 3) memoryCode: Int,
        @ForAll online: Boolean,
        @ForAll typed: Boolean,
    ) {
        val n = seq++
        val draftId = "draft_p_$n"
        val pendingId = "pending_p_$n"
        vault.saveDraft(pendingDraft(draftId, pendingId, statusCode, confirmable))
        queueRows(pendingId, queueCode).forEach({ write -> vault.seedLegacyWrite(write) })
        cloud.reset()

        val text = if (typed) "王副總核准" else ""
        val setup = if (memoryCode == 0) null else startPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "王副總核准", online)
        when {
            setup != null && memoryCode == 2 -> failAction(setup) {
                assertEquals(OnlineActionPhase.FAILED, editor.onlinePendingAnswerFor(pendingId)?.phase)
            }
            setup != null && memoryCode == 3 -> sendingAction(setup) {
                assertEquals(OnlineActionPhase.SENDING, editor.onlinePendingAnswerFor(pendingId)?.phase)
                assertPendingAnswer(pendingId, online, text)
            }
            else -> assertPendingAnswer(pendingId, online, text)
        }
        if (setup != null && memoryCode == 1) {
            assertTrue(editor.undoOnlinePendingAnswer(setup), "等復原的那一筆要能收回")
        }
        // 收掉這一輪的記憶體動作，下一輪從乾淨的卡開始。
        editor.onlinePendingAnswerFor(pendingId)?.let { action ->
            if (!editor.undoOnlinePendingAnswer(action.clientMutationId)) editor.discardOnlinePendingAnswer(action.clientMutationId)
        }
    }

    private fun assertPendingAnswer(pendingId: String, online: Boolean, typed: String) {
        val availability = editor.pendingAnswerAvailability(pendingId, online)
        assertAvailabilityMatchesStart(
            kinds = pendingKinds,
            allows = { kind -> availability.allows(kind, typed) },
            start = { kind -> startPending(pendingId, kind, typed, online) },
            label = { kind -> "pending=$pendingId kind=$kind online=$online typed=[$typed] confirmed=$availability" },
            undo = editor::undoOnlinePendingAnswer,
        )
    }

    private fun startPending(
        pendingId: String,
        kind: PendingAnswerKind,
        typed: String,
        online: Boolean,
    ): String? = editor.startOnlinePendingAnswer(
        pendingId = pendingId,
        kind = kind,
        text = typed,
        onlineNow = online,
    )

    private fun pendingDraft(draftId: String, pendingId: String, statusCode: Int, confirmable: Boolean): Draft {
        val status = when (statusCode) {
            0 -> PendingStatus.PENDING_STATUS_OPEN
            1 -> PendingStatus.PENDING_STATUS_ANSWERED
            2 -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            else -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
        }
        val builder = Draft.newBuilder()
            .setWorkspaceId("ws_rule")
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(
                summary {
                    conclusion = "客戶有興趣"
                    if (confirmable) {
                        points.add(
                            summaryPoint {
                                text = "王副總說明年三月前要上線"
                                this.pendingId = pendingId
                                sourceRef = localSourceRef {
                                    deviceId = "dev_test"
                                    recordingId = "rec_$draftId"
                                    startMs = 1_000
                                    endMs = 2_000
                                    localDigest = "digest"
                                }
                            },
                        )
                    }
                },
            )
            .addPending(
                pendingQuestion {
                    workspaceId = "ws_rule"
                    this.pendingId = pendingId
                    this.draftId = draftId
                    reason = "原話只說明年三月前"
                    this.status = status
                    revision = if (status == PendingStatus.PENDING_STATUS_OPEN) 2 else 3
                    questionKey = "launch_deadline"
                    this.confirmable = confirmable
                },
            )
        return builder.build()
    }

    // ------------------------------------------------------------ 建議決定

    @Property(tries = 80, seed = "20261220")
    fun `建議決定_畫面亮著與 start 收下是同一個答案`(
        @ForAll @IntRange(min = 0, max = 3) suggestCode: Int,
        @ForAll @IntRange(min = 0, max = 2) queueCode: Int,
        @ForAll @IntRange(min = 0, max = 3) memoryCode: Int,
        @ForAll online: Boolean,
    ) {
        val n = seq++
        val draftId = "draft_s_$n"
        val letterId = "letter_s_$n"
        val suggestionId = "sugg_s_$n"
        val moved = suggestCode == 1
        vault.saveDraft(letterDraft(draftId, letterId, if (moved) 3 else 2))
        // 缺建議的那一輪：連本機建議都沒有（畫面根本沒有入口）。
        if (suggestCode != 3) vault.saveSuggestion(localSuggestion(letterId, suggestionId, suggestCode))
        queueRows(suggestionId, queueCode, kind = MutationRoute.SUGGESTION_DECISION, field = "suggestion").forEach({ write -> vault.seedLegacyWrite(write) })
        cloud.reset()

        val setup = if (memoryCode == 0) null else startSuggestion(suggestionId, SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT, online)
        when {
            setup != null && memoryCode == 2 -> failAction(setup) {
                assertEquals(OnlineActionPhase.FAILED, editor.onlineSuggestionDecisionFor(letterId)?.phase)
            }
            setup != null && memoryCode == 3 -> sendingAction(setup) {
                assertEquals(OnlineActionPhase.SENDING, editor.onlineSuggestionDecisionFor(letterId)?.phase)
                assertSuggestion(suggestionId, online)
            }
            else -> assertSuggestion(suggestionId, online)
        }
        if (setup != null && memoryCode == 1) {
            assertTrue(editor.undoOnlineSuggestionDecision(setup), "等復原的那一筆要能收回")
        }
        editor.onlineSuggestionDecisionFor(letterId)?.let { action ->
            if (!editor.undoOnlineSuggestionDecision(action.clientMutationId)) editor.discardOnlineSuggestionDecision(action.clientMutationId)
        }
    }

    private fun assertSuggestion(suggestionId: String, online: Boolean) {
        val availability = editor.suggestionDecisionAvailability(suggestionId, online)
        assertAvailabilityMatchesStart(
            kinds = suggestionKinds,
            allows = availability::allows,
            start = { kind -> startSuggestion(suggestionId, kind, online) },
            label = { kind -> "suggestion=$suggestionId kind=$kind online=$online confirmed=$availability" },
            undo = editor::undoOnlineSuggestionDecision,
        )
    }

    private fun startSuggestion(suggestionId: String, kind: SuggestionDecisionKind, online: Boolean): String? =
        editor.startOnlineSuggestionDecision(suggestionId, kind, onlineNow = online)

    private fun letterDraft(draftId: String, letterId: String, revision: Long): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_rule")
        .setDraftId(draftId)
        .setRecordingId("rec_$draftId")
        .setRevision(1)
        .setSummary(summary { conclusion = "客戶有興趣" })
        .addLetters(
            letter {
                workspaceId = "ws_rule"
                this.draftId = draftId
                this.letterId = letterId
                channel = LetterChannel.LETTER_CHANNEL_EMAIL
                subject = "原本的主旨"
                this.revision = revision
                paragraphs.add(letterParagraph { text = "第一段" })
            },
        )
        .build()

    private fun localSuggestion(letterId: String, suggestionId: String, suggestCode: Int) = suggestion {
        workspaceId = "ws_rule"
        this.letterId = letterId
        this.suggestionId = suggestionId
        field = LetterField.LETTER_FIELD_SUBJECT
        baseRevision = 2
        originalText = "原本的主旨"
        proposedText = "Missy 改寫的主旨"
        state = if (suggestCode == 2) SuggestionState.SUGGESTION_STATE_ACCEPTED else SuggestionState.SUGGESTION_STATE_PENDING
    }

    // ------------------------------------------------------------ 舊佇列列與記憶體動作

    /** 升級前就留在佇列的舊列：同一種動作的 PENDING／REJECTED 都要擋住新的動作。 */
    private fun queueRows(
        entityId: String,
        code: Int,
        kind: MutationRoute = MutationRoute.PENDING_ANSWER,
        field: String = "status",
    ): List<LegacyWrite> {
        if (code == 0) return emptyList()
        val status = if (code == 1) LegacyWriteStatus.PENDING else LegacyWriteStatus.REJECTED
        return listOf(
            LegacyWrite(
                clientMutationId = "cm_legacy_$entityId",
                entityId = entityId,
                route = kind,
                field = field,
                bodyJson = "{}",
                status = status,
                attempts = 1,
                lastError = if (status == LegacyWriteStatus.REJECTED) "bad_request" else null,
                preImageJson = "{}",
                createdAt = clock.nowMs(),
            ),
        )
    }

    private fun failAction(clientMutationId: String, check: () -> Unit) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = true
        runBlocking { editor.flushOnlineDecisions() }
        cloud.fail = false
        assertNotNull(clientMutationId)
        check()
    }

    private fun sendingAction(clientMutationId: String, check: () -> Unit) {
        clock.now += UndoWindow.WINDOW_MS
        val gate = CompletableDeferred<Unit>()
        cloud.gate = gate
        cloud.entered = CompletableDeferred()
        val job = CoroutineScope(Dispatchers.Default).async { editor.flushOnlineDecisions() }
        runBlocking { cloud.entered!!.await() }
        assertNotNull(clientMutationId)
        check()
        gate.complete(Unit)
        runBlocking { job.await() }
        cloud.gate = null
    }

    private fun assertNotNull(value: String?) = assertTrue(value != null)

    private class RuleCloud : CloudApi by FakeCloudApi() {
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        var entered: CompletableDeferred<Unit>? = null

        fun reset() {
            fail = false
            gate = null
            entered = null
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            entered?.complete(Unit)
            gate?.await()
            if (fail) throw ApiException.network(IOException("offline"))
            return Receipt.newBuilder().apply {
                workspaceId = mutation.entityId
                this.mutation = mutationRef {
                    workspaceId = mutation.entityId
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = ReceiptStatus.RECEIPT_STATUS_APPLIED
                revision = mutation.baseRevision + 1
            }.build()
        }
    }

    private companion object {
        val pendingKinds = listOf(
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN,
        )
        val suggestionKinds = listOf(
            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT,
            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL,
        )
    }
}
