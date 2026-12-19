package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.domain.CallLabels
import org.json.JSONObject

/**
 * 票 #182：助手 PR #170（v2Debug）在既有的簽章交接 payload 上新增的可選
 * `verifiedCallerName`。只在既有 parse 已接受的 AUDIO 電話交接邊界讀這一個欄位；
 * 不讀未核實的 `callerName`、`phoneNumber`，也不接受 CALL_STARTED 或非電話來源。
 * 缺欄、非字串型別、空名、號碼與 Unknown number 都由 CallLabels 退回沒有名字。
 */
object VerifiedCallerName {
    const val KEY = "verifiedCallerName"

    fun read(payload: String?, handoff: Handoff): String? {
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
        if (!obj.has(KEY) || obj.isNull(KEY)) return null
        val raw = obj.opt(KEY) as? String ?: return null
        return CallLabels.cleanName(raw)
    }
}
