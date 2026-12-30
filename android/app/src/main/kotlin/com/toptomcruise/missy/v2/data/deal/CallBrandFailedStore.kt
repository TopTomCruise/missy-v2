package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import org.json.JSONObject

/**
 * 票 #546：通話草稿的品牌送出失敗時，把待確認選擇存進該帳號自己的 Vault settings，
 * 重開 App 仍停在對的那一步、保留重試與放棄；不寫進 local_call_match.chosenBrandId，
 * 也不會自動重送或當成已確認。
 */
internal object CallBrandFailedStore {
    private const val PREFIX = "call_brand_failed:"

    private fun key(draftId: String): String = "$PREFIX$draftId"

    fun previousForUndo(
        current: CrossBrandAssignment?,
        brandId: String,
        dealId: String,
    ): CrossBrandAssignment? = current?.takeIf {
        it.phase == CrossBrandPhase.WAITING_UNDO &&
            it.targetDealId.isBlank() &&
            dealId.isNotBlank() &&
            it.targetBrandId == brandId
    }

    fun saveIfCall(vault: Vault, action: CrossBrandAssignment) {
        if (action.phase != CrossBrandPhase.FAILED) return
        val row = vault.draftRow(action.draftId) ?: return
        if (vault.localCallMatch(row.recording_id) == null) return
        vault.setSetting(key(action.draftId), encode(action))
    }

    fun clear(vault: Vault, draftId: String) {
        vault.clearSetting(key(draftId))
    }

    fun load(vault: Vault): LinkedHashMap<String, CrossBrandAssignment> {
        val loaded = LinkedHashMap<String, CrossBrandAssignment>()
        val entries = runCatching { vault.settings() }.getOrNull().orEmpty()
        for ((settingKey, raw) in entries) {
            if (!settingKey.startsWith(PREFIX)) continue
            val draftId = settingKey.removePrefix(PREFIX)
            val parsed = runCatching { decode(raw) }.getOrNull()
            val row = parsed?.let { vault.draftRow(it.draftId) }
            val draft = row?.let { runCatching { vault.draft(it.draft_id) }.getOrNull() }
            val valid = parsed != null &&
                parsed.draftId == draftId &&
                row != null &&
                vault.localCallMatch(row.recording_id) != null &&
                draft != null &&
                draft.revision <= parsed.selectionBase
            if (!valid) {
                vault.clearSetting(settingKey)
                continue
            }
            loaded[parsed.clientMutationId] = parsed
        }
        return loaded
    }

    private fun encode(action: CrossBrandAssignment): String = JSONObject().apply {
        put("clientMutationId", action.clientMutationId)
        put("draftId", action.draftId)
        put("workspaceId", action.workspaceId)
        put("targetBrandId", action.targetBrandId)
        put("targetBrandDisplayName", action.targetBrandDisplayName)
        put("targetDealId", action.targetDealId)
        put("targetDealShortName", action.targetDealShortName)
        put("previousBrandId", action.previousBrandId)
        put("previousBrandDisplayName", action.previousBrandDisplayName)
        put("previousDealId", action.previousDealId)
        put("previousDealShortName", action.previousDealShortName)
        put("previousRevision", action.previousRevision)
        put("selectionBase", action.selectionBase)
        put("rejection", action.rejection?.name ?: "")
        put("newBrand", action.newBrand)
        put("learnTerms", action.learnTerms)
        put("failureMessage", action.failureMessage ?: "")
    }.toString()

    private fun decode(raw: String): CrossBrandAssignment {
        val json = JSONObject(raw)
        val rejectionName = json.optString("rejection")
        val rejection = rejectionName.takeIf { it.isNotBlank() }?.let {
            runCatching { MutationRejection.valueOf(it) }.getOrNull()
        }
        return CrossBrandAssignment(
            learnTerms = json.optBoolean("learnTerms", true),
            clientMutationId = json.getString("clientMutationId"),
            draftId = json.getString("draftId"),
            workspaceId = json.optString("workspaceId"),
            targetBrandId = json.optString("targetBrandId"),
            targetBrandDisplayName = json.optString("targetBrandDisplayName"),
            targetDealId = json.optString("targetDealId"),
            targetDealShortName = json.optString("targetDealShortName"),
            previousBrandId = json.optString("previousBrandId"),
            previousBrandDisplayName = json.optString("previousBrandDisplayName"),
            previousDealId = json.optString("previousDealId"),
            previousDealShortName = json.optString("previousDealShortName"),
            previousRevision = json.optLong("previousRevision"),
            selectionBase = json.optLong("selectionBase"),
            notBefore = 0L,
            phase = CrossBrandPhase.FAILED,
            rejection = rejection,
            retried = false,
            newBrand = json.optBoolean("newBrand", false),
            failureMessage = json.optString("failureMessage").takeIf { it.isNotBlank() },
        )
    }
}
