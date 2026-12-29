package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TranscriptionFailure
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.data.contact.CallPrefillRules
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.db.TranscriptLineInput
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.judgement.CallJudgementRunner
import com.toptomcruise.missy.v2.data.judgement.CallJudgementStep
import com.toptomcruise.missy.v2.data.judgement.CallSkipMode
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.UploadDraftContext
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.timeRange

sealed class ProcessOutcome {
    data class Ready(val draft: Draft) : ProcessOutcome()
    data object Retry : ProcessOutcome()
    /** 票 #487：雲端還在背景轉錄／整理，不是失敗；背景工作要再排一次拉回。 */
    data object Pending : ProcessOutcome()
    data class Failed(val phase: String, val detail: String) : ProcessOutcome()
    data object NothingToDo : ProcessOutcome()
}

/** 票 #503：使用者對失敗段按重試或略過，只有雲端明確受理才改本機狀態。 */
sealed class SegmentActionOutcome {
    data object Accepted : SegmentActionOutcome()
    data object Offline : SegmentActionOutcome()
    data object Failed : SegmentActionOutcome()
}

/**
 * C1～C8 的資料推進：逐段上傳 → 本機組正式逐字稿 → 送雲端整理成草稿。
 * 網路錯與 5xx 交給 WorkManager 指數退避重試；每段仍最多 3 次（C3 才問使用者）。
 */
