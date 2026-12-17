package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.FieldOwnership
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.PreparedDraft
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.UUID

/** 測試要固定 id 才好對帳；正式路徑用 UUID。 */
fun interface ClientIds {
    fun nextClientMutationId(): String

    companion object {
        val Uuid = ClientIds { "cm_" + UUID.randomUUID().toString().replace("-", "") }
    }
}

/** 重試排入後的新身分與它的 base：在同一交易讀出，送出端同時跑也拿得到。 */
data class QueuedRetry(val clientMutationId: String, val baseRevision: Long?)

/** 待辦沿用的相位名稱：[OnlineActionPhase] 是共用引擎那一份，不另外長一個。 */
typealias OnlineTodoPhase = OnlineActionPhase

/**
 * 這張待辦現在能不能做加入、完成、稍後、移除與改期限回覆。
 * 只有 [DraftEditor.todoActionAvailability] 回答這個問題：
 * 畫面拿它決定按鈕／手勢亮不亮，[DraftEditor.startOnlineTodoAction] 拿它決定收不收。
 * 兩邊不再各算一套，才不會出現「亮著但按了沒反應」。
 */
data class TodoActionAvailability(
    val complete: Boolean = false,
    val snooze: Boolean = false,
    val remove: Boolean = false,
    val add: Boolean = false,
    val reply: Boolean = false,
) {
    fun allows(kind: TodoActionKind): Boolean = when (kind) {
        TodoActionKind.TODO_ACTION_KIND_COMPLETE -> complete
        TodoActionKind.TODO_ACTION_KIND_SNOOZE -> snooze
        TodoActionKind.TODO_ACTION_KIND_REMOVE -> remove
        TodoActionKind.TODO_ACTION_KIND_ADD -> add
        TodoActionKind.TODO_ACTION_KIND_REPLY -> reply
        else -> false
    }

    companion object {
        val None = TodoActionAvailability()
    }
}

/**
 * 連網送出的待辦動作（加入、完成、稍後、移除、改期限回覆）：
 * 只存在記憶體，不進離線佇列、也不先寫進本機卡片。4 秒復原窗內畫面靠這一筆顯示新狀態；
 * App 被關掉就整個消失，重開後卡片就是雲端的狀態（資料庫從頭到尾沒被改過）。
 * 回覆沒有本機能決定的目標狀態：期限只有雲端讀得懂，所以 [targetState] 是 null。
 */
data class OnlineTodoAction(
    override val clientMutationId: String,
    val todoId: String,
    override val draftId: String,
    val kind: TodoActionKind,
    val targetState: TodoState?,
    val snoozeUntilMs: Long?,
    val removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
    /** 回覆的原文；只有 REPLY 有。 */
    val replyText: String = "",
    /** 按下送出那一刻：雲端用它算「這週五前」這種相對期限（只有 REPLY 有）。 */
    val repliedAtMs: Long = 0,
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    /** 被拒（版本衝突、找不到等非網路原因）：補拉一次，卡片以雲端最新內容為準。 */
    override val needsRefresh: Boolean = false,
    /** 這一次是同一個 id 的重試：雲端若還是回同一個拒絕，就不再留重試圖示（避免卡死）。 */
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlineTodoAction> {
    /** 一張待辦同時只有一筆在路上的動作：共用引擎用 todoId 當鍵。 */
    override val entityId: String get() = todoId

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
    ): OnlineTodoAction = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
    )
}

/**
 * 信稿的一種連網動作：改一欄、加一個附件、移除一個附件。
 * 畫面每一個入口都用這一份問「現在能不能按」，[DraftEditor.startOnlineLetterAction] 也用同一份決定收不收。
 */
enum class LetterActionKind {
    TO,
    CC,
    BCC,
    SUBJECT,
    BODY,
    ATTACHMENT_ADD,
    ATTACHMENT_REMOVE,
    ;

    val field: LetterField?
        get() = when (this) {
            TO -> LetterField.LETTER_FIELD_TO
            CC -> LetterField.LETTER_FIELD_CC
            BCC -> LetterField.LETTER_FIELD_BCC
            SUBJECT -> LetterField.LETTER_FIELD_SUBJECT
            BODY -> LetterField.LETTER_FIELD_BODY
            ATTACHMENT_ADD, ATTACHMENT_REMOVE -> LetterField.LETTER_FIELD_ATTACHMENTS
        }

    val isAttachment: Boolean
        get() = this == ATTACHMENT_ADD || this == ATTACHMENT_REMOVE
}

/**
 * 這封信現在能不能改。一封信同一刻只有一筆在路上的動作（雲端的版號是整封的），
 * 所以除了「這封信能不能改」以外，只剩「哪些附件真的可以移除」需要逐個回答。
 * 畫面所有入口與 [DraftEditor.startOnlineLetterAction] 都只問這一個答案。
 */
data class LetterActionAvailability(
    val editable: Boolean = false,
    val removableAttachmentIds: Set<String> = emptySet(),
    /**
     * 同一次選多個附件：第一批還在等復原（還沒真的送出）時，後面的檔案可以併進同一批。
     * 跟 [editable] 分開，才不會讓改字在附件等待期間也跟著亮起來。
     */
    val canAddAttachments: Boolean = false,
) {
    fun allows(kind: LetterActionKind, attachmentId: String = ""): Boolean = when (kind) {
        LetterActionKind.ATTACHMENT_ADD -> editable || canAddAttachments
        LetterActionKind.ATTACHMENT_REMOVE -> attachmentId in removableAttachmentIds
        else -> editable
    }

    companion object {
        val None = LetterActionAvailability()
    }
}

/**
 * 連網送出的一次信稿編輯或附件動作：只存在記憶體，不進離線佇列、也不先寫本機信稿。
 * 4 秒復原窗內畫面靠這一筆顯示新內容；App 被關掉就整個消失，本機信稿從頭到尾沒被改過。
 * 一封信就是一個實體（雲端的版號是整封的），所以同一刻只有一筆在路上。
 */
data class OnlineLetterAction(
    override val clientMutationId: String,
    val letterId: String,
    override val draftId: String,
    val kind: LetterActionKind,
    val text: String = "",
    val recipients: List<Recipient> = emptyList(),
    val paragraphIndex: Int = 0,
    val attachmentId: String = "",
    val fileName: String = "",
    val sizeBytes: Long = 0,
    /**
     * ATTACHMENT_ADD 的整批附件：同一次選了 a.pdf 與 b.pdf 就一起顯示、一起送。
     * 雲端一次只收一個附件，送出時依序換成各自的 client_mutation_id（第一個沿用這一筆的 id）。
     */
    val addedAttachments: List<LetterAttachment> = emptyList(),
    /**
     * 這一趟已經拿到回執的檔案：重試時跳過，不再送第二次。
     * 明確被拒換新 id 重送時，已成功的檔案也一併從 [addedAttachments] 拿掉（雲端已補拉回來）。
     */
    val confirmedAttachmentIds: Set<String> = emptySet(),
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    /** 被拒（版本衝突、找不到等非網路原因）：補拉一次，信稿以雲端最新內容為準。 */
    override val needsRefresh: Boolean = false,
    /** 這一次是同一個 id 的重試：雲端若還是回同一個拒絕，就不再留重試圖示。 */
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlineLetterAction> {
    override val entityId: String get() = letterId

    /** 還沒拿到回執的檔案（依選取順序）：畫面列「還沒送成」、重試只送這些。 */
    val pendingAttachments: List<LetterAttachment>
        get() = addedAttachments.filter { it.attachmentId !in confirmedAttachmentIds }

    val field: LetterField get() = kind.field ?: LetterField.LETTER_FIELD_ATTACHMENTS

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
    ): OnlineLetterAction = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
    )
}

/** 一輪信稿連網送出的結果：還要等多久，以及哪些成功、哪些被拒（呼叫端拿去補拉）。 */
data class OnlineLetterFlush(
    val earliestDueInMs: Long? = null,
    val applied: List<OnlineLetterAction> = emptyList(),
    val rejected: List<OnlineLetterAction> = emptyList(),
    /** 這一輪要補拉的草稿：成功、被拒（非網路原因）與重試後仍是同一個拒絕的都在這裡。 */
    val refreshDraftIds: Set<String> = emptySet(),
)

/** 一輪連網送出的結果：還要等多久，以及哪些成功、哪些被拒（呼叫端拿去補拉與重算提醒）。 */
data class OnlineTodoFlush(
    val earliestDueInMs: Long? = null,
    val applied: List<OnlineTodoAction> = emptyList(),
    val rejected: List<OnlineTodoAction> = emptyList(),
    /** 這一輪要補拉的草稿：成功、被拒（非網路原因）與重試後仍是同一個拒絕的都在這裡。 */
    val refreshDraftIds: Set<String> = emptySet(),
)
/**
 * 會後草稿的唯一寫入端：所有變更先寫本機（0ms 生效）與待決佇列，再交給 MutationSender。
 * 4 秒復原窗只存在手機；窗內 undo 會把佇列整筆刪掉，雲端什麼都不會收到（undo-window 向量）。
 */
