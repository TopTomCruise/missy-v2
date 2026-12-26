package com.toptomcruise.missy.v2.data.calendar

import com.toptomcruise.missy.v2.data.bumpRevision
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
import kotlinx.coroutines.withContext

/** 上次成功讀到的本機行程快照；只在允許讀取時透過 Repository 對外給。 */
data class CalendarSnapshot(
    val events: List<CalendarEvent>,
    val readAtMs: Long,
    val lastSuccessAtMs: Long,
)

/**
 * 票 #185 行事曆讀取與本機快照的狀態機（每個帳號一組，跟著自己的 Vault）：
 * - 未授權／撤銷：不讀 provider、不給舊行程，清掉上次清單與快照。
 * - 勾選：預設不勾；勾選綁定行事曆來源身分（帳號欄位），來源換了沿用同 ID 也不繼承，無法證實就重選。
 *   只讀勾選的行事曆，取消勾選立刻從快照移除該本，其他保留，勾選與快照寫回同一個交易。
 * - 每個獨立 provider 查詢（清單、行程、與會者、母系列）前都重驗權限、授權與選取世代；失效即停，
 *   不把舊選取拿去查後續資料，新選取仍由 rerun 重讀。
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
    private val _changes = MutableStateFlow(0L)
    /** 每次行事曆狀態／快照有更新就遞增，讓首頁的下一場跟著同一份狀態重算。 */
    internal val changes: StateFlow<Long> = _changes.asStateFlow()
    /** 成功套用新快照後通知待錄重排鬧鐘（改時間、刪除）。 */
    internal var onCalendarApplied: (() -> Unit)? = null
    /** 成功套用新快照後通知幫我盯著比對改時間／取消（票 #434；只比對本機資料，地點參加者備註不外傳）。 */
    internal var onCalendarChanged: ((previous: List<CalendarEvent>, current: List<CalendarEvent>) -> Unit)? = null
    private val initialized = kotlinx.coroutines.CompletableDeferred<Unit>()

    private var allowed = false
    private var generation = 0L
    private var inFlight = false
    private var rerun = false
    private var refreshQueued = false
    /** 勾選 id → 當時證實的來源身分；同一個 id 換帳號不可繼承舊勾選。 */
    private var selected: Map<String, CalendarSourceIdentity> = emptyMap()
    /** 當次明確手選但無法證實來源的清單項目；只在同一 session、清單項目完全相同時維持連續性。 */
    private var manualUnverified: Map<String, DeviceCalendar> = emptyMap()
    private var catalog: List<DeviceCalendar> = emptyList()
    private var catalogLoaded = false
    private var snapshot: CalendarSnapshot? = null
    private var lastSuccessAtMs: Long? = null
    private var readFailed = false
    /** 冷啟載回舊快照後，等第一次真的讀完才讓「今天沒有下一場」成立。 */
    private var initialReadDone = true
    /** 上一次成功讀到的（已勾選）行程，只用來判斷同一場改時間；只留記憶體，重開就沒有。 */
    private var lastReadEvents: List<CalendarEvent>? = null
    /** 這次成功重讀後，哪一場（同識別）改了時間；只留記憶體，下一次成功重讀重新算。 */
    private var updatedNext: OccurrenceKey? = null

    internal data class CalendarHomeState(
        val settings: CalendarSettingsUi,
        val snapshot: CalendarSnapshot?,
        val updatedNext: OccurrenceKey?,
        /** 冷啟後第一次讀取是否已結束（成功、失敗或確定沒權限）。 */
        val ready: Boolean = true,
    )

    private data class ReadRequest(val generation: Long, val selectedIds: Set<String>)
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
        selected = stored.selected
        if (grantedNow()) {
            allowed = true
            initialReadDone = false
            applyStoredLocked(stored)
            publishLocked()
            ensureReadLocked()
        } else {
            if (stored.hasPersistedData) store.clearForDenied()
            allowed = false
            initialReadDone = true
            publishLocked()
            initialized.complete(Unit)
        }
    }

    /** 等冷啟動的首次初始化與首次讀取完成（鬧鐘喚醒與點通知進會前準備用）。 */
    internal suspend fun awaitInitialized(timeoutMs: Long = 5_000L): Boolean =
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { initialized.await(); true } ?: false

    /**
     * 系統權限回來或檢查結果變了：新允許就重新讀；被撤銷就立刻停止顯示並清掉舊快照。
     * 已允許時（回到前景 MainActivity.onResume）也重讀一次，行程改時間或新增才跟得上；
     * 同一時間已在讀就合併，不重複讀。
     */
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

    private fun toggleLocked(calendarId: String, selectedNow: Boolean) {
        reconcilePermissionLocked(autoRead = false)
        if (!allowed) return
        val calendar = if (selectedNow) catalog.firstOrNull { it.id == calendarId } ?: return else null
        val identity = calendar?.sourceIdentity()
        val next = if (identity != null) selected + (calendarId to identity) else selected - calendarId
        if (next == selected) return
        selected = next
        // 換勾選不是行程改時間：清掉「已更新」標記，下一次成功讀取重新當基準。
        updatedNext = null
        lastReadEvents = null
        manualUnverified = if (calendar != null && identity != null && !identity.isVerifiable()) {
            manualUnverified + (calendarId to calendar)
        } else {
            manualUnverified - calendarId
        }
        generation++
        snapshot = snapshot?.let { current ->
            current.copy(events = current.events.filter { it.calendarId in next.keys })
        }
        store.saveSelectionAndSnapshot(selected, snapshot)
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

    /**
     * 首頁「下一場」要的同一組狀態：權限、勾選、快照與「已更新」標記一次讀，避免拆開看到不一致的兩份。
     * 系統權限已被撤銷時立刻回未允許（不等背景命令），不露出舊行程。
     */
    internal fun homeState(): CalendarHomeState {
        if (!grantedNow()) {
            commands.trySend(Command.RefreshPermission)
            return CalendarHomeState(CalendarSettingsUi(allowed = false), null, null, ready = true)
        }
        return synchronized(lock) {
            if (!allowed) {
                CalendarHomeState(_state.value, null, null, ready = true)
            } else {
                CalendarHomeState(_state.value, snapshot, updatedNext, ready = initialReadDone)
            }
        }
    }

    /** 待錄到點前的一次成功重讀；失敗、未授權或選取在途中變了都回 false，呼叫端不得用舊快照開麥。 */
    suspend fun rereadNow(): Boolean = withContext(Dispatchers.IO) {
        val request = synchronized(lock) { if (!allowed || !grantedNow()) return@withContext false; ReadRequest(generation, selected.keys.toSet()) }
        if (request.selectedIds.isEmpty()) return@withContext false
        val result: Result<ReadSuccess> = try {
            val calendars = source.calendars(); val now = clock.nowMs()
            val events = readEventsAfterList(request, calendars, calendarWindow(now, zone()))
            if (!grantedNow()) return@withContext false
            Result.success(ReadSuccess(calendars, events, now))
        } catch (cancelled: CancellationException) { throw cancelled } catch (error: Throwable) { Result.failure(error) }
        val applied = synchronized(lock) {
            if (!grantedNow()) { reconcilePermissionLocked(autoRead = false); return@withContext false }
            if (!allowed || request.generation != generation || selected.keys.toSet() != request.selectedIds) return@withContext false
            result.fold(onSuccess = { applySuccessLocked(it); true }, onFailure = { applyFailureLocked(it); false })
        }
        if (applied) onCalendarApplied?.invoke()
        applied
    }

    private fun reconcilePermissionLocked(autoRead: Boolean) {
        if (!grantedNow()) {
            if (allowed) {
                allowed = false
                generation++
                rerun = false
                initialReadDone = true
                clearInMemoryLocked()
                store.clearForDenied()
                publishLocked()
            }
            return
        }
        if (!allowed) {
            allowed = true
            generation++
            initialReadDone = false
            val stored = store.load()
            selected = stored.selected
            applyStoredLocked(stored)
            publishLocked()
            if (autoRead) {
                // 舊請求可能還在路上（撤回後馬上又允許）：讓它回來時只重讀最新權限與選取，不套舊結果。
                if (inFlight) rerun = true else ensureReadLocked()
            }
        } else if (autoRead) {
            // 已允許但回到前景：重讀一次讓改時間／新增的行程進來；inFlight 時 ensureReadLocked 會合併。
            ensureReadLocked()
        }
    }

    private fun applyStoredLocked(stored: StoredCalendar) {
        manualUnverified = emptyMap()
        catalog = stored.catalog
        catalogLoaded = stored.catalogLoaded
        readFailed = stored.readFailed
        lastSuccessAtMs = stored.lastSuccessAtMs
        snapshot = stored.snapshotReadAtMs?.let { at ->
            // 只給已勾選的行事曆行程，就算舊檔裡混到其他本的列也不外流。
            CalendarSnapshot(
                stored.events.filter { it.calendarId in selected.keys },
                at,
                stored.lastSuccessAtMs ?: at,
            )
        }
        if (catalogLoaded) {
            // 上一次清單還在時，先按來源身分核對勾選；對不上的舊勾選不再顯示也不再讀。
            reconcileSelectionLocked(stored.catalog, persist = true)
        }
    }

    /**
     * 清單重新核對與發起查詢前沿用同一個 isVerifiable 判定：可證實來源要求 ID 與帳號欄位完全相符；
     * 無法證實來源只延續當次明確手選、且目前清單仍是同一個完整項目，否則必須重選。
     */
    private fun keepsSelection(id: String, identity: CalendarSourceIdentity, calendar: DeviceCalendar?): Boolean {
        if (calendar == null || calendar.id != id) return false
        if (identity.isVerifiable()) {
            val current = calendar.sourceIdentity()
            return current.isVerifiable() && current == identity
        }
        return manualUnverified[id] == calendar
    }

    /** 把勾選綁在來源身分上：同 ID 但帳號欄位不同、或無法證實同來源的勾選一律移除；全部取消維持空選取。 */
    private fun reconcileSelectionLocked(calendars: List<DeviceCalendar>, persist: Boolean): Boolean {
        val byId = calendars.associateBy { it.id }
        val kept = linkedMapOf<String, CalendarSourceIdentity>()
        selected.forEach { (id, identity) ->
            if (keepsSelection(id, identity, byId[id])) kept[id] = identity
        }
        val keptManual = manualUnverified.filter { (id, calendar) ->
            id in kept && kept[id]?.isVerifiable() == false && byId[id] == calendar
        }
        val selectionChanged = kept != selected
        val manualChanged = keptManual != manualUnverified
        if (!selectionChanged && !manualChanged) return false
        selected = kept
        manualUnverified = keptManual
        if (selectionChanged) {
            updatedNext = null
            lastReadEvents = null
            snapshot = snapshot?.let { current ->
                current.copy(events = current.events.filter { it.calendarId in kept.keys })
            }
            if (persist) store.saveSelectionAndSnapshot(selected, snapshot)
        }
        return selectionChanged
    }

    private fun clearInMemoryLocked() {
        manualUnverified = emptyMap()
        catalog = emptyList()
        catalogLoaded = false
        snapshot = null
        lastSuccessAtMs = null
        readFailed = false
        lastReadEvents = null
        updatedNext = null
    }

    private fun publishLocked() {
        _changes.bumpRevision()
        val list = if (allowed) {
            catalog.map { PhoneCalendarUi(it.id, it.displayName, it.accountName, it.id in selected) }
        } else {
            emptyList()
        }
        val known = if (catalogLoaded) {
            selected.keys.count { id -> catalog.any { it.id == id } }
        } else {
            selected.size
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
                ReadRequest(generation, selected.keys.toSet())
            }
            val result: Result<ReadSuccess> = try {
                val calendars = source.calendars()
                val now = clock.nowMs()
                val window = calendarWindow(now, zone())
                // 放行清單後先確認權限與選取世代仍有效、清單來源帳號沒被換掉，才決定要不要查行程。
                val events = readEventsAfterList(request, calendars, window)
                Result.success(ReadSuccess(calendars, events, now))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Result.failure(error)
            }
            var applied = false
            val again = synchronized(lock) {
                if (!grantedNow()) {
                    reconcilePermissionLocked(autoRead = false)
                    inFlight = false
                    return
                }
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
                        onSuccess = { applySuccessLocked(it); applied = true },
                        onFailure = { applyFailureLocked(it) },
                    )
                    if (rerun) true else {
                        inFlight = false
                        false
                    }
                }
            }
            if (applied) onCalendarApplied?.invoke()
            if (!again) return
        }
    }

    /**
     * 清單回來後才能查行程：先確認授權、選取世代仍相同，再按清單的來源身分核對勾選（換帳號沿用同 ID 就重選）。
     * 之後每個獨立查詢前都用 [stillValid] 重驗；失效就不再啟動行程、與會者或母系列查詢。
     */
    private fun readEventsAfterList(
        request: ReadRequest,
        calendars: List<DeviceCalendar>,
        window: Pair<Long, Long>,
    ): List<CalendarEvent> {
        val effectiveSelection: Set<String> = synchronized(lock) {
            if (!grantedNow()) {
                reconcilePermissionLocked(autoRead = false)
                return emptyList()
            }
            if (!allowed || request.generation != generation) {
                return emptyList()
            }
            if (reconcileSelectionLocked(calendars, persist = true)) {
                publishLocked()
            }
            selected.keys.toSet()
        }
        if (effectiveSelection.isEmpty()) return emptyList()
        val stillValid: () -> Boolean = {
            synchronized(lock) {
                allowed && request.generation == generation && grantedNow()
            }
        }
        if (!stillValid()) return emptyList()
        return source.events(effectiveSelection, window.first, window.second, stillValid)
            .filter { it.calendarId in effectiveSelection }
    }

    private fun applySuccessLocked(success: ReadSuccess) {
        val events = success.events.filter { it.calendarId in selected.keys }
        val nowZone = zone()
        val previousEvents = lastReadEvents ?: snapshot?.events.orEmpty()
        val previousNext = lastReadEvents?.let { NextEventRules.select(it, success.atMs, nowZone) }
        val currentNext = NextEventRules.select(events, success.atMs, nowZone)
        updatedNext = if (NextEventRules.isUpdated(previousNext, currentNext)) currentNext?.occurrenceKey() else null
        lastReadEvents = events
        catalog = success.calendars
        catalogLoaded = true
        snapshot = CalendarSnapshot(events, success.atMs, success.atMs)
        readFailed = false
        lastSuccessAtMs = success.atMs
        initialReadDone = true
        store.saveSuccess(selected, catalog, events, success.atMs)
        publishLocked()
        if (previousEvents.isNotEmpty()) onCalendarChanged?.invoke(previousEvents, events)
        initialized.complete(Unit)
    }

    private fun applyFailureLocked(error: Throwable) {
        if (error is SecurityException) {
            // 系統權限在讀取途中被收回：當成未允許，不保留舊資料。
            allowed = false
            generation++
            rerun = false
            initialReadDone = true
            clearInMemoryLocked()
            store.clearForDenied()
            publishLocked()
            initialized.complete(Unit)
            return
        }
        readFailed = true
        initialReadDone = true
        val failedAt = clock.nowMs()
        store.saveFailure(selected, failedAt, lastSuccessAtMs, catalogLoaded)
        publishLocked()
        initialized.complete(Unit)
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
