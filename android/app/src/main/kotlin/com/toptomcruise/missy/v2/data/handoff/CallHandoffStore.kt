package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.db.Handoff_receipt
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.recording.segmentDigest
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 收下一份交接的結果：助手只看得到 [Stored] 與 [Rejected] 對應的回覆。 */
sealed interface CallHandoffResult {
    /** [duplicate] 是同一份重送的第二次：認回同一場，不再複製、也不再建立。 */
    data class Stored(val recordingId: String, val duplicate: Boolean) : CallHandoffResult

    /** 助手只送時間與來源（沒有音訊／內容已過期）：它可以刪掉那一份，V2 不建立空的場次。 */
    data object NoAudio : CallHandoffResult

    data class Rejected(val reason: String) : CallHandoffResult
}

/**
 * 助手交接的落地（票 #181）：把 16 kHz 單聲道 WAV 逐段複製進本機沙盒、驗標頭、登記一場錄音。
 *
 * 三個不變量：
 * 1. 同一份交接只有一場錄音——場次識別由交接識別決定，收據（handoff_receipt）是唯一真相。
 * 2. 不留半份——段先寫進 `<recordingId>/incoming/`，全部驗過才搬進正式檔名；
 *    場次、各段與收據在同一個交易寫入，任何一步失敗就整份刪掉。
 * 3. 中斷可回收——同一份重送時，殘留的 incoming 與同名段檔都會被覆蓋，結果與第一次成功相同。
 *
 * 檔名只有 rec_ + 十六進位與段號；電話號碼與姓名不進模型、不進資料庫、不進檔名。
 */
