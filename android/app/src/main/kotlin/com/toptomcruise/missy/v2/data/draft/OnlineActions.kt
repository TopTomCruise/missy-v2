package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException

/**
 * 連網送出的一筆動作走到哪裡。[FAILED] 的動作回到已確認內容，只留重試；
 * 資料庫從頭到尾沒被改過，App 被關掉就整個消失（票 #113）。
 * [WAITING_RETRY]：雲端說同一筆「還在處理」（票 #164），時間到就用同一個 id 再送。
 */
enum class OnlineActionPhase { WAITING_UNDO, SENDING, WAITING_RETRY, FAILED }

/**
 * 一筆連網送出的動作：只存在記憶體，不進離線佇列，也不先寫進本機。
 *
 * 引擎只碰得到這些欄位；各動作自己的內容（待辦的目標狀態與回覆原文、信稿的欄位、
 * 待查的答案…）留在自己的型別裡，不用為了共用長出一個什麼都有的動作。
 */
interface OnlineActionRecord<Self : OnlineActionRecord<Self>> {
    val clientMutationId: String

    /** 一個實體同時只有一筆：待辦是 todoId，信稿是附件 id，待查是那一題。 */
    val entityId: String
    val draftId: String
    val phase: OnlineActionPhase

    /** 4 秒復原窗到期的那一刻；[OnlineActionPhase.WAITING_RETRY] 則是下一次重送的那一刻。 */
    val notBefore: Long

    /** 被拒的原因；斷線／5xx 是 [MutationRejection.OTHER]，明確拒絕才換 id 重試。 */
    val rejection: MutationRejection?

    /** 被拒後要補拉一次雲端內容（版本衝突、找不到這種明確拒絕）。 */
    val needsRefresh: Boolean

    /** 這一次是同一個 id 的重試：雲端還回同一個拒絕就不再留重試圖示。 */
    val retried: Boolean

    fun patched(
        phase: OnlineActionPhase = this.phase,
        rejection: MutationRejection? = this.rejection,
        needsRefresh: Boolean = this.needsRefresh,
        retried: Boolean = this.retried,
        notBefore: Long = this.notBefore,
    ): Self
}

/**
 * 按下就生效、4 秒後才送的那一組動作的共用引擎（票 #113）。
 *
 * 只管三件事：誰在路上（一個實體一筆）、4 秒復原窗、送完的收尾。
 * 送什麼、送給誰、收到回執後怎麼寫回本機，是各動作自己的事；
 * API 錯誤與回執的分類在 [sendOnlineAction]，重試語意在 [retryOnlineAction]。
 */
