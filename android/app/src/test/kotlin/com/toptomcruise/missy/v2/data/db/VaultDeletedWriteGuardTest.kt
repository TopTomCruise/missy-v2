package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 規則表（票 #233 退修第二輪）：Vault 裡每一個會以「這一場或這一場的待辦」為鍵寫入資料的公開方法，
 * 在這一場已標成私人刪除（已刪除記號存在）後都必須丟掉結果，不能把草稿、逐字稿、講者、信稿、待辦、
 * 提醒、local_setting、場次／段落等任何一列寫回來。
 *
 * 【新增寫入方法要加進這張表】日後在 [Vault] 新增任何會寫入以場次（recording_id）或所屬草稿／待辦為鍵的
 * 公開方法（例如新的草稿子表、新的逐字稿或提醒欄位），請在下方 cases 清單補一列，並在方法內先查
 * `blockedRecording`／`blockedDraft`／`blockedIdentifier`／`blockedTodo` 其中適用的記號。
 * 每個方法標明記號規則：「擋」代表新增或還原資料的寫入必須丟掉；「只減少、放行」代表只會讓資料變少
 * 的寫入（例如到期清理把既有段落 audio_removed 設為 1）必須照常執行。
 * 不屬於這一場的（contact、deal、deal_snapshot、remembered_term、legacy_write、receipt）不列；
 * 私人刪除／復原方法（beginPrivateDeletion、expirePrivateDeletions、restorePrivateDeletion 等）與
 * 純刪除方法本身也不列。call_judgement 的結果與手動私人標記以 recording_id 為鍵，列入。
 */
class VaultDeletedWriteGuardTest {
    private val clock = FixedClock(1_766_000_000_000L)
    private val taipei = ZoneId.of("Asia/Taipei")

    private data class WriteCase(
        val method: String,
        /** 這個方法在已刪除記號存在時的規則：「擋」或「只減少、放行」。 */
        val markerRule: String,
        val call: () -> Unit,
        /** 回傳不符合記號規則的內容；null 代表符合（被擋下，或放行後只減少且結果正確）。 */
        val problem: () -> String?,
    )

    @Test
    fun `已刪除場次的公開寫入依記號規則被擋或只減少放行`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            MissyDatabase.Schema.create(driver).value
            val database = MissyDatabase(driver)
            val vault = Vault(database, clock, { taipei })