class CallHandoffStore(
    private val vault: Vault,
    private val filesDir: File,
    private val clock: Clock = Clock.System,
    private val workspaceId: String,
    private val deviceId: String,
    private val consentVersion: Int,
) {
    fun accept(handoff: Handoff, open: (String) -> InputStream?): CallHandoffResult {
        if (handoff.kind == HandoffKind.METADATA_ONLY) {
            // 沒有音訊可整理：回 stored 讓助手收掉那一份，V2 不留空場次。
            return CallHandoffResult.NoAudio
        }
        vault.handoffReceipt(handoff.handoffId)?.let { receipt ->
            return when (receipt.status) {
                STATUS_STORED -> CallHandoffResult.Stored(
                    recordingId = receipt.recording_id.orEmpty(),
                    duplicate = true,
                )
                else -> CallHandoffResult.Rejected(receipt.reason ?: REASON_BAD_AUDIO)
            }
        }
        if (handoff.segments.size > HandoffProtocol.MAX_SEGMENTS) {
            return reject(handoff.handoffId, REASON_TOO_MANY_SEGMENTS, recordingId = null)
        }
        val recordingId = HandoffProtocol.recordingIdFor(handoff.handoffId)
        // 上一次已經寫進去、只是收據沒補上（交易不會只寫一半，這裡是多一層保險）。
        vault.session(recordingId)?.let {
            vault.saveHandoffReceipt(receipt(handoff.handoffId, STATUS_STORED, recordingId, null))
            return CallHandoffResult.Stored(recordingId, duplicate = true)
        }

        val directory = directoryFor(recordingId)
        val incoming = File(directory, INCOMING)
        incoming.deleteRecursively()
        val copied = mutableListOf<File>()
        val segments = mutableListOf<Recording_segment>()
        var startMs = 0L
        for (segment in handoff.segments) {
            val part = File(incoming, "${segment.sequence}.part")
            val copy = copy(open(segment.uri), part)
            if (copy != null) {
                cleanup(directory)
                return reject(handoff.handoffId, copy, recordingId)
            }
            val check = HandoffWav.check(part, HandoffProtocol.MAX_SEGMENT_BYTES)
            if (check is HandoffWav.Check.Invalid) {
                cleanup(directory)
                return reject(handoff.handoffId, check.reason, recordingId)
            }
            val info = (check as HandoffWav.Check.Valid).info
            val index = segment.sequence - 1
            val target = File(directory, "%05d.wav".format(index))
            runCatching { Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                .onFailure {
                    cleanup(directory)
                    return reject(handoff.handoffId, REASON_STORAGE_FAILED, recordingId)
                }
            copied += target
            segments += Recording_segment(
                recording_id = recordingId,
                idx = index.toLong(),
                start_ms = startMs,
                end_ms = startMs + info.durationMs,
                file_path = target.absolutePath,
                local_digest = segmentDigest(target),
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            )
            startMs += info.durationMs
        }
        if (segments.isEmpty()) {
            cleanup(directory)
            return reject(handoff.handoffId, REASON_BAD_AUDIO, recordingId)
        }
        incoming.deleteRecursively()
        val session = Recording_session(
            recording_id = recordingId,
            workspace_id = workspaceId,
            device_id = deviceId,
            meeting_id = "",
            brand_id = "",
            started_at = handoff.occurredAtMs,
            ended_at = handoff.occurredAtMs + startMs,
            duration_ms = startMs,
            segment_count = segments.size.toLong(),
            consent_version = consentVersion.toLong(),
            audio_expires_at = Retention.audioExpiresAt(handoff.occurredAtMs),
            transcript_expires_at = Retention.transcriptExpiresAt(handoff.occurredAtMs),
            interrupted_at = null,
        )
        try {
            vault.storeCallHandoff(session, segments, receipt(handoff.handoffId, STATUS_STORED, recordingId, null))
        } catch (failure: Exception) {
            // 交易沒成立就當沒收過：刪掉段檔，回可重試的拒收原因。
            cleanup(directory)
            return reject(handoff.handoffId, REASON_STORAGE_FAILED, recordingId)
        }
        return CallHandoffResult.Stored(recordingId, duplicate = false)
    }

    fun receipt(handoffId: String): Handoff_receipt? = vault.handoffReceipt(handoffId)

    /** 只刪這一份交接自己的目錄；其他場次不受影響。 */
    private fun cleanup(directory: File) {
        runCatching { directory.deleteRecursively() }
    }

    private fun reject(handoffId: String, reason: String, recordingId: String?): CallHandoffResult.Rejected {
        runCatching { vault.saveHandoffReceipt(receipt(handoffId, STATUS_REJECTED, recordingId, reason)) }
        return CallHandoffResult.Rejected(reason)
    }

    private fun receipt(handoffId: String, status: String, recordingId: String?, reason: String?) =
        Handoff_receipt(
            handoff_id = handoffId,
            received_at = clock.nowMs(),
            status = status,
            recording_id = recordingId,
            reason = reason,
        )

    /** 複製到暫存檔；讀不到、寫不進去或超過上限都回拒收原因，null 代表這一段沒問題。 */
    private fun copy(input: InputStream?, target: File): String? {
        target.parentFile?.mkdirs()
        input ?: return REASON_STORAGE_FAILED
        return try {
            input.use { source ->
                FileOutputStream(target).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > HandoffProtocol.MAX_SEGMENT_BYTES) return REASON_SEGMENT_TOO_LARGE
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            null
        } catch (_: Exception) {
            target.delete()
            REASON_STORAGE_FAILED
        }
    }

    private fun directoryFor(recordingId: String): File = File(File(filesDir, RECORDINGS), recordingId)

    companion object {
        const val STATUS_STORED = "STORED"
        const val STATUS_REJECTED = "REJECTED"

        const val REASON_BAD_AUDIO = "BAD_AUDIO"
        const val REASON_TOO_MANY_SEGMENTS = "TOO_MANY_SEGMENTS"
        const val REASON_SEGMENT_TOO_LARGE = "SEGMENT_TOO_LARGE"
        const val REASON_STORAGE_FAILED = "STORAGE_FAILED"

        private const val RECORDINGS = "recordings"
        private const val INCOMING = "incoming"
    }
}
