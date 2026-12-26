package com.toptomcruise.missy.v2.data.watch

import com.toptomcruise.missy.v2.CreateWatchRequest
import com.toptomcruise.missy.v2.CreateWatchResponse
import com.toptomcruise.missy.v2.TriggerMeetingWatchRequest
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchListResponse
import com.toptomcruise.missy.v2.WatchMutationRequest
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.domain.WatchNotice
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.net.WatchApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.reminder.Busy
import com.toptomcruise.missy.v2.data.reminder.ToldNotices
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 貼幫我盯著通知：同一個 watchId＋triggeredAtMs 用固定 tag，重貼不重響。 */
fun interface WatchNotifier {
    fun notifyWatch(watch: WatchRule)
}

/**
 * 純函式：偵測行事曆同步前後，有哪些行程被改時間或取消，對得上正在盯的「會議改時間或取消」。
 * 隱私鐵律：只產生日期時間異動或「已取消」短句；地點、參加者、備註絕不離開手機。
 */
object CalendarWatchDiff {
    data class Hit(
        val watch: WatchRule,
        val changeKind: String, // "rescheduled" or "cancelled"
        val changeSummary: String,
        val occurredAtMs: Long,
    )

    private val SHORT_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")

    fun detect(
        watches: List<WatchRule>,
        previous: List<CalendarEvent>,
        current: List<CalendarEvent>,
        nowMs: Long,
        zone: ZoneId,
    ): List<Hit> {
        val meetingWatches = watches.filter {
            it.state == WatchState.WATCH_STATE_ACTIVE && it.kind == WatchKind.WATCH_KIND_MEETING_CHANGED
        }
        if (meetingWatches.isEmpty() || previous.isEmpty()) return emptyList()

        val currentByKey = current.associateBy { "${it.calendarId}:${it.eventId}:${it.instanceStartMs}" }
        val hits = mutableListOf<Hit>()
        for (watch in meetingWatches) {
            val needles = listOf(watch.brandName, watch.dealName)
                .map { it.trim().lowercase() }
                .filter { it.length >= 2 }
            if (needles.isEmpty()) continue

            for (old in previous) {
                val title = old.title.lowercase()
                if (needles.none { title.contains(it) }) continue
                val key = "${old.calendarId}:${old.eventId}:${old.instanceStartMs}"
                val nowEvent = currentByKey[key]
                when {
                    old.cancelled -> Unit
                    nowEvent == null && old.endMs > nowMs -> {
                        hits += Hit(watch, "cancelled", "原本 ${formatShort(old.startMs, zone)} 的會議已取消。", nowMs)
                        break
                    }
                    nowEvent != null && nowEvent.cancelled -> {
                        hits += Hit(watch, "cancelled", "原本 ${formatShort(old.startMs, zone)} 的會議已取消。", nowMs)
                        break
                    }
                    nowEvent != null && (nowEvent.startMs != old.startMs || nowEvent.endMs != old.endMs) -> {
                        hits += Hit(
                            watch,
                            "rescheduled",
                            "從 ${formatShort(old.startMs, zone)} 改到 ${formatShort(nowEvent.startMs, zone)}。",
                            nowMs,
                        )
                        break
                    }
                }
            }
        }
        return hits
    }

    private fun formatShort(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).format(SHORT_TIME)
}

/**
 * 幫我盯著（票 #434）：雲端是真相，手機快取一份在 Vault 供斷網查看；
 * 建立／修改／停掉／復原都是連網動作（失敗照實回報，不做離線佇列或樂觀假成功）。
 */
