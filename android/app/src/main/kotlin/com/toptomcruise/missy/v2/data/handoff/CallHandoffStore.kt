package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.contact.CallMatchRules
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.db.Handoff_receipt
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.CallDirection
import com.toptomcruise.missy.v2.data.domain.CallLabels
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.judgement.CallIdentity
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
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

    /** 同一份交接已經屬於另一個帳號：不建場、不寫檔、不留收據（換回去重送還收得下）。 */
    data object OtherAccount : CallHandoffResult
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
 * 票 #485：助手交來單一長音檔（>10 分鐘）時，在本機串流切成標準 10 分鐘段，後續判斷與上傳走同一條多段路徑。
 */
class CallHandoffStore(
    private val vault: Vault,
    private val filesDir: File,
    private val clock: Clock = Clock.System,
    private val workspaceId: String,
    private val deviceId: String,
    private val consentVersion: Int,
    private val ownership: HandoffOwnership,
) {
    fun accept(handoff: Handoff, open: (String) -> InputStream?): CallHandoffResult =
        accept(handoff, open, verifiedCallerName = null, verifiedPhoneNumber = null, verifiedLineName = null)

    /**
     * 票 #182：[verifiedCallerName] 只來自助手 PR #170 的已核實欄位，且只在
     * AUDIO 電話交接時寫進同交易的 call_label；未核實、缺名或非電話一律留空。
     * 票 #233：[verifiedPhoneNumber] 是 PR #171 的已核實號碼，只用來比對本機聯絡人；
     * 命中就在同一個交易記成聯絡人（短通話例外，見 [Vault.storeCallHandoff]）。票 #339：號碼另存本帳號的通話識別（略過清單用），不寫進檔名或日誌。
     * 票 #351：[appCallerName] 是公司電話與 Meet 的通知原文，只拿來顯示；不配聯絡人、不當略過依據。
     */
    fun accept(
        handoff: Handoff,
        open: (String) -> InputStream?,
        verifiedCallerName: String?,
        verifiedPhoneNumber: String? = null,
        verifiedLineName: String? = null,
        appCallerName: String? = null,
    ): CallHandoffResult {
        if (handoff.kind == HandoffKind.METADATA_ONLY) {
            // 沒有音訊可整理：回 stored 讓助手收掉那一份，V2 不留空場次。
            return CallHandoffResult.NoAudio
        }
        val receipt = vault.handoffReceipt(handoff.handoffId)
        if (receipt != null) return fromReceipt(receipt)
        claim(handoff.handoffId)?.let { return it }
        // 助手被截斷：它留 24 段、時長仍是整通電話，並標 complete=false。
        // 收下只會在 V2 留下一份不完整的錄音，助手還會刪掉唯一的完整原檔；
        // 整份拒收並留下超限原因，助手看到 REJECTED 就留著。
        if (isTruncated(handoff)) {
            return rejectPermanent(handoff.handoffId, REASON_TOO_MANY_SEGMENTS)
        }
        val recordingId = HandoffProtocol.recordingIdFor(handoff.handoffId)
        // 上一次已經寫進去、只是收據沒補上（交易不會只寫一半，這裡是多一層保險）。
        vault.session(recordingId)?.let {
            callMatchRecord(handoff, recordingId, verifiedPhoneNumber, verifiedLineName)?.let(vault::insertLocalCallMatchIfAbsent)
            callIdentity(handoff, recordingId, verifiedCallerName, verifiedPhoneNumber, verifiedLineName, appCallerName)
                ?.let(vault.callSkips::saveIdentityIfAbsent)
            vault.saveHandoffReceipt(receipt(handoff.handoffId, STATUS_STORED, recordingId, null))
            return CallHandoffResult.Stored(recordingId, duplicate = true)
        }

        val directory = directoryFor(recordingId)
        // 尚未有收據／場次時，這個目錄只可能是上一次中斷留下的；先清乾淨，
        // 重試才不會把舊段號或半成品當成這一次的片段。
        directory.deleteRecursively()
        val incoming = File(directory, INCOMING)
        if (!incoming.mkdirs() && !incoming.isDirectory) {
            cleanup(directory)
            return rejectTemporary(REASON_STORAGE_FAILED)
        }
        val chunks = mutableListOf<Chunk>()
        for (segment in handoff.segments) {
            ingestSegment(segment, handoff.handoffId, open, incoming, chunks)?.let { result ->
                cleanup(directory)
                return result
            }
        }
        if (chunks.isEmpty()) {
            cleanup(directory)
            return rejectPermanent(handoff.handoffId, REASON_BAD_AUDIO)
        }
        val segments = mutableListOf<Recording_segment>()
        for ((index, chunk) in chunks.withIndex()) {
            val target = File(directory, "%05d.wav".format(index))
            runCatching { Files.move(chunk.part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
                .onFailure {
                    cleanup(directory)
                    return rejectTemporary(REASON_STORAGE_FAILED)
                }
            segments += Recording_segment(
                recording_id = recordingId,
                idx = index.toLong(),
                start_ms = chunk.startMs,
                end_ms = chunk.startMs + chunk.durationMs,
                file_path = target.absolutePath,
                local_digest = segmentDigest(target),
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            )
        }
        val totalMs = chunks.last().let { it.startMs + it.durationMs }
        incoming.deleteRecursively()
        val session = Recording_session(
            recording_id = recordingId,
            workspace_id = workspaceId,
            device_id = deviceId,
            meeting_id = "",
            brand_id = "",
            started_at = handoff.occurredAtMs,
            ended_at = handoff.occurredAtMs + totalMs,
            duration_ms = totalMs,
            segment_count = segments.size.toLong(),
            consent_version = consentVersion.toLong(),
            audio_expires_at = Retention.audioExpiresAt(handoff.occurredAtMs),
            transcript_expires_at = Retention.transcriptExpiresAt(handoff.occurredAtMs),
            interrupted_at = null,
        )
        try {
            // 電話來電／去電留下本機標籤，姓名只收助手已核實顯示名，缺名／號碼／佔位字留空。
            // 公司電話與 Meet 有通知原文的名稱才留標籤，沒有來電去電之分。
            // 不改收據、檔名、場次或其他欄位；同交易寫入讓失敗時不留下半份標籤。
            val direction = when (handoff.sourceKind) {
                HandoffSource.PHONE_INCOMING -> CallDirection.INCOMING
                HandoffSource.PHONE_OUTGOING -> CallDirection.OUTGOING
                else -> null
            }
            val appName = appName(handoff, appCallerName)
            val callLabel = when {
                direction != null -> com.toptomcruise.missy.v2.data.db.Call_label(
                    recording_id = recordingId,
                    direction = direction.name,
                    counterpart_name = if (handoff.kind == HandoffKind.AUDIO) CallLabels.cleanName(verifiedCallerName) else null,
                )
                appName != null -> com.toptomcruise.missy.v2.data.db.Call_label(
                    recording_id = recordingId,
                    direction = CallLabels.NO_DIRECTION,
                    counterpart_name = appName,
                )
                else -> null
            }
            val callMatch = callMatchRecord(handoff, recordingId, verifiedPhoneNumber, verifiedLineName)
            vault.storeCallHandoff(
                session, segments, receipt(handoff.handoffId, STATUS_STORED, recordingId, null),
                callLabel, callMatch,
                identity = callIdentity(handoff, recordingId, verifiedCallerName, verifiedPhoneNumber, verifiedLineName, appCallerName),
            )
        } catch (failure: Exception) {
            // 交易沒成立就當沒收過：刪掉段檔，回可重試的拒收原因。
            cleanup(directory)
            return rejectTemporary(REASON_STORAGE_FAILED)
        }
        return CallHandoffResult.Stored(recordingId, duplicate = false)
    }

    /** 票 #339：略過清單與「以後都略過」用的本機識別；電話只收已核實的號碼與名稱，公司電話與 Meet 的通知原文只供顯示。都不進場次、檔名或收據。 */
    private fun callIdentity(
        handoff: Handoff,
        recordingId: String,
        verifiedCallerName: String?,
        verifiedPhoneNumber: String?,
        verifiedLineName: String?,
        appCallerName: String?,
    ): CallIdentity? {
        if (handoff.kind != HandoffKind.AUDIO) return null
        val direction = when (handoff.sourceKind) {
            HandoffSource.PHONE_INCOMING -> CallDirection.INCOMING
            HandoffSource.PHONE_OUTGOING -> CallDirection.OUTGOING
            else -> null
        }
        val source = when (handoff.sourceKind) {
            HandoffSource.PHONE_INCOMING, HandoffSource.PHONE_OUTGOING -> CallSourceKind.PHONE
            HandoffSource.LINE_CALL -> CallSourceKind.LINE
            HandoffSource.CLOUD_PBX -> CallSourceKind.CLOUD_PBX
            HandoffSource.GOOGLE_MEET -> CallSourceKind.GOOGLE_MEET
        }
        val appName = appName(handoff, appCallerName)
        return CallIdentity(
            recordingId = recordingId,
            source = source,
            phoneNorm = if (source == CallSourceKind.PHONE) ContactMatcher.normalizePhone(verifiedPhoneNumber) else null,
            name = when (source) {
                CallSourceKind.PHONE -> CallLabels.cleanName(verifiedCallerName)
                CallSourceKind.LINE -> ContactMatcher.normalizeLine(CallMatchRules.cleanLineName(verifiedLineName))
                else -> appName
            },
            direction = direction?.name ?: appName?.let { CallLabels.NO_DIRECTION },
        )
    }

    private fun appName(handoff: Handoff, raw: String?): String? =
        if (handoff.kind == HandoffKind.AUDIO && handoff.sourceKind in VerifiedCallerName.APP_NAME_SOURCES) {
            CallLabels.appName(raw)
        } else {
            null
        }

    /** 票 #232：收件當下用本機聯絡人配對；號碼／LINE 名稱只留在手機，不進場次、檔名或收據。 */
    private fun callMatchRecord(
        handoff: Handoff,
        recordingId: String,
        verifiedPhoneNumber: String?,
        verifiedLineName: String?,
    ): com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord? {
        if (handoff.kind != HandoffKind.AUDIO) return null
        val source = when (handoff.sourceKind) {
            HandoffSource.PHONE_INCOMING, HandoffSource.PHONE_OUTGOING ->
                com.toptomcruise.missy.v2.data.contact.CallSource.PHONE_CALL
            HandoffSource.LINE_CALL -> com.toptomcruise.missy.v2.data.contact.CallSource.LINE_CALL
            else -> return null
        }
        val outcome = com.toptomcruise.missy.v2.data.contact.CallMatchRules.match(
            contacts = vault.allContacts(),
            source = source,
            rawPhone = if (source == com.toptomcruise.missy.v2.data.contact.CallSource.PHONE_CALL) verifiedPhoneNumber else null,
            rawLineName = if (source == com.toptomcruise.missy.v2.data.contact.CallSource.LINE_CALL) verifiedLineName else null,
            liveBrandIds = vault.liveBrandIds(),
        ) ?: return null
        val corrected = com.toptomcruise.missy.v2.data.contact.CallMatchRules
            .correctedBrand(vault.allLocalCallMatches(), outcome.matchedContactId)
        return com.toptomcruise.missy.v2.data.contact.CallMatchRules.toRecord(recordingId, outcome, corrected)
    }

    /**
     * 解析層就看出超過段數上限的入口（第二十五段）：接收器把它帶到這裡，
     * 留下的是與 complete=false 相同的永久收據，而不是一句 BAD_PAYLOAD。
     */
    fun rejectOversized(handoffId: String): CallHandoffResult {
        vault.handoffReceipt(handoffId)?.let { return fromReceipt(it) }
        claim(handoffId)?.let { return it }
        cleanup(directoryFor(HandoffProtocol.recordingIdFor(handoffId)))
        return rejectPermanent(handoffId, REASON_TOO_MANY_SEGMENTS)
    }

    fun receipt(handoffId: String): Handoff_receipt? = vault.handoffReceipt(handoffId)

    private fun fromReceipt(receipt: Handoff_receipt): CallHandoffResult = when (receipt.status) {
        STATUS_STORED -> CallHandoffResult.Stored(receipt.recording_id.orEmpty(), duplicate = true)
        else -> CallHandoffResult.Rejected(receipt.reason ?: REASON_BAD_AUDIO)
    }

    /**
     * 歸屬：第一次收下的帳號固定下來，之後別人的重送不建場、不動檔。
     * 回 null 代表這一份是（或剛變成）本帳號的；不是本帳號的才回傳結果。
     */
    private fun claim(handoffId: String): CallHandoffResult? {
        val owner = ownership.ownerOf(handoffId)
        if (owner != null) return if (owner == workspaceId) null else CallHandoffResult.OtherAccount
        if (!ownership.claim(handoffId, workspaceId) || ownership.ownerOf(handoffId) != workspaceId) {
            // 寫不進去（裝置儲存有問題）：不是別人的，先當暫時失敗，助手留著再試。
            return rejectTemporary(REASON_STORAGE_FAILED)
        }
        return null
    }

    /** 助手被截斷的長通話：段數超過上限、標 complete=false，或時長比送來的段加起來還長。 */
    private fun isTruncated(handoff: Handoff): Boolean {
        if (handoff.segments.size > HandoffProtocol.MAX_SEGMENTS) return true
        if (!handoff.complete) return true
        val recordedMs = handoff.segments.sumOf { it.durationMs }
        return handoff.durationMs > recordedMs + TRUNCATION_SLACK_MS
    }

    /** 只刪這一份交接自己的目錄；其他場次不受影響。 */
    private fun cleanup(directory: File) {
        runCatching { directory.deleteRecursively() }
    }

    /** 永久拒收：留下原因，助手下次重送直接得到同一個答案，不必再複製一次。 */
    private fun rejectPermanent(handoffId: String, reason: String): CallHandoffResult.Rejected {
        runCatching { vault.saveHandoffReceipt(receipt(handoffId, STATUS_REJECTED, null, reason)) }
        return CallHandoffResult.Rejected(reason)
    }

    /** 暫時失敗（空間不足、讀寫失敗、交易沒成立）：不寫收據，同一個 ID 之後要收得下。 */
    private fun rejectTemporary(reason: String): CallHandoffResult.Rejected =
        CallHandoffResult.Rejected(reason)

    private fun receipt(handoffId: String, status: String, recordingId: String?, reason: String?) =
        Handoff_receipt(
            handoff_id = handoffId,
            received_at = clock.nowMs(),
            status = status,
            recording_id = recordingId,
            reason = reason,
        )

    /**
     * 收下一段助手交來的 WAV。一般段（<=10 分鐘）原樣落地成一段；
     * 長通話單檔（超過 10 分鐘）邊讀邊切成固定 10 分鐘的小段，每段重寫 RIFF/data 長度，
     * 不把整個長檔放進記憶體，也不丟最後不足一段的尾音。
     * 回 null 代表這一段全部寫進 [chunks]；有問題則回對應的收件結果。
     */
    private fun ingestSegment(
        segment: HandoffSegment,
        handoffId: String,
        open: (String) -> InputStream?,
        incoming: File,
        chunks: MutableList<Chunk>,
    ): CallHandoffResult? {
        val input = open(segment.uri) ?: return rejectTemporary(REASON_STORAGE_FAILED)
        try {
            val headerBytes = ByteArray(HandoffWav.HEADER_BYTES)
            if (!readFully(input, headerBytes)) return rejectPermanent(handoffId, REASON_BAD_AUDIO)
            val header = HandoffWav.parseHeader(headerBytes) ?: return rejectPermanent(handoffId, REASON_BAD_AUDIO)
            if (header.durationMs <= 0) return rejectPermanent(handoffId, REASON_BAD_AUDIO)
            val totalFrames = header.dataBytes / header.blockAlign
            val framesPerChunk = minOf(
                HandoffProtocol.MAX_SEGMENT_MS * header.sampleRate / 1000,
                (HandoffProtocol.MAX_SEGMENT_BYTES - HandoffWav.HEADER_BYTES) / header.blockAlign,
            )
            if (framesPerChunk <= 0) return rejectPermanent(handoffId, REASON_BAD_AUDIO)
            val chunkCount = ((totalFrames + framesPerChunk - 1) / framesPerChunk).toInt()
            if (chunks.size + chunkCount > HandoffProtocol.MAX_SEGMENTS) {
                return rejectPermanent(handoffId, REASON_TOO_MANY_SEGMENTS)
            }
            val longCall = header.durationMs > HandoffProtocol.MAX_SEGMENT_MS
            if (!longCall && header.dataBytes + HandoffWav.HEADER_BYTES > HandoffProtocol.MAX_SEGMENT_BYTES) {
                return rejectPermanent(handoffId, REASON_SEGMENT_TOO_LARGE)
            }
            val chunkFrames = ArrayList<Long>()
            var remainingFrames = totalFrames
            while (remainingFrames > 0) {
                val frames = minOf(remainingFrames, framesPerChunk)
                chunkFrames += frames
                remainingFrames -= frames
            }
            // 尾段不足 1 ms（16 個取樣）時，把前一段的最後幾個取樣移到尾段，
            // 讓每一段都仍有正長度；否則合法 WAV 會在取整後變成 0 ms 被永久拒收。
            val minAudibleFrames = header.sampleRate / 1000L
            if (chunkFrames.size > 1 && chunkFrames.last() < minAudibleFrames) {
                val deficit = minAudibleFrames - chunkFrames.last()
                val previous = chunkFrames[chunkFrames.size - 2]
                if (previous <= deficit) return rejectPermanent(handoffId, REASON_BAD_AUDIO)
                chunkFrames[chunkFrames.size - 2] = previous - deficit
                chunkFrames[chunkFrames.size - 1] += deficit
            }
            val baseStartMs = chunks.lastOrNull()?.let { it.startMs + it.durationMs } ?: 0L
            var cumulativeFrames = 0L
            for (frames in chunkFrames) {
                val dataBytes = frames * header.blockAlign
                val startMs = baseStartMs + cumulativeFrames * 1000 / header.sampleRate
                val nextFrames = cumulativeFrames + frames
                val endMs = baseStartMs + nextFrames * 1000 / header.sampleRate
                val durationMs = endMs - startMs
                if (durationMs <= 0 || durationMs > HandoffProtocol.MAX_SEGMENT_MS) {
                    return rejectPermanent(handoffId, REASON_BAD_AUDIO)
                }
                val part = File(incoming, "%05d.part".format(chunks.size))
                if (!writeChunk(input, part, header, dataBytes)) return rejectPermanent(handoffId, REASON_BAD_AUDIO)
                chunks += Chunk(part, startMs, durationMs)
                cumulativeFrames = nextFrames
            }
            return null
        } catch (_: Exception) {
            return rejectTemporary(REASON_STORAGE_FAILED)
        } finally {
            runCatching { input.close() }
        }
    }

    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var read = 0
        while (read < target.size) {
            val got = input.read(target, read, target.size - read)
            if (got < 0) return false
            if (got == 0) continue
            read += got
        }
        return true
    }

    /** 回 false 代表來源提前結束（截斷的 WAV）；讀寫例外留給呼叫端當暫時失敗。 */
    private fun writeChunk(input: InputStream, target: File, header: HandoffWav.Header, dataBytes: Long): Boolean {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { output ->
            output.write(HandoffWav.headerBytes(header, dataBytes))
            val buffer = ByteArray(64 * 1024)
            var remaining = dataBytes
            while (remaining > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) return false
                if (read == 0) continue
                output.write(buffer, 0, read)
                remaining -= read
            }
            output.fd.sync()
        }
        return true
    }

    private data class Chunk(val part: File, val startMs: Long, val durationMs: Long)

    private fun directoryFor(recordingId: String): File =
        CallHandoffFiles.directory(filesDir, workspaceId, recordingId)

    companion object {
        const val STATUS_STORED = "STORED"
        const val STATUS_REJECTED = "REJECTED"

        const val REASON_BAD_AUDIO = "BAD_AUDIO"
        const val REASON_TOO_MANY_SEGMENTS = "TOO_MANY_SEGMENTS"
        const val REASON_SEGMENT_TOO_LARGE = "SEGMENT_TOO_LARGE"
        const val REASON_STORAGE_FAILED = "STORAGE_FAILED"

        private const val INCOMING = "incoming"
        private const val TRUNCATION_SLACK_MS = 60_000L
    }
}
