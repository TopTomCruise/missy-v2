package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.contact.CallMatchRules
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.domain.CallLabels
import org.json.JSONObject

/**
 * 票 #182／#231／#232：只在既有 parse 已接受的 AUDIO 交接邊界讀已核實欄位。
 * 電話號碼只拿來比對本機聯絡人與略過清單（票 #339 存本帳號的通話識別），不寫進檔名或日誌；LINE 名稱只在 AUDIO LINE 交接讀。
 */
object VerifiedCallerName {
    const val KEY = "verifiedCallerName"
    const val PHONE_KEY = "verifiedPhoneNumber"
    const val LINE_KEY = "lineName"
    const val APP_KEY = "appCallerName"

    /** 票 #351：只有這兩種來源的通話收 [APP_KEY]。 */
    val APP_NAME_SOURCES = setOf(HandoffSource.CLOUD_PBX, HandoffSource.GOOGLE_MEET)

    fun readAppName(payload: String?, handoff: Handoff): String? =
        readField(payload, handoff, APP_KEY, APP_NAME_SOURCES)?.let { CallLabels.appName(it) }

    fun read(payload: String?, handoff: Handoff): String? =
        readField(payload, handoff, KEY)?.let { CallLabels.cleanName(it) }

    fun readPhone(payload: String?, handoff: Handoff): String? =
        readField(payload, handoff, PHONE_KEY)?.trim()?.takeIf { ContactMatcher.normalizePhone(it) != null }

    fun readLineName(payload: String?, handoff: Handoff): String? =
        readField(payload, handoff, LINE_KEY, setOf(HandoffSource.LINE_CALL))?.let { CallMatchRules.cleanLineName(it) }

    private fun readField(
        payload: String?,
        handoff: Handoff,
        key: String,
        sources: Set<HandoffSource> = setOf(HandoffSource.PHONE_INCOMING, HandoffSource.PHONE_OUTGOING),
    ): String? {
        if (handoff.kind != HandoffKind.AUDIO || handoff.sourceKind !in sources) return null
        val obj = try { JSONObject(payload.orEmpty()) } catch (_: Exception) { return null }
        if (obj.opt("kind") as? String != "AUDIO") return null
        if (obj.opt("handoffId") as? String != handoff.handoffId) return null
        if (HandoffSource.of(obj.opt("sourceKind") as? String) != handoff.sourceKind) return null
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key) as? String
    }
}
