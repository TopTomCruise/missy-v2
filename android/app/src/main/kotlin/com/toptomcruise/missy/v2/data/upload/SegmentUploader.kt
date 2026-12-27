package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TranscriptionFailure
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.UploadDraftContext
import com.toptomcruise.missy.v2.TranscriptSegment
import java.io.File

sealed class UploadOutcome {
    data class Transcribed(val text: String?, val lines: List<TranscriptSegment>) : UploadOutcome()
    /** 票 #486：雲端 202 已受理，背景轉錄中；不阻塞等逐字稿。 */
    data object Accepted : UploadOutcome()
    data class Failed(val failure: String, val retryable: Boolean) : UploadOutcome()
}

/** 首次 + 2 次自動重試＝3 次都失敗才問使用者（示意稿 C3 預設）。 */
object UploadRetry {
    const val MAX_ATTEMPTS = 3

    fun canRetry(attempts: Int): Boolean = attempts < MAX_ATTEMPTS
}

/**
 * 每段都帶 x-local-digest、時間範圍與「記住的詞」；回應的逐字稿與講者分段只落手機。
 * 詞彙從最近記住的開始取，編碼後永不超過 8 KB。
 */
class SegmentUploader(
    private val api: CloudApi,
    private val terms: () -> List<com.toptomcruise.missy.v2.RememberedTerm>,
) {
    suspend fun upload(segment: Recording_segment, draftContext: UploadDraftContext? = null): UploadOutcome {
        val file = File(segment.file_path)
        if (!file.isFile) {
            // 音檔被清掉或搬走：不要再送空白音訊，直接標失敗讓使用者選略過（D4 留洞）。
            return UploadOutcome.Failed(FAILURE_UNREADABLE, retryable = false)
        }
        val header = com.toptomcruise.missy.v2.data.terms.RememberedTermsCodec.encode(terms())
        return try {
            val response = api.uploadSegment(
                recordingId = segment.recording_id,
                index = segment.idx.toInt(),
                audio = file.readBytes(),
                startMs = segment.start_ms,
                endMs = segment.end_ms,
                localDigest = segment.local_digest,
                rememberedTermsHeader = header,
                draftContext = draftContext,
            )
            when (response.segment.state) {
                SegmentState.SEGMENT_STATE_TRANSCRIBED -> UploadOutcome.Transcribed(
                    text = response.text.ifEmpty { null },
                    lines = response.segmentsList,
                )
                SegmentState.SEGMENT_STATE_UPLOADED -> UploadOutcome.Accepted
                else -> {
                    val unreadable = response.segment.failure == TranscriptionFailure.TRANSCRIPTION_FAILURE_AUDIO_UNREADABLE
                    UploadOutcome.Failed(
                        failure = if (unreadable) FAILURE_UNREADABLE else FAILURE_UPSTREAM,
                        retryable = !unreadable,
                    )
                }
            }
        } catch (error: ApiException) {
            if (error.isUnauthorized) throw error
            UploadOutcome.Failed(error.code, retryable = error.retryable)
        }
    }

    companion object {
        const val FAILURE_UNREADABLE = "TRANSCRIPTION_FAILURE_AUDIO_UNREADABLE"
        const val FAILURE_UPSTREAM = "TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE"
    }
}
