package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.google.protobuf.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealUpdateItem
import com.toptomcruise.missy.v2.DealStageChange
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.deal.toProto
import com.toptomcruise.missy.v2.DealUpdateApplySkipReason
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.RememberedTerm
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.DueReminderRecord
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.judgement.CallIdentity
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.PendingCard
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.judgement.CallJudgementRecord
import com.toptomcruise.missy.v2.data.judgement.SHORT_CALL_MAX_MS
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.CloudContact
import com.toptomcruise.missy.v2.data.contact.ContactBrandMatch
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.CallMatchRules
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.contact.CallMatchedBy
import com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord
import com.toptomcruise.missy.v2.data.contact.allowsBlankName
import com.toptomcruise.missy.v2.data.contact.requiresContactMethod
import com.toptomcruise.missy.v2.data.contact.ContactProblem
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import java.security.MessageDigest
import java.time.ZoneId
import com.toptomcruise.missy.v2.data.db.Brand_cache as BrandCacheRow
import com.toptomcruise.missy.v2.data.db.Brand_fact as BrandFactRow
import com.toptomcruise.missy.v2.data.db.Deal as DealRow
import com.toptomcruise.missy.v2.data.db.Deal_snapshot as DealSnapshotRow
import com.toptomcruise.missy.v2.data.db.Draft as DraftRow
import com.toptomcruise.missy.v2.data.db.Letter as LetterRow
import com.toptomcruise.missy.v2.data.db.Legacy_write as MutationRow
import com.toptomcruise.missy.v2.data.db.Pending_question as PendingRow
import com.toptomcruise.missy.v2.data.db.Transcript_line as TranscriptLineRow
import com.toptomcruise.missy.v2.data.db.Todo_card as TodoRow
import com.toptomcruise.missy.v2.data.db.Receipt as ReceiptRow
import com.toptomcruise.missy.v2.data.db.Call_label
import com.toptomcruise.missy.v2.data.db.Call_judgement as CallJudgementRow
import com.toptomcruise.missy.v2.data.db.Meeting_label
import com.toptomcruise.missy.v2.data.db.Contact as ContactRow
import com.toptomcruise.missy.v2.data.db.Recording_segment as SegmentRow
import com.toptomcruise.missy.v2.data.db.Recording_session as SessionRow
import com.toptomcruise.missy.v2.data.db.Processing_state as ProcessingRow
import com.toptomcruise.missy.v2.createdAtOrNull
import com.toptomcruise.missy.v2.readAtOrNull
import com.toptomcruise.missy.v2.rememberedTerm
import com.toptomcruise.missy.v2.snoozedUntilOrNull

/** 票 #415：一份還要叫雲端刪掉的私人草稿；[deletionId] 重送都一樣。 */
data class PrivateCloudDeletion(
    val draftId: String,
    val recordingId: String,
    val deletedAt: Long,
    val deletionId: String,
    /** 以前送出過、沒收到回覆。 */
    val sentBefore: Boolean,
)

private const val CLOUD_DELETION_NOT_SENT = 0L
private const val CLOUD_DELETION_UNKNOWN = 1L
private const val CLOUD_DELETION_CONFIRMED = 2L
private const val REVOKE_DELETION_PREFIX = "private_deletion_revoke:"

/** 雲端給「更新狀況」新增待辦的識別格式（`todo_<建議>_update_<序號>`）。 */
private val STATUS_UPDATE_TODO_ID = Regex("^todo_.+_update_\\d+$")

