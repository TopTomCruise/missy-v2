package com.toptomcruise.missy.v2.data.handoff

import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject

/** 助手（小 app）交接來源；小 app HandoffSource.wire 的同名字串。 */
enum class HandoffSource {
    PHONE_INCOMING,
    PHONE_OUTGOING,
    CLOUD_PBX,
    LINE_CALL,
    GOOGLE_MEET,
    ;

    companion object {
        fun of(raw: String?): HandoffSource? = entries.firstOrNull { it.name == raw }
    }
}

/** AUDIO 才建立錄音；另一種是助手只送時間與來源、沒有音訊可整理。 */
enum class HandoffKind { AUDIO, METADATA_ONLY }

data class HandoffSegment(val sequence: Int, val uri: String, val durationMs: Long)

/**
 * 一份交接在 V2 的樣子。刻意沒有 phoneNumber、callerName：對方姓名與電話是 PII，
 * 這一場只需要時間、來源與音訊（票 #181 明寫檔名與本機資料都不能含它們）。
 * 也刻意沒有 channelLayout：小 app 會把雙聲道混成單聲道卻仍標 STEREO_CALLER_LEFT
 * （小 app HandoffAudio.kt:60-63），聲道一律由 [HandoffWav] 讀標頭決定。
 */
data class Handoff(
    val handoffId: String,
    val kind: HandoffKind,
    val sourceKind: HandoffSource,
    val occurredAtMs: Long,
    val durationMs: Long,
    val complete: Boolean,
    val segments: List<HandoffSegment>,
)

/** 助手在通話開始前問的那一句（S-152 屏障）；V2 只回答「可以錄」，自己不會開麥克風。 */
data class CallStart(
    val handoffId: String,
    val sourceKind: HandoffSource,
    val occurredAtMs: Long,
) {
    /** 與小 app 同一個五秒窗口：已經在傳送路上花掉的時間也要扣掉。 */
    fun remainingMillis(now: Instant): Long =
        Duration.between(now, minOf(now, Instant.ofEpochMilli(occurredAtMs)).plusSeconds(5))
            .toMillis().coerceAtLeast(0)
}

/**
 * 簽章權限的顯式廣播 + 內容 URI（小 app handoff 協定 v1）。
 * 解析是純 Kotlin：不碰 Android，才有辦法把「同一份重送、缺段、壞 WAV、超過上限」都當單元測試跑。
 */
object HandoffProtocol {
    const val PROTOCOL = 1
    const val SCHEMA_VERSION = 1

    /**
     * 小 app 的套件與它 grant 出來的檔案 authority。
     * V2 版小 app 的 applicationId 帶 suffix 時，這裡跟著換（兩邊同一個值，交接才找得到）。
     */
    const val HELPER_PACKAGE = "com.toptomcruise.missy.recorderhelper"
    const val HELPER_RECEIVER = "$HELPER_PACKAGE.RecorderHelperReceiver"
    const val HELPER_ACTIVITY = "$HELPER_PACKAGE.MainActivity"
    const val HELPER_FILES_AUTHORITY = "$HELPER_PACKAGE.files"

    /** 助手狀態 provider（小 app 的 v2Debug 變體沿用同一個 applicationId，只換簽章權限）。 */
    const val STATUS_AUTHORITY = "$HELPER_PACKAGE.status"
    const val STATUS_URI = "content://$STATUS_AUTHORITY/status"

    /** 目前小 app（0.1.0-r05）versionCode 是 100；低於它且簽章可確認才是「要更新」。 */
    const val MIN_HELPER_VERSION_CODE = 100L

    /** V2 自己的簽章權限；小 app 的 V2 版建置也宣告這一個。 */
    const val PERMISSION = "com.toptomcruise.missy.v2.permission.RECORDER_HANDOFF"

    const val ACTION_HANDOFF = "com.toptomcruise.missy.recorder.action.HANDOFF"
    const val ACTION_CALL_STARTED = "com.toptomcruise.missy.recorder.action.CALL_STARTED"
    const val ACTION_INTAKE_SCOPE = "com.toptomcruise.missy.recorder.action.INTAKE_SCOPE"
    const val ACTION_NOTIFICATION_HANDOFF = "com.toptomcruise.missy.recorder.action.NOTIFICATION_HANDOFF"
    const val KIND_GMAIL_HINT = "GMAIL_HINT"
    const val ACTION_RESEND = "$HELPER_PACKAGE.action.RESEND"
    const val ACTION_HANDOFF_ACK = "$HELPER_PACKAGE.action.HANDOFF_ACK"
    const val ACTION_CALL_START_ACK = "$HELPER_PACKAGE.action.CALL_START_ACK"
    const val EXTRA_PAYLOAD = "payload"

    /** 回覆助手的狀態（小 app HandoffAck 只認這三個）。 */
    const val STATUS_STORED = "STORED"
    const val STATUS_REJECTED = "REJECTED"

