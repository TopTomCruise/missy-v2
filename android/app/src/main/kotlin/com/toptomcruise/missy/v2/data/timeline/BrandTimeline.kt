package com.toptomcruise.missy.v2.data.timeline

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.MeetingLabels
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import com.toptomcruise.missy.v2.data.net.ProtoJson
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 商機頁「往來」（票 #396）：節點來源與排法。排序、「今天」節點與相隔天數照 V0 `BrandScreens.kt`。 */
enum class TimelineKind { MEETING, CALL, LINE_CALL, NOTE, UPDATE, MAIL }

data class TimelineItem(
    val kind: TimelineKind,
    val date: LocalDate,
    /** 同一天內的先後。 */
    val atMs: Long,
    /** 會議標題、通話對方、寄件人或紀錄全文；更新狀況是空字串。 */
    val title: String = "",
    val durationMs: Long = 0,
    val hasTranscript: Boolean = false,
    val draftId: String = "",
    val noteId: String = "",
    val suggestionId: String = "",
    /** 更新狀況套用了幾項。 */
    val updateCount: Int = 0,
    /** 改、刪紀錄要帶的版本。 */
    val revision: Long = 0,
    /** 匯入名單帶進來的（票 #443）。 */
    val imported: Boolean = false,
    /** 原文看不出哪一天：[date] 沒有意義，排在最底下。 */
    val undated: Boolean = false,
    /** 來信（票 #433）：唯讀。 */
    val mailId: String = "",
    /** 客戶原話的開頭一句，或 Missy 整理的一句重點。 */
    val excerpt: String = "",
    /** true＝Missy 整理的一句重點；false＝客戶原話開頭。 */
    val excerptIsSummary: Boolean = false,
)

/** 往來脊上的一個節點；[item] 是 null 就是「今天」。 */
data class SpineEntry(val item: TimelineItem?, val date: LocalDate, val gapDaysBelow: Long?)

/** 新的在上；有任何往來才放「今天」。紀錄不能選未來日期，這版沒有未來節點。 */
fun timelineSpine(items: List<TimelineItem>, today: LocalDate): List<SpineEntry> {
    if (items.isEmpty()) return emptyList()
    val (undated, dated) = items.partition { it.undated }
    val sorted = dated.sortedWith(compareByDescending<TimelineItem> { it.date }.thenByDescending { it.atMs })
    // 時區往回跳時，剛記的那筆可能比「今天」晚一天：照日期放在今天上面。
    val ahead = sorted.filter { it.date > today }
    val rows: List<Pair<TimelineItem?, LocalDate>> =
        ahead.map { it to it.date } + listOf(null to today) + sorted.drop(ahead.size).map { it to it.date }
    return rows.mapIndexed { index, (item, date) ->
        SpineEntry(item, date, gapDays(date, rows.getOrNull(index + 1)?.second))
    } + undated.sortedByDescending { it.atMs }.map { SpineEntry(it, it.date, null) }
}

/** 兩個相鄰節點相隔幾天；同一天回 null。 */
fun gapDays(newer: LocalDate, older: LocalDate?): Long? =
    older?.let { ChronoUnit.DAYS.between(it, newer) }?.takeIf { it > 0 }

