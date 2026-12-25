package com.toptomcruise.missy.v2.data.brief

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.MorningBriefAction
import com.toptomcruise.missy.v2.MorningBriefActionKind
import com.toptomcruise.missy.v2.MorningBriefItem
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.PendingMailAction
import com.toptomcruise.missy.v2.PendingMailActionKind
import com.toptomcruise.missy.v2.PendingMailItem
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineActionRecord
import com.toptomcruise.missy.v2.data.draft.OnlineSendOutcome
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.sendOnlineAction
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** 右滑加入待辦、左滑明天再提、移除。本來就是待辦的卡，完成、加入、移除走待辦自己的那一套。 */
enum class BriefActionKind { ADD, SNOOZE, REMOVE }

data class BriefAction(
    override val clientMutationId: String,
    val item: MorningBriefItem,
    val workspaceId: String,
    val day: String,
    val kind: BriefActionKind,
    val removalReason: SuppressionReason? = null,
    override val phase: OnlineActionPhase = OnlineActionPhase.WAITING_UNDO,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    override val needsRefresh: Boolean = false,
    override val retried: Boolean = false,
) : OnlineActionRecord<BriefAction> {
    override val entityId: String get() = item.itemId
    override val draftId: String get() = ""

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): BriefAction = copy(phase = phase, rejection = rejection, needsRefresh = needsRefresh, retried = retried, notBefore = notBefore)
}

/** 首頁上的一張卡。[failedId] 有值＝上一次送出沒成功，卡片回來並給重試。 */
data class BriefCardUi(
    val itemId: String,
    val dealId: String,
    val brandId: String,
    val brandName: String,
    val dealName: String,
    val reason: String,
    val nextStep: String,
    val todo: TodoCard? = null,
    val failedId: String? = null,
)

data class HomeBriefUi(
    val cards: List<BriefCardUi> = emptyList(),
    /** 已經在「今天先追」出現、或今天按了明天再提的待辦：首頁的到期清單不再列。 */
    val hiddenTodoIds: Set<String> = emptySet(),
    /** 票 #433：待確認歸屬的來信（兩品牌／陌生寄件人）。 */
    val pendingMails: List<PendingMailItem> = emptyList(),
    /** 票 #433：Gmail 授權過期滿 30 天刪資料前的單次提醒。 */
    val gmailExpiryNotice: String = "",
    /** 票 #434：到期沒發生或商機結束自動停掉的盯著。 */
    val watchNotices: List<com.toptomcruise.missy.v2.WatchBriefNotice> = emptyList(),
)

/**
 * 票 #431：首頁「今天先追」。雲端半夜整理，手機只讀當天那一份並記在本機（斷網照樣看得到）。
 * 左滑、移除、右滑加入待辦跟其他連網動作同一套：4 秒內可復原，之後才送。
 */
