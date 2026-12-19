package com.toptomcruise.missy.v2.data.calendar

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.state.CalendarSettingsUi
import com.toptomcruise.missy.v2.data.state.PhoneCalendarUi
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 上次成功讀到的本機行程快照；只在允許讀取時透過 Repository 對外給。 */
data class CalendarSnapshot(
    val events: List<CalendarEvent>,
    val readAtMs: Long,
    val lastSuccessAtMs: Long,
)

/**
 * 票 #185 行事曆讀取與本機快照的狀態機（每個帳號一組，跟著自己的 Vault）：
 * - 未授權／撤銷：不讀 provider、不給舊行程，清掉上次清單與快照。
 * - 勾選：預設不勾；只讀勾選的行事曆，取消勾選立刻從快照移除該本，其他保留，勾選與快照寫回同一個交易。
 * - 失敗：保留上次成功資料與勾選，明示失敗（記錄 lastSuccessAtMs），下次成功才恢復成功狀態。
 * - 同一時間重複請求合併成一次讀取、一次成功更新；選取在讀取途中改變時舊結果直接丟掉，
 *   只用最新選取再讀一次，不讓舊請求蓋回新選取。
 * 帳號隔離沿用 V2：每個帳號自己的 Vault／Repository，換帳號整個 coordinator 換掉，舊請求只寫回自己的金庫。
 */
