package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.localSourceRef

/**
 * E1～E4 只能由手機判斷（local_source.proto）：雲端不知道這台手機上還有沒有音檔。
 * 判斷順序：不是原錄音手機 → 換手機；音檔在 → 可播放；逐字稿在 → 只剩字；都沒有 → 只剩結構化筆記。
 */
object SourcePanel {
    data class Result(
        val availability: SourceAvailability,
        val expiresAtMs: Long?,
        val excerpt: String,
    )

    fun resolve(
        ref: LocalSourceRef,
        currentDeviceId: String,
        audioExists: Boolean,
        transcriptExists: Boolean,
        audioExpiresAtMs: Long?,
        transcriptExpiresAtMs: Long?,
        nowMs: Long,
    ): Result {
        if (ref.deviceId.isNotEmpty() && ref.deviceId != currentDeviceId) {
            // E4：保留當時的短摘錄（Q3），不假裝能播放。
            return Result(SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE, null, ref.excerpt)
        }
        if (audioExists && audioExpiresAtMs != null && !Retention.isExpired(audioExpiresAtMs, nowMs)) {
            return Result(SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO, audioExpiresAtMs, ref.excerpt)
        }
        if (transcriptExists && transcriptExpiresAtMs != null && !Retention.isExpired(transcriptExpiresAtMs, nowMs)) {
            return Result(SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED, transcriptExpiresAtMs, ref.excerpt)
        }
        return Result(SourceAvailability.SOURCE_AVAILABILITY_TRANSCRIPT_EXPIRED, transcriptExpiresAtMs, ref.excerpt)
    }

    /** 讓畫面不用自己組 proto：來源面板只需要座標與摘錄。 */
    fun ref(deviceId: String, recordingId: String, startMs: Long, endMs: Long, digest: String, excerpt: String = ""): LocalSourceRef =
        localSourceRef {
            this.deviceId = deviceId
            this.recordingId = recordingId
            this.startMs = startMs
            this.endMs = endMs
            this.localDigest = digest
            this.excerpt = excerpt
        }
}
