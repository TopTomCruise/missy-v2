package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.domain.CallLabels
import org.json.JSONObject

/**
 * 票 #182：助手 PR #170（v2Debug）在既有的簽章交接 payload 上新增的可選
 * `verifiedCallerName`。只在既有 parse 已接受的 AUDIO 電話交接邊界讀這一個欄位；
 * 不讀未核實的 `callerName`、`phoneNumber`，也不接受 CALL_STARTED 或非電話來源。
 * 缺欄、非字串型別、空名、號碼與 Unknown number 都由 CallLabels 退回沒有名字。
 *
 * 票 #233／#231：同一個已驗證邊界讀助手 PR #171 的 `verifiedPhoneNumber`，
 * 只拿去比對本機聯絡人；舊的 `phoneNumber` 仍不採信，號碼不寫進 Vault、檔名或日誌。
 */
object VerifiedCallerName {
    const val KEY = "verifiedCallerName"
    const val PHONE_KEY = "verifiedPhoneNumber"

    fun read(payload: String?, handoff: Handoff): String? =
        readField(payload, handoff, KEY)?.let { CallLabels.cleanName(it) }

    fun readPhone(payload: String?, handoff: Handoff): String? =
        readField(payload, handoff, PHONE_KEY)?.trim()?.takeIf { ContactMatcher.normalizePhone(it) != null }

    private fun readField(payload: String?, handoff: Handoff, key: String): String? {
        if (handoff.kind != HandoffKind.AUDIO) return null
        if (handoff.sourceKind != HandoffSource.PHONE_INCOMING && handoff.sourceKind != HandoffSource.PHONE_OUTGOING) {
            return null
        }
        val obj = try {
            JSONObject(payload.orEmpty())
        } catch (_: Exception) {
            return null
        }
        // 只認同一份已驗證的 AUDIO 電話交接，不重跑整份協議解析。
        if (obj.opt("kind") as? String != "AUDIO") return null
        if (obj.opt("handoffId") as? String != handoff.handoffId) return null
        if (HandoffSource.of(obj.opt("sourceKind") as? String) != handoff.sourceKind) return null
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key) as? String
    }
}