class CalendarCoordinator(
    private val vault: Vault,
    private val source: CalendarSource,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val scope: CoroutineScope,
    private val hasPermission: () -> Boolean,
) {
    private val store = CalendarStore(vault)
    private val lock = Any()
    private val _state = MutableStateFlow(CalendarSettingsUi())
    val state: StateFlow<CalendarSettingsUi> = _state.asStateFlow()

    private var allowed = false
    private var generation = 0L
    private var inFlight = false
    private var rerun = false
    private var refreshQueued = false
    private var selectedIds: Set<String> = emptySet()
    private var catalog: List<DeviceCalendar> = emptyList()
    private var catalogLoaded = false
    private var snapshot: CalendarSnapshot? = null
    private var lastSuccessAtMs: Long? = null
    private var readFailed = false

    private data class ReadRequest(val generation: Long, val selected: Set<String>)
    private class ReadSuccess(val calendars: List<DeviceCalendar>, val events: List<CalendarEvent>, val atMs: Long)

    private sealed interface Command {
        data object Initialize : Command
        data object RefreshPermission : Command
        data object RequestRefresh : Command
        data class Toggle(val calendarId: String, val selected: Boolean) : Command
    }

    private val commands = Channel<Command>(Channel.UNLIMITED)

    init {
        // 金庫讀寫與清理一律在 IO 佇列上依序做，主執行緒不碰 SQLite（冷啟動查詢數留給既有流程）。
        scope.launch(Dispatchers.IO) {
            for (command in commands) {
                synchronized(lock) {
                    when (command) {
                        Command.Initialize -> initializeLocked()
                        Command.RefreshPermission -> reconcilePermissionLocked(autoRead = true)
                        Command.RequestRefresh -> {
                            refreshQueued = false
                            reconcilePermissionLocked(autoRead = false)
                            if (allowed) ensureReadLocked()
                        }
                        is Command.Toggle -> toggleLocked(command.calendarId, command.selected)
                    }
                }
            }
        }
        commands.trySend(Command.Initialize)
    }

    private fun initializeLocked() {
        val stored = store.load()
        selectedIds = stored.selectedIds
        if (grantedNow()) {
            allowed = true
            applyStoredLocked(stored)
            publishLocked()
            ensureReadLocked()
        } else {
            if (stored.hasPersistedData) store.clearForDenied()
            allowed = false
            publishLocked()
        }
    }

    /** 系統權限回來或檢查結果變了：新允許就重新讀；被撤銷就立刻停止顯示並清掉舊快照。 */
    fun refreshPermission() {
        commands.trySend(Command.RefreshPermission)
    }

    /** 使用者按重新整理或背景重讀；同一時間已在讀或已排著一次重讀就合併，不重複讀、不重複刷新畫面。 */
    fun requestRefresh() {
        synchronized(lock) {
            if (inFlight || refreshQueued) return
            refreshQueued = true
        }
        commands.trySend(Command.RequestRefresh)
    }

    fun setSelected(calendarId: String, selected: Boolean) {
        commands.trySend(Command.Toggle(calendarId, selected))
    }

    private fun toggleLocked(calendarId: String, selected: Boolean) {
        reconcilePermissionLocked(autoRead = false)
        if (!allowed) return
        val next = if (selected) selectedIds + calendarId else selectedIds - calendarId
        if (next == selectedIds) return
        selectedIds = next
        generation++
        snapshot = snapshot?.let { current ->
            current.copy(events = current.events.filter { it.calendarId in next })
        }
        store.saveSelectionAndSnapshot(selectedIds, snapshot)
        publishLocked()
        if (inFlight) {
            rerun = true
        } else {
            ensureReadLocked()
        }
    }

    /** 唯讀快照：未授權或撤銷後一律 null，不把舊行程拿出來；主執行緒只讀記憶體與系統權限。 */
    fun snapshot(): CalendarSnapshot? {
        if (!grantedNow()) {
            commands.trySend(Command.RefreshPermission)
            return null
        }
        return synchronized(lock) { if (allowed) snapshot else null }
    }

    private fun reconcilePermissionLocked(autoRead: Boolean) {
        if (!grantedNow()) {
            if (allowed) {
                allowed = false
                generation++
                rerun = false
                clearInMemoryLocked()
                store.clearForDenied()
                publishLocked()
            }
            return
        }
        if (!allowed) {
            allowed = true
            generation++
            val stored = store.load()
            selectedIds = stored.selectedIds
            applyStoredLocked(stored)
            publishLocked()
            if (autoRead) {
                // 舊請求可能還在路上（撤回後馬上又允許）：讓它回來時只重讀最新權限與選取，不套舊結果。
                if (inFlight) rerun = true else ensureReadLocked()
            }
        }
    }

    private fun applyStoredLocked(stored: StoredCalendar) {
        catalog = stored.catalog
        catalogLoaded = stored.catalogLoaded
        readFailed = stored.readFailed
        lastSuccessAtMs = stored.lastSuccessAtMs
        snapshot = stored.snapshotReadAtMs?.let { at ->
            // 只給已勾選的行事曆行程，就算舊檔裡混到其他本的列也不外流。
            CalendarSnapshot(
                stored.events.filter { it.calendarId in selectedIds },
                at,
                stored.lastSuccessAtMs ?: at,
            )
        }
    }

    private fun clearInMemoryLocked() {
        catalog = emptyList()
        catalogLoaded = false
        snapshot = null
        lastSuccessAtMs = null
        readFailed = false
    }

    private fun publishLocked() {
        val list = if (allowed) {
            catalog.map { PhoneCalendarUi(it.id, it.displayName, it.accountName, it.id in selectedIds) }
        } else {
            emptyList()
        }
        val known = if (catalogLoaded) {
            selectedIds.count { id -> catalog.any { it.id == id } }
        } else {
            selectedIds.size
        }
        _state.value = CalendarSettingsUi(
            allowed = allowed,
            readFailed = allowed && readFailed,
            calendars = list,
            selectedCount = if (allowed) known else 0,
            lastSuccessAtMs = if (allowed) lastSuccessAtMs else null,
            hasSnapshot = allowed && snapshot != null,
            catalogLoaded = allowed && catalogLoaded,
        )
    }

    private fun ensureReadLocked() {
        if (!allowed || inFlight) return
        inFlight = true
        rerun = false
        scope.launch(Dispatchers.IO) { readLoop() }
    }

    private suspend fun readLoop() {
        while (true) {
            val request = synchronized(lock) {
                if (!allowed) {
                    inFlight = false
                    return
                }
                rerun = false
                ReadRequest(generation, selectedIds.toSet())
            }
            val result: Result<ReadSuccess> = try {
                val calendars = source.calendars()
                val now = clock.nowMs()
                val window = calendarWindow(now, zone())
                val events = if (request.selected.isEmpty()) {
                    emptyList()
                } else {
                    source.events(request.selected, window.first, window.second)
                        .filter { it.calendarId in request.selected }
                }
                Result.success(ReadSuccess(calendars, events, now))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
            val again = synchronized(lock) {
                if (!allowed) {
                    inFlight = false
                    return
                }
                if (request.generation != generation) {
                    // 讀取途中選取或權限變了：這份結果不算數；選取有變就只用最新選取再讀一次。
                    if (rerun) true else {
                        inFlight = false
                        false
                    }
                } else {
                    result.fold(
                        onSuccess = { applySuccessLocked(it) },
                        onFailure = { applyFailureLocked(it) },
                    )
                    if (rerun) true else {
                        inFlight = false
                        false
                    }
                }
            }
            if (!again) return
        }
    }

    private fun applySuccessLocked(success: ReadSuccess) {
        val events = success.events.filter { it.calendarId in selectedIds }
        catalog = success.calendars
        catalogLoaded = true
        snapshot = CalendarSnapshot(events, success.atMs, success.atMs)
        readFailed = false
        lastSuccessAtMs = success.atMs
        store.saveSuccess(selectedIds, catalog, events, success.atMs)
        publishLocked()
    }

    private fun applyFailureLocked(error: Throwable) {
        if (error is SecurityException) {
            // 系統權限在讀取途中被收回：當成未允許，不保留舊資料。
            allowed = false
            generation++
            rerun = false
            clearInMemoryLocked()
            store.clearForDenied()
            publishLocked()
            return
        }
        readFailed = true
        val failedAt = clock.nowMs()
        store.saveFailure(selectedIds, failedAt, lastSuccessAtMs, catalogLoaded)
        publishLocked()
    }

    private fun grantedNow(): Boolean = runCatching { hasPermission() }.getOrDefault(false)

    companion object {
        private const val LOOKBACK_DAYS = 7L
        private const val LOOKAHEAD_DAYS = 36L

        /** 本機快照的讀取窗：今天前 7 天到往後 36 天（含今天共 6 週），足夠上一週、本週與下幾週。 */
        internal fun calendarWindow(nowMs: Long, zone: ZoneId): Pair<Long, Long> {
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            val from = today.minusDays(LOOKBACK_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
            val until = today.plusDays(LOOKAHEAD_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
            return from to until
        }
    }
}
