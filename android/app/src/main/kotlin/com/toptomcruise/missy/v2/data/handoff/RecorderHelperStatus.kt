package com.toptomcruise.missy.v2.data.handoff

import java.time.Instant
import java.time.OffsetDateTime
import org.json.JSONObject

/** 助手狀態（票 #183）；真正的來源只有助手 status provider 與本機安裝查驗，不另外存設定值。 */
enum class RecorderHelperState {
    CHECKING,
    NOT_INSTALLED,
    UPDATE_REQUIRED,
    SETUP_INCOMPLETE,
    UNAVAILABLE,
    READY,
}

enum class RecorderHelperProblem {
    DAEMON_STOPPED,
    PAIRING_LOST,
    NOT_RESTORED_AFTER_BOOT,
}

/** 畫面固定顯示順序：電話→LINE 通話→雲端分機→Google Meet；電話由助手用 PHONE_INCOMING 代表來去電。 */
enum class RecorderSourceKind {
    PHONE,
    LINE_CALL,
    CLOUD_PBX,
    GOOGLE_MEET,
}

data class RecorderSource(val kind: RecorderSourceKind, val enabled: Boolean)

data class RecorderHelperReport(
    val state: RecorderHelperState,
    val problem: RecorderHelperProblem?,
    val pendingHandoffs: Int,
    val oldestPendingAtMs: Long?,
    val sources: List<RecorderSource>,
    /** 票 #453：小 app 有沒有開通知讀取；舊版小 app 沒回報時為 null。 */
    val notificationAccessGranted: Boolean? = null,
)

/**
 * 一次查詢的結果。NotInstalled 只在套件確實不存在時出現；簽章不符、provider 所屬套件或
 * V2 讀取權限對不上、查詢被拒、空回應與壞資料都各自保留原因，不混成未安裝。
 */
sealed interface RecorderHelperReading {
    data class Report(val report: RecorderHelperReport) : RecorderHelperReading
    data object NotInstalled : RecorderHelperReading
    data object UpdateRequired : RecorderHelperReading
    data object Untrusted : RecorderHelperReading
    data object Unreadable : RecorderHelperReading
}

/** 本帳號最近一次成功收下的交接收據；None 只在查詢成功且真的沒有紀錄時使用。 */
sealed interface LastHandoffReading {
    data class Stored(val atMs: Long) : LastHandoffReading
    data object None : LastHandoffReading
    data object Unreadable : LastHandoffReading
}

/** 助手查詢與開啟的系統邊界；正式路徑由 Android 實作，測試替身從這裡替換。 */
interface RecorderHelperGateway {
    suspend fun lookup(): RecorderHelperReading
    suspend fun openHelper(): Boolean
}

/**
 * 小 app 的 status provider JSON（票 #181／#183）。純 Kotlin 解析，線路格式照小 app
 * HandoffService.statusJson：只接受 READY／SETUP_INCOMPLETE／UNAVAILABLE 三種回報。
 * 待交接段數缺欄位不是 0 段；來源清單必須恰好四項各自一次，壞掉不信任這份回報。
 */
object RecorderHelperStatus {
    fun parse(raw: String?): RecorderHelperReport? {
        if (raw.isNullOrBlank()) return null
        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return null
        }
        if (obj.requiredLong("protocol") != HandoffProtocol.PROTOCOL.toLong()) return null
        if (obj.requiredLong("schemaVersion") != HandoffProtocol.SCHEMA_VERSION.toLong()) return null
        val state = when (obj.string("state")) {
            "READY" -> RecorderHelperState.READY
            "SETUP_INCOMPLETE" -> RecorderHelperState.SETUP_INCOMPLETE
            "UNAVAILABLE" -> RecorderHelperState.UNAVAILABLE
            else -> return null
        }
        val problem = when (val rawProblem = obj.string("problem")) {
            null -> null
            "DAEMON_STOPPED" -> RecorderHelperProblem.DAEMON_STOPPED
            "PAIRING_LOST" -> RecorderHelperProblem.PAIRING_LOST
            "NOT_RESTORED_AFTER_BOOT" -> RecorderHelperProblem.NOT_RESTORED_AFTER_BOOT
            else -> return null
        }
        val pending = obj.requiredLong("pendingHandoffs") ?: return null
        if (pending < 0) return null
        val pendingHandoffs = pending.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val oldestPendingAt = obj.string("oldestPendingAt")?.let(::instantOrNull)
        val sources = parseSources(obj) ?: return null
        val notificationAccess = obj.bool("notificationAccessGranted")
        return RecorderHelperReport(
            state = state,
            problem = problem,
            pendingHandoffs = pendingHandoffs,
            oldestPendingAtMs = oldestPendingAt,
            sources = sources,
            notificationAccessGranted = notificationAccess,
        )
    }

    private fun parseSources(obj: JSONObject): List<RecorderSource>? {
        val array = obj.optJSONArray("sources") ?: return null
        if (array.length() != RecorderSourceKind.entries.size) return null
        val byKind = mutableMapOf<RecorderSourceKind, Boolean>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: return null
            val kind = when (item.string("kind")) {
                "PHONE_INCOMING", "PHONE_OUTGOING" -> RecorderSourceKind.PHONE
                "LINE_CALL" -> RecorderSourceKind.LINE_CALL
                "CLOUD_PBX" -> RecorderSourceKind.CLOUD_PBX
                "GOOGLE_MEET" -> RecorderSourceKind.GOOGLE_MEET
                else -> return null
            }
            if (kind in byKind) return null
            val enabled = item.bool("enabled") ?: return null
            byKind[kind] = enabled
        }
        if (byKind.size != RecorderSourceKind.entries.size) return null
        return RecorderSourceKind.entries.map { kind -> RecorderSource(kind, byKind.getValue(kind)) }
    }

    private fun instantOrNull(raw: String): Long? = runCatching {
        OffsetDateTime.parse(raw).toInstant().toEpochMilli()
    }.getOrElse {
        runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
    }

    private fun JSONObject.string(key: String): String? =
        if (!has(key) || isNull(key)) null else opt(key) as? String

    private fun JSONObject.bool(key: String): Boolean? =
        if (!has(key) || isNull(key)) null else opt(key) as? Boolean

    private fun JSONObject.requiredLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        val number = opt(key) as? Number ?: return null
        val value = number.toLong()
        return value.takeIf { number.toDouble() == it.toDouble() }
    }
}
