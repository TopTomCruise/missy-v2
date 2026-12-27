package com.toptomcruise.missy.v2.data.handoff

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** 測試共用：小 app 真的會送出的那一種交接與它的 WAV bytes。 */
internal object HandoffFixtures {
    const val WORKSPACE = "ws_handoff_test"
    const val OTHER_WORKSPACE = "ws_handoff_other"
    const val HANDOFF_ID = "hnd_20261218_test"
    const val OCCURRED = 1_766_000_000_000L

    /** 一段 70 秒：超過票 #385 的短通話門檻，收件後照常往下判斷。 */
    const val LONG_CALL_BYTES = 70 * 32_000

    fun handoff(
        handoffId: String = HANDOFF_ID,
        kind: HandoffKind = HandoffKind.AUDIO,
        source: HandoffSource = HandoffSource.PHONE_INCOMING,
        segments: Int = 2,
        complete: Boolean = true,
        /** 小 app 被截斷時保留整個通話時長，但只送得出上限內的段；預設等於各段之和。 */
        durationMs: Long = segments * 1_000L,
        segmentMs: Long = 1_000L,
    ) = Handoff(
        handoffId = handoffId,
        kind = kind,
        sourceKind = source,
        occurredAtMs = OCCURRED,
        durationMs = durationMs,
        complete = complete,
        segments = (1..segments).map {
            HandoffSegment(it, segmentUri(handoffId, it), segmentMs)
        },
    )

    /** 助手 HandoffEntry.toJson 的形狀；用來走「從 payload 進來」的那條入口。 */
    fun payload(handoffId: String = HANDOFF_ID, segments: Int = 2, complete: Boolean = true): String = buildString {
        append('{')
        append("\"schemaVersion\":1,\"protocol\":1,\"kind\":\"AUDIO\",\"handoffId\":\"$handoffId\",")
        append("\"sourceKind\":\"PHONE_INCOMING\",\"occurredAt\":\"2026-12-18T06:00:00Z\",")
        append("\"durationMs\":${segments * 1_000L},\"direction\":\"INCOMING\",")
        append("\"phoneNumber\":null,\"callerName\":null,\"audioSides\":\"BOTH\",\"complete\":$complete,")
        append("\"channelLayout\":\"MONO_MIXED\",\"segments\":[")
        append(
            (1..segments).joinToString(",") {
                """{"sequence":$it,"durationMs":1000,"uri":"${segmentUri(handoffId, it)}"}"""
            },
        )
        append("]}")
    }


    /** 合成的 16 kHz 單聲道／雙聲道 16-bit WAV 標頭；長音檔只靠標頭與串流，不把整份放進記憶體。 */
    fun wavHeader(dataBytes: Long, channels: Int = 1): ByteArray {
        require(dataBytes in 1..(Int.MAX_VALUE - 44)) { "合成的 WAV 太大：$dataBytes" }
        val header = ByteArray(44)
        fun put(at: Int, text: String) = text.forEachIndexed { i, c -> header[at + i] = c.code.toByte() }
        fun int(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
            header[at + 2] = ((value shr 16) and 0xff).toByte()
            header[at + 3] = ((value shr 24) and 0xff).toByte()
        }
        fun short(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
        }
        put(0, "RIFF")
        int(4, (36 + dataBytes).toInt())
        put(8, "WAVEfmt ")
        int(16, 16)
        short(20, 1)
        short(22, channels)
        int(24, 16_000)
        int(28, 16_000 * channels * 2)
        short(32, channels * 2)
        short(34, 16)
        put(36, "data")
        int(40, dataBytes.toInt())
        return header
    }

    /** 每個 32,000-byte 區塊填入固定值；測試可從位置驗證段與段之間沒有錯位、尾段沒被丟掉。 */
    fun syntheticBlockValue(blockIndex: Long): Byte = (((blockIndex % 250) + 1).toInt()).toByte()

    class SyntheticWavStream(private val durationMs: Long, private val channels: Int = 1) : InputStream() {
        private val header = wavHeader(durationMs * 32 * channels, channels)
        private val dataBytes = durationMs * 32 * channels
        private var headerPos = 0
        private var dataPos = 0L
        private var blockIndex = -1L
        private val block = ByteArray(32_000)