            val recordingId = "rec_write_guard"
            val draftId = "draft_write_guard"
            val handoffId = "hnd_write_guard"
            val letterId = "letter_guard"
            val todoId = "todo_guard"
            val pendingId = "pending_guard"
            val suggestionId = "suggestion_guard"
            val factId = "fact_guard"
            val started = clock.now
            val sessionBefore = Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_guard",
                device_id = "dev_guard",
                meeting_id = "",
                brand_id = "brand_guard",
                started_at = started,
                ended_at = started + 60_000,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 0,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            )
            vault.saveSession(sessionBefore)
            vault.saveSegment(
                Recording_segment(
                    recording_id = recordingId,
                    idx = 0,
                    start_ms = 0,
                    end_ms = 60_000,
                    file_path = "/tmp/guard.wav",
                    local_digest = "sha256:before",
                    state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                    attempts = 1,
                    failure = null,
                    transcribed_at = started,
                    audio_removed = 0,
                ),
            )
            vault.saveHandoffReceipt(
                Handoff_receipt(
                    handoff_id = handoffId,
                    received_at = started,
                    status = "STORED",
                    recording_id = recordingId,
                    reason = null,
                ),
            )
            vault.insertCallLabelIfAbsent(recordingId, "INCOMING", "private-name")
            vault.insertMeetingLabelIfAbsent(recordingId, "private-meeting", started, started + 60_000)
            vault.recordCallJudgementIfAbsent(recordingId, CallJudgementOutcome.PERSONAL, started)
            val draft = draft {
                workspaceId = "ws_guard"
                this.draftId = draftId
                this.recordingId = recordingId
                revision = 2
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "private conclusion" }
                letters.add(
                    letter {
                        workspaceId = "ws_guard"
                        this.letterId = letterId
                        this.draftId = draftId
                        channel = LetterChannel.LETTER_CHANNEL_EMAIL
                        revision = 1
                        paragraphs.add(letterParagraph { text = "private body" })
                    },
                )
                todos.add(
                    todoCard {
                        workspaceId = "ws_guard"
                        this.todoId = todoId
                        this.draftId = draftId
                        text = "private todo"
                        state = TodoState.TODO_STATE_ADDED
                        revision = 1
                        due = todoDue {
                            state = TodoDueState.TODO_DUE_STATE_FIXED
                            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                            dueDate = "2026-12-23"
                        }
                    },
                )
                pending.add(
                    pendingQuestion {
                        workspaceId = "ws_guard"
                        this.pendingId = pendingId
                        this.draftId = draftId
                        questionKey = "private_question"
                        reason = "private reason"
                        status = PendingStatus.PENDING_STATUS_OPEN
                        revision = 1
                    },
                )
            }
            vault.saveDraft(draft)
            val suggestionBefore = Suggestion.newBuilder()
                .setWorkspaceId("ws_guard")
                .setSuggestionId(suggestionId)
                .setLetterId(letterId)
                .setBaseRevision(1)
                .setField(LetterField.LETTER_FIELD_BODY)
                .setOriginalText("private original")
                .setProposedText("private proposed")
                .setState(SuggestionState.SUGGESTION_STATE_PENDING)
                .build()
            vault.saveSuggestion(suggestionBefore)
            val factBefore = brandFact {
                workspaceId = "ws_guard"
                brandFactId = factId
                brandId = "brand_guard"
                this.pendingId = pendingId
                text = "private fact"
            }
            vault.saveBrandFact(factBefore)
            vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 100, "private transcript")
            vault.renameSpeaker(recordingId, "講者 1", "private-speaker")
            vault.saveTranscriptMeta(recordingId, 60_000, 1, "", started)
            vault.putProcessing(recordingId, ProcessingCoordinator.PHASE_READY, draftId)
            vault.putDueReminder(todoId, "2026-12-23", DueReminderState.PENDING)
            vault.setSetting("draft_snooze:$draftId", "9999999999999")
            vault.setSetting("deal_new_name:$draftId", "private-deal")
            vault.setSetting("letter_draft:$letterId:${LetterField.LETTER_FIELD_BODY.name}", "private-body")
            vault.setSetting("draft_needs_refresh:$draftId", "1")

            val draftBefore = vault.draft(draftId)
            val letterBefore = draftBefore.lettersList.first()
            val todoBefore = draftBefore.todosList.first()
            val pendingBefore = vault.pendingCard(pendingId)!!
            val segmentBefore = vault.segment(recordingId, 0)!!
            val receiptBefore = vault.handoffReceipt(handoffId)!!

            val token = "private-call:guard"
            assertTrue(vault.beginPrivateDeletion(draftId, token, clock.now, clock.now + 4_000))
            vault.expirePrivateDeletions(clock.now + 4_002)
            assertEquals(0, vault.pendingPrivateDeletionCountForTest())
            assertTrue(vault.isDraftDeleted(draftId))
            assertTrue(vault.isRecordingDraftDeleted(recordingId))

            // 已刪除後基準：使用中的內容列都是空的；場次與段落還在（音檔保留到 7 天）。
            assertNull(vault.draftRow(draftId))
            assertEquals(0, count(driver, "brand_fact"))
            assertEquals(0, count(driver, "suggestion"))
            assertEquals(0, count(driver, "due_reminder"))
            val manualPrivateBefore = vault.callJudgement(recordingId)?.manualPrivateAtMs

            fun changedDraft() = draftBefore
            val cases = listOf(
                // 草稿與草稿子表
                WriteCase("saveDraft", "擋", { vault.saveDraft(changedDraft()) }) { vault.draftRow(draftId)?.let { "draft restored" } },
                WriteCase(
                    "saveDraftPrepared",
                    "擋",
                    { vault.saveDraftPrepared(draftId) { PreparedDraft(changedDraft()) } },
                ) { vault.draftRow(draftId)?.let { "draft restored" } },
                WriteCase(
                    "saveDraftPrepared（未指定 draftId，交易內才拿到草稿）",
                    "擋",
                    { vault.saveDraftPrepared { PreparedDraft(changedDraft()) } },
                ) { vault.draftRow(draftId)?.let { "draft restored" } },
                WriteCase("markDraftRead", "擋", { vault.markDraftRead(draftId, "2026-12-23T00:00:00Z") }) {
                    vault.draftRow(draftId)?.let { "draft restored" }
                },
                WriteCase("updateDraftRevision", "擋", { vault.updateDraftRevision(draftId, 99) }) {
                    vault.draftRow(draftId)?.let { "draft restored" }
                },
                WriteCase(
                    "updateDraftDeal",
                    "擋",
                    {
                        vault.updateDraftDeal(
                            draftId = draftId,
                            dealId = "deal_late",
                            dealShortName = "late",
                            assignmentStatus = com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                            assignmentSource = com.toptomcruise.missy.v2.DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN,
                            revision = 99,
                        )
                    },
                ) { vault.draftRow(draftId)?.let { "draft restored" } },
                WriteCase("saveLetter", "擋", { vault.saveLetter(letterBefore) }) {
                    vault.letters(draftId).takeIf { it.isNotEmpty() }?.let { "letter restored" }
                },
                WriteCase("saveTodo", "擋", { vault.saveTodo(todoBefore) }) {
                    val todos = vault.todos(draftId)
                    val reminders = vault.dueReminders().filter { it.todoId == todoId }
                    if (todos.isNotEmpty() || reminders.isNotEmpty()) "todo/reminder restored" else null
                },
                WriteCase("savePending", "擋", { vault.savePending(pendingBefore) }) {
                    vault.pendingCards(draftId).takeIf { it.isNotEmpty() }?.let { "pending restored" }
                },
                WriteCase("updatePending", "擋", { vault.updatePending(pendingBefore) }) {
                    vault.pendingCards(draftId).takeIf { it.isNotEmpty() }?.let { "pending restored" }
                },
                WriteCase("saveBrandFact", "擋", { vault.saveBrandFact(factBefore) }) {
                    count(driver, "brand_fact").takeIf { it > 0 }?.let { "brand_fact leaked ($it)" }
                },
                WriteCase("saveBrandFactEverywhere", "擋", { vault.saveBrandFactEverywhere(factBefore) }) {
                    count(driver, "brand_fact").takeIf { it > 0 }?.let { "brand_fact leaked ($it)" }
                },
                WriteCase("saveSuggestion", "擋", { vault.saveSuggestion(suggestionBefore) }) {
                    count(driver, "suggestion").takeIf { it > 0 }?.let { "suggestion leaked ($it)" }
                },

                // 逐字稿、講者與本機標籤
                WriteCase(
                    "appendTranscriptLine",
                    "擋",
                    { vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 100, "late") },
                ) { vault.transcriptLines(recordingId).takeIf { it.isNotEmpty() }?.let { "transcript restored" } },
                WriteCase(
                    "replaceSegmentTranscript",
                    "擋",
                    {
                        vault.replaceSegmentTranscript(
                            recordingId = recordingId,
                            segmentIndex = 0,
                            lines = listOf(TranscriptLineInput("講者 1", 0, 100, "late")),
                            state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                            attempts = 2,
                            failure = null,
                            transcribedAt = clock.now,
                            audioRemoved = false,
                        )
                    },
                ) { vault.transcriptLines(recordingId).takeIf { it.isNotEmpty() }?.let { "transcript restored" } },
                WriteCase("editTranscriptLine", "擋", { vault.editTranscriptLine(recordingId, 0, "late") }) {
                    vault.transcriptLines(recordingId).takeIf { it.isNotEmpty() }?.let { "transcript restored" }
                },
                WriteCase("renameSpeaker", "擋", { vault.renameSpeaker(recordingId, "講者 1", "late-speaker") }) {
                    vault.speakerNames(recordingId).takeIf { it.isNotEmpty() }?.let { "speaker restored" }
                },
                WriteCase(
                    "saveTranscriptMeta",
                    "擋",
                    { vault.saveTranscriptMeta(recordingId, 60_000, 1, "0:1", clock.now) },
                ) { vault.missingRanges(recordingId).takeIf { it.isNotEmpty() }?.let { "transcript meta restored" } },
                WriteCase("insertCallLabelIfAbsent", "擋", { vault.insertCallLabelIfAbsent(recordingId, "INCOMING", "late") }) {
                    vault.callLabel(recordingId)?.let { "call label restored" }
                },
                WriteCase("insertMeetingLabelIfAbsent", "擋", { vault.insertMeetingLabelIfAbsent(recordingId, "late", 1, 2) }) {
                    vault.meetingLabel(recordingId)?.let { "meeting label restored" }
                },
                WriteCase(
                    "recordCallJudgementIfAbsent",
                    "擋",
                    { vault.recordCallJudgementIfAbsent(recordingId, CallJudgementOutcome.BUSINESS, started + 77) },
                ) {
                    vault.callJudgement(recordingId)?.result?.takeIf { it != CallJudgementOutcome.PERSONAL }
                        ?.let { "judgement overwritten to $it" }
                },
                WriteCase(
                    "setCallJudgementManualPrivate",
                    "擋",
                    { vault.setCallJudgementManualPrivate(recordingId, started + 99) },
                ) {
                    vault.callJudgement(recordingId)?.manualPrivateAtMs?.takeIf { it != manualPrivateBefore }
                        ?.let { "manual private overwritten ($it)" }
                },

                // 場次、段落與交接收據（這一場的鍵）
                WriteCase(
                    "saveSession",
                    "擋",
                    {
                        vault.saveSession(
                            sessionBefore.copy(duration_ms = 999_999L),
                            Meeting_label(recordingId, "late-meeting", 1, 2),
                        )
                    },
                ) {
                    if (vault.session(recordingId)?.duration_ms != sessionBefore.duration_ms) "session overwritten"
                    else vault.meetingLabel(recordingId)?.let { "meeting label restored" }
                },
                WriteCase(
                    "finishSession",
                    "擋",
                    { vault.finishSession(recordingId, endedAt = 999, durationMs = 999, segmentCount = 9, interruptedAt = 999) },
                ) {
                    if (vault.session(recordingId)?.duration_ms != sessionBefore.duration_ms) "session overwritten" else null
                },
                WriteCase(
                    "saveSegment",
                    "擋",
                    {
                        vault.saveSegment(
                            segmentBefore.copy(local_digest = "sha256:late", state = ProcessingCoordinator.PHASE_LOCAL),
                        )
                    },
                ) {
                    if (vault.segment(recordingId, 0)?.local_digest != segmentBefore.local_digest) "segment overwritten" else null
                },
                WriteCase(
                    "updateSegment",
                    "擋",
                    { vault.updateSegment(recordingId, 0, ProcessingCoordinator.PHASE_LOCAL, 9, "late", null, true) },
                ) {
                    if (vault.segment(recordingId, 0)?.state != segmentBefore.state ||
                        vault.segment(recordingId, 0)?.audio_removed != segmentBefore.audio_removed
                    ) {
                        "segment overwritten"
                    } else {
                        null
                    }
                },
                WriteCase(
                    "markSegmentAudioRemoved",
                    "只減少、放行",
                    { vault.markSegmentAudioRemoved(recordingId, 0) },
                ) {
                    val segment = vault.segment(recordingId, 0)
                    when {
                        segment == null -> "segment missing"
                        segment.audio_removed != 1L -> "audio_removed 仍是 ${segment.audio_removed}"
                        segment.copy(audio_removed = 0L) != segmentBefore ->
                            "除了 audio_removed 之外還改了其他欄位：$segment"
                        else -> null
                    }
                },
                WriteCase(
                    "storeCallHandoff",
                    "擋",
                    {
                        vault.storeCallHandoff(
                            session = sessionBefore.copy(duration_ms = 888_888L),
                            segments = listOf(segmentBefore.copy(local_digest = "sha256:late-store")),
                            receipt = receiptBefore.copy(status = "REJECTED", reason = "late"),
                        )
                    },
                ) {
                    if (vault.session(recordingId)?.duration_ms != sessionBefore.duration_ms ||
                        vault.segment(recordingId, 0)?.local_digest != segmentBefore.local_digest ||
                        vault.handoffReceipt(handoffId)?.status != receiptBefore.status
                    ) {
                        "session/segment/receipt overwritten"
                    } else {
                        null
                    }
                },
                WriteCase(
                    "saveHandoffReceipt",
                    "擋",
                    { vault.saveHandoffReceipt(receiptBefore.copy(status = "REJECTED", reason = "late")) },
                ) {
                    if (vault.handoffReceipt(handoffId)?.status != receiptBefore.status) "receipt overwritten" else null
                },

                // 處理狀態、提醒與 local_setting
                WriteCase(
                    "putProcessing",
                    "擋",
                    { vault.putProcessing(recordingId, ProcessingCoordinator.PHASE_UPLOADING, "late") },
                ) { vault.processing(recordingId)?.let { "processing restored" } },
                WriteCase("putDueReminder", "擋", { vault.putDueReminder(todoId, "2026-12-24", DueReminderState.PENDING) }) {
                    vault.dueReminders().filter { it.todoId == todoId }.takeIf { it.isNotEmpty() }?.let { "reminder restored" }
                },
                WriteCase("setDueReminderState", "擋", { vault.setDueReminderState(todoId, "2026-12-23", DueReminderState.SKIPPED) }) {
                    vault.dueReminders().filter { it.todoId == todoId }.takeIf { it.isNotEmpty() }?.let { "reminder restored" }
                },
                WriteCase("putSetting", "擋", { vault.putSetting("note:$draftId", "late") }) {
                    vault.setting("note:$draftId")?.let { "setting restored" }
                },
                WriteCase("setSetting", "擋", { vault.setSetting("deal_snooze:$draftId", "9999999999999") }) {
                    vault.setting("deal_snooze:$draftId")?.let { "setting restored" }
                },
                WriteCase("markDraftNeedsRefresh", "擋", { vault.markDraftNeedsRefresh(draftId) }) {
                    vault.setting("draft_needs_refresh:$draftId")?.let { "refresh marker restored" }
                },
                WriteCase(
                    "markDraftNeedsRefresh（LegacyWrite）",
                    "擋",
                    {
                        vault.markDraftNeedsRefresh(
                            LegacyWrite(
                                clientMutationId = "cm_guard",
                                entityId = draftId,
                                route = MutationRoute.DRAFT_ASSIGN,
                                field = "",
                                bodyJson = "{}",
                                preImageJson = "{}",
                                status = LegacyWriteStatus.PENDING,
                                lastError = null,
                                createdAt = started,
                            ),
                        )
                    },
                ) { vault.setting("draft_needs_refresh:$draftId")?.let { "refresh marker restored" } },
            )

            cases.forEach { case ->
                case.call()
                val problem = case.problem()
                assertNull(problem, "${case.method}（${case.markerRule}）不符合記號規則：$problem")
            }
        } finally {
            driver.close()
        }
    }

    private fun count(driver: JdbcSqliteDriver, table: String): Long =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM $table",
            mapper = { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L) },
            parameters = 0,
        ).value
}
