package com.toptomcruise.missy.v2.data.brand

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.timeline.brandLastContact
import java.time.ZoneId

/** 品牌清單的每一列。更新時間取品牌、商機、事實與會議的最大值；會議看本機錄音與雲端轉寫完成時間（換手機仍有後者）。 */
fun brandListRows(vault: Vault, catalog: BrandCatalog, nowMs: Long, zone: ZoneId): List<BrandListEntry> {
    val updated = HashMap<String, Long>()
    fun touch(brandId: String, atMs: Long) {
        if (atMs > (updated[brandId] ?: 0L)) updated[brandId] = atMs
    }
    catalog.cached().forEach { touch(it.brandId, it.updatedAt.toEpochMs()) }
    val deals = vault.allDeals().filter { it.dealId.isNotBlank() }
    deals.forEach { touch(it.brandId, it.updatedAt.toEpochMs()) }
    fun touchFacts(brandId: String, facts: List<BrandFact>) =
        facts.forEach { touch(brandId, maxOf(it.createdAt.toEpochMs(), it.confirmedAt.toEpochMs())) }
    vault.allDealSnapshots().forEach { touchFacts(it.deal.brandId, it.factsList) }
    val sessions = vault.allSessions().associateBy { it.recording_id }
    vault.allDrafts().forEach { row ->
        val draft = runCatching { Draft.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build() }.getOrNull()
            ?: return@forEach
        touch(draft.brandId, draft.transcript.completedAt.toEpochMs())
        sessions[draft.recordingId]?.let { touch(draft.brandId, it.ended_at ?: it.started_at) }
        touchFacts(draft.brandId, draft.brandFactsList)
    }
    return brandListEntries(vault.selectableBrandNames(), deals, updated, brandLastContact(vault, nowMs, zone))
}