        override fun read(): Int {
            val one = ByteArray(1)
            val got = read(one, 0, 1)
            return if (got < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (headerPos < header.size) {
                val take = minOf(len, header.size - headerPos)
                System.arraycopy(header, headerPos, b, off, take)
                headerPos += take
                return take
            }
            if (dataPos >= dataBytes) return -1
            val blockAt = dataPos / 32_000
            val offset = (dataPos % 32_000).toInt()
            if (blockAt != blockIndex) {
                block.fill(syntheticBlockValue(blockAt))
                blockIndex = blockAt
            }
            val take = minOf(len.toLong(), (32_000 - offset).toLong(), dataBytes - dataPos).toInt()
            System.arraycopy(block, offset, b, off, take)
            dataPos += take
            return take
        }
    }

    /** 讀到指定 byte 數後丟 IOException，模擬切段中途來源被系統斷掉。 */
    class FailingInputStream(private val delegate: InputStream, private val failAfter: Long) : InputStream() {
        private var read = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            val got = read(one, 0, 1)
            return if (got < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (read >= failAfter) throw IOException("simulated mid-handoff read failure")
            val room = (failAfter - read).coerceAtMost(len.toLong()).toInt()
            val got = delegate.read(b, off, room)
            if (got > 0) read += got
            return got
        }
    }

    /** 助手交來的單一長音檔交接：沿用既有多段格式，只有一段且時長等於實際長度。 */
    fun longPayload(
        handoffId: String,
        durationMs: Long,
        complete: Boolean = true,
        source: HandoffSource = HandoffSource.LINE_CALL,
    ): String = buildString {
        append('{')
        append("\"schemaVersion\":1,\"protocol\":1,\"kind\":\"AUDIO\",\"handoffId\":\"$handoffId\",")
        append("\"sourceKind\":\"${source.name}\",\"occurredAt\":\"2026-12-18T06:00:00Z\",")
        append("\"durationMs\":$durationMs,\"direction\":\"INCOMING\",")
        append("\"phoneNumber\":null,\"callerName\":null,\"audioSides\":\"BOTH\",\"complete\":$complete,")
        append("\"channelLayout\":\"MONO_MIXED\",\"segments\":[")
        append("""{"sequence":1,"durationMs":$durationMs,"uri":"${segmentUri(handoffId, 1)}"}""")
        append("]}")
    }

    /** 測試用的歸屬：正式路徑是裝置上的 SharedPreferences，跨帳號共用同一份。 */
    class Ownership : HandoffOwnership {
        private val owners = mutableMapOf<String, String>()

        override fun ownerOf(handoffId: String): String? = owners[handoffId]

        override fun claim(handoffId: String, workspaceId: String): Boolean {
            val owner = owners[handoffId]
            if (owner == null) {
                owners[handoffId] = workspaceId
                return true
            }
            return owner == workspaceId
        }
    }

    fun segmentUri(handoffId: String, sequence: Int) =
        "content://${HandoffProtocol.HELPER_FILES_AUTHORITY}/handoffs/$handoffId/$sequence.wav"

    /** 每一段一秒的 16 kHz 單聲道 16-bit WAV；`valid = false` 時是截斷的標頭。 */
    fun open(bytes: ByteArray = wavBytes()): (String) -> InputStream? =
        { _: String -> ByteArrayInputStream(bytes) }

    fun wavBytes(dataBytes: Int = 32_000, valid: Boolean = true): ByteArray {
        if (!valid) return ByteArray(12) { 0x41 }
        val header = ByteArray(44)
        fun put(at: Int, text: String) = text.forEachIndexed { i, c -> header[at + i] = c.code.toByte() }
        fun int(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
            header[at + 2] = ((value shr 16) and 0xff).toByte()
            header[at + 3] = ((value shr 24) and 0xff).toByte()
        }
        fun short(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
        }
        put(0, "RIFF")
        int(4, 36 + dataBytes)
        put(8, "WAVEfmt ")
        int(16, 16)
        short(20, 1)
        short(22, 1)
        int(24, 16_000)
        int(28, 32_000)
        short(32, 2)
        short(34, 16)
        put(36, "data")
        int(40, dataBytes)
        return header + ByteArray(dataBytes)
    }
}