class ProcessingCoordinator(
    private val vault: Vault,
    private val api: CloudApi,
    private val uploader: SegmentUploader,
    private val clock: Clock = Clock.System,
    private val timezone: () -> String = { java.time.ZoneId.systemDefault().id },
    private val onDraftReady: (Draft) -> Unit = {},
    /** 票 #233：判斷前先看目前有沒有網路；沒網路直接記 NETWORK，不拖慢既有上傳重試。 */
    online: () -> Boolean = { true },
    judgementLog: (CallJudgementOutcome) -> Unit = {},
    /** 票 #339：判成私人要略過還是只標記。 */
    skipMode: CallSkipMode = CallSkipMode.CURRENT,
) {
    private val judgement = CallJudgementRunner(vault, api, clock, online, judgementLog, skipMode)
    private val draftRounds = DraftRounds(vault, clock)

    /** 票 #232：草稿剛落地時通知資料層套用本機通話配對（不擋整理流程）。 */
    var draftReadyObserver: ((Draft) -> Unit)? = null

    /** 票 #486：上傳進度回呼（已處理段數、總段數），Worker 拿它更新前景通知。 */
    var uploadProgressObserver: (suspend (Int, Int) -> Unit)? = null

    suspend fun process(recordingId: String): ProcessOutcome {
        val session = vault.session(recordingId) ?: return ProcessOutcome.NothingToDo
        // 票 #233：已標成私人刪除的場次不再上傳或重建草稿。
        if (vault.isRecordingDraftDeleted(recordingId)) return ProcessOutcome.NothingToDo
        // 票 #339：略過中的通話一段都不送，除非使用者按了「這是業務通話」。
        if (vault.callSkips.isHeld(recordingId)) return ProcessOutcome.NothingToDo
        // 票 #402：自動重試用完就停在失敗，等使用者按「再試一次」；背景工作被系統重跑也不再打雲端。
        val priorProcessing = vault.processing(recordingId)
        val gaveUp = priorProcessing?.takeIf { it.phase == PHASE_FAILED && draftRounds.exhausted(recordingId) }
        if (gaveUp != null && vault.draftForRecording(recordingId) == null) {
            return ProcessOutcome.Failed(PHASE_FAILED, gaveUp.detail)
        }
        var rescuing = vault.callSkips.isRescuing(recordingId)
        if (rescuing && !vault.isCallAudioAvailable(recordingId, clock.nowMs())) {
            // 等網路時原音到期了：救不回來，留在略過清單當紀錄。
            vault.callSkips.cancelRescue(recordingId)
            return ProcessOutcome.NothingToDo
        }
        // 票 #233：助手交來的通話在轉逐字稿前先判斷（已存聯絡人已在收件時記好，直接沿用）。
        // 失敗類別也算結果，重試只照既有上傳重試，不重複判斷、不擋整理。
        if (vault.isHandoffRecording(recordingId)) {
            if (vault.callJudgement(recordingId) == null) vault.putProcessing(recordingId, PHASE_JUDGING, "")
            when (judgement.ensureJudged(recordingId)) {
                CallJudgementStep.Retry -> {
                    vault.putProcessing(recordingId, PHASE_JUDGING, "retrying")
                    return ProcessOutcome.Retry
                }
                is CallJudgementStep.Decided -> Unit
            }
            if (vault.callSkips.isHeld(recordingId)) {
                vault.clearProcessing(recordingId)
                return ProcessOutcome.NothingToDo
            }
        }
        val confirmedDealId = com.toptomcruise.missy.v2.data.prep.MeetingMappingStore(vault)
            .resolveByKey(session.meeting_id)?.dealId.orEmpty()
        val draftContext = draftContextFor(recordingId, session, confirmedDealId)
        vault.putProcessing(recordingId, PHASE_UPLOADING, "")
        var retry = false
        val initialSegments = vault.segments(recordingId)
        val progressTotal = initialSegments.size
        var progressDone = 0
        for (segment in initialSegments) {
            when (segment.state) {
                PHASE_TRANSCRIBED, PHASE_SKIPPED, PHASE_UPLOADED -> continue
                PHASE_FAILED -> continue
            }
            val outcome = uploader.upload(segment, draftContext)
            progressDone += 1
            uploadProgressObserver?.invoke(progressDone, progressTotal)
            if (rescuing && !willRetry(outcome, segment.attempts.toInt() + 1)) {
                // 雲端回覆了（成功或確定失敗）：離開略過清單，接著照一般整理的畫面走。
                vault.callSkips.remove(recordingId)
                rescuing = false
            }
            when (outcome) {
                is UploadOutcome.Transcribed -> vault.replaceSegmentTranscript(
                    recordingId = recordingId,
                    segmentIndex = segment.idx.toInt(),
                    lines = outcome.lines.map {
                        TranscriptLineInput(
                            speakerLabel = it.speakerLabel,
                            startMs = it.startMs,
                            endMs = it.endMs,
                            text = it.text,
                        )
                    },
                    state = PHASE_TRANSCRIBED,
                    attempts = segment.attempts.toInt() + 1,
                    failure = null,
                    transcribedAt = clock.nowMs(),
                    audioRemoved = segment.audio_removed == 1L,
                )
                UploadOutcome.Accepted -> {
                    // 票 #486：雲端 202 已受理就標 uploaded，不留在 local 重送，也不等轉錄完成。
                    vault.setSetting(ASYNC_KEY_PREFIX + recordingId, "1")
                    vault.clearSetting(CONFIRM_KEY_PREFIX + recordingId)
                    vault.updateSegment(
                        recordingId = recordingId,
                        index = segment.idx.toInt(),
                        state = PHASE_UPLOADED,
                        attempts = segment.attempts.toInt() + 1,
                        failure = null,
                        transcribedAt = null,
                        audioRemoved = segment.audio_removed == 1L,
                    )
                }
                is UploadOutcome.Failed -> {
                    val attempts = segment.attempts.toInt() + 1
                    if (willRetry(outcome, attempts)) {
                        vault.updateSegment(
                            recordingId = recordingId,
                            index = segment.idx.toInt(),
                            state = PHASE_LOCAL,
                            attempts = attempts,
                            failure = outcome.failure,
                            transcribedAt = null,
                            audioRemoved = segment.audio_removed == 1L,
                        )
                        retry = true
                    } else {
                        vault.updateSegment(
                            recordingId = recordingId,
                            index = segment.idx.toInt(),
                            state = PHASE_FAILED,
                            attempts = attempts,
                            failure = outcome.failure,
                            transcribedAt = null,
                            audioRemoved = segment.audio_removed == 1L,
                        )
                    }
                }
            }
        }
        // 重新讀一次：這一輪跑的時候使用者可能把某一段按回待傳（開始時抓的清單看不到它）。
        val segments = vault.segments(recordingId)
        // 沒有段落可送（早就轉完）時也一樣算開始整理了。
        if (rescuing && !retry) vault.callSkips.remove(recordingId)
        val failed = segments.any { it.state == PHASE_FAILED }
        val pending = segments.any { it.state == PHASE_LOCAL }
        val uploaded = segments.any { it.state == PHASE_UPLOADED }
        val async = vault.setting(ASYNC_KEY_PREFIX + recordingId) == "1"
        writeMeta(recordingId, segments, session.duration_ms)
        if (retry) {
            vault.putProcessing(recordingId, PHASE_UPLOADING, "retrying")
            return ProcessOutcome.Retry
        }
        if (pending) {
            // 這一輪的清單是開始時抓的，看不到剛被按回待傳的那一段：這一輪到這裡就好（那個人已經排了新工作），
            // 不拿缺段的逐字稿去產生草稿。
            if (failed) {
                vault.putProcessing(recordingId, PHASE_FAILED, SEGMENT_FAILED)
            } else {
                vault.putProcessing(recordingId, PHASE_UPLOADING, "retrying")
            }
            return ProcessOutcome.NothingToDo
        }
        if (failed) {
            // C3：等使用者選「重試這段」或「略過這段繼續」；不要自動送一份缺段的草稿。
            vault.putProcessing(recordingId, PHASE_FAILED, SEGMENT_FAILED)
            return ProcessOutcome.Failed(PHASE_FAILED, SEGMENT_FAILED)
        }
        vault.draftForRecording(recordingId)?.let { existing ->
            if (async && vault.setting(CONFIRM_KEY_PREFIX + recordingId) != "1") {
                // 草稿已存本機但上次確認沒成功（或還沒確認）：再拉一次確認雲端清暫存。
                if (draftRounds.exhausted(recordingId)) {
                    return ProcessOutcome.Failed(PHASE_FAILED, priorProcessing?.takeIf { it.phase == PHASE_FAILED }?.detail ?: "confirm_failed")
                }
                return pullCloud(recordingId, segments, session.duration_ms)
            }
            vault.putProcessing(recordingId, PHASE_READY, existing.draft_id)
            return ProcessOutcome.Ready(vault.draft(existing.draft_id))
        }

        // 票 #486：全部段已 202 受理（或已轉好但草稿還沒拉）就拉一次雲端結果；單次查詢不阻塞等轉錄。
        if (uploaded || async) {
            return pullCloud(recordingId, segments, session.duration_ms)
        }

        draftRounds.begin(recordingId)
        vault.putProcessing(recordingId, PHASE_DRAFTING, "")
        val transcript = draftTranscript(recordingId)
        if (transcript.isEmpty()) {
            vault.putProcessing(recordingId, PHASE_FAILED, DRAFT_EMPTY_TRANSCRIPT)
            return ProcessOutcome.Failed(PHASE_FAILED, DRAFT_EMPTY_TRANSCRIPT)
        }
        return try {
            val draft = api.createDraft(
                recordingId = recordingId,
                brandId = session.brand_id,
                transcript = transcript,
                startedAtMs = session.started_at,
                timezone = timezone(),
                durationMs = session.duration_ms,
                segmentCount = segments.size,
                missingRanges = missingRanges(recordingId, segments),
                rememberedTerms = rememberedTermsForDraft(),
                revokePrivateDeletionId = vault.cloudDeletions.revocation(recordingId),
                dealId = confirmedDealId,
                source = draftContext.source,
                counterpartLineName = draftContext.counterpartLineName,
            )
            vault.saveDraft(draft)
            draftRounds.reset(recordingId)
            vault.putProcessing(recordingId, PHASE_READY, draft.draftId)
            onDraftReady(draft)
            runCatching { draftReadyObserver?.invoke(draft) }
            ProcessOutcome.Ready(draft)
        } catch (error: ApiException) {
            if (error.isUnauthorized) throw error
            if (error.isQuota) {
                draftRounds.restartClock(recordingId)
                vault.putProcessing(recordingId, PHASE_QUOTA, error.resetsAt ?: "")
                ProcessOutcome.Failed(PHASE_QUOTA, error.resetsAt ?: "")
            } else if (error.retryable) {
                draftNotReady(recordingId, error)
            } else {
                vault.putProcessing(recordingId, PHASE_FAILED, error.code)
                ProcessOutcome.Failed(PHASE_FAILED, error.code)
            }
        }
    }

    /** 票 #486：一次拉回查詢。草稿與逐字稿都落本機後才確認，雲端才清暫存正文。 */
    private suspend fun pullCloud(
        recordingId: String,
        segments: List<com.toptomcruise.missy.v2.data.db.Recording_segment>,
        durationMs: Long,
    ): ProcessOutcome {
        val retryRequested = vault.setting(RETRY_KEY_PREFIX + recordingId) == "1"
        return try {
            val pulled = api.pullTranscription(recordingId, retryRequested)
            if (retryRequested) vault.clearSetting(RETRY_KEY_PREFIX + recordingId)
            // 失敗／過期優先：就算雲端還留著草稿編號，也不能跳過 EXPIRED 直接當 Ready。
            if (pulled.state == com.toptomcruise.missy.v2.TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED) {
                val job = try {
                    api.transcription(recordingId)
                } catch (error: ApiException) {
                    if (error.isUnauthorized) throw error
                    if (error.retryable) {
                        vault.putProcessing(recordingId, PHASE_UPLOADING, error.code)
                        return ProcessOutcome.Retry
                    }
                    null
                }
                if (job != null) applyCloudJobStates(recordingId, job)
                if (vault.segments(recordingId).any { it.state == PHASE_FAILED }) {
                    // 票 #503：讓原本的「第 N 段轉不出來」卡片指出是哪一段，等使用者選重試或略過。
                    writeMeta(recordingId, vault.segments(recordingId), durationMs)
                    vault.putProcessing(recordingId, PHASE_FAILED, SEGMENT_FAILED)
                    return ProcessOutcome.Failed(PHASE_FAILED, SEGMENT_FAILED)
                }
                if (pulled.failure == TranscriptionFailure.TRANSCRIPTION_FAILURE_EMPTY_TRANSCRIPT) {
                    vault.putProcessing(recordingId, PHASE_FAILED, DRAFT_EMPTY_TRANSCRIPT)
                    return ProcessOutcome.Failed(PHASE_FAILED, DRAFT_EMPTY_TRANSCRIPT)
                }
                val detail = if (pulled.failure != TranscriptionFailure.TRANSCRIPTION_FAILURE_UNSPECIFIED) {
                    pulled.failure.name
                } else {
                    "transcription_failed"
                }
                vault.putProcessing(recordingId, PHASE_FAILED, detail)
                return ProcessOutcome.Failed(PHASE_FAILED, detail)
            }
            if (pulled.state == com.toptomcruise.missy.v2.TranscriptionJobState.TRANSCRIPTION_JOB_STATE_EXPIRED) {
                // 上次確認沒送到、雲端就自己到期清掉了：草稿與逐字稿早已落本機，不算失敗。
                vault.draftForRecording(recordingId)?.let { saved ->
                    return finishPulled(recordingId, vault.draft(saved.draft_id), durationMs)
                }
                vault.putProcessing(recordingId, PHASE_FAILED, "transcription_expired")
                return ProcessOutcome.Failed(PHASE_FAILED, "transcription_expired")
            }
            if (pulled.draftId.isNotEmpty()) {
                val indices = mutableListOf<Int>()
                for (transcript in pulled.transcriptsList) {
                    val index = transcript.index
                    val segment = vault.segment(recordingId, index) ?: continue
                    val lines = transcript.segmentsList.map {
                        TranscriptLineInput(
                            speakerLabel = it.speakerLabel,
                            startMs = it.startMs,
                            endMs = it.endMs,
                            text = it.text,
                        )
                    }.ifEmpty {
                        if (transcript.text.isEmpty()) emptyList() else listOf(
                            TranscriptLineInput(
                                speakerLabel = "講者 1",
                                startMs = segment.start_ms,
                                endMs = segment.end_ms,
                                text = transcript.text,
                            ),
                        )
                    }
                    if (lines.isNotEmpty()) {
                        vault.replaceSegmentTranscript(
                            recordingId = recordingId,
                            segmentIndex = index,
                            lines = lines,
                            state = PHASE_TRANSCRIBED,
                            attempts = segment.attempts.toInt(),
                            failure = null,
                            transcribedAt = clock.nowMs(),
                            audioRemoved = segment.audio_removed == 1L,
                        )
                        indices += index
                    }
                }
                // 先把雲端草稿存進本機，再確認清雲端暫存逐字稿（回應遺失時重拉仍拿得到同一份）。
                val draft = api.getDraft(pulled.draftId)
                vault.saveDraft(draft)
                try {
                    api.confirmTranscription(recordingId, pulled.draftId, indices)
                } catch (error: ApiException) {
                    // 409＝雲端這場已經結束（例如剛好過期），暫存由雲端自己清；本機已存好，不重送也不算失敗。
                    if (error.status != 409) throw error
                }
                return finishPulled(recordingId, draft, durationMs)
            }
            // 背景還在轉錄／整理：這一輪先收工，不佔著連線等；背景工作稍後再拉，收到門鈴也會立刻拉。
            vault.putProcessing(recordingId, PHASE_UPLOADING, "processing")
            ProcessOutcome.Pending
        } catch (error: ApiException) {
            if (error.isUnauthorized) throw error
            if (error.isQuota) {
                draftRounds.restartClock(recordingId)
                vault.putProcessing(recordingId, PHASE_QUOTA, error.resetsAt ?: "")
                ProcessOutcome.Failed(PHASE_QUOTA, error.resetsAt ?: "")
            } else if (error.retryable) {
                if (draftRounds.countFailure(recordingId)) {
                    vault.putProcessing(recordingId, PHASE_FAILED, error.code)
                    ProcessOutcome.Failed(PHASE_FAILED, error.code)
                } else {
                    vault.putProcessing(recordingId, PHASE_UPLOADING, error.code)
                    ProcessOutcome.Retry
                }
            } else {
                vault.putProcessing(recordingId, PHASE_FAILED, error.code)
                ProcessOutcome.Failed(PHASE_FAILED, error.code)
            }
        }
    }

    /** 草稿與逐字稿都已落本機、雲端暫存也確認清掉（或雲端自己到期清掉）後的收尾。 */
    private fun finishPulled(recordingId: String, draft: Draft, durationMs: Long): ProcessOutcome {
        vault.setSetting(CONFIRM_KEY_PREFIX + recordingId, "1")
        writeMeta(recordingId, vault.segments(recordingId), durationMs)
        draftRounds.reset(recordingId)
        vault.putProcessing(recordingId, PHASE_READY, draft.draftId)
        onDraftReady(draft)
        runCatching { draftReadyObserver?.invoke(draft) }
        return ProcessOutcome.Ready(draft)
    }

    /** 雲端回覆失敗（5xx）才算一輪；斷網、沒回覆、還在處理照舊等。 */
    private fun draftNotReady(recordingId: String, error: ApiException): ProcessOutcome = vault.atomically {
        if (error.status >= 500 && draftRounds.countFailure(recordingId)) {
            vault.putProcessing(recordingId, PHASE_FAILED, error.code)
            ProcessOutcome.Failed(PHASE_FAILED, error.code)
        } else {
            vault.putProcessing(recordingId, PHASE_DRAFTING, error.code)
            ProcessOutcome.Retry
        }
    }

    private fun willRetry(outcome: UploadOutcome, attempts: Int): Boolean =
        outcome is UploadOutcome.Failed && outcome.retryable && UploadRetry.canRetry(attempts)

    /** 「再試一次」：次數歸零；停在失敗的那一場馬上改回整理中，沒網路時背景工作排著等。 */
    fun retryDraft(recordingId: String) = vault.atomically {
        draftRounds.reset(recordingId)
        if (vault.processing(recordingId)?.phase == PHASE_FAILED && vault.draftForRecording(recordingId) == null &&
            vault.segments(recordingId).none { it.state == PHASE_FAILED }
        ) {
            // 票 #486：只有使用者按「再試一次」才記下這一次重試，下一次 pull 帶給雲端重跑一次失敗的草稿。
            vault.setSetting(RETRY_KEY_PREFIX + recordingId, "1")
            vault.putProcessing(recordingId, PHASE_DRAFTING, "")
        }
    }

    fun draftingSlow(recordingId: String): Boolean = draftRounds.slow(recordingId)

    /** 票 #486：背景工作重試次數用完（網路／逾時連續失敗）就明確停在失敗，不再讓系統退避到 5 小時。 */
    fun failRetriesExhausted(recordingId: String) {
        if (vault.draftForRecording(recordingId) != null) return
        if (vault.processing(recordingId)?.phase != PHASE_READY) {
            vault.putProcessing(recordingId, PHASE_FAILED, RETRY_LIMIT)
        }
    }

    /** 票 #503：重試只重送這一份音檔，等雲端受理才改成本機已上傳；斷網／失敗保留原失敗卡片。 */
    suspend fun retrySegment(recordingId: String, index: Int): SegmentActionOutcome {
        val segment = vault.segment(recordingId, index) ?: return SegmentActionOutcome.Failed
        if (segment.state != PHASE_FAILED) return SegmentActionOutcome.Accepted
        val session = vault.session(recordingId) ?: return SegmentActionOutcome.Failed
        val confirmedDealId = com.toptomcruise.missy.v2.data.prep.MeetingMappingStore(vault)
            .resolveByKey(session.meeting_id)?.dealId.orEmpty()
        val outcome = try {
            uploader.upload(segment, draftContextFor(recordingId, session, confirmedDealId))
        } catch (error: ApiException) {
            if (error.isUnauthorized) throw error
            return if (error.code == ApiException.CODE_NETWORK) SegmentActionOutcome.Offline else SegmentActionOutcome.Failed
        }
        return when (outcome) {
            is UploadOutcome.Accepted -> {
                vault.setSetting(ASYNC_KEY_PREFIX + recordingId, "1")
                vault.clearSetting(CONFIRM_KEY_PREFIX + recordingId)
                vault.updateSegment(
                    recordingId = recordingId,
                    index = index,
                    state = PHASE_UPLOADED,
                    attempts = segment.attempts.toInt() + 1,
                    failure = null,
                    transcribedAt = null,
                    audioRemoved = segment.audio_removed == 1L,
                )
                vault.putProcessing(recordingId, PHASE_UPLOADING, "processing")
                SegmentActionOutcome.Accepted
            }
            is UploadOutcome.Transcribed -> {
                vault.replaceSegmentTranscript(
                    recordingId = recordingId,
                    segmentIndex = index,
                    lines = outcome.lines.map {
                        TranscriptLineInput(
                            speakerLabel = it.speakerLabel,
                            startMs = it.startMs,
                            endMs = it.endMs,
                            text = it.text,
                        )
                    },
                    state = PHASE_TRANSCRIBED,
                    attempts = segment.attempts.toInt() + 1,
                    failure = null,
                    transcribedAt = clock.nowMs(),
                    audioRemoved = segment.audio_removed == 1L,
                )
                vault.putProcessing(recordingId, PHASE_UPLOADING, "")
                SegmentActionOutcome.Accepted
            }
            is UploadOutcome.Failed ->
                if (outcome.failure == ApiException.CODE_NETWORK) SegmentActionOutcome.Offline else SegmentActionOutcome.Failed
        }
    }

    /** 票 #503：略過要雲端也記成 SKIPPED 才算數；晚到的結果守門在雲端，手機只照回覆更新。 */
    suspend fun skipSegment(recordingId: String, index: Int): SegmentActionOutcome {
        val segment = vault.segment(recordingId, index) ?: return SegmentActionOutcome.Failed
        if (segment.state == PHASE_SKIPPED) return SegmentActionOutcome.Accepted
        val job = try {
            api.skipSegment(recordingId, index)
        } catch (error: ApiException) {
            if (error.isUnauthorized) throw error
            return if (error.code == ApiException.CODE_NETWORK) SegmentActionOutcome.Offline else SegmentActionOutcome.Failed
        }
        val cloudSegment = job.segmentsList.firstOrNull { it.index == index }
        if (cloudSegment?.state != SegmentState.SEGMENT_STATE_SKIPPED) return SegmentActionOutcome.Failed
        applyCloudJobStates(recordingId, job)
        if (vault.segment(recordingId, index)?.state != PHASE_SKIPPED) {
            vault.updateSegment(
                recordingId = recordingId,
                index = index,
                state = PHASE_SKIPPED,
                attempts = segment.attempts.toInt(),
                failure = segment.failure,
                transcribedAt = null,
                audioRemoved = segment.audio_removed == 1L,
            )
        }
        val segments = vault.segments(recordingId)
        writeMeta(recordingId, segments, vault.session(recordingId)?.duration_ms ?: 0)
        val failed = segments.any { it.state == PHASE_FAILED }
        vault.putProcessing(
            recordingId,
            if (failed) PHASE_FAILED else PHASE_UPLOADING,
            if (failed) SEGMENT_FAILED else "processing",
        )
        return SegmentActionOutcome.Accepted
    }

    private fun draftContextFor(
        recordingId: String,
        session: com.toptomcruise.missy.v2.data.db.Recording_session,
        dealId: String,
    ): UploadDraftContext {
        val match = vault.localCallMatch(recordingId)
        val source = when (match?.source) {
            CallSource.PHONE_CALL -> "phone_call"
            CallSource.LINE_CALL -> "line_call"
            null -> ""
        }
        val lineName = CallPrefillRules.lineNameForDraftRequest(
            match = match,
            judgementOutcome = vault.callJudgement(recordingId)?.result,
            draftDeleted = vault.isRecordingDraftDeleted(recordingId),
            skipHeld = vault.callSkips.isHeld(recordingId),
        ).orEmpty()
        return UploadDraftContext(
            startedAtMs = session.started_at,
            timezone = timezone(),
            durationMs = session.duration_ms,
            segmentCount = vault.segments(recordingId).size,
            brandId = session.brand_id,
            dealId = dealId,
            source = source,
            counterpartLineName = lineName,
        )
    }

    /** 雲端回每段狀態時同步到本機；已略過的段是最終決定， stale 回覆不能再改回來。 */
    private fun applyCloudJobStates(recordingId: String, job: TranscriptionJob) {
        val local = vault.segments(recordingId).associateBy { it.idx.toInt() }
        for (remote in job.segmentsList) {
            val segment = local[remote.index] ?: continue
            val target = when (remote.state) {
                SegmentState.SEGMENT_STATE_FAILED -> PHASE_FAILED
                SegmentState.SEGMENT_STATE_SKIPPED -> PHASE_SKIPPED
                SegmentState.SEGMENT_STATE_TRANSCRIBED -> PHASE_TRANSCRIBED
                SegmentState.SEGMENT_STATE_UPLOADED -> PHASE_UPLOADED
                else -> continue
            }
            if (segment.state == PHASE_SKIPPED && target != PHASE_SKIPPED) continue
            val failure = if (remote.state == SegmentState.SEGMENT_STATE_FAILED &&
                remote.failure != TranscriptionFailure.TRANSCRIPTION_FAILURE_UNSPECIFIED
            ) {
                remote.failure.name
            } else {
                null
            }
            if (segment.state == target && segment.failure == failure) continue
            vault.updateSegment(
                recordingId = recordingId,
                index = remote.index,
                state = target,
                attempts = remote.attempts.toInt(),
                failure = failure,
                transcribedAt = if (target == PHASE_TRANSCRIBED) segment.transcribed_at ?: clock.nowMs() else null,
                audioRemoved = segment.audio_removed == 1L,
            )
        }
    }

    /** 目前已記住的詞只帶正確寫法（詞表只在手機）；最近記住的先，最多 200 個。 */
    private fun rememberedTermsForDraft(): List<String> =
        vault.rememberedTerms().asSequence()
            .map { it.replacement.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_REMEMBERED_TERMS_IN_DRAFT)
            .toList()

    /** 逐字稿的唯一真相在手機：送講者（使用者改過的名字）＋時間＋原話，行號由雲端依序產生。 */
    private fun draftTranscript(recordingId: String): List<TranscriptSegment> =
        vault.transcriptLines(recordingId).map { line ->
            TranscriptSegment.newBuilder()
                .setSpeakerLabel(line.speaker_label)
                .setStartMs(line.start_ms)
                .setEndMs(line.end_ms)
                .setText(line.text)
                .build()
        }

    private fun writeMeta(recordingId: String, segments: List<com.toptomcruise.missy.v2.data.db.Recording_segment>, durationMs: Long) {
        vault.saveTranscriptMeta(
            recordingId = recordingId,
            durationMs = durationMs,
            segmentCount = segments.size,
            missingRanges = missingRanges(recordingId, segments).joinToString(",") { "${it.startMs}:${it.endMs}" },
            completedAt = clock.nowMs(),
        )
    }

    /**
     * 略過或缺字（雲端已轉過但正文拿不回來）的段落都要留洞，D4 才有虛線框。
     * 用「這一段有沒有逐字行」判斷，而不是只看狀態，才不會把拿不回來的正文當成有內容。
     */
    private fun missingRanges(
        recordingId: String,
        segments: List<com.toptomcruise.missy.v2.data.db.Recording_segment>,
    ): List<TimeRange> {
        val covered = vault.transcriptLines(recordingId).map { it.segment_index }.toSet()
        return segments.filter { it.state == PHASE_SKIPPED || it.idx !in covered }
            .map { timeRange { startMs = it.start_ms; endMs = it.end_ms } }
    }

    companion object {
        const val PHASE_LOCAL = "SEGMENT_STATE_LOCAL"
        const val PHASE_UPLOADED = "SEGMENT_STATE_UPLOADED"
        const val ASYNC_KEY_PREFIX = "cloud_async:"
        const val CONFIRM_KEY_PREFIX = "cloud_confirm:"
        const val RETRY_KEY_PREFIX = "cloud_retry:"
        const val PHASE_TRANSCRIBED = "SEGMENT_STATE_TRANSCRIBED"
        const val PHASE_FAILED = "SEGMENT_STATE_FAILED"
        const val PHASE_SKIPPED = "SEGMENT_STATE_SKIPPED"
        const val PHASE_JUDGING = "JUDGING"
        const val PHASE_UPLOADING = "UPLOADING"
        const val PHASE_DRAFTING = "DRAFTING"
        const val PHASE_READY = "READY"
        const val PHASE_QUOTA = "QUOTA"
        const val SEGMENT_FAILED = "segment_failed"
        const val MAX_REMEMBERED_TERMS_IN_DRAFT = 200
        const val DRAFT_EMPTY_TRANSCRIPT = "empty_transcript"
        const val RETRY_LIMIT = "retry_limit"

        /** 票 #535：整場沒有人說話的結果（不是失敗待重試，也不是還在轉）。 */
        fun isSilentRecording(phase: String?, detail: String?, hasDraft: Boolean, hasFailedSegment: Boolean): Boolean =
            phase == PHASE_FAILED && detail == DRAFT_EMPTY_TRANSCRIPT && !hasDraft && !hasFailedSegment
        const val MAX_WORKER_ATTEMPTS = 5
        /** 雲端仍在轉錄／整理時的背景補拉上限（線性退避 30 秒起，足夠等過轉錄 30 分鐘與草稿重試）。 */
        const val MAX_PENDING_ATTEMPTS = 20
    }
}