/** 一次寫入某段的逐字稿行；ordinal 由 Vault 在 transaction 內分配，呼叫端不需自己算。 */
data class TranscriptLineInput(
    val speakerLabel: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * 本機金庫唯一的寫入點：Repository 不直接碰 SQL，畫面也不碰資料庫。
 * 原型訊息以 proto JSON 存進 payload_json，避免為每個契約欄位手寫一份 Kotlin 資料類別；
 * 需要查詢的欄位（到期、狀態、版本）才拉成獨立欄位。
 */
class Vault(
    private val db: MissyDatabase,
    private val clock: Clock = Clock.System,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    /** 待辦寫入後通知提醒排程器重算；提醒只依 Vault 當下資料決定，不在這裡推。 */
    var todosChangedListener: (() -> Unit)? = null

    val queries get() = db.vaultQueries
    private val q get() = db.vaultQueries

    /** 票 #339：略過清單、以後都略過與通話本機識別。 */
    val callSkips = CallSkipStore(db.vaultQueries)

    // ---------------------------------------------------------------- 錄音場次與分段

    fun saveSession(session: SessionRow, meetingLabel: Meeting_label? = null) {
        if (blockedRecording(session.recording_id)) return
        if (meetingLabel == null) {
            insertSessionRow(session)
            return
        }
        q.transaction {
            insertSessionRow(session)
            if (!blockedRecording(meetingLabel.recording_id)) {
                q.insertMeetingLabelIfAbsent(
                    recording_id = meetingLabel.recording_id,
                    title = meetingLabel.title,
                    start_ms = meetingLabel.start_ms,
                    end_ms = meetingLabel.end_ms,
                )
            }
        }
    }

    private fun insertSessionRow(session: SessionRow) {
        q.insertRecordingSession(
            recording_id = session.recording_id,
            workspace_id = session.workspace_id,
            device_id = session.device_id,
            meeting_id = session.meeting_id,
            brand_id = session.brand_id,
            started_at = session.started_at,
            ended_at = session.ended_at,
            duration_ms = session.duration_ms,
            segment_count = session.segment_count,
            consent_version = session.consent_version,
            audio_expires_at = session.audio_expires_at,
            transcript_expires_at = session.transcript_expires_at,
            interrupted_at = session.interrupted_at,
        )
    }

    fun finishSession(recordingId: String, endedAt: Long?, durationMs: Long, segmentCount: Int, interruptedAt: Long?) {
        if (blockedRecording(recordingId)) return
        q.finishRecordingSession(
            ended_at = endedAt,
            duration_ms = durationMs,
            segment_count = segmentCount.toLong(),
            interrupted_at = interruptedAt,
            recording_id = recordingId,
        )
    }

    fun session(recordingId: String): SessionRow? = q.selectRecordingSession(recordingId).executeAsOneOrNull()

    fun latestSession(): SessionRow? = q.selectLatestRecordingSession().executeAsOneOrNull()

    /** 首頁多場：所有場次，新的在前。 */
    fun allSessions(): List<SessionRow> = q.selectAllRecordingSessions().executeAsList()

    fun interruptedSession(): SessionRow? = q.selectInterruptedRecordingSession().executeAsOneOrNull()

    fun expiredAudioSessions(nowMs: Long): List<SessionRow> = q.selectExpiredAudioSessions(nowMs).executeAsList()

    fun expiredTranscriptSessions(nowMs: Long): List<SessionRow> = q.selectExpiredTranscriptSessions(nowMs).executeAsList()

    fun saveSegment(segment: SegmentRow) {
        if (blockedRecording(segment.recording_id)) return
        q.insertRecordingSegment(
            recording_id = segment.recording_id,
            idx = segment.idx,
            start_ms = segment.start_ms,
            end_ms = segment.end_ms,
            file_path = segment.file_path,
            local_digest = segment.local_digest,
            state = segment.state,
            attempts = segment.attempts,
            failure = segment.failure,
            transcribed_at = segment.transcribed_at,
            audio_removed = segment.audio_removed,
        )
    }

    fun segments(recordingId: String): List<SegmentRow> = q.selectRecordingSegments(recordingId).executeAsList()

    /** 到期清理只把既有段落的音檔標記設為已移除，不動其他欄位；只會減少資料，已刪除記號不擋。 */
    fun markSegmentAudioRemoved(recordingId: String, index: Int) {
        q.markSegmentAudioRemoved(recordingId, index.toLong())
    }

    fun segment(recordingId: String, index: Int): SegmentRow? =
        q.selectRecordingSegment(recordingId, index.toLong()).executeAsOneOrNull()

    fun updateSegment(
        recordingId: String,
        index: Int,
        state: String,
        attempts: Int,
        failure: String?,
        transcribedAt: Long?,
        audioRemoved: Boolean,
    ) {
        if (blockedRecording(recordingId)) return
        q.updateSegmentState(
            state = state,
            attempts = attempts.toLong(),
            failure = failure,
            transcribed_at = transcribedAt,
            audio_removed = if (audioRemoved) 1 else 0,
            recording_id = recordingId,
            idx = index.toLong(),
        )
    }

    // ---------------------------------------------------------------- 助手交接（票 #181）

    fun handoffReceipt(handoffId: String): Handoff_receipt? =
        q.selectHandoffReceipt(handoffId).executeAsOneOrNull()

    /** 最近一次成功收下的交接時間（毫秒）；沒有任何 STORED 收據回 null。 */
    fun latestStoredHandoffAtMs(): Long? =
        q.selectLatestStoredHandoffAt().executeAsOneOrNull()

    /**
     * 一場交接只寫一次：場次、各段與收據在同一個交易裡，中途失敗不會留下半份錄音。
     * 收據是「這一份來過了」的唯一真相，重送靠它認回同一場。
     */
    fun storeCallHandoff(
        session: SessionRow,
        segments: List<SegmentRow>,
        receipt: Handoff_receipt,
        /** 電話來電／去電，或公司電話與 Meet 帶了名稱時才有本機通話標籤；與場次、收據同一個交易寫入。 */
        callLabel: Call_label? = null,
        /** 票 #232：號碼／LINE 名稱配對結果與場次同一個交易寫入，重送不會重配。 */
        callMatch: LocalCallMatchRecord? = null,
        /** 票 #339：略過清單與「以後都略過」比對用；同一個交易寫入後立刻套本機規則。 */
        identity: CallIdentity? = null,
    ) {
        if (blockedRecording(session.recording_id)) return
        q.transaction {
            identity?.let(callSkips::saveIdentityIfAbsent)
            if (callMatch != null) {
                insertLocalCallMatchIfAbsent(callMatch)
            }
            if (callLabel != null) {
                q.insertCallLabelIfAbsent(
                    recording_id = callLabel.recording_id,
                    direction = callLabel.direction,
                    counterpart_name = callLabel.counterpart_name,
                )
            }
            q.insertRecordingSession(
                recording_id = session.recording_id,
                workspace_id = session.workspace_id,
                device_id = session.device_id,
                meeting_id = session.meeting_id,
                brand_id = session.brand_id,
                started_at = session.started_at,
                ended_at = session.ended_at,
                duration_ms = session.duration_ms,
                segment_count = session.segment_count,
                consent_version = session.consent_version,
                audio_expires_at = session.audio_expires_at,
                transcript_expires_at = session.transcript_expires_at,
                interrupted_at = session.interrupted_at,
            )
            segments.forEach { segment ->
                q.insertRecordingSegment(
                    recording_id = segment.recording_id,
                    idx = segment.idx,
                    start_ms = segment.start_ms,
                    end_ms = segment.end_ms,
                    file_path = segment.file_path,
                    local_digest = segment.local_digest,
                    state = segment.state,
                    attempts = segment.attempts,
                    failure = segment.failure,
                    transcribed_at = segment.transcribed_at,
                    audio_removed = segment.audio_removed,
                )
            }
            q.insertHandoffReceipt(
                handoff_id = receipt.handoff_id,
                received_at = receipt.received_at,
                status = receipt.status,
                recording_id = receipt.recording_id,
                reason = receipt.reason,
            )
            // 票 #385：短通話排在聯絡人之前，而且只在收件這裡判——更新前收進來的不回頭略過。
            // 長度是實際音檔各段加總；0 代表讀不到，不算短。
            if (session.duration_ms in 1..SHORT_CALL_MAX_MS) {
                recordCallJudgementIfAbsent(session.recording_id, CallJudgementOutcome.TOO_SHORT, clock.nowMs(), skip = true)
            } else {
                decideCallLocally(session.recording_id, clock.nowMs())
            }
        }
    }

    fun saveHandoffReceipt(receipt: Handoff_receipt) {
        if (receipt.recording_id != null && blockedRecording(receipt.recording_id)) return
        q.insertHandoffReceipt(
            handoff_id = receipt.handoff_id,
            received_at = receipt.received_at,
            status = receipt.status,
            recording_id = receipt.recording_id,
            reason = receipt.reason,
        )
    }

    // ---------------------------------------------------------------- 本機通話標籤（票 #182）

    fun callLabel(recordingId: String): Call_label? = q.selectCallLabel(recordingId).executeAsOneOrNull()

    fun allCallLabels(): List<Call_label> = q.selectAllCallLabels().executeAsList()

    // ---------------------------------------------------------------- 通話判斷（票 #233）

    // ---------------------------------------------------------------- 通話品牌配對（票 #232）

    fun localCallMatch(recordingId: String): LocalCallMatchRecord? = q.selectLocalCallMatch(recordingId).executeAsOneOrNull()?.toLocalCallMatch()
    fun allLocalCallMatches(): List<LocalCallMatchRecord> = q.selectAllLocalCallMatches().executeAsList().map { it.toLocalCallMatch() }

    /** 同一通只寫第一次：重送、重開都不覆寫配對結果。 */
    fun insertLocalCallMatchIfAbsent(record: LocalCallMatchRecord) {
        if (blockedRecording(record.recordingId)) return
        q.insertLocalCallMatchIfAbsent(
            recording_id = record.recordingId, source = record.source.name, matched_contact_id = record.matchedContactId,
            matched_by = record.matchedBy?.name, phone_norm = record.phoneNorm, line_name_norm = record.lineNameNorm,
            candidate_brand_ids = record.candidateBrandIds.joinToString(","), chosen_brand_id = record.chosenBrandId,
            remember_prompted = if (record.rememberPrompted) 1L else 0L,
            remembered_contact_id = record.rememberedContactId, brand_override_from = record.brandOverrideFrom)
    }

    fun updateLocalCallMatch(record: LocalCallMatchRecord) {
        if (blockedRecording(record.recordingId)) return
        q.updateLocalCallMatch(
            matched_contact_id = record.matchedContactId, matched_by = record.matchedBy?.name, phone_norm = record.phoneNorm,
            line_name_norm = record.lineNameNorm, candidate_brand_ids = record.candidateBrandIds.joinToString(","),
            chosen_brand_id = record.chosenBrandId, remember_prompted = if (record.rememberPrompted) 1L else 0L,
            remembered_contact_id = record.rememberedContactId, brand_override_from = record.brandOverrideFrom,
            recording_id = record.recordingId)
    }

    /** 原音 7 天到期：待記住的號碼與 LINE 名稱一起清掉。 */
    fun clearExpiredLocalCallMatchPending(nowMs: Long) { q.clearExpiredLocalCallMatchPending(nowMs) }

    private fun Local_call_match.toLocalCallMatch(): LocalCallMatchRecord = LocalCallMatchRecord(
        recordingId = recording_id,
        source = CallSource.entries.firstOrNull { it.name == source } ?: CallSource.PHONE_CALL,
        matchedContactId = matched_contact_id,
        matchedBy = matched_by?.let { raw -> CallMatchedBy.entries.firstOrNull { it.name == raw } },
        phoneNorm = phone_norm, lineNameNorm = line_name_norm,
        candidateBrandIds = candidate_brand_ids.split(',').filter { it.isNotBlank() },
        chosenBrandId = chosen_brand_id?.takeIf { it.isNotBlank() },
        rememberPrompted = remember_prompted == 1L, rememberedContactId = remembered_contact_id,
        brandOverrideFrom = brand_override_from,
    )

    /** 可選品牌清單唯一來源：案子、已命名或已確認的草稿品牌、雲端目錄；排除未確認的「未命名品牌」。 */
    fun selectableBrandNames(): LinkedHashMap<String, String> {
        val ids = LinkedHashSet<String>()
        val names = LinkedHashMap<String, String>()
        val pending = pendingDealIds()
        allDeals().forEach { deal ->
            if (deal.dealId.isBlank() || deal.dealId.startsWith("local_") || deal.dealId in pending) return@forEach
            if (deal.brandId.isNotBlank() && deal.brandDisplayName.isNotBlank()) {
                ids += deal.brandId; names.putIfAbsent(deal.brandId, deal.brandDisplayName)
            }
        }
        allDrafts().forEach { row ->
            val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: return@forEach
            val id = draft.brandId
            if (id.isBlank()) return@forEach
            val named = draft.brandDisplayName.isNotBlank() && draft.brandDisplayName != "未命名品牌"
            val confirmed = draft.brandAssignmentStatus == com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            if (!named && !confirmed) return@forEach
            ids += id; if (draft.brandDisplayName.isNotBlank()) names.putIfAbsent(id, draft.brandDisplayName)
        }
        brandCache().forEach { brand ->
            if (brand.brandId.isBlank() || brand.displayName.isBlank()) return@forEach
            ids += brand.brandId; names[brand.brandId] = brand.displayName
        }
        return LinkedHashMap<String, String>().apply { ids.forEach { id -> names[id]?.let { put(id, it) } } }
    }

    /** 目前還存在的品牌（案子、草稿、雲端目錄）；配對候選只列這些。 */
    fun liveBrandIds(): Set<String> = selectableBrandNames().keys

    fun brandNameOf(brandId: String): String? {
        if (brandId.isBlank()) return null
        brandCache().firstOrNull { it.brandId == brandId && it.displayName.isNotBlank() }?.let { return it.displayName }
        allDeals().firstOrNull { it.brandId == brandId && it.brandDisplayName.isNotBlank() }?.let { return it.brandDisplayName }
        allDrafts().forEach { row ->
            val draft = runCatching { parseDraft(row.payload_json) }.getOrNull()
            if (draft != null && draft.brandId == brandId && draft.brandDisplayName.isNotBlank() && draft.brandDisplayName != "未命名品牌") {
                return draft.brandDisplayName
            }
        }
        return null
    }

    fun isHandoffRecording(recordingId: String): Boolean =
        q.selectStoredHandoffByRecordingId(recordingId).executeAsOneOrNull() != null

    fun callJudgementRow(recordingId: String): CallJudgementRow? =
        q.selectCallJudgement(recordingId).executeAsOneOrNull()

    fun callJudgement(recordingId: String): CallJudgementRecord? = callJudgementRow(recordingId)?.toJudgementRecord()

    fun allCallJudgements(): List<CallJudgementRecord> =
        q.selectAllCallJudgements().executeAsList().map { it.toJudgementRecord() }

    /**
     * 同一通只留第一筆結果；重送／重開看到既有結果就原樣回傳，不覆寫。
     * [skip]（票 #339）只在這一次真的寫下結果時生效，結果與略過同一個交易，不會只寫一半。
     */
    fun recordCallJudgementIfAbsent(
        recordingId: String,
        outcome: CallJudgementOutcome,
        atMs: Long,
        skip: Boolean = false,
    ): CallJudgementRecord {
        if (blockedRecording(recordingId)) {
            return callJudgement(recordingId) ?: CallJudgementRecord(recordingId, outcome, atMs, null)
        }
        return q.transactionWithResult {
            callJudgement(recordingId) ?: run {
                q.insertCallJudgementIfAbsent(recordingId, outcome.name, atMs)
                if (skip) callSkips.skip(recordingId, atMs)
                callJudgement(recordingId) ?: CallJudgementRecord(recordingId, outcome, atMs, null)
            }
        }
    }

    // ---------------------------------------------------------------- 票 #339 略過與救回

    /**
     * 不用問模型就能決定的兩種：已存聯絡人（直接整理）、以後都略過（不上傳直接略過），聯絡人優先。
     * 回 null＝本機決定不了（或早就有結果）。
     */
    fun decideCallLocally(recordingId: String, atMs: Long): CallJudgementRecord? {
        if (callJudgement(recordingId) != null) return null
        val identity = callSkips.identity(recordingId) ?: return null
        val outcome = when {
            isSavedContact(identity) -> CallJudgementOutcome.CONTACT
            callSkips.rules().any { it.matches(identity) } -> CallJudgementOutcome.SKIP_RULE
            else -> return null
        }
        return recordCallJudgementIfAbsent(recordingId, outcome, atMs, skip = outcome == CallJudgementOutcome.SKIP_RULE)
    }

    fun isSavedContact(identity: CallIdentity): Boolean {
        val contacts = allContacts()
        if (ContactMatcher.anyMatchesSavedPhone(contacts, identity.phoneNorm)) return true
        return identity.source == CallSourceKind.LINE && identity.name != null &&
            contacts.any { ContactMatcher.normalizeLine(it.lineName) == identity.name }
    }

    /** 原音還在（未滿 7 天、也還沒被清掉）才救得回來。 */
    fun isCallAudioAvailable(recordingId: String, nowMs: Long): Boolean {
        val session = session(recordingId) ?: return false
        if (Retention.isExpired(session.audio_expires_at, nowMs)) return false
        val segments = segments(recordingId)
        return segments.isNotEmpty() && segments.none { it.audio_removed == 1L }
    }

    /**
     * 「這是業務通話」：只記下意圖，卡片要等雲端回覆才離開清單。手動標私人的那一通同時拿掉刪除記號、
     * 段落改回待傳，之後不再判斷。按第二次什麼都不改；原音到期回 false。
     */
    fun requestCallRescue(recordingId: String, atMs: Long): Boolean {
        if (callSkips.skipped(recordingId) == null || !isCallAudioAvailable(recordingId, atMs)) return false
        if (callSkips.isRescuing(recordingId)) return true
        // 還在 4 秒復原窗裡就按了救回：先把那次刪除做完，之後不能再把舊草稿復原回來。
        val pending = synchronized(privateDeletionsLock) {
            privateDeletions.entries.filter { it.value.snapshot.draft.recording_id == recordingId }
                .map { it.key }
                .mapNotNull { privateDeletions.remove(it) }
        }
        pending.forEach { finalizePrivateDeletion(it.snapshot) }
        synchronized(cloudDeletionLock) { q.transaction {
            rememberRevokedDeletion(recordingId)
            q.deleteDeletedDraftsByRecordingId(recordingId)
            q.insertCallJudgementIfAbsent(recordingId, CallJudgementOutcome.RESCUED.name, atMs)
            q.setCallJudgementResult(CallJudgementOutcome.RESCUED.name, atMs, recordingId)
            segments(recordingId).forEach {
                updateSegment(recordingId, it.idx.toInt(), ProcessingCoordinator.PHASE_LOCAL, 0, null, null, false)
            }
            q.deleteProcessingState(recordingId)
            callSkips.identity(recordingId)?.let { identity ->
                identity.direction?.let { q.insertCallLabelIfAbsent(recordingId, it, identity.name) }
            }
            callSkips.requestRescue(recordingId, atMs)
        } }
        return true
    }

    /** 舊版收下的通話沒有本機識別：從還在的本機標籤與配對拼回來，略過清單才有名稱。 */
    fun callIdentityFromLocalRows(recordingId: String): CallIdentity {
        callSkips.identity(recordingId)?.let { return it }
        val match = localCallMatch(recordingId)
        val label = callLabel(recordingId)
        val source = when {
            match?.source == CallSource.LINE_CALL -> CallSourceKind.LINE
            match != null || label != null -> CallSourceKind.PHONE
            else -> CallSourceKind.UNKNOWN
        }
        return CallIdentity(
            recordingId = recordingId,
            source = source,
            phoneNorm = match?.phoneNorm,
            name = label?.counterpart_name ?: match?.lineNameNorm,
            direction = label?.direction,
        )
    }

    fun setCallJudgementManualPrivate(recordingId: String, atMs: Long?) {
        if (blockedRecording(recordingId)) return
        val exists = q.selectCallJudgement(recordingId).executeAsOneOrNull() != null
        when {
            exists -> q.setCallJudgementManualPrivate(manual_private_at = atMs, recording_id = recordingId)
            atMs != null -> q.insertCallJudgementManualPrivateOnly(recording_id = recordingId, manual_private_at = atMs)
        }
    }

    private fun CallJudgementRow.toJudgementRecord(): CallJudgementRecord {
        val outcome = result?.let { raw -> CallJudgementOutcome.entries.firstOrNull { it.name == raw } }
        return CallJudgementRecord(recording_id, outcome, judged_at, manual_private_at)
    }

    // ---------------------------------------------------------------- 票 #233 私人刪除、記號與復原

    private data class PrivateDeletion(
        val snapshot: PrivateDraftSnapshot,
        val expiresAtMs: Long,
        /** 票 #339：這一次才新增的以後都略過規則，4 秒復原時一起拿掉。 */
        val addedRuleId: String? = null,
    )
    private val privateDeletions = LinkedHashMap<String, PrivateDeletion>()
    private val privateDeletionsLock = Any()

    /** 測試可觀察：時鐘過了 4 秒（或任何 Vault 操作）會先清掉到期快照。 */
    internal fun pendingPrivateDeletionCountForTest(): Int {
        expirePrivateDeletions(clock.nowMs())
        return synchronized(privateDeletionsLock) { privateDeletions.size }
    }

    fun isDraftDeleted(draftId: String): Boolean {
        expirePrivateDeletions(clock.nowMs())
        return hasDeletedDraft(draftId)
    }

    fun isRecordingDraftDeleted(recordingId: String): Boolean {
        expirePrivateDeletions(clock.nowMs())
        return hasDeletedRecording(recordingId)
    }

    private fun hasDeletedDraft(draftId: String): Boolean =
        draftId.isNotBlank() && q.selectDeletedDraft(draftId).executeAsOneOrNull() != null

    private fun hasDeletedRecording(recordingId: String): Boolean =
        recordingId.isNotBlank() && q.selectDeletedDraftByRecordingId(recordingId).executeAsOneOrNull() != null

    private fun deletedIdentifiers(): List<String> =
        q.selectAllDeletedDrafts().executeAsList()
            .flatMap { it.identifiers.split('\n') }
            .filter { it.isNotBlank() }

    private fun blockedDraft(draftId: String): Boolean = hasDeletedDraft(draftId)

    private fun blockedRecording(recordingId: String): Boolean = hasDeletedRecording(recordingId)

    private fun blockedIdentifier(identifier: String): Boolean =
        identifier.isNotBlank() && identifier in deletedIdentifiers()

    private fun blockedSetting(key: String, value: String): Boolean {
        val identifiers = deletedIdentifiers()
        return identifiers.any { key.contains(it) || value.contains(it) }
    }

    /** 這個待辦是不是屬於已標成私人刪除的草稿／場次（含待辦列已被刪掉、靠記號識別的情況）。 */
    private fun blockedTodo(todoId: String): Boolean {
        if (blockedIdentifier(todoId)) return true
        val todo = q.selectTodoCard(todoId).executeAsOneOrNull() ?: return false
        if (blockedDraft(todo.draft_id)) return true
        val draft = q.selectDraft(todo.draft_id).executeAsOneOrNull() ?: return false
        return blockedRecording(draft.recording_id)
    }

    private fun identifiersForDraft(draftId: String, recordingId: String): Set<String> {
        val ids = linkedSetOf<String>()
        fun add(value: String?) {
            if (!value.isNullOrBlank()) ids += value
        }
        add(draftId)
        add(recordingId)
        q.selectDeletedDraft(draftId).executeAsOneOrNull()?.identifiers?.split('\n')?.forEach(::add)
        q.selectDraft(draftId).executeAsOneOrNull()?.let { row ->
            runCatching { parseDraft(row.payload_json) }.getOrNull()?.let { draft ->
                draft.lettersList.forEach { add(it.letterId) }
                draft.todosList.forEach { if (!addedByStatusUpdate(it.todoId)) add(it.todoId) }
                draft.pendingList.forEach { add(it.pendingId) }
                draft.brandFactsList.forEach {
                    add(it.brandFactId)
                    add(it.pendingId)
                }
            }
        }
        q.selectLettersForDraft(draftId).executeAsList().forEach { add(it.letter_id) }
        q.selectSuggestionsForDraft(draftId).executeAsList().forEach {
            add(it.suggestion_id)
            add(it.letter_id)
        }
        q.selectTodoCardsForDraft(draftId).executeAsList()
            .forEach { if (!addedByStatusUpdate(it.todo_id)) add(it.todo_id) }
        q.selectPendingQuestionsForDraft(draftId).executeAsList().forEach { add(it.pending_id) }
        q.selectBrandFactsForDraft(draftId).executeAsList().forEach {
            add(it.brand_fact_id)
            add(it.pending_id)
        }
        return ids
    }

    private fun matchingSettings(identifiers: Set<String>): List<Local_setting> =
        q.selectAllSettings().executeAsList().filter { setting ->
            identifiers.any { id -> id.isNotBlank() && (setting.key.contains(id) || setting.value_.contains(id)) }
        }

    private fun deleteSettingsMatching(identifiers: Set<String>) {
        matchingSettings(identifiers).forEach { q.deleteSetting(it.key) }
    }

    private fun deleteTranscriptData(recordingId: String) {
        q.deleteTranscriptLines(recordingId)
        q.deleteTranscriptMeta(recordingId)
        q.deleteSpeakerNames(recordingId)
        q.deleteCallLabel(recordingId)
        q.deleteMeetingLabel(recordingId)
        q.deleteLocalCallMatch(recordingId)
    }

    private fun deleteDraftRows(draftId: String, recordingId: String, identifiers: Set<String>) {
        q.deleteSuggestionsForDraft(draftId)
        q.deleteLettersForDraft(draftId)
        q.selectDueReminders().executeAsList()
            .filter { it.todo_id in identifiers }
            .forEach { q.deleteDueReminderForTodo(it.todo_id) }
        keepStatusUpdateTodos(draftId)
        q.deleteTodoCardsForDraft(draftId)
        val brandFacts = q.selectBrandFactsForDraft(draftId).executeAsList()
        q.deletePendingQuestionsForDraft(draftId)
        brandFacts.forEach { q.deleteBrandFact(it.brand_fact_id) }
        q.deleteDraftRow(draftId)
        deleteTranscriptData(recordingId)
        q.deleteProcessingState(recordingId)
        deleteSettingsMatching(identifiers)
    }

    private fun snapshotDraft(draftId: String): PrivateDraftSnapshot? {
        val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return null
        val recordingId = row.recording_id
        val identifiers = identifiersForDraft(draftId, recordingId)
        val todos = q.selectTodoCardsForDraft(draftId).executeAsList()
        val pendings = q.selectPendingQuestionsForDraft(draftId).executeAsList()
        val brandFacts = q.selectBrandFactsForDraft(draftId).executeAsList()
        return PrivateDraftSnapshot(
            draft = row,
            letters = q.selectLettersForDraft(draftId).executeAsList(),
            suggestions = q.selectSuggestionsForDraft(draftId).executeAsList(),
            todos = todos,
            pendings = pendings,
            brandFacts = brandFacts,
            transcriptLines = q.selectTranscriptLines(recordingId).executeAsList(),
            transcriptMeta = q.selectTranscriptMeta(recordingId).executeAsOneOrNull(),
            speakerNames = q.selectSpeakerNames(recordingId).executeAsList(),
            callLabel = q.selectCallLabel(recordingId).executeAsOneOrNull(),
            localCallMatch = q.selectLocalCallMatch(recordingId).executeAsOneOrNull(),
            meetingLabel = q.selectMeetingLabel(recordingId).executeAsOneOrNull(),
            dueReminders = q.selectDueReminders().executeAsList().filter { it.todo_id in identifiers },
            processing = q.selectProcessingState(recordingId).executeAsOneOrNull(),
            settings = matchingSettings(identifiers),
            identifiers = identifiers,
            previousManualPrivateAt = q.selectCallJudgement(recordingId).executeAsOneOrNull()?.manual_private_at,
        )
    }

    /**
     * 刪掉一場的草稿與逐字稿（以及講者、信稿／待辦／待查、以草稿或場次為鍵的 local_setting）：
     * 這是唯一一份完整刪除路徑；私人刪除與到期清理共用逐字稿那一段，之後有使用者刪除也走這裡。
     */
    fun deleteDraftAndTranscript(draftId: String, recordingId: String = "") {
        q.transaction {
            val actualRecording = recordingId.ifBlank {
                q.selectDraft(draftId).executeAsOneOrNull()?.recording_id
                    ?: q.selectDeletedDraft(draftId).executeAsOneOrNull()?.recording_id.orEmpty()
            }
            val identifiers = identifiersForDraft(draftId, actualRecording)
            deleteDraftRows(draftId, actualRecording, identifiers)
        }
        notifyTodosChanged()
    }

    private fun finalizePrivateDeletion(snapshot: PrivateDraftSnapshot) {
        // 4 秒後走唯一的完整刪除路徑再掃一次：記號留著，之後任何寫回都還會被擋。
        deleteDraftAndTranscript(snapshot.draft.draft_id, snapshot.draft.recording_id)
    }

    /** 真實 4 秒計時器到點：不等下一個操作，立即釋放快照並完成刪除。 */
    fun forceExpirePrivateDeletion(token: String): Boolean {
        val entry = synchronized(privateDeletionsLock) { privateDeletions.remove(token) } ?: return false
        finalizePrivateDeletion(entry.snapshot)
        return true
    }

    /**
     * 標成私人：先留完整快照、寫「已刪除」記號，再用同一條完整刪除路徑刪掉全部相關列。
     * [token] 與 [expiresAtMs] 由 Repository 配 4 秒復原窗；到期時 [expirePrivateDeletions] 會再掃一次並釋放快照。
     */
    fun beginPrivateDeletion(
        draftId: String,
        token: String,
        atMs: Long,
        expiresAtMs: Long,
        /** 票 #339：勾了「以後都略過這個人」。 */
        alwaysSkip: Boolean = false,
    ): Boolean {
        expirePrivateDeletions(atMs)
        var addedRuleId: String? = null
        val saved: PrivateDraftSnapshot = q.transactionWithResult<PrivateDraftSnapshot?> {
            val snap = snapshotDraft(draftId) ?: return@transactionWithResult null
            val recordingId = snap.draft.recording_id
            // 名稱與號碼先存下來：下面的刪除會帶走本機標籤與配對。
            val identity = callIdentityFromLocalRows(recordingId)
            callSkips.saveIdentityIfAbsent(identity)
            callSkips.remove(recordingId)
            callSkips.skip(recordingId, atMs)
            if (alwaysSkip && !isSavedContact(identity)) addedRuleId = callSkips.addRuleFor(identity, atMs)
            q.insertDeletedDraft(
                draft_id = draftId,
                recording_id = recordingId,
                deleted_at = atMs,
                identifiers = snap.identifiers.joinToString("\n"),
            )
            deleteDraftRows(draftId, recordingId, snap.identifiers)
            if (q.selectCallJudgement(recordingId).executeAsOneOrNull() != null) {
                q.setCallJudgementManualPrivate(manual_private_at = atMs, recording_id = recordingId)
            } else {
                q.insertCallJudgementManualPrivateOnly(recording_id = recordingId, manual_private_at = atMs)
            }
            snap
        } ?: return false
        synchronized(privateDeletionsLock) {
            privateDeletions[token] = PrivateDeletion(saved, expiresAtMs, addedRuleId)
        }
        if (saved.todos.isNotEmpty() || saved.dueReminders.isNotEmpty()) notifyTodosChanged()
        return true
    }

    /** 時鐘過了復原窗：快照立即釋放，並再跑一次完整刪除把期間任何殘留清乾淨。 */
    fun expirePrivateDeletions(nowMs: Long) {
        val expired = mutableListOf<PrivateDraftSnapshot>()
        synchronized(privateDeletionsLock) {
            val iterator = privateDeletions.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (nowMs > entry.value.expiresAtMs) {
                    expired += entry.value.snapshot
                    iterator.remove()
                }
            }
        }
        if (expired.isEmpty()) return
        expired.forEach(::finalizePrivateDeletion)
        if (expired.any { it.todos.isNotEmpty() || it.dueReminders.isNotEmpty() }) notifyTodosChanged()
    }

    /** 同一筆復原只做一次；超過 4 秒就改為完成刪除並回 false。 */
    fun restorePrivateDeletion(token: String, nowMs: Long): Boolean = synchronized(cloudDeletionLock) {
        restoreUnsentDeletion(token, nowMs)
    }

    private fun restoreUnsentDeletion(token: String, nowMs: Long): Boolean {
        val entry = synchronized(privateDeletionsLock) { privateDeletions.remove(token) } ?: return false
        if (nowMs > entry.expiresAtMs) {
            finalizePrivateDeletion(entry.snapshot)
            return false
        }
        val snapshot = entry.snapshot
        val d = snapshot.draft
        val restored = q.transactionWithResult {
            if (q.selectDraft(d.draft_id).executeAsOneOrNull() != null) return@transactionWithResult false
            callSkips.remove(d.recording_id)
            entry.addedRuleId?.let(callSkips::removeRule)
            q.deleteDeletedDraft(d.draft_id)
            q.insertDraft(
                draft_id = d.draft_id,
                workspace_id = d.workspace_id,
                recording_id = d.recording_id,
                revision = d.revision,
                state = d.state,
                read_at = d.read_at,
                summary_json = d.summary_json,
                framework_json = d.framework_json,
                evidence_json = d.evidence_json,
                transcript_meta_json = d.transcript_meta_json,
                items_json = d.items_json,
                brand_facts_json = d.brand_facts_json,
                payload_json = d.payload_json,
                fetched_at = d.fetched_at,
            )
            snapshot.letters.forEach {
                q.insertLetter(it.letter_id, it.draft_id, it.channel, it.revision, it.human_fields, it.payload_json)
            }
            snapshot.suggestions.forEach {
                q.insertSuggestion(it.suggestion_id, it.letter_id, it.draft_id, it.state, it.payload_json)
            }
            snapshot.todos.forEach {
                q.insertTodoCard(it.todo_id, it.draft_id, it.state, it.snoozed_until, it.revision, it.payload_json)
            }
            snapshot.pendings.forEach {
                q.insertPendingQuestion(
                    it.pending_id, it.draft_id, it.workspace_id, it.question_key, it.status,
                    it.revision, it.local_answer, it.payload_json,
                )
            }
            snapshot.brandFacts.forEach {
                q.insertBrandFact(it.brand_fact_id, it.workspace_id, it.brand_id, it.pending_id, it.text, it.created_at)
            }
            snapshot.dueReminders.forEach { q.insertDueReminder(it.todo_id, it.due_date, it.state, it.updated_at) }
            snapshot.transcriptLines.forEach {
                q.insertTranscriptLine(
                    it.recording_id, it.ordinal, it.segment_index, it.speaker_label,
                    it.start_ms, it.end_ms, it.text, it.human_edited,
                )
            }
            snapshot.transcriptMeta?.let {
                q.insertTranscriptMeta(it.recording_id, it.duration_ms, it.segment_count, it.missing_ranges, it.completed_at)
            }
            snapshot.speakerNames.forEach {
                q.insertSpeakerName(it.recording_id, it.speaker_label, it.display_name)
            }
            snapshot.callLabel?.let { q.insertCallLabelIfAbsent(it.recording_id, it.direction, it.counterpart_name) }
            snapshot.localCallMatch?.let {
                q.insertLocalCallMatchIfAbsent(it.recording_id, it.source, it.matched_contact_id, it.matched_by, it.phone_norm,
                    it.line_name_norm, it.candidate_brand_ids, it.chosen_brand_id, it.remember_prompted, it.remembered_contact_id,
                    it.brand_override_from)
            }
            snapshot.meetingLabel?.let { q.insertMeetingLabelIfAbsent(it.recording_id, it.title, it.start_ms, it.end_ms) }
            snapshot.processing?.let { q.putProcessingState(it.recording_id, it.phase, it.detail, it.updated_at) }
            snapshot.settings.forEach { q.putSetting(it.key, it.value_) }
            q.setCallJudgementManualPrivate(
                manual_private_at = snapshot.previousManualPrivateAt,
                recording_id = d.recording_id,
            )
            true
        }
        if (restored && (snapshot.todos.isNotEmpty() || snapshot.dueReminders.isNotEmpty())) notifyTodosChanged()
        return restored
    }

    // ---------------------------------------------------------------- 票 #415 雲端那份也刪掉

    /**
     * 「復原」與「送出雲端刪除」互斥：送出前先在這把鎖裡把記號改成結果不明，復原就不會和在途的刪除交錯。
     * 鎖的順序固定是這把鎖 → 資料庫交易。
     */
    private val cloudDeletionLock = Any()

    /** 還在 4 秒復原窗裡的那幾份，一個字都不能送到雲端。 */
    private fun undoableDraftIds(): Set<String> {
        expirePrivateDeletions(clock.nowMs())
        return synchronized(privateDeletionsLock) { privateDeletions.values.mapTo(HashSet()) { it.snapshot.draft.draft_id } }
    }

    fun hasUndoablePrivateDeletion(): Boolean = undoableDraftIds().isNotEmpty()

    /** 雲端還沒回覆刪好的那幾份；4 秒復原窗裡的不算。 */
    fun pendingCloudDeletions(): List<PrivateCloudDeletion> {
        val undoable = undoableDraftIds()
        return q.selectUnconfirmedDeletedDrafts().executeAsList()
            .filter { it.draft_id !in undoable }
            .map {
                PrivateCloudDeletion(
                    draftId = it.draft_id,
                    recordingId = it.recording_id,
                    deletedAt = it.deleted_at,
                    deletionId = privateDeletionId(it.recording_id, it.deleted_at),
                    sentBefore = it.cloud_state != CLOUD_DELETION_NOT_SENT,
                )
            }
    }

    /** 要送出了；記號已經被救回拿掉就回 false，不送。 */
    fun markCloudDeletionSending(deletion: PrivateCloudDeletion): Boolean = synchronized(cloudDeletionLock) {
        val marker = q.selectDeletedDraft(deletion.draftId).executeAsOneOrNull()
        if (marker?.deleted_at != deletion.deletedAt) return@synchronized false
        setCloudState(deletion, CLOUD_DELETION_UNKNOWN)
        true
    }

    fun markCloudDeletionConfirmed(deletion: PrivateCloudDeletion) = setCloudState(deletion, CLOUD_DELETION_CONFIRMED)

    /** 確定沒有送到（雲端還沒有這個功能）：救回時不必撤銷，雲端那份原草稿還在。 */
    fun markCloudDeletionNotSent(deletion: PrivateCloudDeletion) = setCloudState(deletion, CLOUD_DELETION_NOT_SENT)

    private fun setCloudState(deletion: PrivateCloudDeletion, state: Long) {
        q.setDeletedDraftCloudState(cloud_state = state, draft_id = deletion.draftId, deleted_at = deletion.deletedAt)
    }

    /** 救回後重新整理時要撤銷的那一次刪除；空字串＝沒有刪除送出過。 */
    fun privateDeletionRevocation(recordingId: String): String =
        setting(REVOKE_DELETION_PREFIX + recordingId).orEmpty()

    /** 刪除已送出（不論有沒有回覆）就記住它的編號；還沒送出的直接不送，雲端沿用原草稿。 */
    private fun rememberRevokedDeletion(recordingId: String) {
        val marker = q.selectDeletedDraftByRecordingId(recordingId).executeAsOneOrNull() ?: return
        if (marker.cloud_state == CLOUD_DELETION_NOT_SENT) return
        q.putSetting(REVOKE_DELETION_PREFIX + recordingId, privateDeletionId(marker.recording_id, marker.deleted_at))
    }

    /** 同一次標記永遠算出同一個編號，重送才會被雲端認成同一次。 */
    private fun privateDeletionId(recordingId: String, deletedAt: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$recordingId:$deletedAt".toByteArray())
        return "privdel_" + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** 「更新狀況」新增的待辦掛在最新那份草稿底下，但不是從那通電話整理出來的。 */
    private fun addedByStatusUpdate(todoId: String): Boolean = STATUS_UPDATE_TODO_ID.matches(todoId)

    /** 刪草稿前把那幾件待辦從草稿上拿下來，跟雲端刪除同一個結果。 */
    private fun keepStatusUpdateTodos(draftId: String) {
        q.selectTodoCardsForDraft(draftId).executeAsList()
            .filter { addedByStatusUpdate(it.todo_id) }
            .forEach { row ->
                val payload = runCatching { ProtoJson.write(parseTodo(row.payload_json).toBuilder().clearDraftId().build()) }
                    .getOrDefault(row.payload_json)
                q.insertTodoCard(row.todo_id, "", row.state, row.snoozed_until, row.revision, payload)
            }
    }

    /**
     * 手機快取的商機快照可能是刪除前抓的：雲端刪完、重抓之前（含離線）也不能讀出那一場的內容。
     * 只濾讀出來的那一份，4 秒復原後原樣看得到。
     */
    private fun withoutPrivateCalls(snapshot: DealSnapshot): DealSnapshot {
        val markers = q.selectAllDeletedDrafts().executeAsList()
        if (markers.isEmpty()) return snapshot
        val draftIds = markers.mapTo(HashSet()) { it.draft_id }
        val ids = markers.flatMapTo(HashSet()) { it.identifiers.split('\n') }.apply { remove("") }
        val facts = snapshot.factsList.filterNot {
            it.source.draftId in draftIds || it.brandFactId in ids || it.pendingId in ids
        }
        val todos = snapshot.todosList
            .filterNot { !addedByStatusUpdate(it.todoId) && (it.todoId in ids || it.draftId in draftIds) }
            .map { if (it.draftId in draftIds) it.toBuilder().clearDraftId().build() else it }
        val applied = snapshot.appliedUpdatesList.map { suggestion ->
            suggestion.toBuilder()
                .clearItems()
                .addAllItems(suggestion.itemsList.filterNot { targetOf(it) in ids })
                .build()
        }
        return snapshot.toBuilder()
            .clearFacts().addAllFacts(facts)
            .clearTodos().addAllTodos(todos)
            .clearDraftIds().addAllDraftIds(snapshot.draftIdsList.filterNot { it in draftIds })
            .clearAppliedUpdates().addAllAppliedUpdates(applied)
            .build()
    }

    /** 「更新狀況」的一項改的是哪一筆；新增類沒有目標。 */
    private fun targetOf(item: DealUpdateItem): String = when {
        item.hasReplaceFact() -> item.replaceFact.factId
        item.hasCloseTodo() -> item.closeTodo.todoId
        item.hasUpdateTodo() -> item.updateTodo.todoId
        item.hasAnswerPending() -> item.answerPending.pendingId
        item.hasReviseLetter() -> item.reviseLetter.letterId
        else -> ""
    }

    /** 重複寫入不覆蓋第一次：INSERT OR IGNORE；正式路徑只在 storeCallHandoff 的交易內呼叫。 */
    fun insertCallLabelIfAbsent(recordingId: String, direction: String, counterpartName: String?) {
        if (blockedRecording(recordingId)) return
        q.insertCallLabelIfAbsent(
            recording_id = recordingId,
            direction = direction,
            counterpart_name = counterpartName,
        )
    }

    // ---------------------------------------------------------------- 本機行程標籤（票 #186）

    fun meetingLabel(recordingId: String): Meeting_label? = q.selectMeetingLabel(recordingId).executeAsOneOrNull()

    fun allMeetingLabels(): List<Meeting_label> = q.selectAllMeetingLabels().executeAsList()

    /** 重複寫入不覆蓋第一次（接著錄不重寫標題）；正式路徑跟場次同一個交易寫入。 */
    fun insertMeetingLabelIfAbsent(recordingId: String, title: String, startMs: Long, endMs: Long) {
        if (blockedRecording(recordingId)) return
        q.insertMeetingLabelIfAbsent(
            recording_id = recordingId,
            title = title,
            start_ms = startMs,
            end_ms = endMs,
        )
    }

    // ---------------------------------------------------------------- 本機聯絡人（票 #191）

    fun createContact(draft: ContactDraft): ContactWriteResult {
        val normalized = normalizeContactDraft(draft) ?: return invalidContact(draft)
        return q.transactionWithResult {
            findDuplicateContact(normalized, excludingId = null)?.let {
                return@transactionWithResult ContactWriteResult.Existing(it)
            }
            val id = "ct_${java.util.UUID.randomUUID()}"
            q.insertContact(
                contact_id = id,
                name = normalized.name,
                phone = normalized.phone,
                company_phone = normalized.companyPhone,
                phone_extension = normalized.phoneExtension,
                line_name = normalized.lineName,
                email = normalized.email,
                company = normalized.company,
                title = normalized.title,
                tax_id = normalized.taxId,
                cloud_contact_id = normalized.cloudContactId,
                cloud_revision = normalized.cloudRevision,
                cloud_sync_problem = normalized.cloudSyncProblem,
            )
            q.insertContactOrigin(id, normalized.origin.name)
            normalized.brandIds.forEach { brandId -> q.insertContactBrand(id, brandId) }
            ContactWriteResult.Saved(q.selectContact(id).executeAsOne().toContact())
        }
    }

    /**
     * 雲端建立成功後寫回本機：回應遺失重開時背景 Pull 可能已用同 cloud_contact_id 寫入一列，
     * 要在同一交易把表單的本機欄位補回該列，不重插、不誤判成 Email 衝突。
     */
    fun saveCloudCreatedContact(draft: ContactDraft): ContactWriteResult {
        val normalized = normalizeContactDraft(draft) ?: return invalidContact(draft)
        val cloudId = normalized.cloudContactId ?: return createContact(draft)
        return q.transactionWithResult {
            val existing = q.selectContactByCloudId(cloudId).executeAsOneOrNull()
            if (existing != null) {
                q.updateContact(
                    name = normalized.name,
                    phone = normalized.phone ?: existing.phone,
                    company_phone = normalized.companyPhone ?: existing.company_phone,
                    phone_extension = normalized.phoneExtension ?: existing.phone_extension,
                    line_name = normalized.lineName ?: existing.line_name,
                    email = normalized.email,
                    company = normalized.company ?: existing.company,
                    title = normalized.title,
                    tax_id = normalized.taxId ?: existing.tax_id,
                    contact_id = existing.contact_id,
                )
                q.updateContactCloud(
                    name = normalized.name,
                    email = normalized.email,
                    title = normalized.title,
                    cloud_revision = normalized.cloudRevision,
                    cloud_sync_problem = null,
                    contact_id = existing.contact_id,
                )
                q.insertContactOrigin(existing.contact_id, normalized.origin.name)
                q.deleteContactBrands(existing.contact_id)
                normalized.brandIds.forEach { brandId -> q.insertContactBrand(existing.contact_id, brandId) }
                return@transactionWithResult ContactWriteResult.Saved(q.selectContact(existing.contact_id).executeAsOne().toContact())
            }
            findDuplicateContact(normalized, excludingId = null)?.let {
                return@transactionWithResult ContactWriteResult.Existing(it)
            }
            val id = "ct_${java.util.UUID.randomUUID()}"
            q.insertContact(
                contact_id = id,
                name = normalized.name,
                phone = normalized.phone,
                company_phone = normalized.companyPhone,
                phone_extension = normalized.phoneExtension,
                line_name = normalized.lineName,
                email = normalized.email,
                company = normalized.company,
                title = normalized.title,
                tax_id = normalized.taxId,
                cloud_contact_id = cloudId,
                cloud_revision = normalized.cloudRevision,
                cloud_sync_problem = normalized.cloudSyncProblem,
            )
            q.insertContactOrigin(id, normalized.origin.name)
            normalized.brandIds.forEach { brandId -> q.insertContactBrand(id, brandId) }
            ContactWriteResult.Saved(q.selectContact(id).executeAsOne().toContact())
        }
    }

    fun updateContact(contactId: String, draft: ContactDraft): ContactWriteResult {
        // 本來就沒有聯絡方式的那一位（只有名字），改別的欄位不能因此被擋下。
        val bare = contact(contactId)?.let { listOfNotNull(it.phone, it.companyPhone, it.lineName, it.email).isEmpty() } == true
        val normalized = normalizeContactDraft(draft, requireMethod = !bare && draft.origin.requiresContactMethod)
            ?: return invalidContact(draft)
        return q.transactionWithResult {
            if (q.selectContact(contactId).executeAsOneOrNull() == null) return@transactionWithResult ContactWriteResult.NotFound
            findDuplicateContact(normalized, excludingId = contactId)?.let {
                return@transactionWithResult ContactWriteResult.Existing(it)
            }
            q.updateContact(
                name = normalized.name,
                phone = normalized.phone,
                company_phone = normalized.companyPhone,
                phone_extension = normalized.phoneExtension,
                line_name = normalized.lineName,
                email = normalized.email,
                company = normalized.company,
                title = normalized.title,
                tax_id = normalized.taxId,
                contact_id = contactId,
            )
            q.insertContactOrigin(contactId, normalized.origin.name)
            q.deleteContactBrands(contactId)
            normalized.brandIds.forEach { brandId -> q.insertContactBrand(contactId, brandId) }
            ContactWriteResult.Saved(q.selectContact(contactId).executeAsOne().toContact())
        }
    }

    fun deleteContact(contactId: String): Boolean = q.transactionWithResult {
        if (q.selectContact(contactId).executeAsOneOrNull() == null) return@transactionWithResult false
        q.deleteContactBrands(contactId)
        q.deleteContactOrigin(contactId)
        q.deleteContact(contactId)
        true
    }

    /** 刪除後 4 秒復原：同一筆 id、內容與品牌一起回來；已經回來過就回同一筆。 */
    fun restoreContact(contact: Contact): ContactWriteResult {
        val draft = ContactDraft(
            name = contact.name,
            brandIds = contact.brandIds,
            phone = contact.phone,
            companyPhone = contact.companyPhone,
            phoneExtension = contact.phoneExtension,
            lineName = contact.lineName,
            email = contact.email,
            company = contact.company,
            title = contact.title,
            taxId = contact.taxId,
            origin = contact.origin,
            cloudContactId = contact.cloudContactId,
            cloudRevision = contact.cloudRevision,
            cloudSyncProblem = contact.cloudSyncProblem,
        )
        val normalized = normalizeContactDraft(draft) ?: return invalidContact(draft)
        return q.transactionWithResult {
            q.selectContact(contact.id).executeAsOneOrNull()?.let {
                return@transactionWithResult ContactWriteResult.Saved(it.toContact())
            }
            findDuplicateContact(normalized, excludingId = contact.id)?.let {
                return@transactionWithResult ContactWriteResult.Existing(it)
            }
            q.insertContact(
                contact_id = contact.id,
                name = normalized.name,
                phone = normalized.phone,
                company_phone = normalized.companyPhone,
                phone_extension = normalized.phoneExtension,
                line_name = normalized.lineName,
                email = normalized.email,
                company = normalized.company,
                title = normalized.title,
                tax_id = normalized.taxId,
                cloud_contact_id = normalized.cloudContactId,
                cloud_revision = normalized.cloudRevision,
                cloud_sync_problem = normalized.cloudSyncProblem,
            )
            q.insertContactOrigin(contact.id, normalized.origin.name)
            normalized.brandIds.forEach { brandId -> q.insertContactBrand(contact.id, brandId) }
            ContactWriteResult.Saved(q.selectContact(contact.id).executeAsOne().toContact())
        }
    }

    fun contact(contactId: String): Contact? =
        q.selectContact(contactId).executeAsOneOrNull()?.toContact()

    fun contactByCloudId(cloudContactId: String): Contact? =
        q.selectContactByCloudId(cloudContactId).executeAsOneOrNull()?.toContact()

    /** Pull 合併（#291）：同一本機交易；已配對只換雲端欄位，保留電話等本機欄位與 origin。 */
    fun mergeCloudContacts(
        clouds: List<CloudContact>,
        heldCloudIds: Set<String> = emptySet(),
        removeMissing: Boolean = true,
    ): Boolean = q.transactionWithResult {
        var changed = false
        val before = q.selectAllContacts().executeAsList()
        val matched = before.mapNotNull { row -> row.cloud_contact_id?.let { it to row } }.toMap()
        val activeCloudIds = clouds.map { it.contactId }.toSet()
        for (cloud in clouds) {
            val name = cloud.name.trim()
            val email = cleanText(cloud.email)?.lowercase(java.util.Locale.ROOT)
            val title = cleanText(cloud.title)
            val brands = cloud.brandIds.map(String::trim).filter(String::isNotEmpty).distinct().sorted()
            val existing = matched[cloud.contactId]
            if (existing != null) {
                // 較舊的版本（回執重放、晚到的清單）不蓋掉手機上較新的內容（票 #292）。
                if (cloud.revision < existing.cloud_revision) continue
                val currentBrands = q.selectContactBrandIds(existing.contact_id).executeAsList()
                val needsUpdate = existing.name != name || existing.email != email || existing.title != title ||
                    existing.cloud_revision != cloud.revision || existing.cloud_sync_problem != null || currentBrands != brands
                if (needsUpdate) {
                    q.updateContactCloud(
                        name = name,
                        email = email,
                        title = title,
                        cloud_revision = cloud.revision,
                        cloud_sync_problem = null,
                        contact_id = existing.contact_id,
                    )
                    q.deleteContactBrands(existing.contact_id)
                    brands.forEach { brandId -> q.insertContactBrand(existing.contact_id, brandId) }
                    changed = true
                }
            } else {
                val id = "ct_${java.util.UUID.randomUUID()}"
                q.insertContact(
                    contact_id = id,
                    name = name,
                    phone = null,
                    company_phone = null,
                    phone_extension = null,
                    line_name = null,
                    email = email,
                    company = null,
                    title = title,
                    tax_id = null,
                    cloud_contact_id = cloud.contactId,
                    cloud_revision = cloud.revision,
                    cloud_sync_problem = null,
                )
                q.insertContactOrigin(id, ContactOrigin.MANUAL.name)
                brands.forEach { brandId -> q.insertContactBrand(id, brandId) }
                changed = true
            }
        }
        if (!removeMissing) return@transactionWithResult changed
        for (row in before) {
            val cloudId = row.cloud_contact_id ?: continue
            if (cloudId in activeCloudIds || cloudId in heldCloudIds) continue
            q.deleteContactBrands(row.contact_id)
            q.deleteContactOrigin(row.contact_id)
            q.deleteContact(row.contact_id)
            changed = true
        }
        changed
    }

    fun allContacts(): List<Contact> =
        q.selectAllContacts().executeAsList().map { it.toContact() }

    fun contactsForBrand(brandId: String): List<Contact> =
        q.selectContactsForBrand(brandId).executeAsList().map { it.toContact() }

    /** [liveBrandIds] 是目前還存在的品牌：改名不影響（只認 id），不在這個集合的品牌不會回傳。 */
    fun matchContactByPhone(phone: String, extension: String? = null, liveBrandIds: Set<String>): ContactBrandMatch =
        ContactMatcher.matchPhone(allContacts(), phone, extension, liveBrandIds)

    fun matchContactByLine(lineName: String, liveBrandIds: Set<String>): ContactBrandMatch =
        ContactMatcher.matchLine(allContacts(), lineName, liveBrandIds)

    fun matchContactByEmail(email: String, liveBrandIds: Set<String>): ContactBrandMatch =
        ContactMatcher.matchEmail(allContacts(), email, liveBrandIds)

    private fun ContactRow.toContact(): Contact = Contact(
        id = contact_id,
        name = name,
        brandIds = q.selectContactBrandIds(contact_id).executeAsList(),
        phone = phone,
        companyPhone = company_phone,
        phoneExtension = phone_extension,
        lineName = line_name,
        email = email,
        company = company,
        title = title,
        taxId = tax_id,
        origin = q.selectContactOrigin(contact_id).executeAsOneOrNull()
            ?.let { raw -> ContactOrigin.entries.firstOrNull { it.name == raw } }
            ?: ContactOrigin.MANUAL,
        cloudContactId = cloud_contact_id,
        cloudRevision = cloud_revision,
        cloudSyncProblem = cloud_sync_problem,
    )

    private fun findDuplicateContact(candidate: ContactDraft, excludingId: String?): Contact? {
        val wanted = ContactMatcher.identityKeys(candidate.phone, candidate.email)
        if (wanted.isEmpty()) return null
        return q.selectAllContacts().executeAsList()
            .map { it.toContact() }
            .firstOrNull { existing ->
                existing.id != excludingId && wanted.any {
                    it in ContactMatcher.identityKeys(existing.phone, existing.email)
                }
            }
    }

    private fun cleanText(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

    private fun normalizeContactDraft(
        draft: ContactDraft,
        requireMethod: Boolean = draft.origin.requiresContactMethod,
    ): ContactDraft? {
        val name = draft.name.trim()
        val brandIds = draft.brandIds.map(String::trim).filter(String::isNotEmpty).distinct().sorted()
        val phone = cleanText(draft.phone)
        val companyPhone = cleanText(draft.companyPhone)
        val lineName = cleanText(draft.lineName)
        val email = cleanText(draft.email)?.lowercase(java.util.Locale.ROOT)
        if (name.isEmpty() && !draft.origin.allowsBlankName) return null
        if (brandIds.isEmpty()) return null
        if (requireMethod && phone == null && companyPhone == null && lineName == null && email == null) return null
        return ContactDraft(
            name = name,
            brandIds = brandIds,
            phone = phone,
            companyPhone = companyPhone,
            phoneExtension = cleanText(draft.phoneExtension),
            lineName = lineName,
            email = email,
            company = cleanText(draft.company),
            title = cleanText(draft.title),
            taxId = cleanText(draft.taxId),
            origin = draft.origin,
            cloudContactId = cleanText(draft.cloudContactId),
            cloudRevision = draft.cloudRevision,
            cloudSyncProblem = cleanText(draft.cloudSyncProblem),
        )
    }

    private fun invalidContact(draft: ContactDraft): ContactWriteResult.Invalid = when {
        draft.name.trim().isEmpty() && !draft.origin.allowsBlankName -> ContactWriteResult.Invalid(ContactProblem.NAME_REQUIRED)
        draft.brandIds.none { it.trim().isNotEmpty() } -> ContactWriteResult.Invalid(ContactProblem.BRAND_REQUIRED)
        else -> ContactWriteResult.Invalid(ContactProblem.CONTACT_METHOD_REQUIRED)
    }

    // ---------------------------------------------------------------- 給畫面的 Flow（只讀這裡，畫面不碰 SQL）

    fun latestSessionFlow(): Flow<SessionRow?> = q.selectLatestRecordingSession().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun allSessionsFlow(): Flow<List<SessionRow>> =
        q.selectAllRecordingSessions().asFlow().mapToList(Dispatchers.IO)

    fun sessionFlow(recordingId: String): Flow<SessionRow?> =
        q.selectRecordingSession(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun interruptedSessionFlow(): Flow<SessionRow?> =
        q.selectInterruptedRecordingSession().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun segmentsFlow(recordingId: String): Flow<List<SegmentRow>> =
        q.selectRecordingSegments(recordingId).asFlow().mapToList(Dispatchers.IO)

    /** 首頁所有場次的逐段狀態：單段完成就要讓進度格跟著動。 */
    fun allSegmentsFlow(): Flow<List<SegmentRow>> =
        q.selectAllRecordingSegments().asFlow().mapToList(Dispatchers.IO)

    fun transcriptLinesFlow(recordingId: String): Flow<List<TranscriptLineRow>> =
        q.selectTranscriptLines(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun transcriptMetaFlow(recordingId: String): Flow<Transcript_meta?> =
        q.selectTranscriptMeta(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun latestDraftFlow(): Flow<DraftRow?> = q.selectLatestDraft().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun allDraftsFlow(): Flow<List<DraftRow>> = q.selectAllDrafts().asFlow().mapToList(Dispatchers.IO)

    fun draftFlow(draftId: String): Flow<DraftRow?> = q.selectDraft(draftId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun lettersFlow(draftId: String): Flow<List<LetterRow>> =
        q.selectLettersForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun todosFlow(draftId: String): Flow<List<TodoRow>> =
        q.selectTodoCardsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun allTodosFlow(): Flow<List<TodoRow>> = q.selectAllTodoCards().asFlow().mapToList(Dispatchers.IO)

    fun pendingFlow(draftId: String): Flow<List<PendingRow>> =
        q.selectPendingQuestionsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun suggestionsFlow(draftId: String): Flow<List<com.toptomcruise.missy.v2.data.db.Suggestion>> =
        q.selectSuggestionsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun speakerNamesFlow(recordingId: String): Flow<List<Speaker_name>> =
        q.selectSpeakerNames(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun legacyWritesFlow(): Flow<List<MutationRow>> = q.selectLegacyWrites().asFlow().mapToList(Dispatchers.IO)

    fun processingFlow(recordingId: String): Flow<ProcessingRow?> =
        q.selectProcessingState(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun allProcessingFlow(): Flow<List<ProcessingRow>> =
        q.selectAllProcessingStates().asFlow().mapToList(Dispatchers.IO)

    fun termsFlow(): Flow<List<Remembered_term>> = q.selectRememberedTerms().asFlow().mapToList(Dispatchers.IO)

    // ---------------------------------------------------------------- 正式逐字稿

    fun transcriptLines(recordingId: String): List<TranscriptLineRow> = q.selectTranscriptLines(recordingId).executeAsList()

    fun appendTranscriptLine(
        recordingId: String,
        ordinal: Int,
        segmentIndex: Int,
        speakerLabel: String,
        startMs: Long,
        endMs: Long,
        text: String,
    ) {
        if (blockedRecording(recordingId)) return
        q.insertTranscriptLine(
            recording_id = recordingId,
            ordinal = ordinal.toLong(),
            segment_index = segmentIndex.toLong(),
            speaker_label = speakerLabel,
            start_ms = startMs,
            end_ms = endMs,
            text = text,
            human_edited = 0,
        )
    }

    /**
     * 以整段取代該段的逐字稿，並在同一個 transaction 更新段落狀態。
     * 只刪這一段的行，其他段（含人工編輯）不動；ordinal 用目前最大值往後配，
     * 舊 ordinal 不會被新行重用，避免畫面快照或 undo 指到別行。
     */
    fun replaceSegmentTranscript(
        recordingId: String,
        segmentIndex: Int,
        lines: List<TranscriptLineInput>,
        state: String,
        attempts: Int,
        failure: String?,
        transcribedAt: Long?,
        audioRemoved: Boolean,
    ) {
        if (blockedRecording(recordingId)) return
        q.transaction {
            val nextOrdinal = (q.selectTranscriptLines(recordingId).executeAsList().maxOfOrNull { it.ordinal } ?: -1L) + 1L
            q.deleteTranscriptLinesForSegment(recordingId, segmentIndex.toLong())
            lines.forEachIndexed { offset, line ->
                q.insertTranscriptLine(
                    recording_id = recordingId,
                    ordinal = nextOrdinal + offset,
                    segment_index = segmentIndex.toLong(),
                    speaker_label = line.speakerLabel,
                    start_ms = line.startMs,
                    end_ms = line.endMs,
                    text = line.text,
                    human_edited = 0,
                )
            }
            q.updateSegmentState(
                state = state,
                attempts = attempts.toLong(),
                failure = failure,
                transcribed_at = transcribedAt,
                audio_removed = if (audioRemoved) 1 else 0,
                recording_id = recordingId,
                idx = segmentIndex.toLong(),
            )
        }
    }

    /** 人改過的句子不因重轉而被蓋掉（D11T：只改這句，不送雲端）。 */
    fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) {
        if (blockedRecording(recordingId)) return
        q.updateTranscriptLineText(text = text, recording_id = recordingId, ordinal = ordinal.toLong())
    }

    fun renameSpeaker(recordingId: String, speakerLabel: String, displayName: String) {
        if (blockedRecording(recordingId)) return
        q.insertSpeakerName(recordingId, speakerLabel, displayName)
    }

    fun speakerNames(recordingId: String): Map<String, String> =
        q.selectSpeakerNames(recordingId).executeAsList().associate { it.speaker_label to it.display_name }

    fun missingRanges(recordingId: String): String = q.selectTranscriptMeta(recordingId).executeAsOneOrNull()?.missing_ranges ?: ""

    fun saveTranscriptMeta(recordingId: String, durationMs: Long, segmentCount: Int, missingRanges: String, completedAt: Long?) {
        if (blockedRecording(recordingId)) return
        q.insertTranscriptMeta(
            recording_id = recordingId,
            duration_ms = durationMs,
            segment_count = segmentCount.toLong(),
            missing_ranges = missingRanges,
            completed_at = completedAt,
        )
    }

    fun deleteTranscript(recordingId: String) {
        q.transaction {
            // 逐字稿、講者與本機標籤共用同一段完整刪除；到期清理也清掉以場次為鍵的本機設定。
            deleteTranscriptData(recordingId)
            deleteSettingsMatching(setOf(recordingId))
            // 票 #339：略過紀錄的號碼與名稱跟著 30 天一起刪；略過那一列留著，舊場次才不會又長出處理卡。
            callSkips.deleteIdentity(recordingId)
        }
    }

    // ---------------------------------------------------------------- 記住的詞

    fun rememberTerm(original: String, replacement: String) {
        q.insertRememberedTerm(original.trim(), replacement.trim(), clock.nowMs())
    }

    fun forgetTerm(original: String) {
        q.deleteRememberedTerm(original)
    }

    /** 最近記住的先；上傳時超過 8 KB 就從這裡的尾端丟。 */
    fun rememberedTerms(): List<RememberedTerm> =
        q.selectRememberedTerms().executeAsList().map { rememberedTerm { original = it.original; replacement = it.replacement } }

    // ---------------------------------------------------------------- 草稿與其投影

    fun saveDraft(
        draft: Draft,
        fetchedAt: Long = clock.nowMs(),
        cards: Map<String, PendingCard> = emptyMap(),
        clearSettingOnSave: String? = null,
    ) {
        if (blockedDraft(draft.draftId) || blockedRecording(draft.recordingId)) return
        q.transaction {
            saveDraftBody(draft, fetchedAt, cards)
            // 補拉記號只能跟新內容在同一個交易清：中斷時兩個一起留著，下次開稿會再補。
            if (clearSettingOnSave != null) q.deleteSetting(clearSettingOnSave)
            afterCommit { notifyTodosChanged() }
        }
    }

    /**
     * 補拉的讀、決定、寫都在同一個交易：[prepare] 進到交易裡才執行，網路快照只是它的參數。
     * `fetchedAt` 的預設值在交易前算（呼叫端注入點），佇列與本機卡片則是交易內才讀。
     */
    fun saveDraftPrepared(
        draftId: String? = null,
        fetchedAt: Long = clock.nowMs(),
        prepare: () -> PreparedDraft,
    ) {
        if (draftId != null && blockedDraft(draftId)) return
        q.transaction {
            if (draftId != null && blockedDraft(draftId)) return@transaction
            val prepared = prepare()
            if (blockedDraft(prepared.draft.draftId) || blockedRecording(prepared.draft.recordingId)) {
                return@transaction
            }
            saveDraftBody(prepared.draft, fetchedAt, prepared.cards)
            // 決定要留記號時也在同一個交易寫，才不會被中間另一個補拉清掉。
            prepared.markSettingKey?.let { q.putSetting(it, "1") }
            prepared.clearSettingKey?.let { q.deleteSetting(it) }
            afterCommit { notifyTodosChanged() }
        }
    }

    private fun saveDraftBody(draft: Draft, fetchedAt: Long, cards: Map<String, PendingCard>) {
        // 補拉同一份草稿時，雲端 payload 沒有本機的「已看過」；保留較新的本機 read_at。
        val existingReadAt = q.selectDraft(draft.draftId).executeAsOneOrNull()?.read_at
        val remoteReadAt = draft.readAtOrNull
        val localReadAtMs = readAtMillis(existingReadAt)
        val remoteReadAtMs = remoteReadAt?.toEpochMs()
        val readAt = when {
            remoteReadAt == null -> existingReadAt
            localReadAtMs != null && localReadAtMs >= (remoteReadAtMs ?: Long.MIN_VALUE) -> existingReadAt
            else -> ProtoJson.write(remoteReadAt)
        }
        q.insertDraft(
            draft_id = draft.draftId,
            workspace_id = draft.workspaceId,
            recording_id = draft.recordingId,
            revision = draft.revision,
            state = draft.state.name,
            read_at = readAt,
            summary_json = ProtoJson.write(draft.summary),
            framework_json = ProtoJson.write(draft.framework),
            evidence_json = draft.evidenceList.joinToString(",") { ProtoJson.write(it) },
            transcript_meta_json = ProtoJson.write(draft.transcript),
            items_json = draft.itemsList.joinToString(",") { ProtoJson.write(it) },
            brand_facts_json = draft.brandFactsList.joinToString(",") { ProtoJson.write(it) },
            payload_json = ProtoJson.write(draft),
            fetched_at = fetchedAt,
        )
        // 只刪雲端已經沒有的那幾列：整批先刪再重建，另一條執行緒在同一條連線上讀會看到
        // 「一份沒有信稿、沒有待辦、沒有待查的空草稿」——補拉只是換內容，不該讓本機資料消失一瞬。
        val keptLetters = draft.lettersList.mapTo(HashSet()) { it.letterId }
        q.selectLettersForDraft(draft.draftId).executeAsList()
            .map { it.letter_id }
            .filterNot { it in keptLetters }
            .forEach { q.deleteLetter(it) }
        for (letter in draft.lettersList) saveLetter(letter)
        // 先留下舊卡：刪掉重建後才比得出期限是否真的改了（舊日期的 PENDING 要失效）。
        val previousTodoRows = q.selectTodoCardsForDraft(draft.draftId).executeAsList()
        val previousTodos = previousTodoRows
            .mapNotNull { row -> runCatching { row.todo_id to parseTodo(row.payload_json) }.getOrNull() }
            .toMap()
        val keptTodos = draft.todosList.mapTo(HashSet()) { it.todoId }
        previousTodoRows.map { it.todo_id }
            .filterNot { it in keptTodos }
            .forEach { q.deleteTodoCard(it) }
        for (todo in draft.todosList) saveTodoRow(todo, previousTodos[todo.todoId])
        val keptPending = draft.pendingList.mapTo(HashSet()) { it.pendingId }
        q.selectPendingQuestionsForDraft(draft.draftId).executeAsList()
            .map { it.pending_id }
            .filterNot { it in keptPending }
            .forEach { q.deletePendingQuestion(it) }
        // 忙碌或較新的本機卡片由呼叫端整張傳進來；其他一律照雲端規則換卡。
        for (pending in draft.pendingList) {
            savePending(cards[pending.pendingId] ?: PendingCard(pending, answerFromFact(draft, pending)))
        }
        for (fact in draft.brandFactsList) saveBrandFact(fact)
    }

    /** 本機 read_at 可能是 markDraftRead 寫的 ISO 或舊版 ProtoJson 的 RFC3339（含引號）。 */
    private fun readAtMillis(raw: String?): Long? = raw?.trim()?.trim('"')?.let {
        runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull()
    }

    /** 雲端內容換成待查卡只有這一條規則：ANSWERED 才有字，等於可確認原句時是空的。 */
    fun answerFromFact(draft: Draft, pending: PendingQuestion): String {
        if (pending.status != PendingStatus.PENDING_STATUS_ANSWERED) return ""
        val fact = draft.brandFactsList.firstOrNull { it.pendingId == pending.pendingId }?.text.orEmpty()
        val confirmed = com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(draft, pending.pendingId)
        return if (fact == confirmed) "" else fact
    }

    fun answerFromFact(pending: PendingQuestion): String {
        val draftId = pendingDraftId(pending.pendingId) ?: return ""
        return runCatching { answerFromFact(draft(draftId), pending) }.getOrDefault("")
    }

    fun draftRow(draftId: String): DraftRow? {
        expirePrivateDeletions(clock.nowMs())
        return q.selectDraft(draftId).executeAsOneOrNull()
    }

    fun draftForRecording(recordingId: String): DraftRow? = q.selectDraftForRecording(recordingId).executeAsOneOrNull()

    fun latestDraft(): DraftRow? = q.selectLatestDraft().executeAsOneOrNull()

    fun allDrafts(): List<DraftRow> {
        expirePrivateDeletions(clock.nowMs())
        return q.selectAllDrafts().executeAsList()
    }

    fun draft(draftId: String): Draft = draftRow(draftId)?.let { parseDraft(it.payload_json) } ?: error("找不到草稿 $draftId")

    fun markDraftRead(draftId: String, readAtIso: String) {
        if (blockedDraft(draftId)) return
        q.updateDraftReadAt(read_at = readAtIso, draft_id = draftId)
    }

    /** 歸案回執或衝突補拉之後，把草稿版號與 payload 一起換成同一版（不能只改欄位讓兩份打架）。 */
    fun updateDraftRevision(draftId: String, revision: Long) {
        if (blockedDraft(draftId)) return
        val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return
        val draft = runCatching { parseDraft(row.payload_json) }.getOrNull()
        val payload = if (draft != null) ProtoJson.write(draft.toBuilder().setRevision(revision).build()) else row.payload_json
        q.updateDraftRevision(revision = revision, payload_json = payload, draft_id = draftId)
    }

    /** 樂觀歸案或回執：把契約 Draft 的歸案欄位與版號一起寫進同一份 payload。 */
    fun updateDraftDeal(
        draftId: String,
        dealId: String,
        dealShortName: String,
        assignmentStatus: DraftAssignmentStatus,
        assignmentSource: DraftAssignmentSource,
        revision: Long,
        suggestedShortName: String? = null,
        brandId: String? = null,
        brandDisplayName: String? = null,
        brandAssignmentStatus: DraftAssignmentStatus? = null,
        brandAssignmentSource: DraftAssignmentSource? = null,
    ) {
        if (blockedDraft(draftId)) return
        val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return
        val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: return
        val updated = draft.toBuilder()
            .setDealId(dealId)
            .setDealShortName(dealShortName)
            .setAssignmentStatus(assignmentStatus)
            .setAssignmentSource(assignmentSource)
            .apply {
                if (suggestedShortName != null) setSuggestedDealShortName(suggestedShortName)
                if (brandId != null) {
                    setBrandId(brandId)
                    if (draft.brandFactsList.any { it.brandId != brandId }) {
                        // 換品牌時這一場的案情跟著走（雲端同一個交易一起搬），不能留舊品牌 id。
                        clearBrandFacts()
                        addAllBrandFacts(draft.brandFactsList.map { it.toBuilder().setBrandId(brandId).build() })
                    }
                }
                if (brandDisplayName != null) setBrandDisplayName(brandDisplayName)
                if (brandAssignmentStatus != null) setBrandAssignmentStatus(brandAssignmentStatus)
                if (brandAssignmentSource != null) setBrandAssignmentSource(brandAssignmentSource)
            }
            .setRevision(revision)
            .build()
        q.updateDraftRevision(revision = revision, payload_json = ProtoJson.write(updated), draft_id = draftId)
    }

    // ---------------------------------------------------------------- 案子與歸案

    fun dealRow(dealId: String): DealRow? = q.selectDeal(dealId).executeAsOneOrNull()

    fun deal(dealId: String): Deal? = q.selectDeal(dealId).executeAsOneOrNull()?.toDeal()

    fun dealsForBrand(brandId: String): List<Deal> =
        q.selectDealsForBrand(brandId).executeAsList().map { it.toDeal() }

    fun allDeals(): List<Deal> = q.selectAllDeals().executeAsList().map { it.toDeal() }

    fun pendingDealIds(): Set<String> =
        q.selectAllDeals().executeAsList().filter { it.pending == 1L }.map { it.deal_id }.toSet()

    fun dealRowsFlow(): Flow<List<DealRow>> = q.selectAllDeals().asFlow().mapToList(Dispatchers.IO)

    fun saveDeal(incoming: Deal, pending: Boolean = false, sortOrder: Long? = null) {
        val existing = q.selectDeal(incoming.dealId).executeAsOneOrNull()
        // 晚到的舊回應（補拉比改動早出發、重送拿回舊回執）不蓋掉較新的名稱與階段（票 #395）。
        val deal = if (existing != null && !pending && existing.pending == 0L && existing.revision > incoming.revision) {
            existing.toDeal().toBuilder()
                .setBrandDisplayName(incoming.brandDisplayName.ifBlank { existing.brand_display_name })
                .build()
        } else {
            incoming
        }
        // 紀錄版號自己比（票 #396）：改名、改階段的回應可能帶著較舊的紀錄。
        val notes = if (existing != null && existing.notes_revision > incoming.notesRevision) {
            existing.notes_revision to existing.last_note_on
        } else {
            incoming.notesRevision to incoming.lastNoteOn
        }
        val order = sortOrder ?: existing?.sort_order ?: ((q.selectAllDeals().executeAsList().maxOfOrNull { it.sort_order } ?: 0L) + 1L)
        q.insertDeal(
            deal_id = deal.dealId,
            workspace_id = deal.workspaceId,
            brand_id = deal.brandId,
            brand_display_name = deal.brandDisplayName,
            short_name = deal.shortName,
            revision = deal.revision,
            created_at = if (deal.hasCreatedAt()) deal.createdAt.toEpochMs() else 0L,
            updated_at = if (deal.hasUpdatedAt()) deal.updatedAt.toEpochMs() else 0L,
            sort_order = order,
            pending = if (pending) 1L else 0L,
            stage = deal.stage.toPhase().toProto().number.toLong(),
            stage_history_json = if (deal.stageHistoryCount == 0) {
                ""
            } else {
                ProtoJson.write(Deal.newBuilder().addAllStageHistory(deal.stageHistoryList).build())
            },
            notes_revision = notes.first,
            last_note_on = notes.second,
        )
        if (existing != null && existing.short_name != deal.shortName && deal.shortName.isNotBlank()) {
            renameDealInDrafts(deal.dealId, deal.shortName)
        }
    }

    /** 草稿頁的商機名稱是草稿裡快取的那一份：雲端改名（含資料升級）不會推進草稿版號，這裡跟著換（票 #367）。 */
    private fun renameDealInDrafts(dealId: String, name: String) {
        for (row in allDrafts()) {
            val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: continue
            if (draft.dealId != dealId || draft.dealShortName == name) continue
            val renamed = draft.toBuilder().setDealShortName(name).build()
            q.updateDraftRevision(revision = row.revision, payload_json = ProtoJson.write(renamed), draft_id = row.draft_id)
        }
    }

    private fun DealRow.toDeal(): Deal = Deal.newBuilder()
        .setWorkspaceId(workspace_id)
        .setDealId(deal_id)
        .setBrandId(brand_id)
        .setBrandDisplayName(brand_display_name)
        .setShortName(short_name)
        .setRevision(revision)
        .setCreatedAt(timestampFromEpochMillis(created_at))
        .setUpdatedAt(timestampFromEpochMillis(updated_at))
        .setStageValue(stage.toInt())
        .addAllStageHistory(stageHistory(stage_history_json))
        .setNotesRevision(notes_revision)
        .setLastNoteOn(last_note_on)
        .build()

    /** 讀不出來只丟紀錄，商機照常。 */
    private fun stageHistory(json: String): List<DealStageChange> =
        if (json.isEmpty()) {
            emptyList()
        } else {
            runCatching { Deal.newBuilder().also { ProtoJson.parseInto(json, it) }.stageHistoryList.toList() }
                .getOrDefault(emptyList())
        }

    fun deleteDeal(dealId: String) {
        q.deleteDeal(dealId)
    }

    fun dealSnapshotRow(dealId: String): DealSnapshotRow? = q.selectDealSnapshot(dealId).executeAsOneOrNull()

    fun dealSnapshot(dealId: String): DealSnapshot? = dealSnapshotRow(dealId)?.let { row ->
        runCatching { DealSnapshot.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build() }.getOrNull()
    }?.let(::withoutPrivateCalls)

    fun dealSnapshotsFlow(): Flow<List<DealSnapshotRow>> =
        q.selectAllDealSnapshots().asFlow().mapToList(Dispatchers.IO)

    fun allDealSnapshots(): List<DealSnapshot> = q.selectAllDealSnapshots().executeAsList().mapNotNull { row ->
        runCatching { DealSnapshot.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build() }.getOrNull()
    }.map(::withoutPrivateCalls)

    fun saveDealSnapshot(incoming: DealSnapshot, fetchedAt: Long = clock.nowMs()) {
        // 比紀錄舊的快照（補拉比新增早出發）不能讓剛寫的紀錄消失（票 #396）。
        val existing = dealSnapshot(incoming.deal.dealId)
        val snapshot = if (existing != null && existing.deal.notesRevision > incoming.deal.notesRevision) {
            incoming.toBuilder()
                .clearNotes()
                .addAllNotes(existing.notesList)
                .setDeal(incoming.deal.toBuilder().setNotesRevision(existing.deal.notesRevision).setLastNoteOn(existing.deal.lastNoteOn))
                .build()
        } else {
            incoming
        }
        q.insertDealSnapshot(
            deal_id = snapshot.deal.dealId,
            workspace_id = snapshot.workspaceId,
            payload_json = ProtoJson.write(snapshot),
            fetched_at = fetchedAt,
        )
    }

    /**
     * 按完成套用更新建議的結果（票 #223／#224）：同一個交易換案子快照的事實與待辦，
     * 本機有同一張待辦的列也一起換成雲端結果（含 close_source 收據來源），不留舊狀態。
     */
    /** 紀錄動作的回應（票 #396）：商機與它現在的全部紀錄一起換；比本機舊的由版號擋下。 */
    fun saveNoteResult(workspaceId: String, deal: Deal, notes: List<com.toptomcruise.missy.v2.DealNote>) {
        q.transaction {
            val saved = deal.toBuilder().setWorkspaceId(deal.workspaceId.ifBlank { workspaceId }).build()
            saveDeal(saved)
            val builder = dealSnapshot(saved.dealId)?.toBuilder()
                ?: DealSnapshot.newBuilder().setWorkspaceId(saved.workspaceId)
            saveDealSnapshot(builder.setDeal(saved).clearNotes().addAllNotes(notes).build())
        }
    }

    fun applyDealUpdateResult(dealId: String, result: com.toptomcruise.missy.v2.DealUpdateApplyResult) {
        q.transaction {
            val existing = dealSnapshot(dealId)
            val deal = deal(dealId)
            val workspaceId = existing?.workspaceId?.takeIf { it.isNotBlank() } ?: deal?.workspaceId.orEmpty()
            val builder = existing?.toBuilder() ?: DealSnapshot.newBuilder().setWorkspaceId(workspaceId)
            if (existing == null && deal != null) builder.setDeal(deal)
            // 往來時間軸上的「更新狀況」：不必等下一次補拉（票 #396）。
            val applied = result.itemsList.filter { it.applied }.map { it.item }
            val updateId = result.receipt.mutation.entityId
            if (applied.isNotEmpty() && builder.appliedUpdatesList.none { it.suggestionId == updateId }) {
                builder.addAppliedUpdates(
                    com.toptomcruise.missy.v2.DealUpdateSuggestion.newBuilder()
                        .setSuggestionId(updateId)
                        .setDealId(dealId)
                        .setStatus(com.toptomcruise.missy.v2.DealUpdateStatus.DEAL_UPDATE_STATUS_APPLIED)
                        .setCreatedAt(result.receipt.appliedAt)
                        .addAllItems(applied),
                )
            }
            val updated = builder.clearFacts().addAllFacts(result.factsList).clearTodos().addAllTodos(result.todosList).build()
            q.insertDealSnapshot(
                deal_id = dealId,
                workspace_id = workspaceId,
                payload_json = ProtoJson.write(updated),
                fetched_at = clock.nowMs(),
            )
            for (todo in result.todosList) {
                val row = q.selectTodoCard(todo.todoId).executeAsOneOrNull()
                if (row != null) {
                    q.updateTodoCard(
                        state = todo.state.name,
                        snoozed_until = if (todo.hasSnoozedUntil()) todo.snoozedUntil.seconds * 1000 + todo.snoozedUntil.nanos / 1_000_000 else null,
                        revision = todo.revision,
                        payload_json = ProtoJson.write(todo),
                        todo_id = todo.todoId,
                    )
                } else if (todo.draftId.isBlank() || q.selectDraft(todo.draftId).executeAsOneOrNull() != null) {
                    // 更新狀況新增的待辦（票 #275）：掛在本機已有的草稿下（手動案沒有草稿時 draft_id 留空仍屬於案子），草稿頁／首頁／案子頁讀同一張表。
                    q.insertTodoCard(
                        todo_id = todo.todoId,
                        draft_id = todo.draftId,
                        state = todo.state.name,
                        snoozed_until = if (todo.hasSnoozedUntil()) todo.snoozedUntil.seconds * 1000 + todo.snoozedUntil.nanos / 1_000_000 else null,
                        revision = todo.revision,
                        payload_json = ProtoJson.write(todo),
                    )
                }
            }
            // 更新狀況調整信稿（票 #287）：雲端套用後的完整信稿寫回同一張本地信稿表。
            for (letter in result.lettersList) saveLetter(letter)
            // 回答待查（票 #286）沿用 PendingAnswer TEXT 的狀態：已確認事實＋待查標已回答；
            // 別台先回答了也只照雲端結果同步，不重複套用。
            for (itemResult in result.itemsList) {
                val item = if (itemResult.hasItem()) itemResult.item else continue
                if (itemResult.applied && item.hasRenameBrand()) {
                    applyBrandRenameInTransaction(item.renameBrand.brandId, item.renameBrand.newName)
                }
                if (!item.hasAnswerPending()) continue
                val alreadyAnswered = itemResult.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_PENDING_ALREADY_ANSWERED
                if (!itemResult.applied && !alreadyAnswered) continue
                val pendingId = item.answerPending.pendingId
                val fact = result.factsList.firstOrNull { it.pendingId == pendingId && it.brandFactId.isNotBlank() }
                if (!itemResult.applied && fact == null) continue
                val row = q.selectPendingQuestion(pendingId).executeAsOneOrNull() ?: continue
                val current = PendingCard(parsePending(row.payload_json), row.local_answer)
                val brandFactId = fact?.brandFactId ?: current.question.brandFactId
                val answer = when {
                    itemResult.applied -> item.answerPending.answer
                    fact != null -> fact.text
                    else -> current.answer
                }
                if (current.question.status == PendingStatus.PENDING_STATUS_ANSWERED &&
                    current.question.brandFactId == brandFactId &&
                    current.answer == answer
                ) continue
                val nextRevision = if (current.question.status == PendingStatus.PENDING_STATUS_ANSWERED) {
                    current.question.revision
                } else {
                    current.question.revision + 1
                }
                val nextQuestion = current.question.toBuilder()
                    .setStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                    .setRevision(nextRevision)
                    .apply { if (brandFactId.isNotBlank()) setBrandFactId(brandFactId) }
                    .build()
                updatePending(PendingCard(nextQuestion, answer))
            }
        }
        notifyTodosChanged()
    }

    /** 品牌改名成功（人手動改名後或更新狀況建議套用）：同一品牌在案子、快照、草稿與目錄快取一起換新名字。 */
    fun applyBrandRenameLocally(brandId: String, newName: String) {
        q.transaction { applyBrandRenameInTransaction(brandId, newName) }
        notifyTodosChanged()
    }

    private fun applyBrandRenameInTransaction(brandId: String, newName: String) {
        if (brandId.isBlank() || newName.isBlank()) return
        val cached = q.selectBrandCache(brandId).executeAsOneOrNull()
        val oldBrand = cached?.let { row ->
            runCatching { Brand.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build() }.getOrNull()
        }
        val nextBrand = (oldBrand ?: Brand.newBuilder().setBrandId(brandId).build())
            .toBuilder()
            .setDisplayName(newName)
            .setRevision((oldBrand?.revision ?: 0L) + 1)
            .setUpdatedAt(timestampFromEpochMillis(clock.nowMs()))
            .build()
        upsertBrandCache(nextBrand)
        for (deal in allDeals()) {
            if (deal.brandId != brandId) continue
            val row = dealRow(deal.dealId)
            saveDeal(
                deal.toBuilder().setBrandDisplayName(newName).build(),
                pending = row?.pending == 1L,
                sortOrder = row?.sort_order,
            )
        }
        for (snapshot in allDealSnapshots()) {
            if (snapshot.deal.brandId != brandId) continue
            saveDealSnapshot(snapshot.toBuilder().setDeal(snapshot.deal.toBuilder().setBrandDisplayName(newName).build()).build())
        }
        for (row in allDrafts()) {
            val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: continue
            if (draft.brandId != brandId) continue
            q.updateDraftRevision(
                revision = row.revision,
                payload_json = ProtoJson.write(draft.toBuilder().setBrandDisplayName(newName).build()),
                draft_id = row.draft_id,
            )
        }
    }

    /** 案子快照裡的那一件待辦：本機沒有那一場草稿時，待辦動作仍沿用同一個引擎讀它。 */
    fun snapshotTodo(todoId: String): TodoCard? = allDealSnapshots()
        .asSequence()
        .flatMap { it.todosList.asSequence() }
        .firstOrNull { it.todoId == todoId }

    /** 快照裡的待辦回執寫回：只換那一筆、只收不比現在舊的版號，不動其他事實與待辦。 */
    fun saveSnapshotTodo(todo: TodoCard) {
        q.transaction {
            for (row in q.selectAllDealSnapshots().executeAsList()) {
                val snapshot = runCatching {
                    DealSnapshot.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
                }.getOrNull() ?: continue
                val index = snapshot.todosList.indexOfFirst { it.todoId == todo.todoId }
                if (index < 0) continue
                val current = snapshot.todosList[index]
                if (todo.revision < current.revision) continue
                val updated = snapshot.toBuilder().setTodos(index, todo).build()
                q.updateDealSnapshotPayload(payload_json = ProtoJson.write(updated), deal_id = row.deal_id)
            }
        }
    }

    // ---------------------------------------------------------------- 票 #246 品牌目錄快取（雲端 GET /v1/brands）

    fun brandCache(): List<Brand> = q.selectAllBrandCache().executeAsList().mapNotNull { it.toBrand() }

    fun brandCacheFlow(): Flow<List<Brand>> =
        q.selectAllBrandCache().asFlow().mapToList(Dispatchers.IO).map { rows -> rows.mapNotNull { it.toBrand() } }

    /** 雲端清單一次換整份（GET /v1/brands 是這個帳號的完整品牌清單）。 */
    fun replaceBrandCache(brands: List<Brand>) {
        q.transaction {
            // 比改名、改備註早出發的清單晚到時，不把較新的蓋回去（票 #396）。
            val newer = brandCache().associateBy { it.brandId }
            q.deleteAllBrandCache()
            brands.forEachIndexed { index, incoming ->
                val brand = newer[incoming.brandId]?.takeIf { it.revision > incoming.revision } ?: incoming
                if (brand.brandId.isBlank() || brand.displayName.isBlank()) return@forEachIndexed
                q.insertBrandCache(
                    brand_id = brand.brandId,
                    display_name = brand.displayName,
                    sort_order = index.toLong(),
                    payload_json = ProtoJson.write(brand),
                )
            }
        }
    }

    fun deleteBrandCache(brandId: String) {
        q.deleteBrandCache(brandId)
    }

    /** 建立品牌回執：新品牌排到最後，重放同一品牌不改變原本順序。 */
    fun upsertBrandCache(brand: Brand) {
        if (brand.brandId.isBlank() || brand.displayName.isBlank()) return
        val existing = q.selectBrandCache(brand.brandId).executeAsOneOrNull()
        val order = existing?.sort_order ?: ((q.selectAllBrandCache().executeAsList().maxOfOrNull { it.sort_order } ?: 0L) + 1L)
        q.insertBrandCache(
            brand_id = brand.brandId,
            display_name = brand.displayName,
            sort_order = order,
            payload_json = ProtoJson.write(brand),
        )
    }

    private fun BrandCacheRow.toBrand(): Brand? =
        runCatching { Brand.newBuilder().also { ProtoJson.parseInto(payload_json, it) }.build() }.getOrNull()

    fun settingsFlow(): Flow<Map<String, String>> =
        q.selectAllSettings().asFlow().mapToList(Dispatchers.IO).map { rows -> rows.associate { it.key to it.value_ } }

    fun letters(draftId: String): List<Letter> =
        q.selectLettersForDraft(draftId).executeAsList().map { parseLetter(it.payload_json) }

    fun letter(letterId: String): Letter? = q.selectLetter(letterId).executeAsOneOrNull()?.let { parseLetter(it.payload_json) }

    /** 人改過的欄位整欄歸人；humans 這個集合是合併衝突時的唯一依據。 */
    fun saveLetter(letter: Letter) {
        if (blockedDraft(letter.draftId) || blockedIdentifier(letter.letterId)) return
        val human = letter.ownershipList.filter { it.owner == com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN }.joinToString(",") { it.field.name }
        // 既有信稿走 UPDATE，rowid 不變，清單順序才留得住（INSERT OR REPLACE 會換 rowid 排到最後）。
        if (q.selectLetter(letter.letterId).executeAsOneOrNull() != null) {
            q.updateLetter(
                revision = letter.revision,
                human_fields = human,
                payload_json = ProtoJson.write(letter),
                letter_id = letter.letterId,
            )
        } else {
            q.insertLetter(
                letter_id = letter.letterId,
                draft_id = letter.draftId,
                channel = letter.channel.name,
                revision = letter.revision,
                human_fields = human,
                payload_json = ProtoJson.write(letter),
            )
        }
    }

    fun humanFields(letterId: String): Set<String> =
        q.selectLetter(letterId).executeAsOneOrNull()?.human_fields?.split(",")?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    fun todos(draftId: String): List<TodoCard> =
        q.selectTodoCardsForDraft(draftId).executeAsList().map { parseTodo(it.payload_json) }

    fun saveTodo(todo: TodoCard, preserveReminderOnRestore: Boolean = false) {
        if (blockedDraft(todo.draftId) || blockedIdentifier(todo.todoId)) return
        // 壞掉的本機 payload 不能讓一次修復寫入整個失敗；解析不到就當沒有前一張卡。
        val previous = runCatching { todo(todo.todoId) }.getOrNull()
        q.transaction {
            saveTodoRow(todo, previous, preserveReminderOnRestore)
            // 通知只發在 commit 之後：DraftEditor 的 adopt／resolveCloudOnly／discard 都在自己的
            // 交易裡呼叫這裡，commit 前被叫醒的重算只讀得到舊期限，之後也不會再算一次。
            afterCommit { notifyTodosChanged() }
        }
    }

    /** 寫卡與提醒資格同一個交易：加入／設期限時就決定這一對在當天 07:30 前是否已成立。 */
    private fun saveTodoRow(todo: TodoCard, previous: TodoCard?, preserveReminderOnRestore: Boolean = false): TodoCard {
        // ADDED 的「稍後」只是晚點再看：時間到就等於沒設，不把過期時間帶到畫面。
        val now = clock.nowMs()
        val saved = if (
            todo.state == TodoState.TODO_STATE_ADDED &&
            todo.hasSnoozedUntil() &&
            !TodoSnooze.isSnoozing(todo, now)
        ) {
            todo.toBuilder().clearSnoozedUntil().build()
        } else {
            todo
        }
        // 稍後／復原只是改狀態：走 UPDATE 保留 rowid，卡片才回到原位而不是清單最後。
        if (q.selectTodoCard(saved.todoId).executeAsOneOrNull() != null) {
            q.updateTodoCard(
                state = saved.state.name,
                snoozed_until = saved.snoozedUntilOrNull?.toEpochMs(),
                revision = saved.revision,
                payload_json = ProtoJson.write(saved),
                todo_id = saved.todoId,
            )
        } else {
            q.insertTodoCard(
                todo_id = saved.todoId,
                draft_id = saved.draftId,
                state = saved.state.name,
                snoozed_until = saved.snoozedUntilOrNull?.toEpochMs(),
                revision = saved.revision,
                payload_json = ProtoJson.write(saved),
            )
        }
        rememberReminderEligibility(saved, previous, preserveReminderOnRestore)
        return saved
    }

    private fun rememberReminderEligibility(saved: TodoCard, previous: TodoCard?, preserveReminderOnRestore: Boolean) {
        if (blockedTodo(saved.todoId)) return
        val zone = zone()
        val newDate = DueReminder.dueDateOf(saved, zone)
        val oldDate = previous?.let { DueReminder.dueDateOf(it, zone) }
        if (oldDate != null && oldDate != newDate) {
            // 改到別天：舊日期還沒響過的列作廢；響過的留著去重。
            q.deleteUnshownDueReminder(saved.todoId, oldDate.toString())
        }
        if (!preserveReminderOnRestore &&
            previous?.state == TodoState.TODO_STATE_SNOOZED &&
            saved.state == TodoState.TODO_STATE_ADDED &&
            newDate != null &&
            newDate == oldDate &&
            clock.nowMs() >= DueReminder.reminderAtMs(newDate, zone)
        ) {
            // 稍後到期後才重新加入（ADD 或補拉）：稍後期間已過的 07:30 不補響；
            // 4 秒內復原走 preserveReminderOnRestore，保留原本的 PENDING 讓復原後仍補響。
            q.deleteUnshownDueReminder(saved.todoId, newDate.toString())
        }
        if (saved.state == TodoState.TODO_STATE_SUGGESTED) {
            // 退回未決：還沒響過的不再排；完成與移除不刪，4 秒內復原跨過 07:30 時仍可補響。
            newDate?.let { q.deleteUnshownDueReminder(saved.todoId, it.toString()) }
            return
        }
        if (saved.state != TodoState.TODO_STATE_ADDED || newDate == null) return
        val state = if (clock.nowMs() < DueReminder.reminderAtMs(newDate, zone)) {
            DueReminderState.PENDING
        } else {
            DueReminderState.SKIPPED
        }
        q.insertDueReminderIfAbsent(
            todo_id = saved.todoId,
            due_date = newDate.toString(),
            state = state.name,
            updated_at = clock.nowMs(),
        )
    }

    private fun notifyTodosChanged() {
        todosChangedListener?.invoke()
    }

    fun todo(todoId: String): TodoCard? =
        q.selectTodoCard(todoId).executeAsOneOrNull()?.let { parseTodoOrNull(it.payload_json) }

    fun allTodos(): List<TodoCard> =
        q.selectTodoCards().executeAsList().mapNotNull { parseTodoOrNull(it.payload_json) }

    /** 單件待辦的變動（完成／復原／改期）：那一頁只訂閱這一列。 */
    fun todoFlow(todoId: String): Flow<TodoRow?> =
        q.selectTodoCard(todoId).asFlow().mapToOneOrNull(Dispatchers.IO)

    /** 過期未處理只算仍「已加入」的；期限日只存在 payload，日期比較在記憶體。 */
    fun overdueTodos(today: java.time.LocalDate, zone: java.time.ZoneId): List<TodoCard> = addedTodos()
        .filter { DueReminder.dueDateOf(it, zone)?.isBefore(today) == true }
        .sortedWith(compareBy({ it.due.dueDate }, { it.todoId }))

    // ---------------------------------------------------------------- 期限提醒紀錄

    private fun addedTodos(): List<TodoCard> =
        q.selectAddedTodoCards().executeAsList().mapNotNull { parseTodoOrNull(it.payload_json) }

    fun dueReminders(): List<DueReminderRecord> = q.selectDueReminders().executeAsList().map {
        DueReminderRecord(todoId = it.todo_id, dueDate = it.due_date, state = DueReminderState.valueOf(it.state))
    }

    fun putDueReminder(todoId: String, dueDate: String, state: DueReminderState) {
        // 同一個交易內查待辦所屬的這一場是否已標私人刪除：DueReminderCoordinator 先算好計畫才晚到寫入時丟掉。
        q.transaction {
            if (blockedTodo(todoId)) return@transaction
            q.insertDueReminder(todo_id = todoId, due_date = dueDate, state = state.name, updated_at = clock.nowMs())
        }
    }

    fun setDueReminderState(todoId: String, dueDate: String, state: DueReminderState) {
        q.transaction {
            if (blockedTodo(todoId)) return@transaction
            q.updateDueReminderState(state = state.name, updated_at = clock.nowMs(), todo_id = todoId, due_date = dueDate)
        }
    }

    /** 回執或衝突後需要補拉：先落地記號，GET 成功存妥後由 saveDraft 同交易清掉。 */
    fun markDraftNeedsRefresh(draftId: String) {
        setSetting("draft_needs_refresh:$draftId", "1")
    }

    /**
     * 放棄被拒絕的完成、卡片回到 preimage 時，若是今天 07:30 後才回來，今天不補響。
     * 使用者按的是放棄，不是 4 秒內的復原；卡片在 07:30 當下是完成，不該事後補一聲。
     */
    fun forgetPassedReminder(todoId: String) {
        val todo = todo(todoId) ?: return
        if (todo.state != TodoState.TODO_STATE_ADDED) return
        val date = DueReminder.dueDateOf(todo, zone()) ?: return
        if (clock.nowMs() >= DueReminder.reminderAtMs(date, zone())) {
            q.deleteUnshownDueReminder(todoId, date.toString())
        }
    }

    fun markDraftNeedsRefresh(write: LegacyWrite) {
        val draftId = when (write.route) {
            MutationRoute.LETTER_EDIT, MutationRoute.LETTER_ATTACHMENT -> letterDraftId(write.entityId)
            MutationRoute.PENDING_ANSWER -> pendingDraftId(write.entityId)
            MutationRoute.TODO_ACTION -> todoDraftId(write.entityId)
            MutationRoute.SUGGESTION_DECISION -> suggestionDraftId(write.entityId)
            MutationRoute.DRAFT_ASSIGN -> write.entityId
        }
        if (draftId != null) markDraftNeedsRefresh(draftId)
    }

    /** 回執成功、補拉失敗的草稿；下次 Worker／開 App 自己再試，不等使用者點開。 */
    fun pendingRefreshDraftIds(): List<String> {
        expirePrivateDeletions(clock.nowMs())
        return q.selectSettingKeysWithPrefix("draft_needs_refresh:").executeAsList()
            .map { it.removePrefix("draft_needs_refresh:") }
            .filterNot { blockedDraft(it) }
    }

    fun pending(draftId: String): List<PendingQuestion> =
        q.selectPendingQuestionsForDraft(draftId).executeAsList().map { parsePending(it.payload_json) }

    /** 一題一張卡（問題＋本機答案），同一次查詢；畫面、補拉與佇列快照滿同一張。 */
    fun pendingCards(draftId: String): List<PendingCard> =
        q.selectPendingQuestionsForDraft(draftId).executeAsList().map { PendingCard(parsePending(it.payload_json), it.local_answer) }

    fun pendingRows(draftId: String): List<PendingRow> = q.selectPendingQuestionsForDraft(draftId).executeAsList()

    fun pendingRow(pendingId: String): PendingRow? = q.selectPendingQuestion(pendingId).executeAsOneOrNull()

    /** A：這一題可確認的陳述（沒有就是 null）；畫面只拿這個值，不自己推。 */
    fun confirmableStatement(draftId: String, pendingId: String): String? {
        val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return null
        return com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(parseDraft(row.payload_json), pendingId)
    }

    fun pendingCard(pendingId: String): PendingCard? {
        val row = pendingRow(pendingId) ?: return null
        return PendingCard(parsePending(row.payload_json), row.local_answer)
    }

    fun savePending(card: PendingCard) {
        val pending = card.question
        if (blockedDraft(pending.draftId) || blockedIdentifier(pending.pendingId)) return
        q.insertPendingQuestion(
            pending_id = pending.pendingId,
            draft_id = pending.draftId,
            workspace_id = pending.workspaceId,
            question_key = pending.questionKey,
            status = pending.status.name,
            revision = pending.revision,
            local_answer = card.answer,
            payload_json = ProtoJson.write(pending),
        )
    }

    fun updatePending(card: PendingCard) {
        val pending = card.question
        if (blockedDraft(pending.draftId) || blockedIdentifier(pending.pendingId)) return
        // UPDATE 連 payload_json 一起換，不重插一列：待查順序照雲端草稿，不因補答跳到最後。
        q.updatePendingQuestionState(
            status = pending.status.name,
            revision = pending.revision,
            local_answer = card.answer,
            payload_json = ProtoJson.write(pending),
            pending_id = pending.pendingId,
        )
    }

    fun saveBrandFact(fact: BrandFact) {
        if (blockedIdentifier(fact.pendingId) || blockedIdentifier(fact.brandFactId)) return
        q.insertBrandFact(
            brand_fact_id = fact.brandFactId,
            workspace_id = fact.workspaceId,
            brand_id = fact.brandId,
            pending_id = fact.pendingId,
            text = fact.text,
            created_at = fact.createdAtOrNull?.toEpochMs() ?: clock.nowMs(),
        )
    }

    fun brandFacts(draftId: String): List<BrandFactRow> = q.selectBrandFactsForDraft(draftId).executeAsList()

    /**
     * 事實動作的回執寫回本機（票 #58）：同一筆事實可能在草稿 payload 與案子快照各一份，
     * 兩邊都要換成雲端那一版（確認時間、版本、稍後時間），否則品牌頁會拿舊的希望蓋回去。
     * 兩邊都沒有這一筆時什麼都不寫：下次補拉就會帶回來。
     *
     * 只改 payload 裡的事實欄位，不整份 [saveDraft]：草稿 payload 可能是舊的，
     * 而信稿、待辦、待查各自有自己的列（可能已經是比較新的版本），整份重存會把它們蓋回去。
     */
    fun saveBrandFactEverywhere(fact: BrandFact) {
        if (blockedIdentifier(fact.pendingId) || blockedIdentifier(fact.brandFactId)) return
        q.transaction {
            for (row in q.selectAllDrafts().executeAsList()) {
                val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: continue
                val current = draft.brandFactsList.firstOrNull { it.brandFactId == fact.brandFactId } ?: continue
                if (!replaces(current, fact)) continue
                val updated = draft.toBuilder()
                    .clearBrandFacts()
                    .addAllBrandFacts(
                        draft.brandFactsList.map { if (it.brandFactId == fact.brandFactId) fact else it },
                    )
                    .build()
                q.updateDraftBrandFacts(
                    brand_facts_json = updated.brandFactsList.joinToString(",") { ProtoJson.write(it) },
                    payload_json = ProtoJson.write(updated),
                    draft_id = row.draft_id,
                )
            }
            val dealId = fact.dealId.takeIf { it.isNotBlank() } ?: return@transaction
            val row = q.selectDealSnapshot(dealId).executeAsOneOrNull() ?: return@transaction
            val snapshot = runCatching {
                DealSnapshot.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
            }.getOrNull() ?: return@transaction
            val current = snapshot.factsList.firstOrNull { it.brandFactId == fact.brandFactId } ?: return@transaction
            if (!replaces(current, fact)) return@transaction
            val updated = snapshot.toBuilder()
                .clearFacts()
                .addAllFacts(snapshot.factsList.map { if (it.brandFactId == fact.brandFactId) fact else it })
                .build()
            q.updateDealSnapshotPayload(payload_json = ProtoJson.write(updated), deal_id = dealId)
        }
    }

    /** 過時的回執（舊版號）不能蓋掉新版：晚到的回應只能補上不比現在舊的那一版。 */
    private fun replaces(current: BrandFact, incoming: BrandFact): Boolean =
        incoming.revision >= current.revision

    fun saveSuggestion(suggestion: Suggestion) {
        val draftId = letter(suggestion.letterId)?.draftId ?: ""
        if (blockedIdentifier(suggestion.suggestionId) || blockedIdentifier(suggestion.letterId) ||
            (draftId.isNotBlank() && blockedDraft(draftId))
        ) {
            return
        }
        q.insertSuggestion(
            suggestion_id = suggestion.suggestionId,
            letter_id = suggestion.letterId,
            draft_id = draftId,
            state = suggestion.state.name,
            payload_json = ProtoJson.write(suggestion),
        )
    }

    /** 這份草稿底下的建議（每封信各自一筆）；畫面與「能不能按」都問這一份。 */
    fun suggestions(draftId: String): List<Suggestion> =
        q.selectSuggestionsForDraft(draftId).executeAsList().map {
            Suggestion.newBuilder().also { builder -> ProtoJson.parseInto(it.payload_json, builder) }.build()
        }


    fun suggestionsForLetter(letterId: String): List<Suggestion> =
        q.selectSuggestionsForLetter(letterId).executeAsList().map {
            Suggestion.newBuilder().also { builder -> ProtoJson.parseInto(it.payload_json, builder) }.build()
        }

    fun deleteSuggestion(suggestionId: String) {
        q.deleteSuggestion(suggestionId)
    }

    fun suggestion(suggestionId: String): Suggestion? =
        q.selectSuggestion(suggestionId).executeAsOneOrNull()?.let {
            Suggestion.newBuilder().also { builder -> ProtoJson.parseInto(it.payload_json, builder) }.build()
        }

    fun suggestionDraftId(suggestionId: String): String? = q.selectSuggestion(suggestionId).executeAsOneOrNull()?.draft_id

    fun letterDraftId(letterId: String): String? = q.selectLetter(letterId).executeAsOneOrNull()?.draft_id

    fun todoDraftId(todoId: String): String? = q.selectTodoCard(todoId).executeAsOneOrNull()?.draft_id

    fun pendingDraftId(pendingId: String): String? = q.selectPendingQuestion(pendingId).executeAsOneOrNull()?.draft_id

    // ---------------------------------------------------------------- 升級前的離線寫入舊列（只讀、送、刪）

    /**
     * 升級前留在佇列的舊列：只減不增。沒有任何 insert：唯一進來的方式是 3.sqm 把舊表原地改名。
     */
    fun legacyWrites(): List<LegacyWrite> = q.selectLegacyWrites().executeAsList().map { it.toLegacyWrite() }

    /** 同一個同步實體的變更：信稿、附件與對它的建議決定算同一組，嚴格照寫入順序。 */
    fun legacyWritesForSyncEntity(entityId: String): List<LegacyWrite> =
        legacyWrites().filter { syncEntityId(it) == entityId }

    fun syncEntityId(row: LegacyWrite): String =
        if (row.route == MutationRoute.SUGGESTION_DECISION) suggestion(row.entityId)?.letterId ?: row.entityId else row.entityId

    /** 同一個實體上的所有變更（含等待中與被拒絕）；重送與放棄都要看整組。 */
    fun legacyWritesForEntity(entityId: String): List<LegacyWrite> =
        q.selectLegacyWritesForEntity(entityId).executeAsList().map { it.toLegacyWrite() }

    fun legacyWrite(id: String): LegacyWrite? = q.selectLegacyWrite(id).executeAsOneOrNull()?.toLegacyWrite()

    fun deleteLegacyWrite(id: String) {
        q.deleteLegacyWrite(id)
    }

    /** 同一個實體、同一個意圖有了更新的變更：[rows] 裡較舊、被拒絕的就不用再處理。
     *  版本衝突是「這個實體停住」的記號，只能由使用者重試或放棄清掉。 */
    fun deleteSupersededRejections(entityId: String, rows: List<LegacyWrite>, route: MutationRoute, field: String) {
        for (row in rows) {
            if (row.entityId == entityId && row.route == route && row.field == field &&
                row.status == LegacyWriteStatus.REJECTED && row.lastError != MutationRejection.CODE_CONFLICT
            ) {
                deleteLegacyWrite(row.clientMutationId)
            }
        }
    }

    fun noteLegacyWriteAttempt(id: String, attempts: Int, error: String?) {
        q.noteLegacyWriteAttempt(attempts.toLong(), error, id)
    }

    /** 使用者按重試：同一個 client_mutation_id、同一個 rowid 原地解鎖；內容與 preimage 不動。 */
    fun resetLegacyWrite(id: String, notBefore: Long) {
        q.resetLegacyWrite(
            not_before = notBefore,
            status = LegacyWriteStatus.PENDING.name,
            client_mutation_id = id,
        )
    }

    /** 明確衝突後的使用者重試：同一列換新 id 原地解鎖；內容與 preimage 不動（base 照補拉後的 preimage）。 */
    fun retryLegacyWrite(id: String, newId: String, notBefore: Long) {
        q.retryLegacyWrite(
            new_id = newId,
            not_before = notBefore,
            status = LegacyWriteStatus.PENDING.name,
            client_mutation_id = id,
        )
    }

    fun updateLegacyWritePreImage(id: String, json: String) {
        q.updateLegacyWritePreImage(json, id)
    }

    /** 把「對版本與佇列的改動」放進同一個 SQLite 交易：重試與放棄都不會只做一半。 */
    fun transaction(block: () -> Unit) {
        q.transaction { block() }
    }

    fun <T> transactionResult(block: () -> T): T = q.transactionWithResult { block() }

    /** 被拒絕的舊列不刪（使用者的字還在），只標狀態與可顯示的原因類別。 */
    fun rejectLegacyWrite(id: String, reason: String) {
        q.rejectLegacyWrite(status = LegacyWriteStatus.REJECTED.name, last_error = reason, client_mutation_id = id)
    }

    fun insertReceipt(id: String, receiptJson: String, status: String, revision: Long, appliedAt: Long) {
        q.insertReceipt(id, receiptJson, status, revision, appliedAt)
    }

    fun receipt(id: String): ReceiptRow? = q.selectReceipt(id).executeAsOneOrNull()

    // ---------------------------------------------------------------- 和 Missy 的對話（票 #374）

    fun chatEntries(workspaceId: String): List<ChatEntry> =
        q.selectChatEntries(workspaceId).executeAsList().map { it.toEntry() }

    fun chatEntry(id: String): ChatEntry? = q.selectChatEntry(id).executeAsOneOrNull()?.toEntry()

    fun insertChatEntry(workspaceId: String, entry: ChatEntry, expiresAtMs: Long) {
        q.insertChatEntry(
            entry.id, workspaceId, entry.kind.name, entry.text, entry.card?.kind, entry.card?.id,
            entry.state.name, entry.actions, entry.createdAtMs, expiresAtMs,
        )
    }

    fun updateChatEntry(entry: ChatEntry) {
        q.updateChatEntry(entry.kind.name, entry.text, entry.state.name, entry.actions, entry.id)
    }

    fun deleteChatEntry(id: String) {
        q.deleteChatEntry(id)
    }

    fun deleteExpiredChatEntries(nowMs: Long) {
        q.deleteExpiredChatEntries(nowMs)
    }

    private fun Chat_entry.toEntry() = ChatEntry(
        id = entry_id,
        kind = ChatKind.valueOf(kind),
        text = text,
        state = ChatState.valueOf(state),
        card = if (card_kind != null && card_id != null) ChatCard(card_kind, card_id) else null,
        actions = actions,
        createdAtMs = created_at,
    )

    // ---------------------------------------------------------------- 設定與處理進度

    fun putSetting(key: String, value: String) {
        if (blockedSetting(key, value)) return
        q.putSetting(key, value)
    }

    /** 幾步寫入要嘛全進、要嘛全不進。 */
    fun <T> atomically(block: () -> T): T = q.transactionWithResult { block() }

    fun setting(key: String): String? = q.selectSetting(key).executeAsOneOrNull()

    fun settings(): Map<String, String> =
        q.selectAllSettings().executeAsList().associate { it.key to it.value_ }

    fun setSetting(key: String, value: String) {
        if (blockedSetting(key, value)) return
        q.putSetting(key, value)
    }

    fun clearSetting(key: String) {
        q.deleteSetting(key)
    }

    /** 票 #339：略過的通話不留處理進度。 */
    fun clearProcessing(recordingId: String) {
        q.deleteProcessingState(recordingId)
    }

    fun putProcessing(recordingId: String, phase: String, detail: String) {
        if (blockedRecording(recordingId)) return
        q.putProcessingState(recordingId, phase, detail, clock.nowMs())
    }

    fun processing(recordingId: String): ProcessingRow? = q.selectProcessingState(recordingId).executeAsOneOrNull()

    fun latestProcessing(): ProcessingRow? = q.selectLatestProcessingState().executeAsOneOrNull()

    // ---------------------------------------------------------------- proto JSON

    private fun parseDraft(json: String): Draft = Draft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun parseLetter(json: String): Letter = Letter.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun parseTodo(json: String): TodoCard {
        val todo = TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
        // 已加入的「稍後」時間到就等於沒設；不清狀態、不影響提醒。
        return if (
            todo.state == TodoState.TODO_STATE_ADDED &&
            todo.hasSnoozedUntil() &&
            !TodoSnooze.isSnoozing(todo, clock.nowMs())
        ) {
            todo.toBuilder().clearSnoozedUntil().build()
        } else {
            todo
        }
    }

    /** 一筆壞掉只丟那一筆：清單、提醒與單件頁面都照常，不讓整個帳號的待辦一起消失。 */
    private fun parseTodoOrNull(json: String): TodoCard? = runCatching { parseTodo(json) }.getOrNull()

    private fun parsePending(json: String): PendingQuestion =
        PendingQuestion.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun MutationRow.toLegacyWrite(): LegacyWrite = LegacyWrite(
        clientMutationId = client_mutation_id,
        entityId = entity_id,
        route = MutationRoute.valueOf(kind),
        field = field_,
        bodyJson = body_json,
        preImageJson = pre_image_json,
        status = LegacyWriteStatus.valueOf(status),
        lastError = last_error,
        attempts = attempts.toInt(),
        createdAt = created_at,
    )
}

/** 補拉在交易裡算好的結果：要存的整份草稿、卡片，以及成功時要一起清掉的記號。 */
data class PreparedDraft(
    val draft: Draft,
    val cards: Map<String, PendingCard> = emptyMap(),
    val clearSettingKey: String? = null,
    val markSettingKey: String? = null,
)