class DraftEditor(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val schedule: (Long) -> Unit,
    /** REPLY 要帶裝置時區（IANA），雲端才能把「這週五前」換算成當地日期。 */
    private val timezone: () -> String = { java.util.TimeZone.getDefault().id },
    /**
     * 歸案的連網動作（票 #111）補拉要先讓開的兩段：
     * [assignmentInFlight] 送出中或等復原（整份補拉先不做，補拉記號也要留著）；
     * [assignmentWaitingRetry] 失敗等重試（可以補其他內容，但歸案那幾個欄位保持原狀）。
     * 歸案在另一個資料入口（DealCoordinator），自己不碰它的引擎；沒接時就不讓開。
     */
    private val assignmentInFlight: (String) -> Boolean = { false },
    private val assignmentWaitingRetry: (String) -> Boolean = { false },
    private val ids: ClientIds = ClientIds.Uuid,
) {
    // ---------------------------------------------------------------- 連網送出的待辦狀態動作

    /** 這一刻有哪些卡有連網送出在等（一個 todoId 同時只有一筆）。 */
    private val online = OnlineActionEngine<OnlineTodoAction>(
        clock = clock,
        schedule = schedule,
        onChanged = ::bumpOnline,
    )

    /**
     * 票 #108 退修：被拒的回覆被另一個連網動作暫時蓋住時，先放這裡（鍵＝新動作的 id）。
     * 新的動作在 4 秒內復原就把它還回 [online]；真的開始送或收掉就丟掉。
     */
    private val suspendedReplies = mutableMapOf<String, OnlineTodoAction>()
    private val _onlineRevision = MutableStateFlow(0L)

    /** 畫面快照的失效訊號：這一筆開始、送出中、成功或被拒都要重畫。 */
    val onlineRevision: StateFlow<Long> = _onlineRevision.asStateFlow()

    private fun bumpOnline() {
        _onlineRevision.value = _onlineRevision.value + 1
    }

    fun onlineTodoAction(todoId: String): OnlineTodoAction? = online.current(todoId)

    fun onlineTodoActionById(clientMutationId: String): OnlineTodoAction? = online.byId(clientMutationId)

    fun hasOnlineTodoAction(todoId: String): Boolean = onlineTodoAction(todoId) != null

    /** 送出中或等復原的卡：背景補拉先不算這一張，畫面上的動作要等雲端回覆才算數。 */
    fun onlineTodoActionsInFlight(draftId: String): List<OnlineTodoAction> = online.inFlight(draftId)

    /**
     * 畫面上的那一張：4 秒復原窗與送出中都用使用者的動作，雲端回覆後才換成雲端內容。
     * 被拒時回到原本狀態（資料庫本來就沒被改過），只留重試。回覆沒有本機能算的狀態，卡片不動。
     */
    fun displayTodo(source: TodoCard): TodoCard {
        val action = onlineTodoAction(source.todoId) ?: return source
        // 版本衝突停住的「加入」還是以你的動作為準：卡片是已加入，停住的是下面那一筆（再送一次／放棄）。
        val stoppedAdd = action.phase == OnlineTodoPhase.FAILED &&
            action.kind == TodoActionKind.TODO_ACTION_KIND_ADD &&
            action.rejection == MutationRejection.VERSION_CONFLICT
        // 其他被拒絕（斷線、看不懂）跟狀態動作一樣回到原狀態，由卡上的重試處理。
        val shown = if (stoppedAdd) action else pendingForDisplay(action) ?: return source
        val target = shown.targetState ?: return source
        return source.toBuilder().apply {
            state = target
            if (target == TodoState.TODO_STATE_SNOOZED && shown.snoozeUntilMs != null) {
                snoozedUntil = timestampFromEpochMillis(shown.snoozeUntilMs)
            } else {
                clearSnoozedUntil()
            }
        }.build()
    }

    /**
     * 這張待辦現在能做哪些動作。連網、這張卡沒有在路上的動作、佇列沒有還在等的舊筆，
     * 而且卡片還沒到目標狀態才算可以；版本衝突停住的卡要先處理那一筆，也先不做。
     */
    fun todoActionAvailability(
        todoId: String,
        onlineNow: Boolean,
        stopped: Boolean = false,
    ): TodoActionAvailability {
        val now = clock.nowMs()
        return online.locked {
            onlineTodoPlan(todoId, onlineNow, stopped, now)?.availability ?: TodoActionAvailability.None
        }
    }

    /**
     * 按下加入、完成、稍後、移除或送出改期限回覆。收不收完全由 [todoActionAvailability] 決定，
     * 這裡只負責在通過之後記在記憶體並排 4 秒後的送出。
     */
    fun startOnlineTodoAction(
        todoId: String,
        kind: TodoActionKind,
        snoozeUntilMs: Long? = null,
        replyText: String = "",
        removalReason: com.toptomcruise.missy.v2.SuppressionReason? = null,
        onlineNow: Boolean,
        stopped: Boolean = false,
    ): String? {
        val target = targetStateOf(kind)
        if (kind == TodoActionKind.TODO_ACTION_KIND_SNOOZE) requireNotNull(snoozeUntilMs) { "稍後需要真實的喚回時間" }
        val now = clock.nowMs()
        val action = online.locked {
            val plan = onlineTodoPlan(todoId, onlineNow, stopped, now)
            if (plan == null || !plan.availability.allows(kind)) {
                null
            } else {
                val started = OnlineTodoAction(
                    clientMutationId = ids.nextClientMutationId(),
                    todoId = todoId,
                    draftId = plan.draftId,
                    kind = kind,
                    targetState = target,
                    snoozeUntilMs = snoozeUntilMs,
                    removalReason = removalReason,
                    replyText = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) replyText else "",
                    repliedAtMs = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) now else 0,
                    phase = OnlineTodoPhase.WAITING_UNDO,
                    notBefore = now + UndoWindow.WINDOW_MS,
                )
                // 被拒的回覆擋不住其他動作（PR #93 的同一條規則）；但它是被「蓋住」不是被丟掉：
                // 4 秒內按復原只退回這一步，那一筆原文與拒絕要還回來（票 #108 退修第 3 條）。
                val previous = online.start(started)
                if (previous != null && kind != TodoActionKind.TODO_ACTION_KIND_REPLY &&
                    previous.phase == OnlineTodoPhase.FAILED &&
                    previous.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
                ) {
                    suspendedReplies[started.clientMutationId] = previous
                }
                started
            }
        } ?: return null
        // 回覆的回執用 client_mutation_id 對回這一筆：升級前舊列留下的紀錄要換成新的，
        // 不然雲端收下新的那一句也對不到，畫面收完就沒有結果。
        if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) onReplyQueued(todoId, action.clientMutationId, replyText)
        return action.clientMutationId
    }

    /** 同一次讀取同時回答「能不能做」與「送出去要用哪個 draft」；畫面與 start 共用這一份。 */
    private data class OnlineTodoPlan(
        val draftId: String,
        val availability: TodoActionAvailability,
    )

    private fun onlineTodoPlan(
        todoId: String,
        onlineNow: Boolean,
        stopped: Boolean,
        nowMs: Long,
    ): OnlineTodoPlan? {
        if (!onlineNow || stopped) return null
        val existing = online.current(todoId)
        val todo = vault.todo(todoId) ?: return null
        // 還在等送出的舊筆（升級前的狀態列、等模型讀期限的回覆）先照原順序送完，不從新的路插隊；
        // 被拒絕的是停下來的，不擋新的動作，否則按了會沒反應。
        if (vault.mutationsForSyncEntity(todoId).any { it.status == MutationStatus.PENDING }) return null
        // 等復原或送出中的那一筆還沒有結果：這一張卡先不再排第二個動作。
        if (online.busy(todoId)) return null
        // 被拒的狀態動作要用它自己的重試處理；只有回覆可以換一句話取代被拒的那一筆。
        val replacedReply = existing != null && existing.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
        if (existing != null && !replacedReply) return null
        val draftId = vault.todoDraftId(todoId) ?: return null
        val open = todo.state == TodoState.TODO_STATE_ADDED || todo.state == TodoState.TODO_STATE_SUGGESTED
        return OnlineTodoPlan(
            draftId = draftId,
            availability = TodoActionAvailability(
                // 完成只在還開著的卡上出現（單件頁）；稍後／移除過的卡不另外給完成。
                complete = open,
                snooze = !stillAt(todo, TodoState.TODO_STATE_SNOOZED, nowMs),
                remove = !stillAt(todo, TodoState.TODO_STATE_DISMISSED, nowMs),
                // 加入只給還沒決定的卡；已加入的卡不給第二支「加入待辦」。
                add = todo.state == TodoState.TODO_STATE_SUGGESTED,
                // 回覆只在還開著的卡（完成／移除／稍後的卡沒有改期限可回）。
                reply = open,
            ),
        )
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送；已經開始送或已有結果就回 false。 */
    fun undoOnlineTodoAction(clientMutationId: String): Boolean {
        val undone = online.undo(clientMutationId) ?: return false
        // 這一步蓋住的被拒回覆跟著還回去；只在真的收掉這一個動作時做。
        suspendedReplies.remove(clientMutationId)?.let(online::put)
        return true
    }

    /**
     * 使用者按重試：同一個 client_mutation_id 再送一次（雲端已有冪等），
     * base 用這一刻的已確認版號，別台改過也不會拿舊版硬送。
     * 回覆的 4xx／版本衝突是「雲端沒有套用」：同一個 id 只會拿回同一張拒絕回執，
     * 所以比照舊佇列版的重試換一個新的 id、用最新的 base 再送（斷線／5xx 仍用同一個 id，
     * 雲端可能已經套用了，換 id 會生效兩次）。
     */
    suspend fun retryOnlineTodoAction(clientMutationId: String): Boolean {
        val retried = try {
            retryOnlineTodoActionOnce(clientMutationId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            online.byId(clientMutationId)?.let { onSendCancelled(it.draftId, cancelled) }
            throw cancelled
        }
        online.byId(clientMutationId)?.let { action ->
            if (action.phase == OnlineActionPhase.FAILED && !action.needsRefresh) {
                unmarkRefreshAfterRetryableFailure(action.draftId)
            }
        }
        return retried
    }

    private suspend fun retryOnlineTodoActionOnce(clientMutationId: String): Boolean = retryOnlineAction(
        online = online,
        clientMutationId = clientMutationId,
        markRefreshNeeded = ::markRefreshNeeded,
        refreshIfMarkedAndIdle = ::refreshIfMarkedAndIdle,
        // 回覆的 4xx／版本衝突是「雲端沒有套用」：同一個 id 只會拿回同一張拒絕回執，
        // 所以換一個新的 id、用補拉後的新 base 再送同一句（斷線／5xx 仍用同一個 id，
        // 雲端可能已經套用了，換 id 會生效兩次）。
        mustRestart = { it.kind == TodoActionKind.TODO_ACTION_KIND_REPLY && it.mustRestartOnRetry() },
        resendSameId = { action ->
            val current = vault.todo(action.todoId)
            if (current == null) {
                forgetOnline(action)
                OnlineSendResult(OnlineSendOutcome.FAILED)
            } else {
                sendOnline(action, current)
            }
        },
        restart = ::restartOnlineReply,
        // 開始送了：被它蓋住的被拒回覆到此為止（復原已經來不及）。
        onSending = { suspendedReplies.remove(it.clientMutationId) },
    )

    /**
     * 把 4 秒窗已經過了的動作送出去。每一輪只送當下到期的那幾筆；
     * 回傳還要等多久與成功／被拒的清單，Worker 拿去排下一次、補拉被拒的草稿。
     */
    suspend fun flushOnlineTodoActions(): OnlineTodoFlush {
        val due = online.due(clock.nowMs()).map { it.clientMutationId }
        val applied = mutableListOf<OnlineTodoAction>()
        val rejected = mutableListOf<OnlineTodoAction>()
        val refreshDraftIds = linkedSetOf<String>()
        for (clientMutationId in due) {
            val action = online.byId(clientMutationId) ?: continue
            if (action.phase != OnlineTodoPhase.WAITING_UNDO) continue
            // 送出前先留補拉記號：送出中被關掉時，重開會以雲端為準，不會只做一半。
            markRefreshNeeded(action.draftId)
            if (!online.beginSend(clientMutationId)) continue
            // 開始送了：被它蓋住的被拒回覆到此為止（復原已經來不及）。
            suspendedReplies.remove(clientMutationId)
            val current = vault.todo(action.todoId)
            when {
                current == null -> forgetOnline(action)
                // 已經到了目標狀態（另一台先做了）就不再送；回覆沒有目標狀態，永遠要送。
                action.targetState != null && stillAt(current, action.targetState, clock.nowMs()) -> forgetOnline(action)
                else -> {
                    when (sendTodoCatchingCancel(action, current).outcome) {
                        OnlineSendOutcome.APPLIED -> {
                            applied += action
                            refreshDraftIds += action.draftId
                            forgetOnline(action)
                        }
                        // 同一個 id 重試仍被拒：到此為止，卡片回到雲端內容（補拉記號留著）。
                        OnlineSendOutcome.FINALIZED -> refreshDraftIds += action.draftId
                        OnlineSendOutcome.FAILED -> {
                            // 失敗的種類已寫在那一筆上（要補拉的才補）；這裡只把它收成畫面狀態。
                            val failed = onlineByIdAfterFailure(clientMutationId)
                            failed?.let {
                                rejected += it
                                if (it.needsRefresh) refreshDraftIds += it.draftId
                            }
                        }
                    }
                }
            }
        }
        return OnlineTodoFlush(online.earliestDueInMs(), applied, rejected, refreshDraftIds)
    }

    /** 送出失敗後那一筆（共用引擎已把它標成 FAILED）：要拿它的 draft 與 rejection。 */
    private fun onlineByIdAfterFailure(clientMutationId: String): OnlineTodoAction? =
        online.byId(clientMutationId)?.takeIf { it.phase == OnlineTodoPhase.FAILED }

    private suspend fun sendTodoCatchingCancel(action: OnlineTodoAction, confirmed: TodoCard): OnlineSendResult =
        try {
            sendOnline(action, confirmed)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            onSendCancelled(action.draftId, cancelled)
        }

    /** 送出一次；成功才把雲端的版號與狀態寫進本機卡片，失敗只留重試記號。 */
    private suspend fun sendOnline(action: OnlineTodoAction, confirmed: TodoCard): OnlineSendResult {
        val isReply = action.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
        val body = Mutations.todoAction(
            Mutations.ref(confirmed.workspaceId, action.clientMutationId, action.todoId, confirmed.revision),
            action.kind,
            action.snoozeUntilMs,
            action.replyText,
            action.removalReason,
            // 相對期限以按下的那一刻與裝置時區算：重試同一筆不能因為晚一天送而變成另一個日期。
            repliedAtEpochMs = if (isReply) action.repliedAtMs else null,
            timezone = if (isReply) timezone() else "",
        )
        val outbound = PendingMutation(
            clientMutationId = action.clientMutationId,
            entityId = action.todoId,
            kind = MutationKind.TODO_ACTION,
            // 期限回覆和狀態操作是兩件事：欄位名跟舊的佇列列一致，回執對帳才不會認錯。
            field = if (isReply) "due" else "state",
            baseRevision = confirmed.revision,
            bodyJson = ProtoJson.write(body),
            notBefore = 0,
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = ProtoJson.write(confirmed),
            createdAt = clock.nowMs(),
        )
        // 斷線、5xx、明確拒絕、同一個 id 重試仍被拒：分類與收尾是共用規則（票 #113）。
        val sent = sendOnlineAction(action, online) { api.sendMutation(outbound) }
        val receipt = sent.receipt ?: return sent
        // 雲端回的新版就是這一個動作造成的：內容與版號一起前進，提醒重算在同一筆寫入後發生。
        // 補拉若先拿到更新的版本（別台也改了），就不拿舊版回寫。
        if (isReply) {
            // 期限只有雲端讀得懂：拿回執去補拉那一次的內容，換上新日期與版號（跟舊佇列列同一個出口）。
            return if (resolveCloudOnly(outbound, receipt, action.draftId, selfApplied = true)) {
                sent
            } else {
                online.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = true)
                OnlineSendResult(OnlineSendOutcome.FAILED)
            }
        }
        val latest = vault.todo(action.todoId)
        if (latest != null && receipt.revision >= latest.revision) {
            vault.saveTodo(
                applyTodoTarget(latest, action)
                    .toBuilder()
                    .setRevision(receipt.revision)
                    .build(),
            )
        }
        return sent
    }

    /** 只把「這一個動作造成的狀態」套上去；卡片其他欄位照已確認內容（或剛補拉到的雲端內容）。 */
    private fun applyTodoTarget(source: TodoCard, action: OnlineTodoAction): TodoCard {
        val target = action.targetState ?: return source
        return source.toBuilder().apply {
            state = target
            if (target == TodoState.TODO_STATE_SNOOZED && action.snoozeUntilMs != null) {
                snoozedUntil = timestampFromEpochMillis(action.snoozeUntilMs)
            } else {
                clearSnoozedUntil()
            }
        }.build()
    }

    private fun forgetOnline(action: OnlineTodoAction) {
        // 這一筆蓋住的被拒回覆也真的用不到了（開始送或已有結果）。
        suspendedReplies.remove(action.clientMutationId)
        online.forget(action)
    }

    /**
     * 放棄一筆被拒的連網動作（畫面按叉或「放棄修改」）：回傳那一筆（要拿它的 draft／todoId），
     * 沒有這一筆或還沒停住就回 null。仍未送出去的東西一律不寫進佇列。
     */
    fun discardOnlineTodoAction(clientMutationId: String): OnlineTodoAction? {
        val gone = online.discard(clientMutationId) ?: return null
        suspendedReplies.remove(clientMutationId)
        return gone
    }

    /** 雲端確定沒套用的拒絕（4xx、版本衝突）：重試要換 id 與 base；斷線／5xx 不確定，用同一個 id。 */
    private fun OnlineTodoAction.mustRestartOnRetry(): Boolean =
        rejection != null && rejection != MutationRejection.OTHER

    /**
     * 回覆被拒後重送：先補拉（衝突時 base 不會拿舊版硬送），再換一個新的 client_mutation_id
     * 用同一句、同一個按下時間立刻送出（跟舊佇列版 retryWithBase 一樣，重試不另等 4 秒）。
     */
    private suspend fun restartOnlineReply(action: OnlineTodoAction): Boolean {
        if (action.needsRefresh) {
            val pulled = try {
                refresh(action.draftId)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            // 補拉失敗就維持停住：不拿舊版去撞同一個衝突（跟舊佇列版一樣）。
            if (!pulled) return false
        }
        val current = vault.todo(action.todoId) ?: run { forgetOnline(action); return false }
        val restarted = online.locked {
            if (online.current(action.todoId)?.clientMutationId != action.clientMutationId) {
                null
            } else OnlineTodoAction(
                clientMutationId = ids.nextClientMutationId(),
                todoId = action.todoId,
                draftId = action.draftId,
                kind = action.kind,
                targetState = null,
                snoozeUntilMs = null,
                removalReason = null,
                replyText = action.replyText,
                repliedAtMs = action.repliedAtMs,
                phase = OnlineTodoPhase.SENDING,
                notBefore = 0,
            ).also { online.put(it) }
        } ?: return false
        // 換了新 id，回執也要改成對這一筆，否則雲端收下後畫面找不到結果。
        onReplyQueued(restarted.todoId, restarted.clientMutationId, restarted.replyText)
        markRefreshNeeded(action.draftId)
        return when (sendOnline(restarted, current).outcome) {
            OnlineSendOutcome.APPLIED -> {
                forgetOnline(restarted)
                refreshIfMarkedAndIdle(action.draftId)
                true
            }
            OnlineSendOutcome.FINALIZED, OnlineSendOutcome.FAILED -> false
        }
    }

    private fun targetStateOf(kind: TodoActionKind): TodoState? = when (kind) {
        TodoActionKind.TODO_ACTION_KIND_ADD -> TodoState.TODO_STATE_ADDED
        TodoActionKind.TODO_ACTION_KIND_COMPLETE -> TodoState.TODO_STATE_DONE
        TodoActionKind.TODO_ACTION_KIND_SNOOZE -> TodoState.TODO_STATE_SNOOZED
        TodoActionKind.TODO_ACTION_KIND_REMOVE -> TodoState.TODO_STATE_DISMISSED
        // 回覆只改期限，期限只有雲端讀得懂。
        else -> null
    }

    /** 卡片已經在這個狀態（完成、移除、稍後還沒到點）就不再送第二次。 */
    private fun stillAt(todo: TodoCard, target: TodoState, nowMs: Long): Boolean = when (target) {
        TodoState.TODO_STATE_SNOOZED ->
            todo.state == TodoState.TODO_STATE_SNOOZED && todo.hasSnoozedUntil() && todo.snoozedUntil.toEpochMs() > nowMs
        else -> todo.state == target
    }

    // ---------------------------------------------------------------- 連網送出的待查回答與建議決定（票 #109）

    /** 待查與建議決定各一個引擎：一題（一封信用一筆）同時只有一筆在路上的動作。 */
    private val onlinePendingAnswers = OnlineActionEngine<OnlinePendingAnswer>(
        clock = clock,
        schedule = schedule,
        onChanged = ::bumpOnline,
    )
    private val onlineSuggestionDecisions = OnlineActionEngine<OnlineSuggestionDecision>(
        clock = clock,
        schedule = schedule,
        onChanged = ::bumpOnline,
    )

    // ---------------------------------------------------------------- 連網送出的信稿欄位與附件

    /**
     * 信稿的改字與附件（票 #110）：與待辦同一套引擎，一封信同時只有一筆在路上。
     * 按下立刻變、4 秒復原只存在記憶體；到期才用 client_mutation_id 連網送出。
     */
    private val onlineLetters = OnlineActionEngine<OnlineLetterAction>(
        clock = clock,
        schedule = schedule,
        onChanged = ::bumpOnline,
    )

    fun onlinePendingAnswerFor(pendingId: String): OnlinePendingAnswer? = onlinePendingAnswers.current(pendingId)

    fun onlinePendingAnswer(clientMutationId: String): OnlinePendingAnswer? = onlinePendingAnswers.byId(clientMutationId)

    /** 送出中或等復原的待查回答：背景補拉先不算這一題。 */
    fun onlinePendingAnswersInFlight(draftId: String): List<OnlinePendingAnswer> = onlinePendingAnswers.inFlight(draftId)

    /** 一個實體是「那一封信」：同一封信同時只讓一個決定上路。 */
    fun onlineSuggestionDecisionFor(letterId: String): OnlineSuggestionDecision? = onlineSuggestionDecisions.current(letterId)

    fun onlineSuggestionDecision(clientMutationId: String): OnlineSuggestionDecision? =
        onlineSuggestionDecisions.byId(clientMutationId)

    fun onlineSuggestionDecisionsInFlight(draftId: String): List<OnlineSuggestionDecision> =
        onlineSuggestionDecisions.inFlight(draftId)

    /** 這個 id 是不是連網送出的動作（三種動作共用同一個形狀）；佇列列不算。 */
    fun isOnlineAction(clientMutationId: String): Boolean =
        online.byId(clientMutationId) != null ||
            onlinePendingAnswers.byId(clientMutationId) != null ||
            onlineSuggestionDecisions.byId(clientMutationId) != null ||
            onlineLetters.byId(clientMutationId) != null

    /**
     * 畫面上的那一張待查卡：4 秒復原窗與送出中都用使用者的答案，雲端回覆後才換成雲端內容。
     * 被拒時回到原本那一張（題目照樣是待查），只把打的字留著讓「改這筆」帶回來；重試由卡上的同步列給。
     */
    fun displayPending(source: PendingCard): PendingCard {
        val action = onlinePendingAnswers.current(source.pendingId) ?: return source
        if (action.phase == OnlineActionPhase.FAILED) {
            return if (action.answer.isEmpty()) source else source.withAnswer(action.answer)
        }
        return source.withAnswer(action.answer).withStatus(
            when (action.kind) {
                PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                -> PendingStatus.PENDING_STATUS_ANSWERED
                PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
                PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
                else -> source.status
            },
        )
    }

    /**
     * 這張待查卡現在能不能按哪一種答案。連網、這一題還開著、佇列沒有還在等的舊列、
     * 而且這一題沒有在路上的動作才算可以；`TEXT` 另外要看輸入框裡這一刻有沒有字。
     */
    fun pendingAnswerAvailability(pendingId: String, onlineNow: Boolean): PendingAnswerAvailability {
        val now = clock.nowMs()
        return onlinePendingAnswers.locked {
            pendingAnswerPlan(pendingId, onlineNow, now)?.availability ?: PendingAnswerAvailability.None
        }
    }

    /**
     * 送出一個待查答案。收不收完全由 [pendingAnswerAvailability] 決定，
     * 這裡只負責在通過之後記在記憶體並排 4 秒後的送出。
     * `CONFIRM` 一律用資料層自己讀到的可確認陳述，不採畫面帶進來的字（A 規則）。
     */
    fun startOnlinePendingAnswer(
        pendingId: String,
        kind: PendingAnswerKind,
        text: String = "",
        onlineNow: Boolean,
    ): String? {
        val now = clock.nowMs()
        val action = onlinePendingAnswers.locked {
            val plan = pendingAnswerPlan(pendingId, onlineNow, now) ?: return@locked null
            val (fact, answer) = when (kind) {
                PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> {
                    val statement = plan.statement ?: return@locked null
                    statement to ""
                }
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT -> {
                    val typed = text.trim().takeIf { it.isNotEmpty() } ?: return@locked null
                    typed to typed
                }
                PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
                PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN,
                -> "" to ""
                else -> return@locked null
            }
            if (!plan.availability.allows(kind, fact)) return@locked null
            OnlinePendingAnswer(
                clientMutationId = ids.nextClientMutationId(),
                pendingId = pendingId,
                draftId = plan.draftId,
                kind = kind,
                text = fact,
                answer = answer,
                phase = OnlineActionPhase.WAITING_UNDO,
                notBefore = now + UndoWindow.WINDOW_MS,
            ).also { onlinePendingAnswers.start(it) }
        } ?: return null
        return action.clientMutationId
    }

    fun onlineLetterAction(letterId: String): OnlineLetterAction? = onlineLetters.current(letterId)

    fun onlineLetterActionById(clientMutationId: String): OnlineLetterAction? = onlineLetters.byId(clientMutationId)

    fun hasOnlineLetterAction(letterId: String): Boolean = onlineLetterAction(letterId) != null

    /** 等復原或送出中的信稿：背景補拉先不算這封，畫面上的內容要等雲端回覆才算數。 */
    fun onlineLetterActionsInFlight(draftId: String): List<OnlineLetterAction> = onlineLetters.inFlight(draftId)

    /** 這封信現在能不能改：畫面與 start 共用這一份。 */
    fun letterActionAvailability(letterId: String, onlineNow: Boolean): LetterActionAvailability =
        onlineLetters.locked {
            val pending = onlineLetters.current(letterId)
            if (onlineNow &&
                pending != null &&
                pending.kind == LetterActionKind.ATTACHMENT_ADD &&
                pending.phase == OnlineActionPhase.WAITING_UNDO
            ) {
                // 還在等復原的整批附件：同一次選的後幾個檔案可以再併進來，其他欄位仍先讓它完成。
                return@locked LetterActionAvailability(canAddAttachments = true)
            }
            onlineLetterPlan(letterId, onlineNow)?.availability ?: LetterActionAvailability.None
        }

    /**
     * 按下改一欄、加附件或移除附件。收不收完全由 [letterActionAvailability] 決定，
     * 這裡只負責在通過之後記在記憶體並排 4 秒後的送出。
     */
    fun startOnlineLetterAction(
        letterId: String,
        kind: LetterActionKind,
        text: String = "",
        recipients: List<Recipient> = emptyList(),
        paragraphIndex: Int = 0,
        attachmentId: String = "",
        fileName: String = "",
        sizeBytes: Long = 0,
        onlineNow: Boolean,
    ): String? {
        val now = clock.nowMs()
        val action = onlineLetters.locked {
            // 同一次選了多個附件：第一筆還在等復原（還沒真的送出去）就併進同一筆，整批一起送。
            // 離線時畫面判斷是「不能新增」，這裡也要回 null，不能讓回呼把檔案塞進去。
            if (kind == LetterActionKind.ATTACHMENT_ADD && onlineNow) {
                val pending = onlineLetters.current(letterId)
                if (pending != null &&
                    pending.kind == LetterActionKind.ATTACHMENT_ADD &&
                    pending.phase == OnlineActionPhase.WAITING_UNDO
                ) {
                    val added = LetterAttachment.newBuilder()
                        .setAttachmentId(attachmentId)
                        .setFileName(fileName)
                        .setSizeBytes(sizeBytes)
                        .build()
                    if (pending.addedAttachments.any { it.attachmentId == attachmentId }) return@locked pending
                    return@locked pending.copy(addedAttachments = pending.addedAttachments + added).also {
                        onlineLetters.put(it)
                    }
                }
            }
            val plan = onlineLetterPlan(letterId, onlineNow) ?: return@locked null
            if (!plan.availability.allows(kind, attachmentId)) return@locked null
            if (kind.isAttachment && attachmentId.isBlank()) return@locked null
            OnlineLetterAction(
                clientMutationId = ids.nextClientMutationId(),
                letterId = letterId,
                draftId = plan.draftId,
                kind = kind,
                text = if (kind.isAttachment) "" else text,
                recipients = if (kind == LetterActionKind.TO || kind == LetterActionKind.CC || kind == LetterActionKind.BCC) {
                    recipients
                } else {
                    emptyList()
                },
                paragraphIndex = if (kind == LetterActionKind.BODY) paragraphIndex else 0,
                attachmentId = attachmentId,
                fileName = if (kind == LetterActionKind.ATTACHMENT_ADD) fileName else "",
                sizeBytes = if (kind == LetterActionKind.ATTACHMENT_ADD) sizeBytes else 0,
                addedAttachments = if (kind == LetterActionKind.ATTACHMENT_ADD) {
                    listOf(
                        LetterAttachment.newBuilder()
                            .setAttachmentId(attachmentId)
                            .setFileName(fileName)
                            .setSizeBytes(sizeBytes)
                            .build(),
                    )
                } else {
                    emptyList()
                },
                phase = OnlineActionPhase.WAITING_UNDO,
                notBefore = now + UndoWindow.WINDOW_MS,
            ).also { onlineLetters.start(it) }
        } ?: return null
        claimLetterDraft(action)
        return action.clientMutationId
    }

    /** 同一次讀取同時回答「能不能按」與「送出去要用哪個 draft／哪一句」；畫面與 start 共用這一份。 */
    private data class PendingAnswerPlan(
        val draftId: String,
        val statement: String?,
        val availability: PendingAnswerAvailability,
    )

    private fun pendingAnswerPlan(pendingId: String, onlineNow: Boolean, nowMs: Long): PendingAnswerPlan? {
        if (!onlineNow) return null
        val card = vault.pendingCard(pendingId) ?: return null
        // 升級前留在佇列的答案（還在送或被拒停住）先照原順序處理完，不從新的路插隊。
        val queued = vault.mutationsForSyncEntity(pendingId).any {
            it.kind == MutationKind.PENDING_ANSWER &&
                (it.status == MutationStatus.PENDING || it.status == MutationStatus.REJECTED)
        }
        if (queued) return null
        // 這一題已經有一筆在等復原、送出中或等重試：先用它自己的重試／放棄處理。
        if (onlinePendingAnswers.current(pendingId) != null) return null
        val draftId = vault.pendingDraftId(pendingId) ?: return null
        val statement = vault.confirmableStatement(draftId, pendingId)
        return PendingAnswerPlan(
            draftId = draftId,
            statement = statement,
            availability = PendingAnswerAvailability(
                // 沒有可確認的陳述就沒有「確認無誤」：不拿問句或理由頂替（A 規則）。
                confirm = statement != null,
                text = true,
                notDiscussed = true,
                neverAskAgain = true,
            ),
        )
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送；已經開始送或已有結果就回 false。 */
    fun undoOnlinePendingAnswer(clientMutationId: String): Boolean =
        onlinePendingAnswers.undo(clientMutationId) != null

    /** 放棄一筆被拒的待查回答（畫面按叉或「放棄修改」）：回傳那一筆（要拿它的 draft）；沒停住就回 null。 */
    fun discardOnlinePendingAnswer(clientMutationId: String): OnlinePendingAnswer? =
        onlinePendingAnswers.discard(clientMutationId)

    /** 使用者按重試：同一個 client_mutation_id 再送一次（雲端已有冪等），base 用這一刻的已確認版號。 */
    suspend fun retryOnlinePendingAnswer(clientMutationId: String): Boolean {
        val retried = try {
            retryOnlinePendingAnswerOnce(clientMutationId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            onlinePendingAnswers.byId(clientMutationId)?.let { onSendCancelled(it.draftId, cancelled) }
            throw cancelled
        }
        onlinePendingAnswers.byId(clientMutationId)?.let { action ->
            if (action.phase == OnlineActionPhase.FAILED && !action.needsRefresh) {
                unmarkRefreshAfterRetryableFailure(action.draftId)
            }
        }
        return retried
    }

    private suspend fun retryOnlinePendingAnswerOnce(clientMutationId: String): Boolean {
        val retried = retryOnlineAction(
            online = onlinePendingAnswers,
            clientMutationId = clientMutationId,
            markRefreshNeeded = ::markRefreshNeeded,
            refreshIfMarkedAndIdle = ::refreshIfMarkedAndIdle,
            // 待查回答的 4xx／衝突是「雲端沒有套用」：同一個 id 只會拿回同一張拒絕回執，不再無限重送。
            mustRestart = { false },
            resendSameId = { action -> sendPendingAnswer(action) },
            restart = { false },
        )
        return retried
    }

    /**
     * 送出被取消（排程 REPLACE 換掉那一次工作、換帳號收掉 scope）是「等重試」，不是「等補拉」：
     * 取消前先留的補拉記號在這裡收起來，否則下次開稿的補拉會把這一筆靜默成雲端那一版。
     */
    private fun onSendCancelled(draftId: String, cancelled: kotlinx.coroutines.CancellationException): Nothing {
        unmarkRefreshAfterRetryableFailure(draftId)
        throw cancelled
    }

    private suspend fun sendPendingAnswerCatchingCancel(action: OnlinePendingAnswer): OnlineSendResult =
        try {
            sendPendingAnswer(action)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            onSendCancelled(action.draftId, cancelled)
        }

    private suspend fun sendSuggestionDecisionCatchingCancel(action: OnlineSuggestionDecision): OnlineSendResult =
        try {
            sendSuggestionDecision(action)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            onSendCancelled(action.draftId, cancelled)
        }

    /** 送出一次待查回答；成功才把雲端的版號與狀態寫進本機卡片，失敗只留重試記號。 */
    private suspend fun sendPendingAnswer(action: OnlinePendingAnswer): OnlineSendResult {
        val confirmed = vault.pendingCard(action.pendingId)
            ?: run {
                onlinePendingAnswers.forget(action)
                return OnlineSendResult(OnlineSendOutcome.FAILED)
            }
        val body = Mutations.pendingAnswer(
            Mutations.ref(confirmed.question.workspaceId, action.clientMutationId, action.pendingId, confirmed.revision),
            action.pendingId,
            action.kind,
            action.text,
        )
        val outbound = PendingMutation(
            clientMutationId = action.clientMutationId,
            entityId = action.pendingId,
            kind = MutationKind.PENDING_ANSWER,
            // 跟舊佇列列一致：回執對帳才不會認錯。
            field = "status",
            baseRevision = confirmed.revision,
            bodyJson = ProtoJson.write(body),
            notBefore = 0,
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = confirmed.preImageJson(),
            createdAt = clock.nowMs(),
        )
        // 斷線、5xx、明確拒絕、同一個 id 重試仍被拒：分類與收尾是共用規則（票 #113）。
        val sent = sendOnlineAction(action, onlinePendingAnswers) { api.sendMutation(outbound) }
        val receipt = sent.receipt ?: return sent
        val latest = vault.pendingCard(action.pendingId) ?: return sent
        if (receipt.revision >= latest.revision) {
            vault.updatePending(applyPendingTarget(latest, action).withRevision(receipt.revision))
        }
        return sent
    }

    /** 只把「這一個答案造成的狀態」套上去；卡片其他欄位照已確認內容。 */
    private fun applyPendingTarget(source: PendingCard, action: OnlinePendingAnswer): PendingCard = when (action.kind) {
        PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> source.withStatus(PendingStatus.PENDING_STATUS_ANSWERED).withAnswer("")
        PendingAnswerKind.PENDING_ANSWER_KIND_TEXT ->
            source.withStatus(PendingStatus.PENDING_STATUS_ANSWERED).withAnswer(action.answer)
        PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED ->
            source.withStatus(PendingStatus.PENDING_STATUS_NOT_DISCUSSED).withAnswer("")
        PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN ->
            source.withStatus(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN).withAnswer("")
        else -> source
    }

    /**
     * 畫面上的建議：等復原與送出中都當成已經有結果（卡片收起），被拒就回到還在等你的那一張。
     */
    fun displaySuggestion(source: Suggestion): Suggestion {
        val action = onlineSuggestionDecisions.current(source.letterId) ?: return source
        if (action.suggestionId != source.suggestionId || action.phase == OnlineActionPhase.FAILED) return source
        val decided = when (action.kind) {
            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT -> SuggestionState.SUGGESTION_STATE_ACCEPTED
            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL -> SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL
            else -> return source
        }
        return source.toBuilder().setState(decided).build()
    }

    /**
     * 畫面上的信稿：採用中的那一段先換成建議的句子（雲端收下之後才真的寫進本機）；
     * 改字與附件的等復原／送出中也照使用者的動作，被拒就回到已確認內容（票 #110）。
     * 建議只有已確認內容還停在建議產生那一版才換得動（跟舊佇列版的 `applyLetter` 同一個規則）。
     */
    fun displayLetter(source: Letter): Letter {
        val withSuggestion = displaySuggestionOnLetter(source)
        val action = pendingForDisplay(onlineLetters.current(source.letterId)) ?: return withSuggestion
        return applyOnlineLetter(withSuggestion, action)
    }

    private fun displaySuggestionOnLetter(source: Letter): Letter {
        val action = onlineSuggestionDecisions.current(source.letterId) ?: return source
        if (action.phase == OnlineActionPhase.FAILED) return source
        if (action.kind != SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) return source
        val suggestion = vault.suggestion(action.suggestionId) ?: return source
        if (suggestion.baseRevision != source.revision) return source
        return applySuggestion(source, suggestion)
    }

    /**
     * 這一筆建議能不能按「採用這段」與「保留原文」。連網、建議還在等、
     * 這一封信沒有在路上的決定、佇列沒有還在等的舊建議列；採用另外要求信稿還停在建議那一版。
     */
    fun suggestionDecisionAvailability(suggestionId: String, onlineNow: Boolean): SuggestionDecisionAvailability {
        val now = clock.nowMs()
        return onlineSuggestionDecisions.locked {
            suggestionDecisionPlan(suggestionId, onlineNow, now)?.availability ?: SuggestionDecisionAvailability.None
        }
    }

    /** 送出一個建議決定。收不收完全由 [suggestionDecisionAvailability] 決定。 */
    fun startOnlineSuggestionDecision(
        suggestionId: String,
        kind: SuggestionDecisionKind,
        onlineNow: Boolean,
    ): String? {
        val now = clock.nowMs()
        val action = onlineSuggestionDecisions.locked {
            val plan = suggestionDecisionPlan(suggestionId, onlineNow, now) ?: return@locked null
            if (!plan.availability.allows(kind)) return@locked null
            OnlineSuggestionDecision(
                clientMutationId = ids.nextClientMutationId(),
                suggestionId = suggestionId,
                letterId = plan.letterId,
                draftId = plan.draftId,
                kind = kind,
                phase = OnlineActionPhase.WAITING_UNDO,
                notBefore = now + UndoWindow.WINDOW_MS,
            ).also { onlineSuggestionDecisions.start(it) }
        } ?: return null
        return action.clientMutationId
    }

    private data class SuggestionDecisionPlan(
        val letterId: String,
        val draftId: String,
        val availability: SuggestionDecisionAvailability,
    )

    private fun suggestionDecisionPlan(suggestionId: String, onlineNow: Boolean, nowMs: Long): SuggestionDecisionPlan? {
        if (!onlineNow) return null
        val suggestion = vault.suggestion(suggestionId) ?: return null
        if (suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING) return null
        val letterId = suggestion.letterId
        // 升級前留在佇列的建議決定（還在送或被拒停住）先照原順序處理完，不從新的路插隊。
        val queued = vault.mutationsForSyncEntity(suggestionId).any {
            it.kind == MutationKind.SUGGESTION_DECISION &&
                (it.status == MutationStatus.PENDING || it.status == MutationStatus.REJECTED)
        }
        if (queued) return null
        // 這一封信已經有一個決定在等復原、送出中或等重試：先用它自己的重試／放棄處理。
        if (onlineSuggestionDecisions.current(letterId) != null) return null
        val draftId = vault.suggestionDraftId(suggestionId) ?: return null
        val confirmed = confirmedLetter(letterId)
        return SuggestionDecisionPlan(
            letterId = letterId,
            draftId = draftId,
            availability = SuggestionDecisionAvailability(
                // 採用會寫進信稿：只有已確認內容還停在建議那一版才不會被雲端判衝突。
                accept = confirmed != null && confirmed.revision == suggestion.baseRevision,
                keepOriginal = true,
            ),
        )
    }

    fun undoOnlineSuggestionDecision(clientMutationId: String): Boolean =
        onlineSuggestionDecisions.undo(clientMutationId) != null

    fun discardOnlineSuggestionDecision(clientMutationId: String): OnlineSuggestionDecision? =
        onlineSuggestionDecisions.discard(clientMutationId)?.also {
            // 放棄了就不要在下次重開時又拿它去問回執：使用者已經說這一筆不算。
            forgetDecisionTrace(clientMutationId)
        }

    suspend fun retryOnlineSuggestionDecision(clientMutationId: String): Boolean {
        val retried = try {
            retryOnlineSuggestionDecisionOnce(clientMutationId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            onlineSuggestionDecisions.byId(clientMutationId)?.let { onSendCancelled(it.draftId, cancelled) }
            throw cancelled
        }
        onlineSuggestionDecisions.byId(clientMutationId)?.let { action ->
            if (action.phase == OnlineActionPhase.FAILED && !action.needsRefresh) {
                unmarkRefreshAfterRetryableFailure(action.draftId)
            }
        }
        return retried
    }

    private suspend fun retryOnlineSuggestionDecisionOnce(clientMutationId: String): Boolean =
        retryOnlineAction(
            online = onlineSuggestionDecisions,
            clientMutationId = clientMutationId,
            markRefreshNeeded = ::markRefreshNeeded,
            refreshIfMarkedAndIdle = ::refreshIfMarkedAndIdle,
            mustRestart = { false },
            resendSameId = { action -> sendSuggestionDecision(action) },
            restart = { false },
        )

    /** 送出一次建議決定；雲端收下之後才把信稿（採用）與建議狀態寫進本機。 */
    private suspend fun sendSuggestionDecision(action: OnlineSuggestionDecision): OnlineSendResult {
        val suggestion = vault.suggestion(action.suggestionId)
        val letter = suggestion?.let { vault.letter(it.letterId) }
        if (suggestion == null || letter == null) {
            onlineSuggestionDecisions.forget(action)
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        }
        val body = Mutations.suggestionDecision(
            // 雲端用「建議產生時那一版」當鎖，不是信稿現在的版號。
            Mutations.ref(letter.workspaceId, action.clientMutationId, action.suggestionId, suggestion.baseRevision),
            action.suggestionId,
            action.kind,
        )
        val outbound = PendingMutation(
            clientMutationId = action.clientMutationId,
            entityId = action.suggestionId,
            kind = MutationKind.SUGGESTION_DECISION,
            field = "suggestion",
            baseRevision = suggestion.baseRevision,
            bodyJson = ProtoJson.write(body),
            notBefore = 0,
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = ProtoJson.write(letter),
            createdAt = clock.nowMs(),
        )
        // 送出前先留對帳記號：回應遺失、程序被殺，重開後才問得回同一張回執（票 #165）。
        val trace = DecisionTrace(
            clientMutationId = action.clientMutationId,
            suggestionId = action.suggestionId,
            draftId = action.draftId,
            kind = action.kind,
            baseRevision = suggestion.baseRevision,
        )
        rememberDecisionTrace(trace)
        val sent = try {
            sendOnlineAction(action, onlineSuggestionDecisions) { api.sendMutation(outbound) }
        } catch (cancelled: CancellationException) {
            // 取消＝不知道雲端收下了沒：記號留著，重開再對帳（同一個 id 重送只會有一筆）。
            throw cancelled
        }
        val receipt = sent.receipt ?: run {
            // 被拒（明確拒絕、同一個 id 重試仍被拒）有答案了；斷線／5xx 沒有，記號留到下次對帳。
            val failed = onlineSuggestionDecisions.byId(action.clientMutationId)
            if (failed != null && failed.needsRefresh) forgetDecisionTrace(action.clientMutationId)
            if (sent.outcome == OnlineSendOutcome.FINALIZED) forgetDecisionTrace(action.clientMutationId)
            return sent
        }
        applySuggestionDecision(action.kind, suggestion, receipt)
        forgetDecisionTrace(action.clientMutationId)
        return sent
    }

    /**
     * 回執到了才寫本機：採用的話信稿內容與版號一起前進（版號比本機舊就不拿舊的蓋回去），
     * 建議狀態收成結果。第一次送出與重開後的對帳都走這一個，不另外寫一份。
     */
    private fun applySuggestionDecision(
        kind: SuggestionDecisionKind,
        suggestion: Suggestion,
        receipt: Receipt,
    ) {
        if (kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
            val latest = vault.letter(suggestion.letterId)
            if (latest != null && receipt.revision >= latest.revision) {
                vault.saveLetter(applySuggestion(latest, suggestion).toBuilder().setRevision(receipt.revision).build())
            }
        }
        vault.suggestion(suggestion.suggestionId)?.let {
            vault.saveSuggestion(
                it.toBuilder().setState(
                    when (kind) {
                        SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT -> SuggestionState.SUGGESTION_STATE_ACCEPTED
                        else -> SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL
                    },
                ).build(),
            )
        }
    }

    /**
     * 已經送出、還在等回執的建議決定（重開後對帳用，票 #165）。
     *
     * 待辦、待查、信稿、歸案的效果整稿補拉就讀得到；建議決定在雲端是另一個物件，`GET /draft`
     * 看不到它（保留原文連信稿都不動），重開後只能拿同一個 client_mutation_id 再送一次問回執
     * （雲端有冪等，問到的是同一張回執）。這不是離線佇列：連不上時按不下去、不會有；
     * 拿到結果就刪；同一程序內那一筆還在記憶體時不重送，讓畫面留著「再送一次」給使用者按。
     */
    private data class DecisionTrace(
        val clientMutationId: String,
        val suggestionId: String,
        val draftId: String,
        val kind: SuggestionDecisionKind,
        val baseRevision: Long,
    ) {
        fun toJson(): String = JSONObject()
            .put("clientMutationId", clientMutationId)
            .put("suggestionId", suggestionId)
            .put("draftId", draftId)
            .put("kind", kind.name)
            .put("baseRevision", baseRevision)
            .toString()

        companion object {
            fun parse(raw: String): DecisionTrace? = runCatching {
                val json = JSONObject(raw)
                DecisionTrace(
                    clientMutationId = json.getString("clientMutationId"),
                    suggestionId = json.getString("suggestionId"),
                    draftId = json.getString("draftId"),
                    kind = SuggestionDecisionKind.valueOf(json.getString("kind")),
                    baseRevision = json.getLong("baseRevision"),
                )
            }.getOrNull()
        }
    }

    private fun rememberDecisionTrace(trace: DecisionTrace) {
        vault.setSetting(DECISION_TRACE_PREFIX + trace.clientMutationId, trace.toJson())
    }

    private fun forgetDecisionTrace(clientMutationId: String) {
        vault.clearSetting(DECISION_TRACE_PREFIX + clientMutationId)
    }

    /**
     * 重開後對帳：把上一次送出沒有回執的建議決定，用同一個 client_mutation_id 再送一次問回執，
     * 拿到才寫本機（採用要留下，不能又退回待決）。回 false 代表還有沒問成功的，Worker 要退避再試。
     */
    private suspend fun reconcileDecisionTraces(): Boolean {
        var all = true
        for ((key, raw) in vault.settingsWithPrefix(DECISION_TRACE_PREFIX)) {
            val trace = DecisionTrace.parse(raw)
            if (trace == null) {
                vault.clearSetting(key)
                continue
            }
            // 同一程序內那一筆還在記憶體：畫面留著「再送一次」，不偷偷替使用者送。
            if (onlineSuggestionDecisions.byId(trace.clientMutationId) != null) continue
            val suggestion = vault.suggestion(trace.suggestionId)
            val letter = suggestion?.let { vault.letter(it.letterId) }
            if (suggestion == null || letter == null || suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING) {
                // 建議已經不在、或本機已經有結果：沒有東西要對。
                vault.clearSetting(key)
                continue
            }
            val body = Mutations.suggestionDecision(
                Mutations.ref(letter.workspaceId, trace.clientMutationId, trace.suggestionId, trace.baseRevision),
                trace.suggestionId,
                trace.kind,
            )
            val outbound = PendingMutation(
                clientMutationId = trace.clientMutationId,
                entityId = trace.suggestionId,
                kind = MutationKind.SUGGESTION_DECISION,
                field = "suggestion",
                baseRevision = trace.baseRevision,
                bodyJson = ProtoJson.write(body),
                notBefore = 0,
                status = MutationStatus.PENDING,
                attempts = 0,
                lastError = null,
                preImageJson = ProtoJson.write(letter),
                createdAt = clock.nowMs(),
            )
            val receipt = try {
                api.sendMutation(outbound)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                if (error.isUnauthorized) throw error
                if (error.retryable) {
                    all = false
                } else {
                    // 明確拒絕：這一筆不會生效，畫面以雲端為準。
                    vault.clearSetting(key)
                    markRefreshNeeded(trace.draftId)
                }
                continue
            } catch (_: Exception) {
                all = false
                continue
            }
            if (receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED) {
                applySuggestionDecision(trace.kind, suggestion, receipt)
            } else {
                markRefreshNeeded(trace.draftId)
            }
            vault.clearSetting(key)
        }
        return all
    }

    /** 這一刻能不能改這封信：[plan] 同時回答「能改哪些」與送出要用的 draft。 */
    private data class OnlineLetterPlan(
        val draftId: String,
        val availability: LetterActionAvailability,
    )

    private fun onlineLetterPlan(letterId: String, onlineNow: Boolean): OnlineLetterPlan? {
        if (!onlineNow) return null
        val letter = vault.letter(letterId) ?: return null
        // 升級前留在佇列的舊列（含被拒停住、待決建議）先照原順序處理完，不從新的路插隊。
        if (vault.mutationsForSyncEntity(letterId).isNotEmpty()) return null
        // 這封信已經有一筆在等復原、送出中或停住：先讓它完成，或由使用者重試／放棄。
        if (onlineLetters.current(letterId) != null) return null
        val draftId = vault.letterDraftId(letterId) ?: return null
        val removable = letter.attachmentsList
            .filter { it.attachmentId.isNotBlank() && it.state != AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN }
            .map { it.attachmentId }
            .toSet()
        return OnlineLetterPlan(draftId, LetterActionAvailability(editable = true, removableAttachmentIds = removable))
    }

    private fun applyOnlineLetter(source: Letter, action: OnlineLetterAction): Letter = when (action.kind) {
        LetterActionKind.ATTACHMENT_ADD -> action.addedAttachments.fold(source) { letter, added ->
            applyLetterAttachment(
                source = letter,
                attachmentId = added.attachmentId,
                action = AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD,
                added = added,
            )
        }
        LetterActionKind.ATTACHMENT_REMOVE -> applyLetterAttachment(
            source = source,
            attachmentId = action.attachmentId,
            action = AttachmentEditAction.ATTACHMENT_EDIT_ACTION_REMOVE,
            added = null,
        )
        else -> applyLetterField(source, action.field, action.text, action.recipients, action.paragraphIndex)
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送；已經開始送或已有結果就回 false。 */
    fun undoOnlineLetterAction(clientMutationId: String): Boolean {
        val undone = onlineLetters.undo(clientMutationId) ?: return false
        releaseLetterDraftClaim(undone)
        return true
    }

    /** 放棄一筆被拒的信稿動作（畫面按叉或「放棄修改」）：還沒停住就回 null。 */
    fun discardOnlineLetterAction(clientMutationId: String): OnlineLetterAction? =
        onlineLetters.discard(clientMutationId)?.also { clearLetterDraftFor(it) }

    /**
     * 把 4 秒窗已經過了的信稿動作送出去。每一輪只送當下到期的那幾筆；
     * 回傳還要等多久與成功／被拒的清單，Worker 拿去排下一次、補拉被拒的草稿。
     */
    suspend fun flushOnlineLetterActions(): OnlineLetterFlush {
        val due = onlineLetters.due(clock.nowMs()).map { it.clientMutationId }
        val applied = mutableListOf<OnlineLetterAction>()
        val rejected = mutableListOf<OnlineLetterAction>()
        val refreshDraftIds = linkedSetOf<String>()
        for (clientMutationId in due) {
            val action = onlineLetters.byId(clientMutationId) ?: continue
            if (action.phase != OnlineActionPhase.WAITING_UNDO) continue
            // 送出前先留補拉記號：送出中被關掉時，重開會以雲端為準，不會只做一半。
            markRefreshNeeded(action.draftId)
            if (!onlineLetters.beginSend(clientMutationId)) continue
            when (sendOnlineLetterCatchingCancel(action).outcome) {
                OnlineSendOutcome.APPLIED -> {
                    applied += action
                    refreshDraftIds += action.draftId
                    onlineLetters.forget(action)
                    clearLetterDraftFor(action)
                }
                // 同一個 id 重試仍被拒：到此為止，信稿回到雲端內容（補拉記號留著）。
                OnlineSendOutcome.FINALIZED -> refreshDraftIds += action.draftId
                OnlineSendOutcome.FAILED -> {
                    val failed = onlineLetters.byId(clientMutationId)?.takeIf { it.phase == OnlineActionPhase.FAILED }
                    if (failed != null) {
                        rejected += failed
                        if (failed.needsRefresh) refreshDraftIds += failed.draftId
                        else unmarkRefreshAfterRetryableFailure(failed.draftId)
                    }
                }
            }
        }
        return OnlineLetterFlush(onlineLetters.earliestDueInMs(), applied, rejected, refreshDraftIds)
    }

    /**
     * 使用者按重試（票 #110）：斷線／5xx 用同一個 client_mutation_id 再送一次（雲端已有冪等）；
     * 明確拒絕或版本衝突是「雲端沒套用」，先補拉再換新 id、用最新的 base 重送。
     */
    suspend fun retryOnlineLetterAction(clientMutationId: String): Boolean {
        val before = onlineLetters.byId(clientMutationId)
        val retried = try {
            retryOnlineLetterActionOnce(clientMutationId)
        } catch (cancelled: CancellationException) {
            onlineLetters.byId(clientMutationId)?.let { onSendCancelled(it.draftId, cancelled) }
            throw cancelled
        }
        // 同一個 id 重試成功：本機稿是這一筆的，收掉；換新 id 的成功由 restart 自己清。
        if (retried && before != null) clearLetterDraftFor(before)
        onlineLetters.byId(clientMutationId)?.let { action ->
            if (action.phase == OnlineActionPhase.FAILED && !action.needsRefresh) {
                unmarkRefreshAfterRetryableFailure(action.draftId)
            }
        }
        return retried
    }

    private suspend fun retryOnlineLetterActionOnce(clientMutationId: String): Boolean = retryOnlineAction(
        online = onlineLetters,
        clientMutationId = clientMutationId,
        markRefreshNeeded = ::markRefreshNeeded,
        refreshIfMarkedAndIdle = ::refreshIfMarkedAndIdle,
        mustRestart = { it.rejection != null && it.rejection != MutationRejection.OTHER },
        resendSameId = { action ->
            // 本機這一刻讀不到那一封（背景補拉刪掉再寫回的中間）：筆留著等下一輪，
            // 不把使用者的修改當成「信已不存在」收掉。
            if (vault.letter(action.letterId) == null) missingLetter(action) else sendOnlineLetter(action)
        },
        restart = ::restartOnlineLetter,
    )

    /**
     * 送出被取消（排程 REPLACE 換掉那一次工作、換帳號收掉 scope）是「等重試」，不是「等補拉」：
     * 取消前先留的補拉記號在這裡收起來，否則下次開稿的補拉會把這一筆靜默成雲端那一版。
     */
    private suspend fun sendOnlineLetterCatchingCancel(action: OnlineLetterAction): OnlineSendResult =
        try {
            sendOnlineLetter(action)
        } catch (cancelled: CancellationException) {
            onSendCancelled(action.draftId, cancelled)
        }

    /** 明確拒絕：先補拉（不拿舊版撞同一個衝突），再換新 id、用最新的 base 送同一個內容。 */
    private suspend fun restartOnlineLetter(action: OnlineLetterAction): Boolean {
        if (action.needsRefresh) {
            val pulled = try {
                refresh(action.draftId)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            // 補拉失敗就維持停住：不拿舊版去撞同一個衝突。
            if (!pulled) return false
        }
        if (vault.letter(action.letterId) == null) {
            markRefreshNeeded(action.draftId)
            return false
        }
        val restarted = onlineLetters.locked {
            if (onlineLetters.current(action.letterId)?.clientMutationId != action.clientMutationId) {
                null
            } else {
                action.copy(
                    clientMutationId = ids.nextClientMutationId(),
                    // 已經確認成功的檔案剛才已補拉回來：從這一筆拿掉，重試不會再送一次。
                    addedAttachments = action.pendingAttachments,
                    confirmedAttachmentIds = emptySet(),
                    phase = OnlineActionPhase.SENDING,
                    rejection = null,
                    needsRefresh = false,
                    retried = false,
                    notBefore = 0,
                ).also { onlineLetters.put(it) }
            }
        } ?: return false
        transferLetterDraftClaim(action, restarted)
        markRefreshNeeded(action.draftId)
        return when (sendOnlineLetter(restarted).outcome) {
            OnlineSendOutcome.APPLIED -> {
                onlineLetters.forget(restarted)
                clearLetterDraftFor(restarted)
                refreshIfMarkedAndIdle(action.draftId)
                true
            }
            OnlineSendOutcome.FINALIZED, OnlineSendOutcome.FAILED -> false
        }
    }

    /** 送出一次；雲端收下才把那一欄套到本機已確認內容上，版號一起前進（跟舊佇列 adopt 同一個形狀）。 */
    private suspend fun sendOnlineLetter(action: OnlineLetterAction): OnlineSendResult {
        val confirmed = vault.letter(action.letterId) ?: return missingLetter(action)
        // 雲端一次只收一個附件：同一次選的整批依序送出。
        // 已拿到回執的檔案跳過；換新 id 重送時清單只剩未完成的，所以這裡的序號就是接下來的版。
        val outbound = if (action.kind == LetterActionKind.ATTACHMENT_ADD) {
            action.addedAttachments.withIndex()
                .filter { (_, added) -> added.attachmentId !in action.confirmedAttachmentIds }
                .map { (index, added) -> attachmentAddMutation(action, confirmed, added, index) }
        } else {
            val body = if (action.kind == LetterActionKind.ATTACHMENT_REMOVE) {
                Mutations.attachmentEdit(
                    Mutations.ref(confirmed.workspaceId, action.clientMutationId, action.letterId, confirmed.revision),
                    action.attachmentId,
                    AttachmentEditAction.ATTACHMENT_EDIT_ACTION_REMOVE,
                    action.fileName,
                    action.sizeBytes,
                )
            } else {
                Mutations.letterEdit(
                    Mutations.ref(confirmed.workspaceId, action.clientMutationId, action.letterId, confirmed.revision),
                    action.field.name,
                    action.text,
                    action.recipients,
                    action.paragraphIndex,
                )
            }
            listOf(
                PendingMutation(
                    clientMutationId = action.clientMutationId,
                    entityId = action.letterId,
                    kind = if (action.kind.isAttachment) MutationKind.LETTER_ATTACHMENT else MutationKind.LETTER_EDIT,
                    field = if (action.kind.isAttachment) "attachments" else serverFieldName(action.field),
                    baseRevision = confirmed.revision,
                    bodyJson = ProtoJson.write(body),
                    notBefore = 0,
                    status = MutationStatus.PENDING,
                    attempts = 0,
                    lastError = null,
                    preImageJson = ProtoJson.write(confirmed),
                    createdAt = clock.nowMs(),
                ),
            )
        }
        // 斷線、5xx、明確拒絕、同一個 id 重試仍被拒：分類與收尾是共用規則（票 #113）。
        // 整批附件不算「同一個內容被拒第二次」：每一輪剩下的檔案不同，仍要讓使用者只重送剩下的。
        val sent = sendOnlineAction(
            if (action.kind == LetterActionKind.ATTACHMENT_ADD) action.copy(retried = false) else action,
            onlineLetters,
        ) {
            var last: Receipt? = null
            for (mutation in outbound) {
                val receipt = api.sendMutation(mutation)
                // 任何一個被拒就停在這裡：前面的已套用，同一個 id 重試會拿回同一張回執。
                if (receipt.status != ReceiptStatus.RECEIPT_STATUS_APPLIED) return@sendOnlineAction receipt
                // 記住這一個檔案已經在雲端了：後面失敗時重試只送剩下的。
                if (action.kind == LetterActionKind.ATTACHMENT_ADD) {
                    recordAttachmentProgress(action.clientMutationId, mutation)
                }
                last = receipt
            }
            checkNotNull(last) { "沒有送出任何變更" }
        }
        val receipt = sent.receipt ?: return sent
        // 雲端回的新版就是這一個動作造成的：內容與版號一起前進；補拉若先拿到更新的版本，就不拿舊版回寫。
        val latest = vault.letter(action.letterId)
        if (latest != null && receipt.revision >= latest.revision) {
            vault.saveLetter(applyOnlineLetter(latest, action).toBuilder().setRevision(receipt.revision).build())
        }
        return sent
    }

    /**
     * 把剛拿到回執的檔案記進這一筆的進度（引擎裡的那一筆，不是呼叫端的舊副本）。
     * 停在中途時那一筆已經是 FAILED：先記進度，共用規則才不會把已成功的檔案再送一次。
     */
    private fun recordAttachmentProgress(clientMutationId: String, mutation: PendingMutation) {
        val edit = com.toptomcruise.missy.v2.LetterAttachmentEdit.newBuilder()
            .also { ProtoJson.parseInto(mutation.bodyJson, it) }
            .build()
        onlineLetters.locked {
            val current = onlineLetters.byId(clientMutationId) ?: return@locked
            if (edit.attachmentId in current.confirmedAttachmentIds) return@locked
            onlineLetters.put(
                current.copy(confirmedAttachmentIds = current.confirmedAttachmentIds + edit.attachmentId),
            )
        }
    }

    /**
     * 本機這一刻讀不到那一封：留著這一筆等補拉後再送，不當成已刪除收掉
     * （補拉原本就是先刪再寫回，讀的這一刻可能剛好在中間）。
     */
    private fun missingLetter(action: OnlineLetterAction): OnlineSendResult {
        onlineLetters.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = true)
        return OnlineSendResult(OnlineSendOutcome.FAILED)
    }

    /**
     * 同一筆動作裡的第 [index] 個附件。第一個沿用動作自己的 client_mutation_id，
     * 其餘由它衍生：重試時每個檔案都拿回同一張回執，雲端只生效一次。
     */
    private fun attachmentAddMutation(
        action: OnlineLetterAction,
        confirmed: Letter,
        added: LetterAttachment,
        index: Int,
    ): PendingMutation {
        val clientMutationId = if (index == 0) action.clientMutationId else "${action.clientMutationId}-$index"
        val revision = confirmed.revision + index
        val body = Mutations.attachmentEdit(
            Mutations.ref(confirmed.workspaceId, clientMutationId, action.letterId, revision),
            added.attachmentId,
            AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD,
            added.fileName,
            added.sizeBytes,
        )
        return PendingMutation(
            clientMutationId = clientMutationId,
            entityId = action.letterId,
            kind = MutationKind.LETTER_ATTACHMENT,
            field = "attachments",
            baseRevision = revision,
            bodyJson = ProtoJson.write(body),
            notBefore = 0,
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = ProtoJson.write(confirmed),
            createdAt = clock.nowMs(),
        )
    }

    /**
     * 把 4 秒窗已經過了的待查回答與建議決定送出去。每一輪只送當下到期的那幾筆；
     * 回傳還要等多久與成功／被拒的清單，Worker 拿去排下一次、補拉被拒的草稿。
     */
    suspend fun flushOnlineDecisions(): OnlineDecisionFlush {
        val applied = mutableListOf<String>()
        val rejected = mutableListOf<String>()
        val refreshDraftIds = linkedSetOf<String>()
        for (clientMutationId in onlinePendingAnswers.due(clock.nowMs()).map { it.clientMutationId }) {
            val action = onlinePendingAnswers.byId(clientMutationId) ?: continue
            if (action.phase != OnlineActionPhase.WAITING_UNDO) continue
            // 送出前先留補拉記號：送出中被關掉時，重開會以雲端為準，不會只做一半。
            markRefreshNeeded(action.draftId)
            if (!onlinePendingAnswers.beginSend(clientMutationId)) continue
            val card = vault.pendingCard(action.pendingId)
            if (card == null) {
                // 這一題已經不在了：不必再送，畫面以雲端為準。
                refreshDraftIds += action.draftId
                onlinePendingAnswers.forget(action)
                continue
            }
            when (sendPendingAnswerCatchingCancel(action).outcome) {
                OnlineSendOutcome.APPLIED -> {
                    applied += clientMutationId
                    refreshDraftIds += action.draftId
                    onlinePendingAnswers.forget(action)
                }
                // 同一個 id 重試仍被拒：到此為止，卡片回到雲端內容（補拉記號留著）。
                OnlineSendOutcome.FINALIZED -> refreshDraftIds += action.draftId
                OnlineSendOutcome.FAILED -> {
                    val failed = onlinePendingAnswers.byId(clientMutationId)
                        ?.takeIf { it.phase == OnlineActionPhase.FAILED }
                    if (failed != null) {
                        rejected += clientMutationId
                        if (failed.needsRefresh) refreshDraftIds += failed.draftId
                        else unmarkRefreshAfterRetryableFailure(failed.draftId)
                    }
                }
            }
        }
        for (clientMutationId in onlineSuggestionDecisions.due(clock.nowMs()).map { it.clientMutationId }) {
            val action = onlineSuggestionDecisions.byId(clientMutationId) ?: continue
            if (action.phase != OnlineActionPhase.WAITING_UNDO) continue
            markRefreshNeeded(action.draftId)
            if (!onlineSuggestionDecisions.beginSend(clientMutationId)) continue
            val suggestion = vault.suggestion(action.suggestionId)
            if (suggestion == null || suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING) {
                // 建議已經不在、或另一台先決定了：不必再送，畫面以雲端為準。
                refreshDraftIds += action.draftId
                onlineSuggestionDecisions.forget(action)
                continue
            }
            when (sendSuggestionDecisionCatchingCancel(action).outcome) {
                OnlineSendOutcome.APPLIED -> {
                    applied += clientMutationId
                    refreshDraftIds += action.draftId
                    onlineSuggestionDecisions.forget(action)
                }
                OnlineSendOutcome.FINALIZED -> refreshDraftIds += action.draftId
                OnlineSendOutcome.FAILED -> {
                    val failed = onlineSuggestionDecisions.byId(clientMutationId)
                        ?.takeIf { it.phase == OnlineActionPhase.FAILED }
                    if (failed != null) {
                        rejected += clientMutationId
                        if (failed.needsRefresh) refreshDraftIds += failed.draftId
                        else unmarkRefreshAfterRetryableFailure(failed.draftId)
                    }
                }
            }
        }
        return OnlineDecisionFlush(
            earliestDueInMs = listOfNotNull(
                onlinePendingAnswers.earliestDueInMs(),
                onlineSuggestionDecisions.earliestDueInMs(),
            ).minOrNull(),
            applied = applied,
            rejected = rejected,
            refreshDraftIds = refreshDraftIds,
        )
    }

    /** 打字留本機：改到一半斷網或 App 被殺，重開後打的字還在（票 #110）。 */
    fun letterDraftText(letterId: String, field: LetterField): String? = vault.setting(letterDraftKey(letterId, field))

    fun setLetterDraftText(letterId: String, field: LetterField, text: String) {
        vault.setSetting(letterDraftKey(letterId, field), text)
        // 新打的字不屬於任何已經在路上的那一筆：那一筆成功或放棄時都不能把它清掉。
        vault.clearSetting(letterDraftOwnerKey(letterId, field))
    }

    fun clearLetterDraftText(letterId: String, field: LetterField) {
        vault.clearSetting(letterDraftKey(letterId, field))
        vault.clearSetting(letterDraftOwnerKey(letterId, field))
    }

    /** 按完成時把這一版本機稿記在這一筆名下；之後只有在同一筆結束時才清得掉它。 */
    private fun claimLetterDraft(action: OnlineLetterAction) {
        if (action.kind.isAttachment) return
        val field = action.field
        if (vault.setting(letterDraftKey(action.letterId, field)) == null) return
        vault.setSetting(letterDraftOwnerKey(action.letterId, field), action.clientMutationId)
    }

    /** 雲端收下或使用者明確放棄：只清這一筆的版本，之後新打的字留著。 */
    private fun clearLetterDraftFor(action: OnlineLetterAction) {
        if (action.kind.isAttachment) return
        val field = action.field
        if (vault.setting(letterDraftOwnerKey(action.letterId, field)) != action.clientMutationId) return
        clearLetterDraftText(action.letterId, field)
    }

    /** 4 秒內復原：字還在使用者手上，只把名分收回來，不動內容。 */
    private fun releaseLetterDraftClaim(action: OnlineLetterAction) {
        if (action.kind.isAttachment) return
        val field = action.field
        if (vault.setting(letterDraftOwnerKey(action.letterId, field)) != action.clientMutationId) return
        vault.clearSetting(letterDraftOwnerKey(action.letterId, field))
    }

    /** 換新 id 重送：本機稿的名分跟著換，新的那一筆成功才清得掉。 */
    private fun transferLetterDraftClaim(from: OnlineLetterAction, to: OnlineLetterAction) {
        if (to.kind.isAttachment) return
        val field = to.field
        if (vault.setting(letterDraftOwnerKey(to.letterId, field)) != from.clientMutationId) return
        vault.setSetting(letterDraftOwnerKey(to.letterId, field), to.clientMutationId)
    }

    private fun letterDraftKey(letterId: String, field: LetterField) = "letter_draft:$letterId:${field.name}"

    private fun letterDraftOwnerKey(letterId: String, field: LetterField) = "letter_draft_owner:$letterId:${field.name}"

    // ---------------------------------------------------------------- 待查

    /**
     * A：事實只能來自使用者認可的明確陳述。
     * `CONFIRM`／`TEXT` 的文字空白時不寫本機、不進佇列、回 null（雲端也會回 400，不能先假裝補好）。
     * `NOT_DISCUSSED`／`NEVER_ASK_AGAIN` 一律不帶文字，也不會產生品牌事實。
     */
    fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
        val factText = when (kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            -> text.trim().takeIf { it.isNotEmpty() } ?: return null
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED,
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN,
            -> ""
            else -> return null
        }
        val defer = if (kind == PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN) UndoWindow.WINDOW_MS else 0
        // 讀已確認卡、插佇列、重算畫面在同一個交易：背景補拉的舊決定不能插在中間。
        val id = vault.transactionResult {
            val confirmed = confirmedPending(pendingId) ?: return@transactionResult null
            val id = ids.nextClientMutationId()
            val body = Mutations.pendingAnswer(
                Mutations.ref(confirmed.question.workspaceId, id, pendingId, 0),
                pendingId,
                kind,
                factText,
            )
            vault.insertMutation(
                mutation(
                    id = id,
                    entityId = pendingId,
                    kind = MutationKind.PENDING_ANSWER,
                    field = "status",
                    body = body,
                    preImage = confirmed.preImageJson(),
                    deferMs = defer,
                ),
            )
            recomputePending(pendingId)
            id
        } ?: return null
        schedule(defer)
        return id
    }

    /** 只在這一題真的有可確認的陳述時才送 CONFIRM；沒有陳述就不假裝補好（回 null）。 */
    fun confirmPending(pendingId: String): String? = vault.transactionResult {
        val draftId = vault.pendingDraftId(pendingId) ?: return@transactionResult null
        val statement = vault.confirmableStatement(draftId, pendingId) ?: return@transactionResult null
        answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, statement)
    }

    // ---------------------------------------------------------------- 待辦手勢

    fun todoAction(
        todoId: String,
        kind: TodoActionKind,
        snoozeUntilMs: Long? = null,
        replyText: String = "",
        removalReason: com.toptomcruise.missy.v2.SuppressionReason? = null,
    ): String? {
        if (kind == TodoActionKind.TODO_ACTION_KIND_SNOOZE) requireNotNull(snoozeUntilMs) { "稍後需要真實的喚回時間" }
        // 連網送出才是現在的路（票 #87／#108）；這條只給升級前留在佇列的舊列重送。
        // 同一張卡已經有一筆連網動作在路上或停住時，舊路不能繞過它先送出去。
        if (onlineTodoAction(todoId) != null) return null
        val defer = when (kind) {
            TodoActionKind.TODO_ACTION_KIND_REMOVE,
            TodoActionKind.TODO_ACTION_KIND_SNOOZE,
            TodoActionKind.TODO_ACTION_KIND_COMPLETE,
            -> UndoWindow.WINDOW_MS
            else -> 0
        }
        val id = vault.transactionResult {
            val todo = vault.todo(todoId) ?: return@transactionResult null
            // 狀態動作是單向的：目標狀態已在 pending 佇列等送（連點兩下）或完成已 DONE 時不再排第二筆，
            // 否則 4 秒復原只會刪掉最後一筆，畫面收掉卻還有另一筆會送出去。
            // 只有佇列最後一筆仍是同一種待送狀態動作才算連點；後面已接 REPLY 等其他意圖照既有佇列順序送。
            val lastPendingStateChange = vault.mutationsForSyncEntity(todoId).lastOrNull()?.let {
                it.kind == MutationKind.TODO_ACTION && it.field == "state" && it.status == MutationStatus.PENDING
            } == true
            val duplicateStateAction = when (kind) {
                TodoActionKind.TODO_ACTION_KIND_COMPLETE -> todo.state == TodoState.TODO_STATE_DONE
                TodoActionKind.TODO_ACTION_KIND_REMOVE ->
                    todo.state == TodoState.TODO_STATE_DISMISSED && lastPendingStateChange
                TodoActionKind.TODO_ACTION_KIND_SNOOZE ->
                    todo.state == TodoState.TODO_STATE_SNOOZED && lastPendingStateChange
                else -> false
            }
            if (duplicateStateAction) return@transactionResult null
            val id = ids.nextClientMutationId()
            val body = Mutations.todoAction(
                Mutations.ref(todo.workspaceId, id, todoId, 0),
                kind,
                snoozeUntilMs,
                replyText,
                removalReason,
                repliedAtEpochMs = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) clock.nowMs() else null,
                timezone = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) timezone() else "",
            )
            vault.insertMutation(
                mutation(
                    id = id,
                    entityId = todoId,
                    kind = MutationKind.TODO_ACTION,
                    // 期限回覆和狀態操作是兩件事：新的狀態不取代被拒絕的改期原文。
                    field = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) "due" else "state",
                    body = body,
                    preImage = ProtoJson.write(todo),
                    deferMs = defer,
                ),
            )
            recomputeTodo(todoId)
            // 跟排進佇列同一個交易、在 schedule 之前回報：就算背景馬上送完，回執也對得到這一筆。
            if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) onReplyQueued(todoId, id, replyText)
            id
        } ?: return null
        schedule(defer)
        return id
    }

    // ---------------------------------------------------------------- 信稿欄位與附件

    fun editLetterField(
        letterId: String,
        field: LetterField,
        text: String = "",
        recipients: List<Recipient> = emptyList(),
        paragraphIndex: Int = 0,
    ): String? {
        val id = vault.transactionResult {
            val letter = vault.letter(letterId) ?: return@transactionResult null
            val id = ids.nextClientMutationId()
            val body = Mutations.letterEdit(
                Mutations.ref(letter.workspaceId, id, letterId, 0),
                field.name,
                text,
                recipients,
                paragraphIndex,
            )
            vault.insertMutation(
                mutation(
                    id = id,
                    entityId = letterId,
                    kind = MutationKind.LETTER_EDIT,
                    field = serverFieldName(field),
                    body = body,
                    preImage = ProtoJson.write(letter),
                    deferMs = 0,
                ),
            )
            recomputeLetter(letterId)
            id
        } ?: return null
        schedule(0)
        return id
    }

    fun editAttachment(
        letterId: String,
        attachmentId: String,
        action: AttachmentEditAction,
        fileName: String = "",
        sizeBytes: Long = 0,
    ): String? {
        val id = vault.transactionResult {
            val letter = vault.letter(letterId) ?: return@transactionResult null
            if (action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_REMOVE &&
                letter.attachmentsList.none { it.attachmentId == attachmentId }
            ) return@transactionResult null
            val id = ids.nextClientMutationId()
            val body = Mutations.attachmentEdit(
                Mutations.ref(letter.workspaceId, id, letterId, 0),
                attachmentId,
                action,
                fileName,
                sizeBytes,
            )
            vault.insertMutation(
                mutation(
                    id = id,
                    entityId = letterId,
                    kind = MutationKind.LETTER_ATTACHMENT,
                    field = "attachments",
                    body = body,
                    preImage = ProtoJson.write(letter),
                    deferMs = 0,
                ),
            )
            recomputeLetter(letterId)
            id
        } ?: return null
        schedule(0)
        return id
    }

    // ---------------------------------------------------------------- 建議

    suspend fun rewrite(letterId: String, field: LetterField, paragraphIndex: Int, askName: String): Suggestion? {
        val entry = when (askName) {
            "shorter" -> RewriteAsk.REWRITE_ASK_SHORTER
            "more_formal" -> RewriteAsk.REWRITE_ASK_MORE_FORMAL
            else -> RewriteAsk.REWRITE_ASK_UNSPECIFIED
        }
        val suggestion = api.rewrite(letterId, serverFieldName(field), paragraphIndex, entry, askName)
        vault.saveSuggestion(suggestion)
        return suggestion
    }

    fun decideSuggestion(suggestionId: String, kind: SuggestionDecisionKind): String? {
        val result = vault.transactionResult {
            val suggestion = vault.suggestion(suggestionId) ?: return@transactionResult null
            if (suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING) return@transactionResult null
            val letter = vault.letter(suggestion.letterId) ?: return@transactionResult null
            val accepted = kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT
            // 只有已確認內容剛好是建議產生的那一版，本機才看得到「採用」；佇列裡的舊版不算。
            val apply = accepted && confirmedLetter(suggestion.letterId)?.revision == suggestion.baseRevision
            val defer = if (apply) UndoWindow.WINDOW_MS else 0
            vault.saveSuggestion(
                suggestion.toBuilder()
                    .setState(if (accepted) SuggestionState.SUGGESTION_STATE_ACCEPTED else SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL)
                    .build(),
            )
            val id = ids.nextClientMutationId()
            val body = Mutations.suggestionDecision(
                Mutations.ref(suggestion.workspaceId, id, suggestionId, 0),
                suggestionId,
                kind,
            )
            vault.insertMutation(
                mutation(
                    id = id,
                    entityId = suggestionId,
                    kind = MutationKind.SUGGESTION_DECISION,
                    field = "suggestion",
                    body = body,
                    preImage = ProtoJson.write(confirmedLetter(suggestion.letterId) ?: letter),
                    deferMs = defer,
                ),
            )
            recomputeLetter(suggestion.letterId)
            id to defer
        } ?: return null
        schedule(result.second)
        return result.first
    }

    // ---------------------------------------------------------------- 復原與回執

    /** 只有還在 4 秒窗內、且尚未送出的那筆能復原；回 false 代表重新整理畫面即可。 */
    fun undo(clientMutationId: String): Boolean = vault.transactionResult {
        val row = vault.mutation(clientMutationId) ?: return@transactionResult false
        // 歸案復原要走反向 AssignDraft（DealCoordinator），不是把佇列列刪掉就好。
        if (row.kind == MutationKind.DRAFT_ASSIGN) return@transactionResult false
        if (row.notBefore <= clock.nowMs()) return@transactionResult false
        val rows = vault.mutationsForSyncEntity(vault.syncEntityId(row))
        if (row.kind == MutationKind.SUGGESTION_DECISION) {
            if (!canUndoSuggestion(row, rows)) return@transactionResult false
        } else if (rows.last().clientMutationId != clientMutationId) {
            // 後面又接了同一實體的新動作：單獨抽掉會讓畫面對不上。
            return@transactionResult false
        }
        val remaining = rows.filter { it.clientMutationId != clientMutationId }
        // 待辦直接從剩下的佇列重算：先寫回 preimage 會短暫變成 SUGGESTED，把提醒資格刪掉。
        if (row.kind != MutationKind.PENDING_ANSWER && row.kind != MutationKind.TODO_ACTION) restorePreimage(row)
        if (row.kind == MutationKind.SUGGESTION_DECISION) {
            vault.suggestion(row.entityId)?.let {
                vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
            }
        }
        // 復原的是佇列裡最後一筆時，才回到它的 preimage；前面還有答案時，畫面用剩下的佇列重算。
        // 前一筆刪掉後，後面只是為了等它才延後的立即動作可以馬上送；自己的 4 秒窗要留著。
        // 要在刪列前做：刪掉後就看不到那筆的 notBefore，後面的等待放不掉。
        releaseWaitingAfterUndo(row)
        vault.deleteMutation(clientMutationId)
        when (row.kind) {
            // 4 秒內復原等於沒有按過：稍後期間過了的 07:30，復原後仍要補響（保留原本的提醒資格）。
            MutationKind.TODO_ACTION ->
                if (remaining.isEmpty()) restorePreimage(row, preserveReminder = true) else recomputeTodo(row.entityId, preserveReminder = true)
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> recomputeLetter(row.entityId)
            MutationKind.SUGGESTION_DECISION -> vault.suggestion(row.entityId)?.let { recomputeLetter(it.letterId) }
            MutationKind.PENDING_ANSWER -> {
                if (remaining.isEmpty()) restorePreimage(row) else recomputePending(row.entityId)
            }
            MutationKind.DRAFT_ASSIGN -> Unit
        }
        true
    }

    suspend fun applyReceipt(mutation: PendingMutation, receipt: com.toptomcruise.missy.v2.Receipt) {
        val draftId = draftIdOf(mutation) ?: return
        val base = mutation.baseRevision
        when {
            // 期限是雲端讀懂回覆才算的：內容只有雲端知道，不能只拿回執版號就前進。
            mutation.kind == MutationKind.TODO_ACTION && replyKindOf(mutation) == TodoActionKind.TODO_ACTION_KIND_REPLY ->
                resolveCloudOnly(mutation, receipt, draftId, selfApplied = true)
            // 保留原文只改建議狀態，信稿版本不是自己造成的。回執等於 base 才可以直接刪。
            mutation.kind == MutationKind.SUGGESTION_DECISION && decisionKindOf(mutation) == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL ->
                if (receipt.revision == base) {
                    vault.deleteMutation(mutation.clientMutationId)
                } else {
                    resolveCloudOnly(mutation, receipt, draftId, selfApplied = false)
                }
            // 自己造成的新版：內容就是剛送出的那筆，版本與內容成對前進，後面的照順序繼續。
            receipt.revision == base + 1 -> adopt(mutation, receipt.revision)
            // 回執沒有新版：沒有內容可以換，直接刪列讓後面的照原順序送。
            receipt.revision == base -> vault.deleteMutation(mutation.clientMutationId)
            // 中間有別處的版本：先補拉，換上雲端內容再讓後面的停住等使用者決定。
            else -> resolveCloudOnly(mutation, receipt, draftId, selfApplied = false)
        }
        // 送達後跟復原、放棄走同一個出口：記號還在、這份草稿沒有等待中的列就立刻補拉。
        refreshIfMarkedAndIdle(draftId)
    }

    /**
     * 改期限那一筆真的被雲端收下了：哪一筆、回執回的版號、有沒有真的前進一版。
     * 在刪列的同一個交易內回報（見 [resolveCloudOnly]），補拉失敗或被取消都不會漏掉。
     */
    class AppliedReply(
        val entityId: String,
        val clientMutationId: String,
        val text: String,
        val revision: Long,
        val advanced: Boolean,
    )

    /** 收下回執時同步回報；由 MissyRepository 接上，畫面只讀它推出來的 StateFlow。 */
    var onReplyApplied: (AppliedReply) -> Unit = {}

    /** 重試把回覆換了新 id、排進佇列時回報（在送出之前）：畫面才知道現在等的是哪一筆。 */
    var onReplyQueued: (entityId: String, clientMutationId: String, text: String) -> Unit = { _, _, _ -> }

    /** 自己造成的新版：把那一筆套到 preimage 上，內容與版號一起換，後面的 preimage 跟著更新。 */
    private fun adopt(mutation: PendingMutation, revision: Long) {
        val entity = vault.syncEntityId(mutation)
        vault.transaction {
            when (mutation.kind) {
                MutationKind.TODO_ACTION -> {
                    val todo = applyTodo(todoOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(todo))
                    vault.deleteMutation(mutation.clientMutationId)
                    if (vault.mutationsForSyncEntity(entity).isEmpty()) vault.saveTodo(todo) else recomputeTodo(entity)
                }
                MutationKind.PENDING_ANSWER -> {
                    val confirmed = pendingCardOf(mutation.preImageJson) ?: return@transaction
                    val card = applyPending(confirmed, mutation).withRevision(revision)
                    rebaseRows(entity, card.preImageJson())
                    vault.deleteMutation(mutation.clientMutationId)
                    if (vault.mutationsForSyncEntity(entity).isEmpty()) vault.updatePending(card) else recomputePending(entity)
                }
                MutationKind.DRAFT_ASSIGN -> Unit
                else -> {
                    val letter = applyLetter(letterOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(letter))
                    vault.deleteMutation(mutation.clientMutationId)
                    if (vault.mutationsForSyncEntity(entity).isEmpty()) vault.saveLetter(letter) else recomputeLetter(entity)
                }
            }
        }
    }

    /**
     * 本機不能自行套用的回執：先補拉雲端內容，成功才在同一個交易換上內容與版號、刪掉那一列。
     * 回覆是自己的新版（selfApplied 且版本等於回執）後面照順序送；別處也改了或保留原文，
     * 後面第一筆標成衝突停住。補拉失敗就留著那一列，之後同 id 重送再補拉。
     */
    private suspend fun resolveCloudOnly(
        mutation: PendingMutation,
        receipt: com.toptomcruise.missy.v2.Receipt,
        draftId: String,
        selfApplied: Boolean,
    ): Boolean {
        val server = try {
            api.getDraft(draftId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Worker 被取消（App 被關掉）：佇列那一列還在，但先把記號落地，重開才會主動補。
            markRefreshNeeded(draftId)
            throw cancelled
        } catch (_: Exception) {
            markRefreshNeeded(draftId)
            return false
        }
        val entity = vault.syncEntityId(mutation)
        val letter = server.lettersList.firstOrNull { it.letterId == entity }
        val todo = server.todosList.firstOrNull { it.todoId == entity }
        val pending = server.pendingList.firstOrNull { it.pendingId == entity }
        val pendingCard = pending?.let { PendingCard(it, vault.answerFromFact(server, it)) }
        val version = letter?.revision ?: todo?.revision ?: pendingCard?.revision ?: run {
            markRefreshNeeded(draftId)
            return false
        }
        if (version < receipt.revision) {
            markRefreshNeeded(draftId)
            return false
        }
        val confirmedJson = when {
            letter != null -> ProtoJson.write(letter)
            todo != null -> ProtoJson.write(todo)
            else -> pendingCard!!.preImageJson()
        }
        vault.transaction {
            rebaseRows(entity, confirmedJson)
            if (mutation.kind == MutationKind.TODO_ACTION &&
                replyKindOf(mutation) == TodoActionKind.TODO_ACTION_KIND_REPLY
            ) {
                // 跟刪列同一個交易，而且排在刪列之前：任何執行緒只要看得到「列沒了」，就一定看得到
                // 這一筆的結果（反過來不會），不用等後面的補拉（可能失敗或被 Worker 取消）。
                // 這一筆真的讓卡片前進一版才算「改好」。
                onReplyApplied(
                    AppliedReply(
                        entityId = entity,
                        clientMutationId = mutation.clientMutationId,
                        text = replyTextOf(mutation).orEmpty(),
                        revision = receipt.revision,
                        advanced = receipt.revision == mutation.baseRevision + 1,
                    ),
                )
            }
            vault.deleteMutation(mutation.clientMutationId)
            // 票 #108 退修：升級前留在佇列的舊回覆被這次連網回覆取代（雲端真的收下新的那一句），
            // 舊的內容拒絕要一起收掉；不然畫面收完這一筆又撈到舊列，永遠停在「看不出是哪一天」。
            if (selfApplied && mutation.kind == MutationKind.TODO_ACTION &&
                replyKindOf(mutation) == TodoActionKind.TODO_ACTION_KIND_REPLY
            ) {
                vault.deleteSupersededRejections(
                    entity,
                    vault.mutationsForSyncEntity(entity),
                    MutationKind.TODO_ACTION,
                    "due",
                )
            }
            val remaining = vault.mutationsForSyncEntity(entity)
            if (!selfApplied || version > receipt.revision) {
                remaining.firstOrNull { it.status == MutationStatus.PENDING }?.let { vault.rejectMutation(it.clientMutationId, MutationRejection.CODE_CONFLICT) }
            }
            when {
                letter != null -> if (remaining.isEmpty()) vault.saveLetter(letter) else recomputeLetter(entity)
                todo != null -> if (remaining.isEmpty()) vault.saveTodo(todo) else recomputeTodo(entity)
                remaining.isEmpty() -> vault.updatePending(pendingCard!!)
                else -> recomputePending(entity)
            }
        }
        return true
    }

    /** 上次補拉沒成功（斷線、5xx）：下次開這份草稿時再補一次。 */
    suspend fun refreshIfNeeded(draftId: String): Boolean {
        if (!needsRefresh(draftId)) return false
        return try {
            refresh(draftId)
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 自己重試所有補拉失敗的草稿；回 false 代表還有沒補成功的，Worker 要退避再試。
     * 先對上一次送出沒有回執的建議決定（票 #165），再做整稿補拉。
     */
    suspend fun refreshPendingDrafts(): Boolean {
        var all = reconcileDecisionTraces()
        for (draftId in vault.pendingRefreshDraftIds()) {
            if (!refreshIfNeeded(draftId)) all = false
        }
        return all
    }

    /**
     * 復原、放棄、送達之後：記號還在、這份草稿沒有等待中的列，就立刻補拉一次。
     * 只有這個函式負責「立刻補拉」；失敗記號留著，下次開稿再由 [refreshIfNeeded] 補。
     */
    suspend fun refreshIfMarkedAndIdle(draftId: String): Boolean {
        if (!needsRefresh(draftId)) return false
        if (vault.mutations().any { draftIdOf(it) == draftId && it.status == MutationStatus.PENDING }) return false
        // 送出中或等復原的卡不能用補拉蓋掉；等它被送出、失敗或復原後再補這一張。
        if (onlineTodoActionsInFlight(draftId).isNotEmpty()) return false
        if (onlinePendingAnswersInFlight(draftId).isNotEmpty()) return false
        if (onlineSuggestionDecisionsInFlight(draftId).isNotEmpty()) return false
        // 歸案還在送出中或等復原：整份補拉先不要動，等它被送出、失敗或復原後再補這一張。
        if (assignmentInFlight(draftId)) return false
        return try {
            refresh(draftId)
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    fun needsRefresh(draftId: String): Boolean = vault.setting(refreshKey(draftId)) == "1"

    /**
     * 斷線（雲端可能沒收下）是「留在原地等重試」，不是「回去對一次雲端」。
     * 送出前先留下的補拉記號在這裡收起來：否則下次開稿的補拉會把這一筆靜默成雲端那一版，
     * 畫面就從「回到原狀＋重試」偷偷變成「已完成」。
     * 同一份草稿還有別筆真的要補拉（被拒、衝突）就留著。
     */
    private fun unmarkRefreshAfterRetryableFailure(draftId: String) {
        if (onlinePendingAnswers.inFlight(draftId).any { it.needsRefresh }) return
        if (onlineSuggestionDecisions.inFlight(draftId).any { it.needsRefresh }) return
        if (onlineLetters.inFlight(draftId).any { it.needsRefresh }) return
        if (onlineTodoActionsInFlight(draftId).any { it.needsRefresh }) return
        if (vault.mutations().any { draftIdOf(it) == draftId && it.status == MutationStatus.PENDING }) return
        vault.setSetting(refreshKey(draftId), "0")
    }

    /** 給 UI／Repository 在復原後找這份草稿：那一列可能已被刪掉，先在手上前查。 */
    fun draftIdOfMutation(clientMutationId: String): String? =
        vault.mutation(clientMutationId)?.let { draftIdOf(it) }

    fun markRefreshNeeded(draftId: String) {
        vault.setSetting(refreshKey(draftId), "1")
    }

    /** 送出時回應在網路途中遺失：雲端可能已套用，先留待補拉記號；同 id 重送會拿回同一張回執。 */
    fun onUnknown(mutation: PendingMutation) {
        draftIdOf(mutation)?.let { markRefreshNeeded(it) }
    }

    private fun refreshKey(draftId: String) = "draft_needs_refresh:$draftId"

    private companion object {
        /** 送出後等回執的建議決定（重開後對帳用，票 #165）。 */
        const val DECISION_TRACE_PREFIX = "online_decision_trace:"
    }

    private fun replyKindOf(mutation: PendingMutation): TodoActionKind? = runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().kind
    }.getOrNull()

    private fun PendingMutation.isReply(): Boolean =
        kind == MutationKind.TODO_ACTION && replyKindOf(this) == TodoActionKind.TODO_ACTION_KIND_REPLY

    private fun newestReply(entityId: String): PendingMutation? =
        vault.mutationsForSyncEntity(entityId).lastOrNull { it.isReply() }

    private fun replyTextOf(mutation: PendingMutation): String? = runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().replyText
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun decisionKindOf(mutation: PendingMutation): SuggestionDecisionKind? = runCatching {
        SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().kind
    }.getOrNull()

    // ---------------------------------------------------------------- 拒絕、重送與放棄（B）

    /**
     * 被伺服器拒絕（4xx 或版本衝突）：使用者的輸入與 preimage 都留著。
     * 版本衝突只標停住、留下待補拉記號，版號不動；等使用者重試或放棄。
     */
    suspend fun onMutationRejected(mutation: PendingMutation, serverRevision: Long) {
        vault.transaction {
            if (mutation.kind == MutationKind.SUGGESTION_DECISION) {
                vault.suggestion(mutation.entityId)?.let {
                    vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                }
            }
            // 4xx 沒有新版本；衝突回執的版號沒有內容，不能寫進卡片，只留待補拉記號。
            if (vault.mutation(mutation.clientMutationId)?.lastError == MutationRejection.CODE_CONFLICT) {
                draftIdOf(mutation)?.let { markRefreshNeeded(it) }
            }
        }
    }

    /**
     * 使用者按重試：先補拉這一實體的雲端內容（沒有拉到就維持停住，不拿舊版硬送），
     * 再換新 id 原地解鎖；後面的修改照原順序送，不從畫面重組（附件才不會少）。
     */
    suspend fun retry(clientMutationId: String): String? = retryWithBase(clientMutationId)?.clientMutationId

    /** 重試排入與它的 base 一起在同一個交易讀出，呼叫端不必再查一次（避免送出端同時刪列）。 */
    suspend fun retryWithBase(clientMutationId: String): QueuedRetry? {
        val row = vault.mutation(clientMutationId) ?: return null
        if (row.status != MutationStatus.REJECTED) return null
        val draftId = draftIdOf(row) ?: return null
        // 版本衝突的列一律先補拉：衝突已寫進 DB、記號還沒寫就中斷時，記號不可信，不能拿舊內容解鎖。
        val mustPull = row.lastError == MutationRejection.CODE_CONFLICT ||
            vault.setting(refreshKey(draftId)) == "1"
        if (mustPull && !pullEntity(vault.syncEntityId(row), draftId)) {
            return null
        }
        val id = ids.nextClientMutationId()
        val queued = vault.transactionResult {
            if (vault.mutation(clientMutationId)?.status != MutationStatus.REJECTED) return@transactionResult null
            vault.retryMutation(clientMutationId, id, clock.nowMs())
            // 跟換 id 同一個交易、在送出之前回報：之後的回執一定對得到這一筆。
            val row = vault.mutation(id)
            if (row != null && row.isReply() && newestReply(row.entityId)?.clientMutationId == id) {
                replyTextOf(row)?.let { onReplyQueued(row.entityId, id, it) }
            }
            QueuedRetry(id, vault.mutation(id)?.let(::confirmedRevisionOf))
        } ?: return null
        schedule(0)
        return queued
    }

    /** 重試前只換這一實體的已確認內容與版本，不動停住記號；補拉失敗回 false，維持停住。 */
    private suspend fun pullEntity(entity: String, draftId: String): Boolean {
        val server = try {
            api.getDraft(draftId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            markRefreshNeeded(draftId)
            return false
        }
        val letter = server.lettersList.firstOrNull { it.letterId == entity }
        val todo = server.todosList.firstOrNull { it.todoId == entity }
        val pending = server.pendingList.firstOrNull { it.pendingId == entity }
        if (letter == null && todo == null && pending == null) {
            markRefreshNeeded(draftId)
            return false
        }
        val pendingCard = pending?.let { PendingCard(it, vault.answerFromFact(server, it)) }
        val serverRevision = letter?.revision ?: todo?.revision ?: pendingCard!!.revision
        val confirmedJson = when {
            letter != null -> ProtoJson.write(letter)
            todo != null -> ProtoJson.write(todo)
            else -> pendingCard!!.preImageJson()
        }
        return vault.transactionResult {
            val confirmedRevision = vault.mutationsForSyncEntity(entity).firstOrNull()?.let { confirmedRevisionOf(it) }
                ?: return@transactionResult false
            // 伺服器比本機已確認的版本舊（例如同一次 flush 前面那筆剛換過）：不要倒回去。
            if (serverRevision < confirmedRevision) return@transactionResult true
            rebaseRows(entity, confirmedJson)
            when {
                letter != null -> recomputeLetter(entity)
                todo != null -> recomputeTodo(entity)
                else -> recomputePending(entity)
            }
            true
        }
    }

    /**
     * 放棄：這個同步實體所有還沒送出的修改一起丟掉（含停住後才打的字），
     * 畫面在同一個交易回到最舊那筆的 preimage，先寫下待補拉記號；補拉成功後顯示雲端版本。
     * 不可以留下「畫面已經沒有、卻還會送出」的內容。
     */
    fun discard(clientMutationId: String): String? = vault.transactionResult {
        val row = vault.mutation(clientMutationId) ?: return@transactionResult null
        if (row.status != MutationStatus.REJECTED) return@transactionResult null
        val rows = vault.mutationsForSyncEntity(vault.syncEntityId(row))
        val oldest = rows.firstOrNull() ?: return@transactionResult null
        val draftId = draftIdOf(oldest) ?: return@transactionResult null
        markRefreshNeeded(draftId)
        restorePreimage(oldest)
        if (oldest.kind == MutationKind.TODO_ACTION) vault.forgetPassedReminder(oldest.entityId)
        for (other in rows) {
            if (other.kind == MutationKind.SUGGESTION_DECISION) {
                vault.suggestion(other.entityId)?.let {
                    vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                }
            }
            vault.deleteMutation(other.clientMutationId)
        }
        draftId
    }

    // ---------------------------------------------------------------- 已確認內容、套用與重算

    /** 已確認內容：佇列空時就是卡片；不空時是最舊那筆的 preimage（內容與版本成對）。 */
    private fun confirmedLetter(letterId: String): Letter? {
        val rows = vault.mutationsForSyncEntity(letterId)
        return if (rows.isEmpty()) vault.letter(letterId) else letterOf(rows.first().preImageJson)
    }

    private fun confirmedRevisionOf(row: PendingMutation): Long = when (row.kind) {
        MutationKind.TODO_ACTION -> todoOf(row.preImageJson).revision
        MutationKind.PENDING_ANSWER -> requireNotNull(PendingCard.questionOf(row.preImageJson)).revision
        MutationKind.DRAFT_ASSIGN ->
            com.toptomcruise.missy.v2.data.deal.AssignmentState.parse(row.preImageJson)?.revision ?: 0L
        else -> letterOf(row.preImageJson).revision
    }

    private fun letterOf(json: String): Letter =
        Letter.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun todoOf(json: String): TodoCard =
        TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    /** 已確認的待查卡：佇列空就是存著的那張；不空就是最舊那筆的 preimage（整張，含答案）。 */
    private fun confirmedPending(pendingId: String): PendingCard? {
        val rows = vault.mutationsForSyncEntity(pendingId)
        return if (rows.isEmpty()) vault.pendingCard(pendingId) else pendingCardOf(rows.first().preImageJson)
    }

    /** 讀佇列快照：新格式直接有答案；舊格式（直接是 PendingQuestion）照規則從本機草稿取。 */
    private fun pendingCardOf(json: String): PendingCard? {
        val (question, answer) = PendingCard.fromPreImage(json) ?: return null
        return PendingCard(question, answer ?: vault.answerFromFact(question))
    }

    private fun rebaseRows(entity: String, confirmedJson: String) {
        for (row in vault.mutationsForSyncEntity(entity)) vault.updateMutationPreImage(row.clientMutationId, confirmedJson)
    }
    /** 一個純函式：把一筆 mutation 套到一張信稿上；編輯、復原、放棄、補拉與回執都共用。 */
    private fun applyLetter(source: Letter, row: PendingMutation): Letter = when (row.kind) {
        MutationKind.LETTER_EDIT -> {
            val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            applyLetterField(source, edit.field, edit.text, edit.recipientsList, edit.paragraphIndex)
        }
        MutationKind.LETTER_ATTACHMENT -> {
            val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            applyLetterAttachment(source, edit.attachmentId, edit.action, edit.attachment)
        }
        MutationKind.SUGGESTION_DECISION -> {
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            val suggestion = vault.suggestion(decision.suggestionId)
            if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT &&
                suggestion != null && suggestion.baseRevision == source.revision
            ) applySuggestion(source, suggestion) else source
        }
        MutationKind.DRAFT_ASSIGN -> source
        else -> source
    }

    /** 改一欄：佇列舊列與連網動作走同一份，不讓兩邊的合併規則不同。 */
    private fun applyLetterField(
        source: Letter,
        field: LetterField,
        text: String,
        recipients: List<Recipient>,
        paragraphIndex: Int,
    ): Letter = source.toBuilder().apply {
        when (field) {
            LetterField.LETTER_FIELD_SUBJECT -> subject = text
            LetterField.LETTER_FIELD_BODY -> {
                if (paragraphIndex == 0) {
                    val next = LetterBody.paragraphs(paragraphsList, text)
                    clearParagraphs()
                    addAllParagraphs(next)
                } else if (paragraphIndex < paragraphsCount) {
                    setParagraphs(
                        paragraphIndex,
                        getParagraphs(paragraphIndex).toBuilder().setText(text).build(),
                    )
                }
            }
            LetterField.LETTER_FIELD_TO -> {
                clearTo()
                addAllTo(recipients)
            }
            LetterField.LETTER_FIELD_CC -> {
                clearCc()
                addAllCc(recipients)
            }
            LetterField.LETTER_FIELD_BCC -> {
                clearBcc()
                addAllBcc(recipients)
            }
            else -> Unit
        }
        setOwnership(field, source.revision)
    }.build()

    /** 加或移除一個附件；人移除的留 tombstone，AI 之後只能建議，不能讓它復活（D7A）。 */
    private fun applyLetterAttachment(
        source: Letter,
        attachmentId: String,
        action: AttachmentEditAction,
        added: LetterAttachment?,
    ): Letter = source.toBuilder().apply {
        val index = attachmentsList.indexOfFirst { it.attachmentId == attachmentId }
        if (action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD && added != null) {
            val next = added.toBuilder()
                .setAttachmentId(attachmentId)
                .setState(AttachmentState.ATTACHMENT_STATE_PRESENT)
                .build()
            if (index >= 0) setAttachments(index, next) else addAttachments(next)
        } else if (index >= 0) {
            setAttachments(
                index,
                getAttachments(index).toBuilder().setState(AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN).build(),
            )
        }
        setOwnership(LetterField.LETTER_FIELD_ATTACHMENTS, source.revision)
    }.build()


    private fun applyTodo(source: TodoCard, row: PendingMutation): TodoCard {
        val body = TodoAction.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
        return when (body.kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> source.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build()
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> source.toBuilder()
                .setState(TodoState.TODO_STATE_SNOOZED)
                .setSnoozedUntil(body.snoozeUntil)
                .build()
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> source.toBuilder()
                .setState(TodoState.TODO_STATE_DISMISSED)
                .build()
            TodoActionKind.TODO_ACTION_KIND_COMPLETE -> source.toBuilder()
                .setState(TodoState.TODO_STATE_DONE)
                .clearSnoozedUntil()
                .build()
            // REPLY 的期限只有雲端讀懂後才算：本機畫面不動，補拉後由已確認內容帶進來。
            else -> source
        }
    }

    private fun applyPending(source: PendingCard, row: PendingMutation): PendingCard {
        val body = PendingAnswer.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
        return when (body.kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM ->
                source.withStatus(PendingStatus.PENDING_STATUS_ANSWERED).withAnswer("")
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT ->
                source.withStatus(PendingStatus.PENDING_STATUS_ANSWERED).withAnswer(body.text)
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED ->
                source.withStatus(PendingStatus.PENDING_STATUS_NOT_DISCUSSED).withAnswer("")
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN ->
                source.withStatus(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN).withAnswer("")
            else -> source
        }
    }

    private fun recomputeLetter(letterId: String) {
        val rows = vault.mutationsForSyncEntity(letterId)
        val confirmed = if (rows.isEmpty()) vault.letter(letterId) ?: return else letterOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyLetter(screen, row)
        vault.saveLetter(screen.toBuilder().setRevision(confirmed.revision).build())
    }

    private fun recomputeTodo(todoId: String, preserveReminder: Boolean = false) {
        val rows = vault.mutationsForSyncEntity(todoId)
        val confirmed = if (rows.isEmpty()) vault.todo(todoId) ?: return else todoOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyTodo(screen, row)
        vault.saveTodo(screen.toBuilder().setRevision(confirmed.revision).build(), preserveReminderOnRestore = preserveReminder)
    }

    private fun recomputePending(pendingId: String) {
        val rows = vault.mutationsForSyncEntity(pendingId)
        val confirmed = confirmedPending(pendingId) ?: return
        var screen = confirmed
        for (row in rows) screen = applyPending(screen, row)
        vault.updatePending(screen)
    }

    /** 放棄：preimage 已經是完整快照，版本號照它自己的；補拉成功後才會變成雲端版本。 */
    private fun restorePreimage(row: PendingMutation, preserveReminder: Boolean = false) {
        when (row.kind) {
            MutationKind.PENDING_ANSWER -> vault.updatePending(pendingCardOf(row.preImageJson) ?: return)
            MutationKind.TODO_ACTION -> vault.saveTodo(todoOf(row.preImageJson), preserveReminderOnRestore = preserveReminder)
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT, MutationKind.SUGGESTION_DECISION ->
                vault.saveLetter(letterOf(row.preImageJson))
            MutationKind.DRAFT_ASSIGN -> Unit
        }
    }

    private fun draftIdOf(mutation: PendingMutation): String? = when (mutation.kind) {
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letterDraftId(mutation.entityId)
        MutationKind.PENDING_ANSWER -> vault.pendingDraftId(mutation.entityId)
        MutationKind.TODO_ACTION -> vault.todoDraftId(mutation.entityId)
        MutationKind.SUGGESTION_DECISION -> vault.suggestionDraftId(mutation.entityId)
        MutationKind.DRAFT_ASSIGN -> mutation.entityId
    }

    /** 前面那筆刪掉後，後面只是為了等它的立即動作可以馬上送；自己的 4 秒窗（建議決定）留著。 */
    private fun releaseWaitingAfterUndo(row: PendingMutation) {
        if (row.kind != MutationKind.SUGGESTION_DECISION) return
        val rows = vault.mutationsForSyncEntity(vault.syncEntityId(row))
        val after = rows.dropWhile { it.clientMutationId != row.clientMutationId }.drop(1)
        val now = clock.nowMs()
        for (next in after) {
            if (next.status != MutationStatus.PENDING) continue
            if (next.kind == MutationKind.SUGGESTION_DECISION) continue
            if (next.notBefore in (now + 1)..row.notBefore) vault.updateMutationNotBefore(next.clientMutationId, now)
        }
    }

    /**
     * 從雲端補拉一份草稿：佇列空著的實體換成雲端版本；還有等待中的實體先不動（留待補拉記號）；
     * 只有停住（被拒）的實體可以把雲端內容換成新的已確認版本，後面照順序重算畫面。
     */
    suspend fun refresh(draftId: String) {
        // 這份草稿還有樂觀歸案在佇列裡：先不和雲端舊歸屬對撞，等回執或衝突處理完再補。
        if (vault.mutationsForSyncEntity(draftId).any { it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING }) {
            markRefreshNeeded(draftId)
            return
        }
        // 先記下「這一刻之後的卡要以雲端為準」：GET 途中被殺或斷網，下次仍會重補。
        markRefreshNeeded(draftId)
        val server = api.getDraft(draftId)
        // 記號跟新內容在同一個交易清；GET 前先留，途中被殺或斷網才會再補。
        vault.saveDraftPrepared { mergeFromServer(draftId, server) }
        // 補拉確認這封信已經不在雲端：收掉沒有入口的失敗動作。
        // 本機稿（打的字）不動：那個版本還沒確認成功，信被刪掉也要留給使用者。
        val serverLetters = server.lettersList.map { it.letterId }.toSet()
        for (action in onlineLetters.all(draftId)) {
            if (action.letterId !in serverLetters && action.phase == OnlineActionPhase.FAILED) {
                onlineLetters.forget(action)
                // 只收回名分、不動內容：這個版本還沒確認成功，本機稿要留著。
                releaseLetterDraftClaim(action)
            }
        }
    }

    /**
     * 補拉的讀取、決定與寫入都在同一個交易裡：佇列與本機卡片到這裡才讀，
     * 網路快照只是輸入。只看這份草稿的列；任何一張卡比手機已知的舊，就留本機並留記號。
     */
    private fun mergeFromServer(draftId: String, server: Draft): PreparedDraft {
        val busy = vault.mutations()
            .filter { draftIdOf(it) == draftId }
            .map { vault.syncEntityId(it) }
            .toSet()
        val localDraft = runCatching { vault.draft(draftId) }.getOrNull()
        val pendingAssignment = vault.mutationsForSyncEntity(draftId).any {
            it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
        }
        // 歸案的連網動作（票 #111）：等復原與送出中照使用者的動作；失敗等重試也一樣，
        // 雲端可能已經收下（回應遺失），只有同一個 client_mutation_id 的重試能收尾。
        val assignmentHeld = assignmentInFlight(draftId) || assignmentWaitingRetry(draftId)
        // 網路在交易外：GET 在途期間使用者可能剛做了樂觀歸案；交易內要保留本機歸案欄位與版號。
        val preserveAssignment = localDraft != null &&
            (pendingAssignment || localDraft.revision > server.revision || assignmentHeld)
        // 送出中或等復原的待辦：畫面以使用者的動作為準，補拉的快照不能蓋掉它。
        // 失敗等重試的也算：雲端可能已經收下（回應遺失），只有同一個 id 的重試能收尾（退修第 1 輪第 1 項）。
        val onlineBusy = online.heldByRefresh(draftId).map { it.todoId }.toSet()
        // 待查回答與建議決定也一樣：送出中、等復原或失敗等重試的那一題／那一封信先以使用者的動作為準。
        val onlinePendingBusy = onlinePendingAnswers.heldByRefresh(draftId).map { it.pendingId }.toSet()
        val onlineLetterBusy = onlineSuggestionDecisions.heldByRefresh(draftId).map { it.letterId }.toSet()
        // 信稿改字與附件（票 #110）：送出中、等復原或失敗等重試的那一封也先以使用者的動作為準。
        val onlineLetterEditBusy = onlineLetters.heldByRefresh(draftId).map { it.letterId }.toSet()
        var held = false
        for (letter in server.lettersList) {
            if (letter.letterId in onlineLetterBusy || letter.letterId in onlineLetterEditBusy) {
                held = true
                continue
            }
            val rows = vault.mutationsForSyncEntity(letter.letterId)
            val local = vault.letter(letter.letterId)
            if (local != null && local.revision > letter.revision) held = true
            if (rows.isEmpty()) continue
            val confirmed = letterOf(rows.first().preImageJson).revision
            if (rows.any { it.status == MutationStatus.PENDING } || letter.revision < confirmed) {
                held = true
            } else if (letter.revision > confirmed) {
                rebaseRows(letter.letterId, ProtoJson.write(letter))
                recomputeLetter(letter.letterId)
            }
        }
        for (todo in server.todosList) {
            val rows = vault.mutationsForSyncEntity(todo.todoId)
            val local = vault.todo(todo.todoId)
            if (local != null && local.revision > todo.revision) held = true
            if (rows.isEmpty()) {
                if (todo.todoId in onlineBusy) held = true
                continue
            }
            val confirmed = todoOf(rows.first().preImageJson).revision
            if (rows.any { it.status == MutationStatus.PENDING } || todo.revision < confirmed) {
                held = true
            } else if (todo.revision > confirmed) {
                rebaseRows(todo.todoId, ProtoJson.write(todo))
                recomputeTodo(todo.todoId)
            }
        }
        for (pending in server.pendingList) {
            if (pending.pendingId in onlinePendingBusy) {
                held = true
                continue
            }
            val rows = vault.mutationsForSyncEntity(pending.pendingId)
            val local = vault.pendingCard(pending.pendingId)
            if (local != null && local.revision > pending.revision) held = true
            if (rows.isEmpty()) continue
            val confirmed = pendingCardOf(rows.first().preImageJson)?.revision ?: 0
            if (rows.any { it.status == MutationStatus.PENDING } || pending.revision < confirmed) {
                held = true
            } else if (pending.revision > confirmed) {
                val card = PendingCard(pending, vault.answerFromFact(server, pending))
                rebaseRows(pending.pendingId, card.preImageJson())
                recomputePending(pending.pendingId)
            }
        }
        val serverIds = server.lettersList.map { it.letterId } + server.todosList.map { it.todoId } + server.pendingList.map { it.pendingId }
        if (busy.any { it !in serverIds }) held = true
        val merged = server.toBuilder()
        merged.clearLetters()
        for (serverLetter in server.lettersList) {
            val local = vault.letter(serverLetter.letterId)
            val useLocal = local != null &&
                (serverLetter.letterId in busy ||
                    serverLetter.letterId in onlineLetterBusy ||
                    serverLetter.letterId in onlineLetterEditBusy ||
                    local.revision > serverLetter.revision)
            merged.addLetters(if (useLocal) local!! else serverLetter)
        }
        merged.clearPending()
        val cards = LinkedHashMap<String, PendingCard>()
        for (pending in server.pendingList) {
            val local = vault.pendingCard(pending.pendingId)
            val useLocal = local != null &&
                (pending.pendingId in busy || pending.pendingId in onlinePendingBusy || local.revision > pending.revision)
            val card = if (useLocal) local!! else PendingCard(pending, vault.answerFromFact(server, pending))
            cards[pending.pendingId] = card
            merged.addPending(card.question)
        }
        merged.clearTodos()
        for (todo in server.todosList) {
            val local = vault.todo(todo.todoId)
            val useLocal = local != null && (todo.todoId in busy || todo.todoId in onlineBusy || local.revision > todo.revision)
            val source = if (useLocal) local!! else todo
            // 停住的「加入」：換上雲端的新版號，狀態仍是你按下的那個（卡上另有一筆停住的修改要你處理）。
            val stoppedAdd = online.current(todo.todoId)?.takeIf {
                it.phase == OnlineTodoPhase.FAILED &&
                    it.kind == TodoActionKind.TODO_ACTION_KIND_ADD &&
                    it.rejection == MutationRejection.VERSION_CONFLICT
            }
            merged.addTodos(if (stoppedAdd != null) applyTodoTarget(source, stoppedAdd) else source)
        }
        // 這份草稿還有修改（等待中或停住）、雲端這次沒給那張卡：留手機的卡，記號也留著。
        // 沒有修改的卡不在此列，照雲端移除；別份草稿的列不在 busy 裡。
        for (missingId in busy - serverIds) {
            vault.letter(missingId)?.let { merged.addLetters(it) }
            vault.todo(missingId)?.let { merged.addTodos(it) }
            vault.pendingCard(missingId)?.let {
                cards[it.pendingId] = it
                merged.addPending(it.question)
            }
        }
        // 每一題整張二選一（問題＋狀態＋版號＋答案）：忙碌或本機版號較新用本機卡，否則用雲端卡。
        // 空字也是答案，不因為是空的就回頭找事實或畫面上的舊字。
        if (preserveAssignment && localDraft != null) {
            merged.setDealId(localDraft.dealId)
            merged.setDealShortName(localDraft.dealShortName)
            merged.setAssignmentStatus(localDraft.assignmentStatus)
            merged.setAssignmentSource(localDraft.assignmentSource)
            merged.setSuggestedDealShortName(localDraft.suggestedDealShortName)
            merged.setRevision(localDraft.revision)
            // 送出中：補拉記號要留著，程序被殺重開才知道雲端可能已套用（與待辦、待查同一條）。
            // 失敗等重試：雲端可能已經收下（回應遺失），本機卻只能先維持舊案；記號留到真的對過帳，
            // 否則重開後記憶體那一筆不見了、又沒有記號，畫面就永遠停在舊案（退修第 1 輪第 2 項）。
            // 只有雲端這一版已經跟本機一樣（沒有東西要對）才不收：否則每一輪背景工作都白補同一份。
            val assignmentDiffers = localDraft.dealId != server.dealId ||
                localDraft.dealShortName != server.dealShortName ||
                localDraft.assignmentStatus != server.assignmentStatus ||
                localDraft.revision != server.revision
            if (assignmentInFlight(draftId) || (assignmentWaitingRetry(draftId) && assignmentDiffers)) held = true
        }
        return PreparedDraft(
            draft = merged.build(),
            cards = cards,
            clearSettingKey = if (held) null else refreshKey(draftId),
            // 快照過期（本機卡片較新）也要把記號寫回來：前面另一個補拉可能已經把它清掉。
            markSettingKey = if (held) refreshKey(draftId) else null,
        )
    }

    private fun applySuggestion(letter: Letter, suggestion: Suggestion): Letter =
        letter.toBuilder().apply {
            when (suggestion.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = suggestion.proposedText
                LetterField.LETTER_FIELD_BODY -> {
                    val index = suggestion.paragraphIndex
                    if (index > 0 && index < paragraphsCount) {
                        setParagraphs(index, getParagraphs(index).toBuilder().setText(suggestion.proposedText).build())
                    }
                }
                LetterField.LETTER_FIELD_ATTACHMENTS -> {
                    // AI 的新附件只能停在建議，等人按「採用」才由這裡轉成人的編輯（尚未在 T1 開啟）。
                }
                else -> Unit
            }
            setOwnership(suggestion.field, letter.revision)
        }.build()

    private fun Letter.Builder.setOwnership(field: LetterField, revision: Long) {
        val existing = ownershipList.indexOfFirst { it.field == field }
        val value = FieldOwnership.newBuilder()
            .setField(field)
            .setOwner(FieldOwner.FIELD_OWNER_HUMAN)
            .setRevision(revision)
            .build()
        if (existing >= 0) setOwnership(existing, value) else addOwnership(value)
    }

    /**
     * 採用建議只有「那個欄位後面的內容仍等於採用時寫入的字」才能復原；
     * 同一個欄位後來又被改過（全文編輯也包含那段）就不做部分復原，回 false。
     */
    private fun canUndoSuggestion(row: PendingMutation, rows: List<PendingMutation>): Boolean {
        val suggestion = vault.suggestion(row.entityId) ?: return false
        val letter = vault.letter(suggestion.letterId) ?: return false
        val pre = letterOf(row.preImageJson)
        if (pre.revision != suggestion.baseRevision) return true
        val written = appliedTextOf(pre, suggestion) ?: return true
        if (currentTextOf(letter, suggestion) != written) return false
        val index = rows.indexOfFirst { it.clientMutationId == row.clientMutationId }
        val field = serverFieldName(suggestion.field)
        return rows.drop(index + 1).none { it.kind == MutationKind.LETTER_EDIT && it.field == field }
    }

    /** 採用建議會寫進信稿的內容；附件建議與當時就不存在的段落不會改信稿（回 null）。 */
    private fun appliedTextOf(letter: Letter, suggestion: Suggestion): String? = when (suggestion.field) {
        LetterField.LETTER_FIELD_SUBJECT -> suggestion.proposedText
        LetterField.LETTER_FIELD_BODY ->
            if (suggestion.paragraphIndex > 0 && suggestion.paragraphIndex < letter.paragraphsCount) suggestion.proposedText else null
        else -> null
    }

    private fun currentTextOf(letter: Letter, suggestion: Suggestion): String? = when (suggestion.field) {
        LetterField.LETTER_FIELD_SUBJECT -> letter.subject
        LetterField.LETTER_FIELD_BODY -> letter.paragraphsList.getOrNull(suggestion.paragraphIndex)?.text
        else -> null
    }

    /** 只把那一個欄位（連同欄位歸屬）換回採用前的樣子，其他欄位照目前畫面留著；版本不動。 */
    private fun restoreFieldOf(current: Letter, pre: Letter, suggestion: Suggestion): Letter =
        current.toBuilder().apply {
            when (suggestion.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = pre.subject
                LetterField.LETTER_FIELD_BODY -> {
                    val index = suggestion.paragraphIndex
                    if (index > 0 && index < paragraphsCount && index < pre.paragraphsCount) {
                        setParagraphs(index, pre.getParagraphs(index))
                    }
                }
                else -> Unit
            }
            val restored = pre.ownershipList.firstOrNull { it.field == suggestion.field }
            val existing = ownershipList.indexOfFirst { it.field == suggestion.field }
            when {
                restored != null && existing >= 0 -> setOwnership(existing, restored)
                restored != null -> addOwnership(restored)
                existing >= 0 -> removeOwnership(existing)
            }
        }.build()

    private fun mutation(
        id: String,
        entityId: String,
        kind: MutationKind,
        field: String,
        body: com.google.protobuf.Message,
        preImage: String,
        deferMs: Long,
    ): PendingMutation {
        val now = clock.nowMs()
        val syncEntity = if (kind == MutationKind.SUGGESTION_DECISION) {
            vault.suggestion(entityId)?.letterId ?: entityId
        } else {
            entityId
        }
        val queued = vault.mutationsForSyncEntity(syncEntity)
        // 佇列只存意圖：新的一筆也要用「已確認內容」（最舊那筆的 preimage）當快照，
        // 不能拿畫面上已套用前面幾筆的卡片，否則它變成最舊那筆時版本與內容會對不上。
        val snapshot = queued.firstOrNull()?.preImageJson ?: preImage
        // 使用者又改了同一個意圖：舊的 4xx 內容拒絕由這次取代；版本衝突要等使用者重試或放棄，不能順手清掉。
        // 附件是不同的動作（att_a 不是 att_b）：不能因為同一個欄位就清掉另一筆，順序與內容都要留。
        if (deferMs == 0L && kind != MutationKind.LETTER_ATTACHMENT) {
            vault.deleteSupersededRejections(entityId, queued, kind, field)
        }
        // 同一實體嚴格照順序：前一筆還在復原窗內，這一筆就等它一起送，不能搶先。
        val afterQueued = queued.filter { it.status == MutationStatus.PENDING }.maxOfOrNull { it.notBefore } ?: 0L
        return PendingMutation(
            clientMutationId = id,
            entityId = entityId,
            kind = kind,
            field = field,
            baseRevision = 0,
            bodyJson = ProtoJson.write(body),
            notBefore = maxOf(now + deferMs, afterQueued),
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = snapshot,
            createdAt = now,
        )
    }

    fun serverFieldName(field: LetterField): String = when (field) {
        LetterField.LETTER_FIELD_SUBJECT -> "subject"
        LetterField.LETTER_FIELD_BODY -> "body"
        LetterField.LETTER_FIELD_TO -> "to"
        LetterField.LETTER_FIELD_CC -> "cc"
        LetterField.LETTER_FIELD_BCC -> "bcc"
        LetterField.LETTER_FIELD_ATTACHMENTS -> "attachments"
        else -> "subject"
    }
}
