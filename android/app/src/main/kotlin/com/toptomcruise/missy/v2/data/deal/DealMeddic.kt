package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DealMeddicEvidence
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidence
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.MeddicSource
import com.toptomcruise.missy.v2.data.domain.facetState
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import com.toptomcruise.missy.v2.data.timeline.contactDrafts
import com.toptomcruise.missy.v2.data.timeline.hiddenRecordings
import com.toptomcruise.missy.v2.data.timeline.recordingContact
import java.time.Instant
import java.time.ZoneId

/**
 * 小蛇卡與「有沒有開過會」共用的一次讀取：重算途中寫進新會議，才不會一邊算到、一邊沒有（票 #450）。
 */
class DealMeetingReads(val onThisPhone: Set<String>, val drafts: List<Pair<Draft, Long>>, val snapshot: DealSnapshot?)

fun dealMeetingReads(vault: Vault, dealId: String): DealMeetingReads {
    // 先記本機有哪幾份再讀內容：中間下載下來的那一份寧可兩邊都算，不能兩邊都漏。
    val onThisPhone = vault.allDrafts().mapTo(HashSet()) { it.draft_id }
    val drafts = contactDrafts(vault).filter { (draft, _) -> draft.dealId == dealId }
    return DealMeetingReads(onThisPhone, drafts, vault.dealSnapshot(dealId))
}

/**
 * 一個商機每一場的 MEDDIC（票 #411）。本機有那份草稿就以本機為準（改選、私人跟往來同一套），
 * 本機沒有的（換手機）用雲端快照帶的；同一筆兩邊都有時取版本新的。
 */
fun dealMeddicSources(
    vault: Vault,
    dealId: String,
    zone: ZoneId,
    reads: DealMeetingReads = dealMeetingReads(vault, dealId),
): List<MeddicSource> {
    val cloud = reads.snapshot?.meddicList.orEmpty()
    val cloudByFacet = cloud.associateBy { it.evidence.draftId to it.evidence.facetKey }
    val local = reads.drafts.flatMap { (draft, at) -> localSources(vault, draft, at, cloudByFacet, zone) }
    val onThisPhone = reads.onThisPhone
    val hidden = hiddenRecordings(vault)
    val elsewhere = cloud
        .filter { it.evidence.draftId !in onThisPhone && it.recordingId !in hidden }
        .filterNot { vault.isDraftDeleted(it.evidence.draftId) }
        .map { entry ->
            source(entry.evidence, entry.occurredAt.toEpochMs(), zone, entry.pendingOrNull(), entry.answer)
        }
    return local + elsewhere
}

/** 推進清單「約到第一場業務會議」（票 #413）：這一案有會議就算，通話不算；別支手機錄的分不出種類，照算。 */
fun dealHasMeeting(vault: Vault, reads: DealMeetingReads): Boolean {
    val here = reads.drafts.any { (draft, _) -> recordingContact(vault, draft.recordingId).first == TimelineKind.MEETING }
    if (here) return true
    return reads.snapshot?.draftIdsList.orEmpty().any { it !in reads.onThisPhone && !vault.isDraftDeleted(it) }
}

private fun localSources(
    vault: Vault,
    draft: Draft,
    atMs: Long,
    cloudByFacet: Map<Pair<String, String>, DealMeddicEvidence>,
    zone: ZoneId,
): List<MeddicSource> {
    val cards = vault.pendingCards(draft.draftId).associateBy { it.pendingId }
    val (kind, title) = recordingContact(vault, draft.recordingId)
    return draft.evidenceList.distinctBy { it.facetKey }.map { mine ->
        val entry = cloudByFacet[draft.draftId to mine.facetKey]
        val evidence = entry?.evidence?.takeIf { it.revision > mine.revision } ?: mine
        val card = cards[evidence.pendingId]
        val here = card?.question ?: draft.pendingList.firstOrNull { it.pendingId == evidence.pendingId }
        val there = entry?.pendingOrNull()?.takeIf { it.pendingId == evidence.pendingId }
        val newerThere = there != null && (here == null || there.revision > here.revision)
        val pending = if (newerThere) there else here
        val typed = if (newerThere) "" else card?.answer.orEmpty()
        val answer = typed.ifBlank { entry?.answer.orEmpty() }
            .ifBlank { draft.brandFactsList.firstOrNull { it.brandFactId == pending?.brandFactId }?.text.orEmpty() }
        source(evidence, atMs, zone, pending, answer).copy(title = title, kindLabel = kind.label())
    }
}

private fun source(
    evidence: FacetEvidence,
    atMs: Long,
    zone: ZoneId,
    pending: PendingQuestion?,
    answer: String,
) = MeddicSource(
    draftId = evidence.draftId,
    facetKey = evidence.facetKey,
    state = facetState(evidence.status, evidence.pendingId.isNotEmpty(), pending?.status, answeredWith = pending?.answeredWith),
    atMs = atMs,
    date = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate(),
    statement = evidence.point,
    quotes = evidence.sourceRefsList.map { it.excerpt }.filter { it.isNotBlank() }.distinct(),
    answer = answer,
)

private fun DealMeddicEvidence.pendingOrNull(): PendingQuestion? = if (hasPending()) pending else null

private fun TimelineKind.label(): String = when (this) {
    TimelineKind.CALL -> "通話"
    TimelineKind.LINE_CALL -> "LINE 通話"
    else -> "會議"
}