class WatchCoordinator(
    private val vault: Vault,
    private val api: WatchApi,
    private val clock: Clock,
    private val ids: ClientIds,
    private val zone: () -> ZoneId,
    private val notifier: WatchNotifier? = null,
    private val notificationsAllowed: () -> Boolean = { true },
    private val busy: (nowMs: Long) -> Busy = { Busy() },
) {
    private val toldNotices = ToldNotices(vault)
    private val _watches = MutableStateFlow(loadCached())
    val watches: StateFlow<List<WatchRule>> = _watches.asStateFlow()
    /** 追蹤建立、改時間、停用、恢復、復原或會議異動後通知共用提醒排程重算（不另外造鬧鐘）。 */
    var onChanged: (() -> Unit)? = null

    /** 給商機頁顯示：只回正在盯的，沒有就是空清單（畫面不出現區段）。 */
    fun activeForDeal(dealId: String): List<WatchRule> =
        _watches.value.filter { it.dealId == dealId && it.state == WatchState.WATCH_STATE_ACTIVE }

    /** 只回正在盯的（給對話列出）。 */
    fun activeWatches(): List<WatchRule> =
        _watches.value.filter { it.state == WatchState.WATCH_STATE_ACTIVE }

    suspend fun refresh(dispatch: Boolean = true): List<WatchRule> {
        return try {
            val response = api.listWatches()
            if (response.watchesList != _watches.value) {
                saveCached(response)
                _watches.value = response.watchesList
            }
            if (dispatch) dispatchPendingNotices(response.watchesList)
            response.watchesList
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            _watches.value
        }
    }

    suspend fun create(request: CreateWatchRequest): Result<CreateWatchResponse> = runCatching {
        val withId = if (request.clientMutationId.isBlank()) {
            request.toBuilder().setClientMutationId(ids.nextClientMutationId()).build()
        } else {
            request
        }
        val res = api.createWatch(withId)
        upsertLocal(res.watch)
        res
    }

    suspend fun update(watchId: String, request: UpdateWatchRequest): Result<WatchRule> = runCatching {
        val withId = if (request.clientMutationId.isBlank()) {
            request.toBuilder().setClientMutationId(ids.nextClientMutationId()).build()
        } else {
            request
        }
        val updated = api.updateWatch(watchId, withId)
        upsertLocal(updated)
        updated
    }

    suspend fun stop(watchId: String): Result<WatchRule> = runCatching {
        val updated = api.stopWatch(
            watchId,
            WatchMutationRequest.newBuilder().setClientMutationId(ids.nextClientMutationId()).build(),
        )
        upsertLocal(updated)
        updated
    }

    suspend fun resume(watchId: String): Result<WatchRule> = runCatching {
        val updated = api.resumeWatch(
            watchId,
            WatchMutationRequest.newBuilder().setClientMutationId(ids.nextClientMutationId()).build(),
        )
        upsertLocal(updated)
        updated
    }

    suspend fun undoCreate(watchId: String): Result<WatchRule> = runCatching {
        val updated = api.undoCreateWatch(
            watchId,
            WatchMutationRequest.newBuilder().setClientMutationId(ids.nextClientMutationId()).build(),
        )
        upsertLocal(updated)
        updated
    }

    /** 接現有 CalendarCoordinator 的成功回呼：不另開輪詢，地點／參加者／備註絕不離開手機。 */
    suspend fun onCalendarChanged(previous: List<CalendarEvent>, current: List<CalendarEvent>): Int {
        val hits = CalendarWatchDiff.detect(_watches.value, previous, current, clock.nowMs(), zone())
        var sent = 0
        for (hit in hits) {
            val req = TriggerMeetingWatchRequest.newBuilder()
                .setClientMutationId("mtg_${hit.watch.watchId}_${hit.changeKind}_${hit.occurredAtMs}")
                .setChangeKind(hit.changeKind)
                .setChangeSummary(hit.changeSummary)
                .setOccurredAtMs(hit.occurredAtMs)
                .build()
            val updated = runCatching { api.triggerMeetingWatch(hit.watch.watchId, req) }.getOrNull() ?: continue
            upsertLocal(updated)
            sent += 1
        }
        if (sent > 0) dispatchPendingNotices(_watches.value)
        return sent
    }

    /** 照共用 NoticeRule 決定要不要響；指定時間不佔 DAYTIME 2 次上限；只說日期的留給早報。 */
    fun dispatchPendingNotices(list: List<WatchRule> = _watches.value): WatchNotice.Plan {
        val activeNotifier = notifier ?: return WatchNotice.Plan(emptyList(), emptyList(), null)
        if (!notificationsAllowed()) return WatchNotice.Plan(emptyList(), emptyList(), null)
        val hasTriggered = list.any { it.state == WatchState.WATCH_STATE_TRIGGERED && it.triggeredAtMs > 0L }
        val hasScheduledActive = list.any {
            it.state == WatchState.WATCH_STATE_ACTIVE && it.kind == WatchKind.WATCH_KIND_AT_TIME && it.targetDate.isNotBlank()
        }
        if (!hasTriggered && !hasScheduledActive) {
            return WatchNotice.Plan(emptyList(), emptyList(), null)
        }
        val now = clock.nowMs()
        val state = busy(now)
        val told = if (hasTriggered) toldNotices.all() else emptyList()
        val allSettings = if (hasTriggered) vault.settings() else emptyMap()
        val schedKeys = allSettings.keys.filter { it.startsWith(SCHED_KEY_PREFIX) }.map { it.removePrefix(SCHED_KEY_PREFIX) }.toSet()
        val deferredDays = allSettings
            .filterKeys { it.startsWith(DEFER_KEY_PREFIX) }
            .mapKeys { it.key.removePrefix(DEFER_KEY_PREFIX) }
        val plan = WatchNotice.plan(
            watches = list,
            told = told,
            toldScheduledKeys = schedKeys,
            moment = NoticeRule.Moment(now, zone(), state.recording, state.meetingEndsAtMs),
            deferredBriefDays = deferredDays,
        )
        for (deferred in plan.deferToBrief) {
            vault.setSetting("$DEFER_KEY_PREFIX${deferred.key}", deferred.day)
        }
        for (item in plan.ring) {
            activeNotifier.notifyWatch(item.watch)
            if (item.scheduled) {
                vault.setSetting("$SCHED_KEY_PREFIX${item.key}", now.toString())
            } else {
                toldNotices.mark(item.key, NoticeRule.Kind.DAYTIME, now)
            }
        }
        return plan
    }

    /** 併入早報通知的盯著項目已貼出，記帳避免重複出現。 */
    fun markMorningItemsShown(items: List<WatchRule>) {
        if (items.isEmpty()) return
        val now = clock.nowMs()
        for (item in items) {
            val key = WatchNotice.scheduledKeyOf(item)
            vault.setSetting("$SCHED_KEY_PREFIX$key", now.toString())
            vault.clearSetting("$DEFER_KEY_PREFIX$key")
        }
    }

    private fun upsertLocal(watch: WatchRule) {
        val next = _watches.value.filterNot { it.watchId == watch.watchId } + watch
        _watches.value = next
        saveCached(WatchListResponse.newBuilder().addAllWatches(next).build())
        onChanged?.invoke()
    }

    private fun saveCached(response: WatchListResponse) {
        runCatching { vault.setSetting(KEY_CACHE, ProtoJson.write(response)) }
    }

    private fun loadCached(): List<WatchRule> {
        val raw = runCatching { vault.setting(KEY_CACHE) }.getOrNull() ?: return emptyList()
        return runCatching {
            WatchListResponse.newBuilder().also { ProtoJson.parseInto(raw, it) }.build().watchesList
        }.getOrDefault(emptyList())
    }

    private companion object {
        const val KEY_CACHE = "watches_v1"
        const val SCHED_KEY_PREFIX = "watch_sched:"
        const val DEFER_KEY_PREFIX = "watch_brief_day:"
    }
}