class OnlineActionEngine<A : OnlineActionRecord<A>>(
    private val clock: Clock,
    private val schedule: (Long) -> Unit,
    private val onChanged: () -> Unit,
    private val windowMs: Long = UndoWindow.WINDOW_MS,
) {
    // 同一把鎖保護「問能不能做」與「收下來」看到的是同一刻的狀態。
    private val lock = Any()
    private val actions = LinkedHashMap<String, A>()

    /**
     * 這一筆「還在處理」等過幾次、總共等掉多少毫秒（票 #164 退修）。
     * 只存在記憶體：它算的是「這個使用者這一次等多久」，不是要留到下次的資料。
     */
    private val processingWaits = HashMap<String, LongArray>()

    /** 鎖裡發生過變更、還沒通知。只在 [lock] 裡讀寫。 */
    private var unannounced = false

    /**
     * 「問能不能做」與「收下來」看到同一刻的記憶體狀態。順序固定是先資料庫、後這把鎖（票 #322）：
     * 要讀資料庫就在外面先開交易。鎖裡發生的變更等放開鎖才通知：
     * 通知會當場叫畫面重讀資料庫，在鎖裡發會跟背景補拉互等。
     */
    fun <R> locked(block: () -> R): R {
        val outermost = !Thread.holdsLock(lock)
        try {
            return synchronized(lock) { block() }
        } finally {
            if (outermost) announceDeferred()
        }
    }

    private fun changed() {
        if (Thread.holdsLock(lock)) unannounced = true else onChanged()
    }

    private fun announceDeferred() {
        val due = synchronized(lock) { unannounced.also { unannounced = false } }
        if (due) onChanged()
    }

    fun current(entityId: String): A? = synchronized(lock) { actions[entityId] }

    fun byId(clientMutationId: String): A? = synchronized(lock) {
        actions.values.firstOrNull { it.clientMutationId == clientMutationId }
    }

    /** 等復原或送出中的動作：背景補拉先不算這些，畫面上的動作要等雲端回覆才算數。 */
    fun inFlight(draftId: String): List<A> = synchronized(lock) {
        actions.values.filter { it.draftId == draftId && it.phase != OnlineActionPhase.FAILED }
    }

    /** 這份草稿上所有動作（含已失敗）：補拉確認實體已被刪掉時，要把沒有入口的那一筆收掉。 */
    fun all(draftId: String): List<A> = synchronized(lock) {
        actions.values.filter { it.draftId == draftId }
    }

    /**
     * 補拉要先讓開的動作：等復原、送出中，還有**失敗等重試**（票 #109 退修第 1 輪第 1 項）。
     *
     * 失敗等重試的雲端可能已經收下（只是回應遺失），只有同一個 client_mutation_id 的重試能收尾；
     * 讓別筆動作觸發的整份補拉把它套成雲端那一版，畫面就會同時說「已回答」和「送出失敗」。
     * 要回去對一次雲端的失敗（版本衝突、4xx）不算：那一種本來就以雲端內容為準。
     */
    fun heldByRefresh(draftId: String): List<A> = synchronized(lock) {
        actions.values.filter {
            it.draftId == draftId && (it.phase != OnlineActionPhase.FAILED || !it.needsRefresh)
        }
    }

    /** 這一張還有沒結果的動作：先不再排第二個。 */
    fun busy(entityId: String): Boolean =
        synchronized(lock) { actions[entityId]?.let { it.phase != OnlineActionPhase.FAILED } == true }

    /**
     * 收下一個動作並排 4 秒後的送出；回傳被換掉的舊那一筆（呼叫端要暫存供復原就自己存）。
     * 必須在 [locked] 內呼叫：換掉誰、收下誰要在同一刻決定。
     */
    fun start(action: A): A? {
        val previous = synchronized(lock) { actions.put(action.entityId, action) }
        changed()
        schedule(windowMs)
        return previous
    }

    /** 還原暫存的那一筆、或直接換掉內容：不重新排復原窗。 */
    fun put(action: A) {
        synchronized(lock) { actions[action.entityId] = action }
        changed()
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送；已經開始送或已有結果就回 null。 */
    fun undo(clientMutationId: String): A? {
        val undone = synchronized(lock) {
            val current = actions.values.firstOrNull { it.clientMutationId == clientMutationId }
                ?: return@synchronized null
            if (current.phase != OnlineActionPhase.WAITING_UNDO || current.notBefore <= clock.nowMs()) {
                return@synchronized null
            }
            actions.remove(current.entityId)
            current
        } ?: return null
        changed()
        return undone
    }

    /** 放棄一筆被拒的動作（畫面按叉）：還沒停住就回 null。仍未送出去的東西一律不寫進佇列。 */
    fun discard(clientMutationId: String): A? {
        val gone = synchronized(lock) {
            val current = actions.values.firstOrNull { it.clientMutationId == clientMutationId }
                ?: return@synchronized null
            if (current.phase != OnlineActionPhase.FAILED) return@synchronized null
            actions.remove(current.entityId)
            current
        } ?: return null
        changed()
        return gone
    }

    /**
     * 離開 App（票 #364）：還在復原窗的不等了，這一刻就到期、也不能再復原。回傳那幾筆的 id。
     * 只改到期時刻，送出仍走各自的 flush；已經在送的、等「還在處理」重送的、失敗的都不動。
     */
    fun expireUndoWindows(only: String? = null): List<String> {
        val expired = synchronized(lock) {
            val now = clock.nowMs()
            actions.values
                .filter { it.phase == OnlineActionPhase.WAITING_UNDO && (only == null || it.clientMutationId == only) }
                .map { current ->
                    actions[current.entityId] = current.patched(notBefore = now)
                    current.clientMutationId
                }
        }
        if (expired.isNotEmpty()) changed()
        return expired
    }

    /** 這一刻該送的那幾筆：復原窗過了，或雲端說「還在處理」等的時間到了。 */
    fun due(nowMs: Long): List<A> = synchronized(lock) {
        actions.values.filter {
            (it.phase == OnlineActionPhase.WAITING_UNDO || it.phase == OnlineActionPhase.WAITING_RETRY) &&
                it.notBefore <= nowMs
        }
    }

    /** 開始送：等復原、等重試或被拒的都可以（後兩者就是重試）。收不到就 false。 */
    fun beginSend(clientMutationId: String, retried: Boolean = false): Boolean {
        val started = synchronized(lock) {
            // 使用者自己按的重試是新的開始：「還在處理」等多久重新算，不要拿上一輪的額度。
            if (retried) processingWaits.remove(clientMutationId)
            val current = actions.values.firstOrNull { it.clientMutationId == clientMutationId }
                ?: return@synchronized false
            if (current.phase != OnlineActionPhase.WAITING_UNDO &&
                current.phase != OnlineActionPhase.WAITING_RETRY &&
                current.phase != OnlineActionPhase.FAILED
            ) {
                return@synchronized false
            }
            actions[current.entityId] = current.patched(phase = OnlineActionPhase.SENDING, rejection = null, retried = retried)
            true
        }
        if (started) changed()
        return started
    }

    /**
     * 雲端說這一筆還在處理（票 #164）：不是被拒，也不是沒送出去。
     * 回到「等送去」的狀態、過 [delayMs] 之後用**同一個** client_mutation_id 再送；
     * 畫面靠[WAITING_RETRY] 維持原本送出的樣子（打的字還在），復原也不再受理。
     *
     * 等夠了就停損（[PROCESSING_RETRY_MAX_ATTEMPTS]／[PROCESSING_RETRY_MAX_WAIT_MS]）：
     * 這一筆轉成失敗，回到已確認的內容，只留「再試一次」——不讓畫面永遠停在送出中。
     */
    fun retryLater(clientMutationId: String, delayMs: Long): A? {
        val delay = delayMs.coerceAtLeast(MIN_RETRY_DELAY_MS)
        val settled = synchronized(lock) {
            val current = actions.values.firstOrNull { it.clientMutationId == clientMutationId }
                ?: return@synchronized null
            // 只從「送出中」轉：已經有結果或已經在等的不動。
            if (current.phase != OnlineActionPhase.SENDING) return@synchronized null
            val seen = processingWaits[clientMutationId] ?: longArrayOf(0L, 0L)
            val attempts = seen[0] + 1
            val waitedMs = seen[1] + delay
            if (attempts >= PROCESSING_RETRY_MAX_ATTEMPTS || waitedMs >= PROCESSING_RETRY_MAX_WAIT_MS) {
                processingWaits.remove(clientMutationId)
                return@synchronized current.patched(
                    phase = OnlineActionPhase.FAILED,
                    rejection = MutationRejection.OTHER,
                    needsRefresh = false,
                ).also { actions[current.entityId] = it }
            }
            processingWaits[clientMutationId] = longArrayOf(attempts, waitedMs)
            current.patched(
                phase = OnlineActionPhase.WAITING_RETRY,
                rejection = null,
                needsRefresh = false,
                notBefore = clock.nowMs() + delay,
            ).also { actions[current.entityId] = it }
        } ?: return null
        changed()
        // 時間到了要有人醒來送：跟 4 秒復原窗同一條排程。停損的那一筆不用再排。
        if (settled.phase == OnlineActionPhase.WAITING_RETRY) schedule(delay)
        return settled
    }

    /** 送出被拒或斷線：回到已確認內容，只留這一筆等重試。 */
    fun fail(clientMutationId: String, rejection: MutationRejection, needsRefresh: Boolean): A? {
        val failed = synchronized(lock) {
            val current = actions.values.firstOrNull { it.clientMutationId == clientMutationId }
                ?: return@synchronized null
            current.patched(phase = OnlineActionPhase.FAILED, rejection = rejection, needsRefresh = needsRefresh)
                .also { actions[current.entityId] = it }
        } ?: return null
        changed()
        return failed
    }

    /** 這一筆有結果了（成功、放棄、或到此為止）：不要誤刪後來的那一筆。 */
    fun forget(action: A) {
        synchronized(lock) {
            if (actions[action.entityId]?.clientMutationId == action.clientMutationId) {
                actions.remove(action.entityId)
                processingWaits.remove(action.clientMutationId)
            }
        }
        changed()
    }

    fun forget(clientMutationId: String) {
        val gone = synchronized(lock) {
            val current = actions.values.firstOrNull { it.clientMutationId == clientMutationId }
                ?: return@synchronized false
            actions.remove(current.entityId)
            processingWaits.remove(clientMutationId)
            true
        }
        if (gone) changed()
    }

    /** 還有幾毫秒要送下一筆；null＝沒有在等的。 */
    fun earliestDueInMs(): Long? = synchronized(lock) {
        actions.values
            .filter { it.phase == OnlineActionPhase.WAITING_UNDO || it.phase == OnlineActionPhase.WAITING_RETRY }
            .minOfOrNull { it.notBefore - clock.nowMs() }
            ?.coerceAtLeast(0)
    }
}

/** 送一次的結果：雲端收下（[APPLIED]）／失敗停住等重試（[FAILED]）／這個 id 到此為止（[FINALIZED]）／
 * 雲端還在處理、時間到用同一個 id 再送（[RETRY_LATER]）。 */
enum class OnlineSendOutcome { APPLIED, FAILED, FINALIZED, RETRY_LATER }

/** 送一次的結果與雲端回執：收下時才有回執，呼叫端拿它換卡片或到期日。 */
data class OnlineSendResult(
    val outcome: OnlineSendOutcome,
    val receipt: Receipt? = null,
)

/**
 * 送出去，並把「斷線、5xx、明確拒絕、同一個 id 重試仍被拒、版本衝突」分類成同一組結果（票 #113）。
 *
 * 失敗一律回到已確認內容（[OnlineActionEngine.fail]）；只有雲端真的收下才回 [APPLIED]，
 * 收下之後怎麼寫回本機由呼叫端決定（待辦是換卡片，回覆是拿回執去補拉）。
 */
suspend fun <A : OnlineActionRecord<A>> sendOnlineAction(
    action: A,
    online: OnlineActionEngine<A>,
    send: suspend () -> Receipt,
): OnlineSendResult {
    val receipt = try {
        send()
    } catch (cancelled: CancellationException) {
        // 送出被取消（排程 REPLACE 換掉那一次工作、換帳號收掉 scope）：雲端可能已經收下，
        // 這一筆不能停在「送出中」等一個不會回來的回執；回到原狀只留重試，同一個 id 重送只生效一次。
        online.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
        throw cancelled
    } catch (error: ApiException) {
        if (error.isUnauthorized) {
            online.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            throw error
        }
        if (error.isProcessing) {
            // 同一筆還在雲端處理（票 #164）：不是被拒絕，也不是沒送出去。
            // 換 id 會白白多做一次，所以等雲端說的時間、用同一個 id 再送；
            // 畫面維持送出中（打的字還在），不要退成「再試一次」。
            // 等夠了（[retryLater] 停損）就退成失敗，讓使用者自己決定要不要再試。
            val settled = online.retryLater(action.clientMutationId, error.retryAfterMs)
            if (settled?.phase == OnlineActionPhase.FAILED) return OnlineSendResult(OnlineSendOutcome.FAILED)
            return OnlineSendResult(OnlineSendOutcome.RETRY_LATER)
        }
        if (action.retried && !error.retryable) {
            // 同一個 id 重試還是同一個內容拒絕：不再留重試圖示，回到雲端內容。
            online.forget(action)
            return OnlineSendResult(OnlineSendOutcome.FINALIZED)
        }
        // 斷線或 5xx：回到原狀態等使用者按重試，不用補拉把回應遺失的那一筆補成完成。
        online.fail(
            action.clientMutationId,
            if (error.retryable) MutationRejection.OTHER else MutationRejection.of(error.code),
            needsRefresh = !error.retryable,
        )
        return OnlineSendResult(OnlineSendOutcome.FAILED)
    } catch (_: Exception) {
        online.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
        return OnlineSendResult(OnlineSendOutcome.FAILED)
    }
    if (receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
        if (action.retried) {
            // 雲端把同一張拒絕回執存起來了：同一個 id 再送也不會過，這次動作到此為止。
            online.forget(action)
            return OnlineSendResult(OnlineSendOutcome.FINALIZED)
        }
        online.fail(action.clientMutationId, MutationRejection.VERSION_CONFLICT, needsRefresh = true)
        return OnlineSendResult(OnlineSendOutcome.FAILED)
    }
    return OnlineSendResult(OnlineSendOutcome.APPLIED, receipt)
}

/**
 * 使用者按重試（票 #113）。
 *
 * 預設用**同一個** client_mutation_id 再送一次：雲端已有冪等，回應遺失也不會生效兩次。
 * 只有明確拒絕（4xx、版本衝突）才由 [mustRestart] 決定換新 id 與新 base 重送，
 * 換 id 的實作由呼叫端給（要先補拉才不會拿舊版硬撞）。
 */
suspend fun <A : OnlineActionRecord<A>> retryOnlineAction(
    online: OnlineActionEngine<A>,
    clientMutationId: String,
    markRefreshNeeded: (String) -> Unit,
    refreshIfMarkedAndIdle: suspend (String) -> Unit,
    mustRestart: (A) -> Boolean,
    resendSameId: suspend (A) -> OnlineSendResult,
    restart: suspend (A) -> Boolean,
    /** 真的開始送了（復原已經來不及）：各動作把只為復原而留的東西在這裡丟掉。 */
    onSending: (A) -> Unit = {},
): Boolean {
    val action = online.byId(clientMutationId)?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return false
    if (mustRestart(action)) return restart(action)
    // 同一個 id 重試：base 用這一刻的已確認版號，別台改過也不會拿舊版硬送。
    if (!online.beginSend(clientMutationId, retried = true)) return false
    onSending(action)
    markRefreshNeeded(action.draftId)
    return when (resendSameId(action.patched(retried = true)).outcome) {
        OnlineSendOutcome.APPLIED -> {
            online.forget(action)
            // 回執已到、那一筆已經不在路上：補拉記號趁現在補一次（失敗留著，下次開稿再補）。
            refreshIfMarkedAndIdle(action.draftId)
            true
        }
        // 同一個 id 重試仍被拒（雲端回同一張拒絕回執）、又斷線、或雲端還在處理：留在原地。
        OnlineSendOutcome.FINALIZED, OnlineSendOutcome.FAILED, OnlineSendOutcome.RETRY_LATER -> false
    }
}

/**
 * 畫面上的那一份：等復原與送出中都照使用者的動作，被拒就回到已確認內容
 * （資料庫從頭到尾沒被改過）。各動作再把這個結果疊到自己的畫面上。
 */
fun <A : OnlineActionRecord<A>> pendingForDisplay(action: A?): A? =
    action?.takeIf { it.phase != OnlineActionPhase.FAILED }