    /** S-152 屏障：沒有會議錄音在跑；有在錄時回 RECORDING（小 app 這通不錄）。 */
    const val CALL_START_IDLE = "NO_MEETING"
    const val CALL_START_RECORDING = "RECORDING"

    /** 小 app 的協定上限（HandoffContract）：24 段、每段 25 MB、每段 10 分鐘。 */
    const val MAX_SEGMENTS = 24
    const val MAX_SEGMENT_BYTES = 25L * 1024 * 1024
    const val MAX_SEGMENT_MS = 600_000L

    /** 長通話單檔交給本機切成標準段後仍不能超過 24 段（4 小時）。 */
    const val MAX_HANDOFF_MS = MAX_SEGMENTS * MAX_SEGMENT_MS

    /** 助手把音訊放在這個路徑底下；不是這個形狀的 URI 一律不開。 */
    private const val HANDOFF_DIRECTORY = "handoffs"
    private val HANDOFF_ID = Regex("[A-Za-z0-9._:-]{8,128}")
    private val SEGMENT_FILE = Regex("""\d+\.wav""")
    private val SIMPLE_EMAIL = Regex("""^[^\s@]+@[^\s@]+\.[^\s@]+$""")

    /** 票 #453：小 app 送來的 Gmail 門鈴（只帶去查信用的線索，不含內文）。 */
    data class GmailDoorbellHint(
        val hintId: String,
        val email: String,
        val name: String,
        val stacked: Boolean,
    )

    fun parseGmailHint(raw: String?): GmailDoorbellHint? {
        val obj = try {
            JSONObject(raw.orEmpty())
        } catch (_: Exception) {
            return null
        }
        if (obj.long("protocol") != PROTOCOL.toLong() || obj.long("schemaVersion") != SCHEMA_VERSION.toLong()) return null
        if (obj.string("kind") != KIND_GMAIL_HINT) return null
        val hintId = obj.string("hintId")?.trim().orEmpty()
        if (hintId.isEmpty()) return null
        val email = obj.string("fromEmail")?.trim()?.lowercase().orEmpty()
        val name = obj.string("senderName")?.trim().orEmpty()
        val stacked = obj.bool("stacked") == true
        if (!stacked && email.isEmpty() && name.isEmpty()) return null
        return GmailDoorbellHint(hintId = hintId, email = email, name = name, stacked = stacked)
    }

    /**
     * 票 #453：組給小 app 的門鈴名單（格式照 missy-app#174）。
     * 只放格式合法的信箱；空名單代表中斷 Gmail、清空小 app 手上那份。
     */
    fun intakeScopePayload(
        revision: Long,
        contactEmails: Collection<String>,
        contactNames: Collection<String>,
    ): String {
        val emails = contactEmails.map { it.trim().lowercase() }.filter { SIMPLE_EMAIL.matches(it) }.distinct().sorted()
        val names = contactNames.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        val gmail = JSONObject()
            .put("contactEmails", JSONArray(emails))
            .put("brandDomains", JSONArray())
            .put("keywords", JSONArray())
            .put("contactNames", JSONArray(names))
        return JSONObject()
            .put("protocol", PROTOCOL)
            .put("schemaVersion", SCHEMA_VERSION)
            .put("revision", revision.coerceAtLeast(1L))
            .put("gmail", gmail)
            .toString()
    }

