package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.brand.UNNAMED_BRAND_NAME
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson

/** 首頁到期待辦現在歸的品牌與商機：每次快照從案子、草稿與品牌目錄解析，改名或改歸屬下次就跟著換。 */
internal class HomeDueBrandingIndex(vault: Vault) {
    private val draftsById = vault.allDrafts().mapNotNull { row ->
        runCatching {
            row.draft_id to Draft.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
        }.getOrNull()
    }.toMap()
    private val dealsById = LinkedHashMap<String, Deal>().apply {
        vault.allDeals().filter { it.dealId.isNotBlank() }.forEach { put(it.dealId, it) }
        vault.allDealSnapshots().map { it.deal }.filter { it.dealId.isNotBlank() }.forEach { putIfAbsent(it.dealId, it) }
    }
    private val brandNames = vault.selectableBrandNames()

    fun of(todo: TodoCard): Pair<String, String> {
        val draft = draftsById[todo.draftId]
        val deal = dealsById[todo.dealId.ifBlank { draft?.dealId.orEmpty() }]
        val draftDeal = draft?.takeIf { todo.dealId.isBlank() || draft.dealId == todo.dealId }
        val brandId = listOfNotNull(deal?.brandId, draftDeal?.brandId).firstOrNull { it.isNotBlank() }.orEmpty()
        fun usableName(raw: String) = raw.takeIf { it.isNotBlank() && it != UNNAMED_BRAND_NAME }.orEmpty()
        val brandName = brandNames[brandId].orEmpty()
            .ifBlank { usableName(deal?.brandDisplayName.orEmpty()) }
            .ifBlank { usableName(draftDeal?.brandDisplayName.orEmpty()) }
        val dealName = listOf(deal?.shortName, draftDeal?.dealShortName, todo.dealShortName)
            .firstOrNull { !it.isNullOrBlank() }
            .orEmpty()
        return brandName to dealName
    }
}