class MorningBriefCoordinator(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val ids: ClientIds,
    schedule: (Long) -> Unit,
    /** 走既有的「商機新增待辦」那一條路。 */
    private val addTodo: suspend (workspaceId: String, dealId: String, text: String, dueDate: String, clientMutationId: String) -> Unit,
) {
    private val changes = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changes.asStateFlow()

    private val engine = OnlineActionEngine<BriefAction>(clock, schedule, ::changed)
    private val fetching = Mutex()

    @Volatile
    private var fetchedAtMs: Long? = null

    /** 這一份變了（拿到新的、滑掉一張）：早上那一則跟著對一次。 */
    @Volatile
    var onChanged: (() -> Unit)? = null

    /** 最後一次雲端有回話的時刻。 */
    @Volatile
    private var answeredAtMs: Long? = null

    @Volatile
    private var expiryAckedDay: String? = null

    private fun changed() {
        changes.update { it + 1 }
        onChanged?.invoke()
    }

    /** 雲端給過這個帳號早報、或手機上有商機：每天早上值得去拿一次。 */
    fun available(): Boolean = vault.setting(KEY) != null || vault.allDeals().isNotEmpty()

    fun answeredSince(atMs: Long): Boolean = answeredAtMs.let { it != null && it >= atMs }

    private fun today(): String = Instant.ofEpochMilli(clock.nowMs()).atZone(TAIPEI).toLocalDate().toString()

    /** 本機那一份超過幾分鐘沒跟雲端對過。 */
    fun stale(): Boolean = fetchedAtMs.let { it == null || clock.nowMs() - it >= REFRESH_AFTER_MS }

    /** 讀雲端今天那一份；失敗（斷網、舊雲端）就照舊顯示本機的。 */
    suspend fun refresh() {
        if (!fetching.tryLock()) return
        try {
            fetch()
        } finally {
            fetching.unlock()
        }
    }

    /** 早上那一則要用：別人正在拿就等他拿完；[sinceMs] 之後已經拿到過就不再拿。 */
    suspend fun refreshSince(sinceMs: Long) {
        fetching.withLock { if (!answeredSince(sinceMs)) fetch() }
    }

    private suspend fun fetch() {
        try {
            val asked = clock.nowMs()
            fetchedAtMs = asked
            // 私人刪除雲端還沒回覆刪好：這時讀回來的那一份可能還含那場通話。
            if (deletionUnsettled()) return
            val brief = api.morningBrief()
            if (deletionUnsettled()) return
            if (brief.day.isNotEmpty()) {
                for (item in brief.itemsList) {
                    if (item.hasTodo() && item.todo.revision > (vault.todo(item.todo.todoId)?.revision ?: 0L)) vault.saveTodo(item.todo)
                }
                val marks = JSONObject()
                brief.itemsList.filterNot { it.hasTodo() }.forEach { marks.put(it.itemId, dealMark(it.dealId)) }
                store(Cached(brief, marks))
            }
            // 舊雲端沒有早報也算回過話：不必一直重試。
            answeredAtMs = asked
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 下一次快照過了間隔再試。
        }
    }

    private fun deletionUnsettled(): Boolean =
        vault.cloudDeletions.hasUndoable() || vault.cloudDeletions.pending().isNotEmpty()

    /** [marks]：「沒有待辦」的卡抓回來當下，那個商機在手機上的樣子。 */
    private class Cached(val brief: MorningBrief, val marks: JSONObject)

    /**
     * 雲端整理那種卡時看的事實，手機上看得到的這一半：階段、紀錄、成交日、會議、還沒做完的待辦。
     * 之後變了就先收起、回雲端問還算不算。
     */
    private fun dealMark(dealId: String): String {
        val deal = vault.deal(dealId)
        val snapshot = vault.dealSnapshot(dealId)
        val open = vault.allTodos()
            .filter { it.dealId == dealId && it.state in OPEN_STATES }
            .map { it.todoId }
            .sorted()
        return listOf(
            deal?.stageValue ?: 0,
            deal?.notesRevision ?: 0L,
            snapshot?.expectedClose?.date.orEmpty(),
            snapshot?.appliedUpdatesCount ?: 0,
            snapshot?.draftIdsCount ?: 0,
            open,
        ).joinToString("|")
    }

    private fun store(cached: Cached) {
        val value = "${vault.privateDeletionMark()}\n${cached.marks}\n${ProtoJson.write(cached.brief)}"
        if (value == vault.setting(KEY)) return
        vault.setSetting(KEY, value)
        changed()
    }

    /** 本機記的今天那一份；不是今天的、或之後又刪過私人通話的都不算。 */
    private fun cached(): Cached? {
        val value = vault.setting(KEY) ?: return null
        if (value.substringBefore('\n').toIntOrNull() != vault.privateDeletionMark()) return null
        val rest = value.substringAfter('\n')
        val cached = runCatching {
            val brief = MorningBrief.newBuilder().also { ProtoJson.parseInto(rest.substringAfter('\n'), it) }.build()
            Cached(brief, JSONObject(rest.substringBefore('\n')))
        }.getOrNull()
        return cached?.takeIf { it.brief.day == today() }
    }

    /** 畫面上的那一份。[shown] 回這件待辦現在畫面上的樣子（含 4 秒復原窗裡還沒送出的動作）。 */
    fun snapshot(shown: (todoId: String) -> TodoCard?): HomeBriefUi {
        val cached = cached() ?: return HomeBriefUi()
        val brief = cached.brief
        val hidden = brief.snoozedTodoIdsList.toMutableSet()
        val cards = brief.itemsList.mapNotNull { item ->
            val action = engine.current(item.itemId)
            val failed = action?.phase == OnlineActionPhase.FAILED
            if (action != null && !failed) {
                if (action.kind == BriefActionKind.SNOOZE && item.hasTodo()) hidden += item.todo.todoId
                return@mapNotNull null
            }
            // 商機在手機上已經結案：不等雲端。
            if (vault.deal(item.dealId)?.stage in CLOSED_STAGES) return@mapNotNull null
            var nextStep = item.nextStep
            var todo: TodoCard? = null
            if (!item.hasTodo() && cached.marks.optString(item.itemId) != dealMark(item.dealId)) {
                fetchedAtMs = null
                return@mapNotNull null
            }
            if (item.hasTodo()) {
                val now = shown(item.todo.todoId) ?: item.todo
                // 做完、移除、稍後（不管在哪裡按的）就不再是今天要追的那件事。
                if (now.state != item.todo.state || TodoSnooze.isSnoozing(now, clock.nowMs())) return@mapNotNull null
                todo = now
                nextStep = now.text
                hidden += now.todoId
            }
            BriefCardUi(
                itemId = item.itemId,
                dealId = item.dealId,
                brandId = item.brandId,
                brandName = item.brandName,
                dealName = item.dealName,
                reason = item.reason,
                nextStep = nextStep,
                todo = todo,
                failedId = action?.clientMutationId,
            )
        }
        return HomeBriefUi(
            cards = cards.take(MAX_CARDS),
            hiddenTodoIds = hidden,
            pendingMails = brief.pendingMailsList,
            gmailExpiryNotice = brief.gmailExpiryNotice,
            watchNotices = brief.watchNoticesList,
        )
    }

    /** 票 #433：處理早報待確認來信（連網，成功後移除本機快取並重新對雲端）。 */
    suspend fun actOnPendingMail(
        mailId: String,
        kind: PendingMailActionKind,
        brandId: String = "",
        brandName: String = "",
    ): Boolean {
        val payload = PendingMailAction.newBuilder()
            .setClientMutationId(ids.nextClientMutationId())
            .setKind(kind)
            .setBrandId(brandId)
            .setBrandName(brandName)
            .build()
        val ok = runCatching { api.pendingMailAction(mailId, ProtoJson.write(payload)) }.getOrDefault(false)
        if (!ok) return false
        fetchedAtMs = null
        cached()?.let { current ->
            val kept = current.brief.pendingMailsList.filterNot { it.mailId == mailId }
            val next = current.brief.toBuilder().clearPendingMails().addAllPendingMails(kept).build()
            store(Cached(next, current.marks))
        }
        return true
    }

    /** 票 #466：畫面真的顯示過授權過期刪前提醒時呼叫一次，背景讀早報不會呼叫。 */
    suspend fun ackGmailExpiryNotice(): Boolean {
        val day = today()
        if (expiryAckedDay == day) return true
        val ok = runCatching { api.ackGmailExpiryNotice() }.getOrDefault(false)
        if (ok) expiryAckedDay = day
        return ok
    }

    /** 按下右滑、左滑或移除。這張已經有一筆在路上就回 null。 */
    fun start(itemId: String, kind: BriefActionKind): String? {
        val brief = cached()?.brief ?: return null
        val item = brief.itemsList.firstOrNull { it.itemId == itemId } ?: return null
        return engine.locked {
            if (engine.busy(itemId)) return@locked null
            val action = BriefAction(
                clientMutationId = ids.nextClientMutationId(),
                item = item,
                workspaceId = brief.workspaceId,
                day = brief.day,
                kind = kind,
                notBefore = clock.nowMs() + UndoWindow.WINDOW_MS,
            )
            engine.start(action)
            action.clientMutationId
        }
    }

    fun undo(clientMutationId: String): Boolean = engine.undo(clientMutationId) != null

    /** 4 秒內點移除原因：附在同一筆還沒送出的移除上。 */
    fun setRemovalReason(clientMutationId: String, reason: SuppressionReason): Boolean = engine.locked {
        val action = engine.byId(clientMutationId)
        if (action == null || action.kind != BriefActionKind.REMOVE || action.phase != OnlineActionPhase.WAITING_UNDO) {
            return@locked false
        }
        engine.put(action.copy(removalReason = reason))
        true
    }

    fun expireUndoWindows(): List<String> = engine.expireUndoWindows()

    /** 送出復原窗已過的動作，回下一筆還要幾毫秒。 */
    suspend fun flush(): Long? {
        for (action in engine.due(clock.nowMs())) {
            if (engine.beginSend(action.clientMutationId)) send(action)
        }
        return engine.earliestDueInMs()
    }

    suspend fun retry(clientMutationId: String) {
        val action = engine.byId(clientMutationId)?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return
        if (engine.beginSend(clientMutationId, retried = true)) send(action.copy(retried = true))
    }

    private suspend fun send(action: BriefAction) {
        val result = sendOnlineAction(action, engine) {
            if (action.kind == BriefActionKind.ADD) {
                // 編號固定綁這張卡：兩台手機滑同一張，雲端只會建一件。
                addTodo(action.workspaceId, action.item.dealId, action.item.nextStep, action.day, "brief-add:${action.item.itemId}")
                Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).build()
            } else {
                api.morningBriefAction(action.item.itemId, body(action))
            }
        }
        when (result.outcome) {
            OnlineSendOutcome.APPLIED -> {
                settle(action)
                engine.forget(action)
            }
            OnlineSendOutcome.FAILED, OnlineSendOutcome.FINALIZED -> {
                // 雲端明確拒絕（這張已經換掉、別台先移除了）：讀回它現在的樣子。
                if (engine.current(action.item.itemId)?.needsRefresh == true) {
                    fetchedAtMs = null
                    refresh()
                }
            }
            OnlineSendOutcome.RETRY_LATER -> Unit
        }
    }

    /** 雲端收下了：本機那一份也拿掉這張，不等下一次讀。 */
    private fun settle(action: BriefAction) {
        // 在途的舊回應可能把這張帶回來：下一輪快照再跟雲端對一次。
        fetchedAtMs = null
        val cached = cached() ?: return
        val brief = cached.brief
        val next = brief.toBuilder().clearItems().addAllItems(brief.itemsList.filter { it.itemId != action.item.itemId })
        if (action.kind == BriefActionKind.SNOOZE && action.item.hasTodo()) next.addSnoozedTodoIds(action.item.todo.todoId)
        store(Cached(next.build(), cached.marks))
    }

    private fun body(action: BriefAction): String {
        val builder = MorningBriefAction.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(action.workspaceId)
                    .setClientMutationId(action.clientMutationId)
                    .setEntityId(action.item.itemId),
            )
            .setKind(
                if (action.kind == BriefActionKind.REMOVE) {
                    MorningBriefActionKind.MORNING_BRIEF_ACTION_KIND_REMOVE
                } else {
                    MorningBriefActionKind.MORNING_BRIEF_ACTION_KIND_SNOOZE
                },
            )
        action.removalReason?.let { builder.setRemovalReason(it) }
        return ProtoJson.write(builder.build())
    }

    private companion object {
        const val KEY = "morning_brief"
        const val MAX_CARDS = 3
        const val REFRESH_AFTER_MS = 5 * 60_000L
        val OPEN_STATES = setOf(TodoState.TODO_STATE_ADDED, TodoState.TODO_STATE_SUGGESTED)
        val CLOSED_STAGES = setOf(DealStage.DEAL_STAGE_WON, DealStage.DEAL_STAGE_LOST)
        val TAIPEI: ZoneId = ZoneId.of("Asia/Taipei")
    }
}