    sealed interface Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>
        data class Invalid(val reason: String) : Parsed<Nothing>
    }

    fun parse(raw: String?): Parsed<Handoff> {
        val obj = try {
            JSONObject(raw.orEmpty())
        } catch (_: Exception) {
            return Parsed.Invalid("json")
        }
        if (obj.long("protocol") != PROTOCOL.toLong() || obj.long("schemaVersion") != SCHEMA_VERSION.toLong()) {
            return Parsed.Invalid("protocol")
        }
        val handoffId = obj.string("handoffId")?.trim().orEmpty()
        if (!HANDOFF_ID.matches(handoffId)) return Parsed.Invalid("handoffId")
        val source = HandoffSource.of(obj.string("sourceKind")) ?: return Parsed.Invalid("sourceKind")
        val occurredAtMs = instant(obj.string("occurredAt")) ?: return Parsed.Invalid("occurredAt")
        val durationMs = obj.long("durationMs") ?: return Parsed.Invalid("durationMs")
        if (durationMs < 0) return Parsed.Invalid("durationMs")
        val complete = obj.bool("complete") ?: return Parsed.Invalid("complete")
        val kind = when (obj.string("kind")) {
            "AUDIO" -> HandoffKind.AUDIO
            "NO_AUDIO", "EXPIRED_METADATA" -> HandoffKind.METADATA_ONLY
            else -> return Parsed.Invalid("kind")
        }
        val segments = obj.optJSONArray("segments") ?: return Parsed.Invalid("segments")
        // 與「缺段」分開：這一種要在 Store 留下 TOO_MANY_SEGMENTS 的永久收據。
        if (segments.length() > MAX_SEGMENTS) return Parsed.Invalid(HandoffIntake.REASON_TOO_MANY_SEGMENTS)
        val parsed = ArrayList<HandoffSegment>(segments.length())
        for (index in 0 until segments.length()) {
            val segment = segments.optJSONObject(index) ?: return Parsed.Invalid("segment")
            val sequence = segment.long("sequence")?.toInt() ?: return Parsed.Invalid("segment.sequence")
            if (sequence != index + 1) return Parsed.Invalid("segment.sequence")
            val ms = segment.long("durationMs") ?: return Parsed.Invalid("segment.durationMs")
            if (ms <= 0) return Parsed.Invalid("segment.durationMs")
            if (ms > MAX_HANDOFF_MS) return Parsed.Invalid(HandoffIntake.REASON_TOO_MANY_SEGMENTS)
            val uri = segment.string("uri")?.takeIf { isOwnSegment(it, handoffId) }
                ?: return Parsed.Invalid("segment.uri")
            parsed += HandoffSegment(sequence, uri, ms)
        }
        if (kind == HandoffKind.AUDIO && parsed.isEmpty()) return Parsed.Invalid("segments")
        if (kind == HandoffKind.METADATA_ONLY && parsed.isNotEmpty()) return Parsed.Invalid("segments")
        return Parsed.Ok(
            Handoff(
                handoffId = handoffId,
                kind = kind,
                sourceKind = source,
                occurredAtMs = occurredAtMs,
                durationMs = durationMs,
                complete = complete,
                segments = parsed,
            ),
        )
    }

    /**
     * 場次識別只由交接識別推出：同一份重送必得同一個 rec_（第二份不會蓋掉第一份、也不會多一場），
     * 檔名因此不含電話或姓名。
     */
    fun recordingIdFor(handoffId: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("missy-handoff:$handoffId".toByteArray())
        return "rec_" + digest.joinToString("") { "%02x".format(it) }.take(30)
    }

    fun parseCallStart(raw: String?): Parsed<CallStart> {
        val obj = try {
            JSONObject(raw.orEmpty())
        } catch (_: Exception) {
            return Parsed.Invalid("json")
        }
        if (obj.string("kind") != "CALL_STARTED" ||
            obj.long("protocol") != PROTOCOL.toLong() ||
            obj.long("schemaVersion") != SCHEMA_VERSION.toLong()
        ) {
            return Parsed.Invalid("callStart")
        }
        val handoffId = obj.string("handoffId")?.trim().orEmpty()
        val source = HandoffSource.of(obj.string("sourceKind"))
        val occurredAtMs = instant(obj.string("occurredAt"))
        if (!HANDOFF_ID.matches(handoffId) || source == null || occurredAtMs == null) {
            return Parsed.Invalid("callStart")
        }
        return Parsed.Ok(CallStart(handoffId, source, occurredAtMs))
    }

    /** 壞掉的 payload 還是要能回覆助手「這一份不收」，否則它會一直重送。 */
    fun handoffId(raw: String?): String? = try {
        JSONObject(raw.orEmpty()).string("handoffId")?.trim()?.takeIf { HANDOFF_ID.matches(it) }
    } catch (_: Exception) {
        null
    }

    /** 回覆的形狀沿用 v0（小 app HandoffAck.parse 只認這個扁平格式）。 */
    fun ack(handoffId: String, status: String, problem: String?): String {
        val reason = if (problem == null) "null" else "\"${problem.replace("\"", "")}\""
        return """{"schemaVersion":$SCHEMA_VERSION,"protocol":$PROTOCOL,"handoffId":"$handoffId","status":"$status","problem":$reason}"""
    }

    fun callStartAck(handoffId: String, status: String): String =
        """{"schemaVersion":$SCHEMA_VERSION,"protocol":$PROTOCOL,"handoffId":"$handoffId","status":"$status"}"""

    /** 只開小 app 為這一份交接 grant 出來的段檔；其他路徑（含別份、外部 App）一律不碰。 */
    private fun isOwnSegment(raw: String, handoffId: String): Boolean {
        val prefix = "content://$HELPER_FILES_AUTHORITY/$HANDOFF_DIRECTORY/$handoffId/"
        if (!raw.startsWith(prefix)) return false
        val file = raw.removePrefix(prefix)
        return SEGMENT_FILE.matches(file) && !raw.contains('?') && !raw.contains('#')
    }

    private fun instant(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
            .getOrElse { runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull() }
    }

    private fun JSONObject.string(key: String): String? =
        if (!has(key) || isNull(key)) null else opt(key) as? String

    private fun JSONObject.long(key: String): Long? =
        if (!has(key) || isNull(key)) null else (opt(key) as? Number)?.toLong()

    private fun JSONObject.bool(key: String): Boolean? =
        if (!has(key) || isNull(key)) null else opt(key) as? Boolean
}