private fun day(ms: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

private fun parsedDate(raw: String): LocalDate? = runCatching { LocalDate.parse(raw) }.getOrNull()

/** 不算進商機的錄音：略過清單裡的和手動標成私人的。 */
internal fun hiddenRecordings(vault: Vault): Set<String> {
    val hidden = vault.callSkips.allSkipped().mapTo(HashSet()) { it.recordingId }
    vault.allCallJudgements().filter { it.manualPrivateAtMs != null }.forEach { hidden += it.recordingId }
    return hidden
}

/** 這段錄音是會議還是通話，以及叫什麼（會議標題或通話對方）。 */
internal fun recordingContact(vault: Vault, recordingId: String): Pair<TimelineKind, String> {
    val call = vault.callLabel(recordingId) != null || vault.callJudgement(recordingId) != null ||
        vault.isHandoffRecording(recordingId)
    val identity = if (call) vault.callIdentityFromLocalRows(recordingId) else null
    return when {
        identity == null ->
            TimelineKind.MEETING to MeetingLabels.cleanTitle(vault.meetingLabel(recordingId)?.title).orEmpty()
        identity.source == CallSourceKind.LINE -> TimelineKind.LINE_CALL to identity.name.orEmpty()
        else -> TimelineKind.CALL to identity.name.orEmpty()
    }
}

/**
 * 本機草稿裡算得上往來的那些：略過清單裡的（私人、太短）和手動標成私人的不列。
 * 使用者救回來的通話已離開略過清單，照列。
 * 時間用本機錄音的開始時間；換手機沒有錄音就用雲端帶的。
 */
internal fun contactDrafts(vault: Vault): List<Pair<Draft, Long>> {
    val hidden = hiddenRecordings(vault)
    return vault.allDrafts().mapNotNull { row ->
        val draft = runCatching { Draft.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build() }.getOrNull()
            ?: return@mapNotNull null
        if (draft.recordingId in hidden) return@mapNotNull null
        val at = vault.session(draft.recordingId)?.started_at
            ?: if (draft.hasOccurredAt()) draft.occurredAt.toEpochMs() else row.fetched_at
        draft to at
    }
}

private fun draftItem(vault: Vault, draft: Draft, at: Long, nowMs: Long, zone: ZoneId): TimelineItem {
    val recordingId = draft.recordingId
    val session = vault.session(recordingId)
    val (kind, title) = recordingContact(vault, recordingId)
    // 逐字稿只在本機留 30 天：過了節點還在，不再寫「有逐字稿」。
    val hasTranscript = session != null && !Retention.isExpired(session.transcript_expires_at, nowMs) &&
        vault.transcriptLines(recordingId).isNotEmpty()
    return TimelineItem(
        kind = kind,
        date = day(at, zone),
        atMs = at,
        title = title,
        durationMs = session?.duration_ms ?: 0,
        hasTranscript = hasTranscript,
        draftId = draft.draftId,
    )
}

/** 一個商機的往來。草稿歸到哪一案就出現在哪一案（系統猜的或已確認都算），改選就跟著走。 */
fun dealTimeline(vault: Vault, dealId: String, nowMs: Long, zone: ZoneId): List<TimelineItem> {
    val meetings = contactDrafts(vault)
        .filter { (draft, _) -> draft.dealId == dealId }
        .map { (draft, at) -> draftItem(vault, draft, at, nowMs, zone) }
    val snapshot = vault.dealSnapshot(dealId) ?: return meetings
    val notes = snapshot.notesList.mapNotNull { note ->
        val date = parsedDate(note.occurredOn)
        // 只有匯入的可以沒日期；其他讀不出日期的照舊不列。
        if (date == null && !(note.imported && note.occurredOn.isEmpty())) return@mapNotNull null
        TimelineItem(
            TimelineKind.NOTE, date ?: LocalDate.MIN, note.createdAt.toEpochMs(), title = note.text, noteId = note.noteId,
            revision = note.revision, imported = note.imported, undated = date == null,
        )
    }
    val updates = snapshot.appliedUpdatesList.map { update ->
        val at = update.createdAt.toEpochMs()
        TimelineItem(TimelineKind.UPDATE, day(at, zone), at, suggestionId = update.suggestionId, updateCount = update.itemsCount)
    }
    val mails = snapshot.mailsList.mapNotNull { mail ->
        val date = parsedDate(mail.receivedOn) ?: return@mapNotNull null
        TimelineItem(
            TimelineKind.MAIL, date, date.atStartOfDay(zone).toInstant().toEpochMilli(),
            title = mail.senderName, mailId = mail.mailId, excerpt = mail.excerpt, excerptIsSummary = mail.excerptIsSummary,
        )
    }
    return meetings + notes + updates + mails
}

/** 每個品牌最後一次聯絡：會議、通話、LINE 與手動紀錄，今天以前的；更新狀況不算。 */
fun brandLastContact(vault: Vault, nowMs: Long, zone: ZoneId): Map<String, LocalDate> {
    val today = day(nowMs, zone)
    val last = HashMap<String, LocalDate>()
    fun touch(brandId: String, date: LocalDate) {
        if (date <= today && (last[brandId]?.let { date > it } != false)) last[brandId] = date
    }
    contactDrafts(vault).forEach { (draft, at) -> touch(draft.brandId, day(at, zone)) }
    vault.allDeals().forEach { deal -> parsedDate(deal.lastNoteOn)?.let { touch(deal.brandId, it) } }
    return last
}
