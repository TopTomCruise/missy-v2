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
import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.db.PreparedDraft
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    val editText: Boolean = false,
    /** 票 #543：回答過的提問（或 Missy 收掉的）按「復原」，走同一個加入動作。 */
    val reopen: Boolean = false,
) {
    fun allows(kind: TodoActionKind): Boolean = when (kind) {
        TodoActionKind.TODO_ACTION_KIND_COMPLETE -> complete
        TodoActionKind.TODO_ACTION_KIND_SNOOZE -> snooze
        TodoActionKind.TODO_ACTION_KIND_REMOVE -> remove
        TodoActionKind.TODO_ACTION_KIND_ADD -> add || reopen
        TodoActionKind.TODO_ACTION_KIND_REPLY -> reply
        TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT -> editText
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
    /** 新的待辦內容；只有 UPDATE_TEXT 有。 */
    val text: String = "",
    /** UPDATE_TEXT 送出時要用的基底版號：打開編輯時看到的版本，不是送出那一刻的最新版。 */
    val baseRevision: Long? = null,
    /** 復原一個回答：卡片可能本來就是「已加入」（只改了日期），照樣要送。 */
    val reopen: Boolean = false,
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
        notBefore: Long,
    ): OnlineTodoAction = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
        notBefore = notBefore,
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
        notBefore: Long,
    ): OnlineLetterAction = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
        notBefore = notBefore,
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
    /** App 內的到期試送（[InAppFlush]）；系統排程 [schedule] 照舊一起排。 */
    var onScheduled: (Long) -> Unit = {}

    /** 票 #575：剛抓到的草稿雲端還在換名字。 */
    var onNamesPending: (draftId: String) -> Unit = {}

    /** 票 #578：改待辦文字生效了。 */
    var onTodoTextApplied: (draftId: String, todoId: String, before: String, after: String) -> Unit = { _, _, _, _ -> }

    private fun scheduleSend(delayMs: Long) {
        schedule(delayMs)
        onScheduled(delayMs)
    }

    // ---------------------------------------------------------------- 連網送出的待辦狀態動作

    /** 這一刻有哪些卡有連網送出在等（一個 todoId 同時只有一筆）。 */
    private val online = OnlineActionEngine<OnlineTodoAction>(
        clock = clock,
        schedule = ::scheduleSend,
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
        _onlineRevision.bumpRevision()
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
        if (shown.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) {
            return source.toBuilder().setText(shown.text).build()
        }
        return applyTodoTarget(source, shown)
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
        // 只拿來顯示：不外包引擎鎖，拿著它讀資料庫會跟背景補拉互等（票 #322）。
        return onlineTodoPlan(todoId, onlineNow, stopped, now)?.availability ?: TodoActionAvailability.None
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
        text: String = "",
        baseRevision: Long? = null,
    ): String? {
        val target = targetStateOf(kind)
        if (kind == TodoActionKind.TODO_ACTION_KIND_SNOOZE) requireNotNull(snoozeUntilMs) { "稍後需要真實的喚回時間" }
        val nextText = if (kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) text.trim() else ""
        val now = clock.nowMs()
        val action = vault.transactionResult {
            online.locked {
                val plan = onlineTodoPlan(todoId, onlineNow, stopped, now)
                val current = todoForAction(todoId)
                if (plan == null || !plan.availability.allows(kind)) {
                    null
                } else if (kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT &&
                    (nextText.isEmpty() || current?.text == nextText)
                ) {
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
                        text = nextText,
                        baseRevision = if (kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) {
                            baseRevision?.takeIf { it > 0 } ?: current?.revision
                        } else {
                            null
                        },
                        reopen = kind == TodoActionKind.TODO_ACTION_KIND_ADD && !plan.availability.add,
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
            }
        } ?: return null
        // 回覆的回執用 client_mutation_id 對回這一筆：升級前舊列留下的紀錄要換成新的，
        // 不然雲端收下新的那一句也對不到，畫面收完就沒有結果。
        if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) onReplyQueued(todoId, action.clientMutationId, replyText)
        claimTodoDraft(action)
        return action.clientMutationId
    }

    /** 同一次讀取同時回答「能不能做」與「送出去要用哪個 draft」；畫面與 start 共用這一份。 */
    private data class OnlineTodoPlan(
        val draftId: String,
        val availability: TodoActionAvailability,
    )

    /** 本機卡片優先；本機沒有那一場草稿時（案子的快照帶來的別場待辦）沿用同一個已確認內容。 */
    private fun todoForAction(todoId: String): TodoCard? = vault.todo(todoId) ?: vault.snapshotTodo(todoId)

    private fun onlineTodoPlan(
        todoId: String,
        onlineNow: Boolean,
        stopped: Boolean,
        nowMs: Long,
    ): OnlineTodoPlan? {
        if (!onlineNow || stopped) return null
        val existing = online.current(todoId)
        val todo = todoForAction(todoId) ?: return null
        // 還在等送出的舊筆（升級前的狀態列、等模型讀期限的回覆）先照原順序送完，不從新的路插隊；
        // 被拒絕的是停下來的，不擋新的動作，否則按了會沒反應。
        if (vault.legacyWritesForSyncEntity(todoId).any { it.status == LegacyWriteStatus.PENDING }) return null
        // 等復原或送出中的那一筆還沒有結果：這一張卡先不再排第二個動作。
        if (online.busy(todoId)) return null
        // 被拒的狀態動作要用它自己的重試處理；只有回覆可以換一句話取代被拒的那一筆。
        val replacedReply = existing != null && existing.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
        if (existing != null && !replacedReply) return null
        val draftId = vault.todoDraftId(todoId) ?: todo.draftId.takeIf { it.isNotBlank() } ?: return null
        // 稍後到點就跟草稿頁、案子頁的清單同一套規則回到可處理（TodoSnooze.visible 會當成還沒決定）。
        val wokeFromSnooze = todo.state == TodoState.TODO_STATE_SNOOZED && !TodoSnooze.isSnoozing(todo, nowMs)
        val open = todo.state == TodoState.TODO_STATE_ADDED ||
            todo.state == TodoState.TODO_STATE_SUGGESTED ||
            wokeFromSnooze
        return OnlineTodoPlan(
            draftId = draftId,
            availability = TodoActionAvailability(
                // 完成只在還開著的卡上出現（單件頁）；稍後／移除過的卡不另外給完成。
                complete = open,
                snooze = !stillAt(todo, TodoState.TODO_STATE_SNOOZED, nowMs),
                remove = !stillAt(todo, TodoState.TODO_STATE_DISMISSED, nowMs),
                // 加入只給還沒決定的卡；已加入的卡不給第二支「加入待辦」。
                add = todo.state == TodoState.TODO_STATE_SUGGESTED || wokeFromSnooze,
                // 回覆只在還開著的卡（完成／移除／稍後的卡沒有改期限可回）。
                reply = open,
                editText = open,
                reopen = answeredAsk(todo, nowMs) || closedByMissy(todo),
            ),
        )
    }

    private fun answeredAsk(todo: TodoCard, nowMs: Long): Boolean = todo.hasAsk() &&
        (
            todo.state == TodoState.TODO_STATE_DONE || todo.state == TodoState.TODO_STATE_DISMISSED ||
                TodoSnooze.isSnoozing(todo, nowMs) || todo.ask.resultText.isNotEmpty()
            )

    /**
     * 4 秒復原窗內點原因：附在同一筆還沒送出的刪除上，跟著它一起送；不是那筆刪除或已經開始送就回 false。
     * 不另外送一筆，也不寫入任何本機佇列。
     */
    fun setOnlineTodoRemovalReason(
        clientMutationId: String,
        reason: com.toptomcruise.missy.v2.SuppressionReason,
    ): Boolean {
        if (reason == com.toptomcruise.missy.v2.SuppressionReason.SUPPRESSION_REASON_UNSPECIFIED) return false
        return online.locked {
            val current = online.byId(clientMutationId) ?: return@locked false
            if (current.kind != TodoActionKind.TODO_ACTION_KIND_REMOVE || current.phase != OnlineActionPhase.WAITING_UNDO) {
                return@locked false
            }
            online.put(current.copy(removalReason = reason))
            true
        }
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送；已經開始送或已有結果就回 false。 */
    fun undoOnlineTodoAction(clientMutationId: String): Boolean {
        val undone = online.undo(clientMutationId) ?: return false
        // 這一步蓋住的被拒回覆跟著還回去；只在真的收掉這一個動作時做。
        suspendedReplies.remove(clientMutationId)?.let(online::put)
        releaseTodoDraftClaim(undone)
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
        val before = online.byId(clientMutationId)
        val retried = try {
            retryOnlineTodoActionOnce(clientMutationId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            online.byId(clientMutationId)?.let { onSendCancelled(it.draftId, cancelled) }
            throw cancelled
        }
        if (retried && before != null) clearTodoDraftFor(before)
        online.byId(clientMutationId)?.let { action ->
            if (action.phase == OnlineActionPhase.FAILED && !action.needsRefresh &&
                vault.draftRow(action.draftId) != null
            ) {
                unmarkRefreshAfterRetryableFailure(action.draftId)
            }
        }
        return retried
    }

    private suspend fun retryOnlineTodoActionOnce(clientMutationId: String): Boolean = retryOnlineAction(
        online = online,
        clientMutationId = clientMutationId,
        // 快照帶來的別場待辦本機沒有那份草稿：不標補拉也不去抓別場草稿。
        markRefreshNeeded = { draftId -> if (vault.draftRow(draftId) != null) markRefreshNeeded(draftId) },
        refreshIfMarkedAndIdle = { draftId -> if (vault.draftRow(draftId) != null) refreshIfMarkedAndIdle(draftId) },
        // 回覆與改內容的 4xx／版本衝突是「雲端沒有套用」：同一個 id 只會拿回同一張拒絕回執，
        // 所以換一個新的 id、用補拉後的新 base 再送同一句（斷線／5xx 仍用同一個 id，
        // 雲端可能已經套用了，換 id 會生效兩次）。
        mustRestart = {
            (it.kind == TodoActionKind.TODO_ACTION_KIND_REPLY ||
                it.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) && it.mustRestartOnRetry()
        },
        resendSameId = { action ->
            val current = todoForAction(action.todoId)
            if (current == null) {
                forgetOnline(action)
                OnlineSendResult(OnlineSendOutcome.FAILED)
            } else {
                sendOnline(action, current)
            }
        },
        restart = ::restartOnlineRejectedTodo,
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
            if (action.phase != OnlineTodoPhase.WAITING_UNDO && action.phase != OnlineTodoPhase.WAITING_RETRY) continue
            // 送出前先留補拉記號：送出中被關掉時，重開會以雲端為準，不會只做一半。
            // 快照帶來的別場待辦本機沒有那份草稿，不標草稿補拉（不把別場草稿搬進本機）。
            val localDraft = vault.draftRow(action.draftId) != null
            if (localDraft) markRefreshNeeded(action.draftId)
            if (!online.beginSend(clientMutationId)) continue
            // 開始送了：被它蓋住的被拒回覆到此為止（復原已經來不及）。
            suspendedReplies.remove(clientMutationId)
            val current = todoForAction(action.todoId)
            when {
                current == null -> forgetOnline(action)
                // 已經到了目標狀態（另一台先做了）就不再送；回覆沒有目標狀態，永遠要送。
                action.targetState != null && !action.reopen && stillAt(current, action.targetState, clock.nowMs()) -> forgetOnline(action)
                else -> {
                    when (sendTodoCatchingCancel(action, current).outcome) {
                        OnlineSendOutcome.APPLIED -> {
                            applied += action
                            if (localDraft) refreshDraftIds += action.draftId
                            clearTodoDraftFor(action)
                            forgetOnline(action)
                            if (action.reopen && !localDraft) adoptDealTodo(action.todoId)
                        }
                        // 同一個 id 重試仍被拒：到此為止，卡片回到雲端內容（補拉記號留著）。
                        OnlineSendOutcome.FINALIZED -> if (localDraft) refreshDraftIds += action.draftId
                        // 雲端說這一筆還在處理（票 #164）：不是被拒，已經排了同一個 id 的下一次；
                        // 什麼都不收，下一輪醒來它自己會再到期。
                        OnlineSendOutcome.RETRY_LATER -> Unit
                        OnlineSendOutcome.FAILED -> {
                            // 失敗的種類已寫在那一筆上（要補拉的才補）；這裡只把它收成畫面狀態。
                            val failed = onlineByIdAfterFailure(clientMutationId)
                            failed?.let {
                                rejected += it
                                if (it.needsRefresh && localDraft) refreshDraftIds += it.draftId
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
            // 回執已經到了、回執之後的補拉被取消（Worker 被換掉、App 被關）：雲端一定已經套用，
            // 而這一筆只活在本機記憶體、重開就沒了。記號無論如何要留著，重開才會以雲端為準；
            // 送去途中被取消（下面那條已經標成 FAILED）仍是「等重試」，不補拉。
            if (online.byId(action.clientMutationId)?.phase == OnlineActionPhase.SENDING) {
                online.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = true)
            }
            onSendCancelled(action.draftId, cancelled)
        }

    /** 送出一次；成功才把雲端的版號與狀態寫進本機卡片，失敗只留重試記號。 */
    private suspend fun sendOnline(action: OnlineTodoAction, confirmed: TodoCard): OnlineSendResult {
        val isReply = action.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
        // 改內容用打開編輯時看到的版號：送出前雲端／模型換了版，會照實回衝突讓使用者決定。
        val base = if (action.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) {
            action.baseRevision ?: confirmed.revision
        } else {
            confirmed.revision
        }
        val body = Mutations.todoAction(
            Mutations.ref(confirmed.workspaceId, action.clientMutationId, action.todoId, base),
            action.kind,
            action.snoozeUntilMs,
            action.replyText,
            action.removalReason,
            // 相對期限以按下的那一刻與裝置時區算：重試同一筆不能因為晚一天送而變成另一個日期。
            repliedAtEpochMs = if (isReply) action.repliedAtMs else null,
            timezone = if (isReply) timezone() else "",
            text = action.text,
        )
        val outbound = PendingMutation(
            clientMutationId = action.clientMutationId,
            entityId = action.todoId,
            route = MutationRoute.TODO_ACTION,
            bodyJson = ProtoJson.write(body),
            baseRevision = base,
        )
        // 斷線、5xx、明確拒絕、同一個 id 重試仍被拒：分類與收尾是共用規則（票 #113）。
        val sent = sendOnlineAction(action, online) { api.sendMutation(outbound) }
        val receipt = sent.receipt ?: return sent
        // 改期限的回覆也算自己的動作：收到回執就記下，不管後面的補拉成不成功。
        advanceTodoDraftAfterOwnSuccess(action, base, receipt.revision)
        if (action.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) onTodoTextApplied(action.draftId, action.todoId, confirmed.text, action.text)
        // 雲端回的新版就是這一個動作造成的：內容與版號一起前進，提醒重算在同一筆寫入後發生。
        // 補拉若先拿到更新的版本（別台也改了），就不拿舊版回寫。
        if (isReply) {
            // 期限只有雲端讀得懂：拿回執去補拉那一次的內容，換上新日期與版號（跟舊佇列列同一個出口）。
            return if (
                resolveCloudOnly(
                    clientMutationId = outbound.clientMutationId,
                    route = outbound.route,
                    entityId = outbound.entityId,
                    bodyJson = outbound.bodyJson,
                    baseRevision = confirmed.revision,
                    receipt = receipt,
                    draftId = action.draftId,
                    selfApplied = true,
                )
            ) {
                sent
            } else {
                online.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = true)
                OnlineSendResult(OnlineSendOutcome.FAILED)
            }
        }
        val latest = vault.todo(action.todoId)
        if (latest != null) {
            if (receipt.revision >= latest.revision) {
                vault.saveTodo(
                    applyTodoTarget(latest, action)
                        .toBuilder()
                        .setRevision(receipt.revision)
                        .build(),
                )
            }
        } else {
            val snapshotLatest = vault.snapshotTodo(action.todoId)
            if (snapshotLatest != null && receipt.revision >= snapshotLatest.revision) {
                vault.saveSnapshotTodo(
                    applyTodoTarget(snapshotLatest, action)
                        .toBuilder()
                        .setRevision(receipt.revision)
                        .build(),
                )
            }
        }
        return sent
    }

    /** 自己的待辦動作造成的換版（一定是 +1）：(待辦, 底版) → 改內容時送出的新原文。 */
    private val ownTodoAdvances = java.util.concurrent.ConcurrentHashMap<Pair<String, Long>, OwnAdvance>()

    private class OwnAdvance(val text: String?)

    /**
     * 編輯中的底版與原文只沿著自己造成的換版往前走；別台或模型的換版沒有紀錄，
     * 照樣停在舊版，送出時讓雲端回衝突。
     */
    fun rebaseTodoEdit(todoId: String, baseRevision: Long, originalText: String): Pair<Long, String> {
        var revision = baseRevision
        var original = originalText
        while (true) {
            val step = ownTodoAdvances[todoId to revision] ?: return revision to original
            revision += 1
            original = step.text ?: original
        }
    }

    /**
     * 自己的待辦動作成功（回執剛好是底版 +1）時記下這一步；本機還有以同一個版號為底的文字草稿就
     * 把草稿的底版（與改內容的原文）一起前進：剛改完馬上再改不會把自己造成的換版當成別處衝突。
     * 只有回執是 base + 1 才換，別台造成的換版不會被放過。
     */
    private fun advanceTodoDraftAfterOwnSuccess(action: OnlineTodoAction, base: Long, receiptRevision: Long) {
        if (receiptRevision != base + 1) return
        val todoId = action.todoId
        ownTodoAdvances[todoId to base] =
            OwnAdvance(action.text.takeIf { action.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT })
        val draftText = vault.setting(todoDraftKey(todoId)) ?: return
        if (vault.setting(todoDraftBaseKey(todoId))?.toLongOrNull() != base) return
        vault.setSetting(todoDraftBaseKey(todoId), receiptRevision.toString())
        if (action.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) {
            vault.setSetting(todoDraftOriginalKey(todoId), action.text)
        } else if (vault.setting(todoDraftOriginalKey(todoId)) == null) {
            vault.setSetting(todoDraftOriginalKey(todoId), draftText)
        }
    }

    /** 只把「這一個動作造成的狀態」套上去；卡片其他欄位照已確認內容（或剛補拉到的雲端內容）。 */
    private fun applyTodoTarget(source: TodoCard, action: OnlineTodoAction): TodoCard {
        if (action.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) {
            return source.toBuilder().setText(action.text).build()
        }
        val target = action.targetState ?: return source
        // 稍後的目標是「稍後中」，不一定換狀態：已加入的維持已加入。
        if (target == TodoState.TODO_STATE_SNOOZED && action.snoozeUntilMs != null) {
            return TodoSnooze.snoozed(source, timestampFromEpochMillis(action.snoozeUntilMs))
        }
        val next = source.toBuilder().setState(target).clearSnoozedUntil()
        if (action.reopen) next.clearCloseSource()
        return next.build()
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
        clearTodoDraftFor(gone)
        return gone
    }

    /** 雲端確定沒套用的拒絕（4xx、版本衝突）：重試要換 id 與 base；斷線／5xx 不確定，用同一個 id。 */
    private fun OnlineTodoAction.mustRestartOnRetry(): Boolean =
        rejection != null && rejection != MutationRejection.OTHER

    /**
     * 回覆／改內容被拒後重送：先補拉（衝突時 base 不會拿舊版硬送），再換一個新的 client_mutation_id
     * 用同一句、同一個按下時間立刻送出（跟舊佇列版 retryWithBase 一樣，重試不另等 4 秒）。
     */
    private suspend fun restartOnlineRejectedTodo(action: OnlineTodoAction): Boolean {
        val localDraft = vault.draftRow(action.draftId) != null
        if (action.needsRefresh && localDraft) {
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
        val current = todoForAction(action.todoId) ?: run { forgetOnline(action); return false }
        val isReply = action.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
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
                replyText = if (isReply) action.replyText else "",
                repliedAtMs = if (isReply) action.repliedAtMs else 0,
                text = if (action.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) action.text else "",
                // 衝突後使用者已看過補拉的最新內容，按再送一次才用當下確認版號；還原成 null 讓 sendOnline 取 current.revision。
                baseRevision = null,
                phase = OnlineTodoPhase.SENDING,
                notBefore = 0,
            ).also { online.put(it) }
        } ?: return false
        // 換了新 id，回執也要改成對這一筆，否則雲端收下後畫面找不到結果。
        if (isReply) onReplyQueued(restarted.todoId, restarted.clientMutationId, restarted.replyText)
        transferTodoDraftClaim(action, restarted)
        if (localDraft) markRefreshNeeded(action.draftId)
        return when (sendOnline(restarted, current).outcome) {
            OnlineSendOutcome.APPLIED -> {
                clearTodoDraftFor(restarted)
                forgetOnline(restarted)
                if (localDraft) refreshIfMarkedAndIdle(action.draftId)
                true
            }
            // 還在處理：已經排了同一個 id 的下一次，這一輪先當還沒完成。
            OnlineSendOutcome.FINALIZED, OnlineSendOutcome.FAILED, OnlineSendOutcome.RETRY_LATER -> false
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
        TodoState.TODO_STATE_SNOOZED -> TodoSnooze.isSnoozing(todo, nowMs)
        else -> todo.state == target
    }

    // ---------------------------------------------------------------- 連網送出的待查回答與建議決定（票 #109）

    /** 待查與建議決定各一個引擎：一題（一封信用一筆）同時只有一筆在路上的動作。 */
    private val onlinePendingAnswers = OnlineActionEngine<OnlinePendingAnswer>(
        clock = clock,
        schedule = ::scheduleSend,
        onChanged = ::bumpOnline,
    )
    private val onlineSuggestionDecisions = OnlineActionEngine<OnlineSuggestionDecision>(
        clock = clock,
        schedule = ::scheduleSend,
        onChanged = ::bumpOnline,
    )

    // ---------------------------------------------------------------- 連網送出的信稿欄位與附件

    /**
     * 信稿的改字與附件（票 #110）：與待辦同一套引擎，一封信同時只有一筆在路上。
     * 按下立刻變、4 秒復原只存在記憶體；到期才用 client_mutation_id 連網送出。
     */
    private val onlineLetters = OnlineActionEngine<OnlineLetterAction>(
        clock = clock,
        schedule = ::scheduleSend,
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
        if (action.kind == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM ||
            action.kind == PendingAnswerKind.PENDING_ANSWER_KIND_TEXT
        ) {
            return source.answeredBy(action.kind, action.answer)
        }
        return source.withAnswer(action.answer).withStatus(
            when (action.kind) {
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
        return pendingAnswerPlan(pendingId, onlineNow, now)?.availability ?: PendingAnswerAvailability.None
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
        val action = vault.transactionResult {
            onlinePendingAnswers.locked {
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
            }
        } ?: return null
        return action.clientMutationId
    }

    fun onlineLetterAction(letterId: String): OnlineLetterAction? = onlineLetters.current(letterId)

    fun onlineLetterActionById(clientMutationId: String): OnlineLetterAction? = onlineLetters.byId(clientMutationId)

    fun hasOnlineLetterAction(letterId: String): Boolean = onlineLetterAction(letterId) != null

    /** 等復原或送出中的信稿：背景補拉先不算這封，畫面上的內容要等雲端回覆才算數。 */
    fun onlineLetterActionsInFlight(draftId: String): List<OnlineLetterAction> = onlineLetters.inFlight(draftId)

    /** 這封信現在能不能改：畫面與 start 共用這一份。 */
    fun letterActionAvailability(letterId: String, onlineNow: Boolean): LetterActionAvailability {
        val pending = onlineLetters.current(letterId)
        if (onlineNow &&
            pending != null &&
            pending.kind == LetterActionKind.ATTACHMENT_ADD &&
            pending.phase == OnlineActionPhase.WAITING_UNDO
        ) {
            // 還在等復原的整批附件：同一次選的後幾個檔案可以再併進來，其他欄位仍先讓它完成。
            return LetterActionAvailability(canAddAttachments = true)
        }
        return onlineLetterPlan(letterId, onlineNow)?.availability ?: LetterActionAvailability.None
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
        val action = vault.transactionResult {
            onlineLetters.locked {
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
            }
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
        val queued = vault.legacyWritesForSyncEntity(pendingId).any {
            it.route == MutationRoute.PENDING_ANSWER &&
                (it.status == LegacyWriteStatus.PENDING || it.status == LegacyWriteStatus.REJECTED)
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
            route = MutationRoute.PENDING_ANSWER,
            bodyJson = ProtoJson.write(body),
            baseRevision = confirmed.revision,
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
        PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> source.answeredBy(action.kind, "")
        PendingAnswerKind.PENDING_ANSWER_KIND_TEXT -> source.answeredBy(action.kind, action.answer)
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
        val action = pendingForDisplay(onlineLetters.current(source.letterId))
        val shown = if (action == null) withSuggestion else applyOnlineLetter(withSuggestion, action)
        return queuedLetterEdits.values.filter { it.letterId == source.letterId }
            .fold(shown) { letter, edit -> applyLetterField(letter, edit.field, edit.text, edit.recipients, 0) }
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
        val available = suggestionDecisionPlan(suggestionId, onlineNow, now)?.availability ?: SuggestionDecisionAvailability.None
        return available.copy(outdated = suggestionOutdated(suggestionId))
    }

    /** 信稿版號動過，這個待決建議已經對不上（斷網也照樣算）。 */
    private fun suggestionOutdated(suggestionId: String): Boolean {
        val suggestion = vault.suggestion(suggestionId) ?: return false
        if (suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING) return false
        val confirmed = confirmedLetter(suggestion.letterId) ?: return false
        return confirmed.revision != suggestion.baseRevision
    }

    /** 送出一個建議決定。收不收完全由 [suggestionDecisionAvailability] 決定。 */
    fun startOnlineSuggestionDecision(
        suggestionId: String,
        kind: SuggestionDecisionKind,
        onlineNow: Boolean,
    ): String? {
        val now = clock.nowMs()
        val action = vault.transactionResult {
            onlineSuggestionDecisions.locked {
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
            }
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
        val queued = vault.legacyWritesForSyncEntity(suggestionId).any {
            it.route == MutationRoute.SUGGESTION_DECISION &&
                (it.status == LegacyWriteStatus.PENDING || it.status == LegacyWriteStatus.REJECTED)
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
        onlineSuggestionDecisions.discard(clientMutationId)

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
            route = MutationRoute.SUGGESTION_DECISION,
            bodyJson = ProtoJson.write(body),
            baseRevision = suggestion.baseRevision,
        )
        val sent = sendOnlineAction(action, onlineSuggestionDecisions) { api.sendMutation(outbound) }
        val receipt = sent.receipt ?: return sent
        // 採用：信稿內容與版號一起前進（版號比本機舊就不拿舊的蓋回去）。
        vault.transaction {
            if (action.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) {
                val latest = vault.letter(action.letterId)
                if (latest != null && receipt.revision >= latest.revision) {
                    vault.saveLetter(applySuggestion(latest, suggestion).toBuilder().setRevision(receipt.revision).build())
                }
            }
            vault.suggestion(action.suggestionId)?.let {
                vault.saveSuggestion(
                    it.toBuilder().setState(
                        when (action.kind) {
                            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT -> SuggestionState.SUGGESTION_STATE_ACCEPTED
                            else -> SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL
                        },
                    ).build(),
                )
            }
        }
        return sent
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
        if (vault.legacyWritesForSyncEntity(letterId).isNotEmpty()) return null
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
        markLetterDraftUndone(undone)
        scheduleQueuedLetterEdits()
        return true
    }

    /** 放棄一筆被拒的信稿動作（畫面按叉或「放棄修改」）：還沒停住就回 null。 */
    fun discardOnlineLetterAction(clientMutationId: String): OnlineLetterAction? =
        onlineLetters.discard(clientMutationId)?.also {
            clearLetterDraftFor(it)
            scheduleQueuedLetterEdits()
        }

    // ---------------------------------------------------------------- 排在上一筆後面的改字（票 #356）

    private data class QueuedLetterEdit(
        val letterId: String,
        val kind: LetterActionKind,
        val field: LetterField,
        val text: String,
        val recipients: List<Recipient>,
    )

    /**
     * 離開編輯時這封信上一筆還沒送完：記下哪一封哪一欄打了什麼，那一筆收掉就接著送。
     * 跟其他連網動作一樣只在記憶體；字本身也在本機稿。
     */
    private val queuedLetterEdits = ConcurrentHashMap<Pair<String, LetterField>, QueuedLetterEdit>()

    /** 離開 App 時還排著的那幾欄：輪到它們時不再等 4 秒（票 #364）。之後又改同一欄就照舊等。 */
    private val queuedForLeave: MutableSet<Pair<String, LetterField>> = ConcurrentHashMap.newKeySet()

    /**
     * 離開 App（票 #364）：待辦、待查、建議決定與信稿還在復原窗的動作立刻到期，回傳它們的 id。
     * 排在上一筆後面的改字一併記下，輪到時馬上到期。
     */
    fun expireUndoWindows(): List<String> {
        queuedForLeave.addAll(queuedLetterEdits.keys)
        return online.expireUndoWindows() +
            onlinePendingAnswers.expireUndoWindows() +
            onlineSuggestionDecisions.expireUndoWindows() +
            onlineLetters.expireUndoWindows()
    }

    val hasQueuedLetterEdits: Boolean get() = queuedLetterEdits.isNotEmpty()

    /** 只在「有網路、只是上一筆還沒送完」時收下；斷網照舊留本機稿，不偷偷排隊。 */
    fun queueLetterEdit(
        letterId: String,
        kind: LetterActionKind,
        text: String,
        recipients: List<Recipient>,
        onlineNow: Boolean,
    ): Boolean {
        val field = kind.field ?: return false
        val ahead = onlineLetters.current(letterId)
        if (!onlineNow || ahead == null) return false
        queuedForLeave.remove(letterId to field)
        // 路上那一筆就是同一欄、同一段字：已經交出去了，不排第二次（畫面停下存一次、收掉又存一次）。
        // 失敗的不算，照舊能重送。
        val handedOver = ahead.phase != OnlineActionPhase.FAILED &&
            ahead.kind == kind && ahead.text == text && ahead.recipients == recipients
        if (handedOver) {
            if (queuedLetterEdits.remove(letterId to field) != null) bumpOnline()
            claimLetterDraft(ahead)
            return true
        }
        queuedLetterEdits[letterId to field] = QueuedLetterEdit(letterId, kind, field, text, recipients)
        bumpOnline()
        return true
    }

    /** 輪到的就送（一封信一次一筆）；回傳下一筆信稿動作還要等多久。 */
    fun startQueuedLetterEdits(onlineNow: Boolean): Long? {
        for ((key, edit) in queuedLetterEdits.entries.map { it.key to it.value }) {
            if (vault.letter(edit.letterId) == null) {
                queuedLetterEdits.remove(key, edit)
                continue
            }
            val id = startOnlineLetterAction(
                letterId = edit.letterId,
                kind = edit.kind,
                text = edit.text,
                recipients = edit.recipients,
                onlineNow = onlineNow,
            ) ?: continue
            if (queuedForLeave.remove(key)) onlineLetters.expireUndoWindows(only = id)
            // 送的同時又打了新字：本機稿已經不是這一版，這一筆成功時不能把它清掉。
            if (!queuedLetterEdits.remove(key, edit)) onlineLetters.byId(id)?.let { releaseLetterDraftClaim(it) }
        }
        // 上一筆已經收掉卻還沒送得出去（剛好斷網）：再排一次，有網路時接著送。
        if (queuedLetterEdits.values.any { onlineLetters.current(it.letterId) == null }) scheduleQueuedLetterEdits()
        return onlineLetters.earliestDueInMs()
    }

    private fun scheduleQueuedLetterEdits() {
        if (queuedLetterEdits.isNotEmpty()) scheduleSend(UndoWindow.WINDOW_MS)
    }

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
            if (action.phase != OnlineActionPhase.WAITING_UNDO && action.phase != OnlineActionPhase.WAITING_RETRY) continue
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
                OnlineSendOutcome.RETRY_LATER -> Unit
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
        // 那一筆已經不在（送成功，或重試被明確拒絕而收掉）：排著的接著送。
        if (onlineLetters.byId(clientMutationId) == null) scheduleQueuedLetterEdits()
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
                scheduleQueuedLetterEdits()
                true
            }
            // 還在處理：已經排了同一個 id 的下一次，這一輪先當還沒完成。
            OnlineSendOutcome.FINALIZED, OnlineSendOutcome.FAILED, OnlineSendOutcome.RETRY_LATER -> false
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
                    route = if (action.kind.isAttachment) MutationRoute.LETTER_ATTACHMENT else MutationRoute.LETTER_EDIT,
                    bodyJson = ProtoJson.write(body),
                    baseRevision = confirmed.revision,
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
            route = MutationRoute.LETTER_ATTACHMENT,
            bodyJson = ProtoJson.write(body),
            baseRevision = revision,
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
            if (action.phase != OnlineActionPhase.WAITING_UNDO && action.phase != OnlineActionPhase.WAITING_RETRY) continue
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
                OnlineSendOutcome.RETRY_LATER -> Unit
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
            if (action.phase != OnlineActionPhase.WAITING_UNDO && action.phase != OnlineActionPhase.WAITING_RETRY) continue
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
                OnlineSendOutcome.RETRY_LATER -> Unit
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
        // 又改了：排著的那一版作廢，離開時再排新的。
        if (queuedLetterEdits.remove(letterId to field) != null) bumpOnline()
    }

    /** 打的字跟信稿一樣：本機稿不留，免得之後蓋掉新內容。還有一筆在路上時留著（它落地後兩者就不一樣了）。 */
    fun discardUnchangedLetterDraft(letterId: String, field: LetterField) {
        if (onlineLetters.current(letterId) == null && letterId to field !in queuedLetterEdits.keys) {
            clearLetterDraftText(letterId, field)
        }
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
        // 復原掉的那一版不是這一筆送的字（例如改用挑人換收件人）：記號留著。
        if (letterDraftUndone(action.letterId, field)) return
        vault.setSetting(letterDraftOwnerKey(action.letterId, field), action.clientMutationId)
    }

    /** 雲端收下或使用者明確放棄：只清這一筆的版本，之後新打的字留著。 */
    private fun clearLetterDraftFor(action: OnlineLetterAction) {
        if (action.kind.isAttachment) return
        val field = action.field
        if (vault.setting(letterDraftOwnerKey(action.letterId, field)) != action.clientMutationId) return
        clearLetterDraftText(action.letterId, field)
    }

    /**
     * 4 秒內復原：那一欄回到復原前的信稿，這一版本機稿從此不再帶回編輯框、不再送出（票 #362）。
     * 按完成之後又打過字（名分已經不是這一筆）就不動：只退回那一步。
     */
    private fun markLetterDraftUndone(action: OnlineLetterAction) {
        if (action.kind.isAttachment) return
        val owner = letterDraftOwnerKey(action.letterId, action.field)
        if (vault.setting(owner) == action.clientMutationId) vault.setSetting(owner, UNDONE_LETTER_DRAFT)
    }

    fun letterDraftUndone(letterId: String, field: LetterField): Boolean =
        vault.setting(letterDraftOwnerKey(letterId, field)) == UNDONE_LETTER_DRAFT

    /** 只把名分收回來，內容照樣是使用者的本機稿。 */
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

    /** 待辦改到一半的字留本機：斷網或 App 被殺，重開後打的字、原文與打開時版號都還在（票 #295）。 */
    fun todoDraftText(todoId: String): String? = vault.setting(todoDraftKey(todoId))

    fun todoDraftBaseRevision(todoId: String): Long? = vault.setting(todoDraftBaseKey(todoId))?.toLongOrNull()

    fun todoDraftOriginalText(todoId: String): String? = vault.setting(todoDraftOriginalKey(todoId))

    fun setTodoDraftText(todoId: String, text: String, baseRevision: Long, originalText: String) {
        if (text.isEmpty()) {
            clearTodoDraftText(todoId)
            return
        }
        vault.setSetting(todoDraftKey(todoId), text)
        vault.setSetting(todoDraftBaseKey(todoId), baseRevision.toString())
        vault.setSetting(todoDraftOriginalKey(todoId), originalText)
        // 新打的字不屬於任何已經在路上的那一筆：那一筆成功或放棄時都不能把它清掉。
        vault.clearSetting(todoDraftOwnerKey(todoId))
    }

    fun clearTodoDraftText(todoId: String) {
        vault.clearSetting(todoDraftKey(todoId))
        vault.clearSetting(todoDraftBaseKey(todoId))
        vault.clearSetting(todoDraftOriginalKey(todoId))
        vault.clearSetting(todoDraftOwnerKey(todoId))
    }

    private fun claimTodoDraft(action: OnlineTodoAction) {
        if (action.kind != TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) return
        if (vault.setting(todoDraftKey(action.todoId)) == null) return
        vault.setSetting(todoDraftOwnerKey(action.todoId), action.clientMutationId)
    }

    private fun clearTodoDraftFor(action: OnlineTodoAction) {
        if (action.kind != TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) return
        if (vault.setting(todoDraftOwnerKey(action.todoId)) != action.clientMutationId) return
        clearTodoDraftText(action.todoId)
    }

    private fun releaseTodoDraftClaim(action: OnlineTodoAction) {
        if (action.kind != TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) return
        if (vault.setting(todoDraftOwnerKey(action.todoId)) != action.clientMutationId) return
        vault.clearSetting(todoDraftOwnerKey(action.todoId))
    }

    private fun transferTodoDraftClaim(from: OnlineTodoAction, to: OnlineTodoAction) {
        if (to.kind != TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) return
        if (vault.setting(todoDraftOwnerKey(to.todoId)) != from.clientMutationId) return
        vault.setSetting(todoDraftOwnerKey(to.todoId), to.clientMutationId)
    }

    private fun todoDraftKey(todoId: String) = "todo_draft:$todoId"

    private fun todoDraftBaseKey(todoId: String) = "todo_draft_base:$todoId"

    private fun todoDraftOriginalKey(todoId: String) = "todo_draft_original:$todoId"

    private fun todoDraftOwnerKey(todoId: String) = "todo_draft_owner:$todoId"

    // ---------------------------------------------------------------- 建議

    /** 路上的改寫請求；畫面的「改寫中」照這一份算。 */
    val rewrites = RewriteRequests()

    /**
     * 存下新的改寫，同一封信同一欄還沒決定的舊建議退場（DESIGN §1.2），畫面只剩新的那一版。
     * 正在決定中、或升級前舊列還指著的那一筆不動。
     */
    private fun saveRewrite(latest: Suggestion) = vault.transaction {
        onlineSuggestionDecisions.locked {
            vault.saveSuggestion(latest)
            vault.markLatestRewrite(latest)
            // 停住的舊「採用」信稿改過就再也過不了：改出新版就收掉，不然新版的採用一直灰著。
            onlineSuggestionDecisions.current(latest.letterId)
                ?.takeIf { it.phase == OnlineActionPhase.FAILED && it.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT }
                ?.takeIf { suggestionOutdated(it.suggestionId) }
                ?.let { discardOnlineSuggestionDecision(it.clientMutationId) }
            val held = vault.legacyWrites().filter { it.route == MutationRoute.SUGGESTION_DECISION }.map { it.entityId } +
                listOfNotNull(onlineSuggestionDecisions.current(latest.letterId)?.suggestionId)
            vault.suggestionsForLetter(latest.letterId)
                .filter {
                    it.suggestionId != latest.suggestionId && it.suggestionId !in held &&
                        it.field == latest.field && it.state == SuggestionState.SUGGESTION_STATE_PENDING
                }
                .forEach { vault.deleteSuggestion(it.suggestionId) }
        }
    }

    /**
     * 「請 Missy 改」（票 #164）：同一次按下帶一個 client_mutation_id，
     * 雲端回「還在處理」時用**同一個** id 再送（換 id 只會多做一次），最多等到 [maxWaitMs]。
     * 舊行為不變：真的失敗就回 null，畫面說「改寫沒有成功，原文沒有動」。
     */
    suspend fun rewrite(
        letterId: String,
        field: LetterField,
        paragraphIndex: Int,
        askName: String,
        maxWaitMs: Long = REWRITE_PROCESSING_MAX_WAIT_MS,
    ): Suggestion? {
        val entry = RewriteChoice.entries.firstOrNull { it.key == askName }?.wire ?: RewriteAsk.REWRITE_ASK_UNSPECIFIED
        val clientMutationId = ids.nextClientMutationId()
        val startedAt = clock.nowMs()
        // 真的等掉多少自己記：牆上的時鐘不一定會動（測試、暫停中的裝置），
        // 預算是給使用者的，只認真的等掉的時間，不認一個可能不會前進的時鐘。
        var waitedMs = 0L
        // 兩個上限都要有：時間是給使用者的，次數是給「時鐘不會動」的環境。
        for (attempt in 1..REWRITE_PROCESSING_MAX_ATTEMPTS) {
            try {
                val suggestion = api.rewrite(letterId, serverFieldName(field), paragraphIndex, entry, askName, clientMutationId)
                saveRewrite(suggestion)
                return suggestion
            } catch (busy: ApiException) {
                // 同一個 id 的一筆還在雲端處理：不是失敗，等一等再用同一個 id 問一次。
                if (!busy.isProcessing || attempt == REWRITE_PROCESSING_MAX_ATTEMPTS) throw busy
                waitedMs = maxOf(waitedMs, clock.nowMs() - startedAt)
                val leftMs = maxWaitMs - waitedMs
                // 剩下的預算連一次最短的等待都不夠：不要再拖，直接當失敗。
                if (leftMs < MIN_RETRY_DELAY_MS) throw busy
                // 單次等待不超過剩餘預算：雲端的「還在處理」可能回近五分鐘，
                // 但使用者只願意坐在這裡三十秒，不能拿整段去睡。
                val waitMs = busy.retryAfterMs.coerceIn(MIN_RETRY_DELAY_MS, leftMs)
                delay(waitMs)
                waitedMs += waitMs
            }
        }
        // 迴圈一定在上面 return 或 throw；這行只讓編譯器閉嘴。
        throw ApiException(ApiException.CODE_IN_PROGRESS, 409, "這個動作還在處理")
    }

    // ---------------------------------------------------------------- 復原與回執

    /** 只有還在 4 秒窗內、且尚未送出的那筆能復原；回 false 代表重新整理畫面即可。 */
    suspend fun applyReceipt(mutation: LegacyWrite, receipt: com.toptomcruise.missy.v2.Receipt) {
        val draftId = draftIdOf(mutation) ?: return
        val base = confirmedRevisionOf(mutation)
        when {
            // 期限是雲端讀懂回覆才算的：內容只有雲端知道，不能只拿回執版號就前進。
            mutation.route == MutationRoute.TODO_ACTION && replyKindOf(mutation.route, mutation.bodyJson) == TodoActionKind.TODO_ACTION_KIND_REPLY ->
                resolveCloudOnly(
                    clientMutationId = mutation.clientMutationId,
                    route = mutation.route,
                    entityId = mutation.entityId,
                    bodyJson = mutation.bodyJson,
                    baseRevision = confirmedRevisionOf(mutation),
                    receipt = receipt,
                    draftId = draftId,
                    selfApplied = true,
                )
            // 保留原文只改建議狀態，信稿版本不是自己造成的。回執等於 base 才可以直接刪。
            mutation.route == MutationRoute.SUGGESTION_DECISION && decisionKindOf(mutation.route, mutation.bodyJson) == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL ->
                if (receipt.revision == base) {
                    vault.deleteLegacyWrite(mutation.clientMutationId)
                } else {
                    resolveCloudOnly(mutation.clientMutationId, mutation.route, mutation.entityId, mutation.bodyJson, base, receipt, draftId, selfApplied = false)
                }
            // 自己造成的新版：內容就是剛送出的那筆，版本與內容成對前進，後面的照順序繼續。
            receipt.revision == base + 1 -> adopt(mutation, receipt.revision)
            // 回執沒有新版：沒有內容可以換，直接刪列讓後面的照原順序送。
            receipt.revision == base -> vault.deleteLegacyWrite(mutation.clientMutationId)
            // 中間有別處的版本：先補拉，換上雲端內容再讓後面的停住等使用者決定。
            else -> resolveCloudOnly(
                mutation.clientMutationId,
                mutation.route,
                mutation.entityId,
                mutation.bodyJson,
                base,
                receipt,
                draftId,
                selfApplied = false,
            )
        }
        // 升級前的建議決定送達：本機建議狀態跟著落地（舊版在入列那一刻就寫，現在等雲端收下才算）。
        if (mutation.route == MutationRoute.SUGGESTION_DECISION) {
            vault.suggestion(mutation.entityId)?.let { suggestion ->
                vault.saveSuggestion(
                    suggestion.toBuilder().setState(
                        when (decisionKindOf(mutation.route, mutation.bodyJson)) {
                            SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT -> SuggestionState.SUGGESTION_STATE_ACCEPTED
                            else -> SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL
                        },
                    ).build(),
                )
            }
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
    private fun adopt(mutation: LegacyWrite, revision: Long) {
        val entity = vault.syncEntityId(mutation)
        vault.transaction {
            when (mutation.route) {
                MutationRoute.TODO_ACTION -> {
                    val todo = applyTodo(todoOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(todo))
                    vault.deleteLegacyWrite(mutation.clientMutationId)
                    if (vault.legacyWritesForSyncEntity(entity).isEmpty()) vault.saveTodo(todo) else recomputeTodo(entity)
                }
                MutationRoute.PENDING_ANSWER -> {
                    val confirmed = pendingCardOf(mutation.preImageJson) ?: return@transaction
                    val card = applyPending(confirmed, mutation).withRevision(revision)
                    rebaseRows(entity, card.preImageJson())
                    vault.deleteLegacyWrite(mutation.clientMutationId)
                    if (vault.legacyWritesForSyncEntity(entity).isEmpty()) vault.updatePending(card) else recomputePending(entity)
                }
                MutationRoute.DRAFT_ASSIGN -> Unit
                else -> {
                    val letter = applyLetter(letterOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(letter))
                    vault.deleteLegacyWrite(mutation.clientMutationId)
                    if (vault.legacyWritesForSyncEntity(entity).isEmpty()) vault.saveLetter(letter) else recomputeLetter(entity)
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
        clientMutationId: String,
        route: MutationRoute,
        entityId: String,
        bodyJson: String,
        baseRevision: Long,
        receipt: com.toptomcruise.missy.v2.Receipt,
        draftId: String,
        selfApplied: Boolean,
    ): Boolean {
        val server = try {
            if (draftId.isEmpty()) dealTodosOf(entityId) else api.getDraft(draftId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // Worker 被取消（App 被關掉）：佇列那一列還在，但先把記號落地，重開才會主動補。
            markRefreshNeeded(draftId)
            throw cancelled
        } catch (_: Exception) {
            markRefreshNeeded(draftId)
            return false
        }
        val entity = if (route == MutationRoute.SUGGESTION_DECISION) vault.suggestion(entityId)?.letterId ?: entityId else entityId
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
            if (route == MutationRoute.TODO_ACTION &&
                replyKindOf(route, bodyJson) == TodoActionKind.TODO_ACTION_KIND_REPLY
            ) {
                // 跟刪列同一個交易，而且排在刪列之前：任何執行緒只要看得到「列沒了」，就一定看得到
                // 這一筆的結果（反過來不會），不用等後面的補拉（可能失敗或被 Worker 取消）。
                // 這一筆真的讓卡片前進一版才算「改好」。
                onReplyApplied(
                    AppliedReply(
                        entityId = entity,
                        clientMutationId = clientMutationId,
                        text = replyTextOf(route, bodyJson).orEmpty(),
                        revision = receipt.revision,
                        advanced = receipt.revision == baseRevision + 1,
                    ),
                )
            }
            vault.deleteLegacyWrite(clientMutationId)
            // 票 #108 退修：升級前留在佇列的舊回覆被這次連網回覆取代（雲端真的收下新的那一句），
            // 舊的內容拒絕要一起收掉；不然畫面收完這一筆又撈到舊列，永遠停在「看不出是哪一天」。
            if (selfApplied && route == MutationRoute.TODO_ACTION &&
                replyKindOf(route, bodyJson) == TodoActionKind.TODO_ACTION_KIND_REPLY
            ) {
                vault.deleteSupersededRejections(
                    entity,
                    vault.legacyWritesForSyncEntity(entity),
                    MutationRoute.TODO_ACTION,
                    "due",
                )
            }
            val remaining = vault.legacyWritesForSyncEntity(entity)
            if (!selfApplied || version > receipt.revision) {
                remaining.firstOrNull { it.status == LegacyWriteStatus.PENDING }?.let { vault.rejectLegacyWrite(it.clientMutationId, MutationRejection.CODE_CONFLICT) }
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

    /** 沒有草稿的待辦（對話、更新狀況建的，票 #375）：雲端內容在它那一案的快照裡。 */
    private suspend fun dealTodosOf(todoId: String): Draft {
        val dealId = (vault.todo(todoId) ?: vault.snapshotTodo(todoId))?.dealId.orEmpty()
        return Draft.newBuilder().addAllTodos(api.dealSnapshot(dealId).todosList).build()
    }

    /** 沒有草稿可補拉的那件按復原後（票 #543）：雲端放回的稍後時間跟那一案拿；拿不到就照手機上的。 */
    private suspend fun adoptDealTodo(todoId: String) {
        try {
            dealTodosOf(todoId).todosList.firstOrNull { it.todoId == todoId }?.let { vault.saveTodo(it) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        }
    }

    /** 上次補拉沒成功（斷線、5xx）：下次開這份草稿時再補一次。 */
    suspend fun refreshIfNeeded(draftId: String): Boolean {
        if (vault.isDraftDeleted(draftId)) {
            vault.clearSetting(refreshKey(draftId))
            return true
        }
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

    /** 自己重試所有補拉失敗的草稿；回 false 代表還有沒補成功的，Worker 要退避再試。 */
    suspend fun refreshPendingDrafts(): Boolean {
        var all = true
        for (draftId in vault.pendingRefreshDraftIds()) {
            if (vault.isDraftDeleted(draftId)) {
                vault.clearSetting(refreshKey(draftId))
                continue
            }
            if (!refreshIfNeeded(draftId)) all = false
        }
        return all
    }

    /**
     * 復原、放棄、送達之後：記號還在、這份草稿沒有等待中的列，就立刻補拉一次。
     * 只有這個函式負責「立刻補拉」；失敗記號留著，下次開稿再由 [refreshIfNeeded] 補。
     */
    suspend fun refreshIfMarkedAndIdle(draftId: String): Boolean {
        if (vault.isDraftDeleted(draftId)) return false
        if (!needsRefresh(draftId)) return false
        if (vault.legacyWrites().any { draftIdOf(it) == draftId && it.status == LegacyWriteStatus.PENDING }) return false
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

    fun needsRefresh(draftId: String): Boolean =
        !vault.isDraftDeleted(draftId) && vault.setting(refreshKey(draftId)) == "1"

    /**
     * 斷線（雲端可能沒收下）是「留在原地等重試」，不是「回去對一次雲端」。
     * 送出前先留下的補拉記號在這裡收起來：否則下次開稿的補拉會把這一筆靜默成雲端那一版，
     * 畫面就從「回到原狀＋重試」偷偷變成「已完成」。
     * 同一份草稿還有別筆真的要補拉（被拒、衝突）就留著。
     */
    private fun unmarkRefreshAfterRetryableFailure(draftId: String) {
        // 記號要留給「要回去對一次雲端」的那一筆：它已經是 FAILED，不在 inFlight 裡。
        if (onlinePendingAnswers.all(draftId).any { it.needsRefresh }) return
        if (onlineSuggestionDecisions.all(draftId).any { it.needsRefresh }) return
        if (onlineLetters.all(draftId).any { it.needsRefresh }) return
        if (online.all(draftId).any { it.needsRefresh }) return
        if (vault.legacyWrites().any { draftIdOf(it) == draftId && it.status == LegacyWriteStatus.PENDING }) return
        vault.setSetting(refreshKey(draftId), "0")
    }

    /** 給 UI／Repository 在復原後找這份草稿：那一列可能已被刪掉，先在手上前查。 */
    fun draftIdOfMutation(clientMutationId: String): String? =
        vault.legacyWrite(clientMutationId)?.let { draftIdOf(it) }

    fun markRefreshNeeded(draftId: String) {
        // 沒有草稿的待辦沒有可補拉的草稿。
        if (draftId.isEmpty() || vault.isDraftDeleted(draftId)) return
        vault.setSetting(refreshKey(draftId), "1")
    }

    /** 送出時回應在網路途中遺失：雲端可能已套用，先留待補拉記號；同 id 重送會拿回同一張回執。 */
    fun onUnknown(mutation: LegacyWrite) {
        draftIdOf(mutation)?.let { markRefreshNeeded(it) }
    }

    private fun refreshKey(draftId: String) = draftRefreshKey(draftId)

    private fun replyKindOf(route: MutationRoute, bodyJson: String): TodoActionKind? = if (route != MutationRoute.TODO_ACTION) null else runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().kind
    }.getOrNull()

    private fun LegacyWrite.isReply(): Boolean =
        replyKindOf(route, bodyJson) == TodoActionKind.TODO_ACTION_KIND_REPLY

    private fun newestReply(entityId: String): LegacyWrite? =
        vault.legacyWritesForSyncEntity(entityId).lastOrNull { it.isReply() }

    private fun replyTextOf(route: MutationRoute, bodyJson: String): String? = if (route != MutationRoute.TODO_ACTION) null else runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().replyText
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun decisionKindOf(route: MutationRoute, bodyJson: String): SuggestionDecisionKind? = if (route != MutationRoute.SUGGESTION_DECISION) null else runCatching {
        SuggestionDecision.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().kind
    }.getOrNull()

    // ---------------------------------------------------------------- 拒絕、重送與放棄（B）

    /**
     * 被伺服器拒絕（4xx 或版本衝突）：使用者的輸入與 preimage 都留著。
     * 版本衝突只標停住、留下待補拉記號，版號不動；等使用者重試或放棄。
     */
    suspend fun onMutationRejected(mutation: LegacyWrite, serverRevision: Long) {
        vault.transaction {
            if (mutation.route == MutationRoute.SUGGESTION_DECISION) {
                vault.suggestion(mutation.entityId)?.let {
                    vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                }
            }
            // 4xx 沒有新版本；衝突回執的版號沒有內容，不能寫進卡片，只留待補拉記號。
            if (vault.legacyWrite(mutation.clientMutationId)?.lastError == MutationRejection.CODE_CONFLICT) {
                draftIdOf(mutation)?.let { markRefreshNeeded(it) }
            }
        }
    }

    /**
     * 使用者按重試：先補拉這一實體的雲端內容（沒有拉到就維持停住，不拿舊版硬送），
     * 再換新 id 原地解鎖；後面的修改照原順序送，不從畫面重組（附件才不會少）。
     */
    suspend fun retry(clientMutationId: String): String? = retryWithBase(clientMutationId)?.clientMutationId

    /** 重試把同一筆舊列原地解鎖（同一個 client_mutation_id）；呼叫端不必再查一次。 */
    suspend fun retryWithBase(clientMutationId: String): QueuedRetry? {
        val row = vault.legacyWrite(clientMutationId) ?: return null
        if (row.status != LegacyWriteStatus.REJECTED) return null
        val draftId = draftIdOf(row) ?: return null
        val conflicting = row.lastError == MutationRejection.CODE_CONFLICT
        // 版本衝突的列一律先補拉：衝突已寫進 DB、記號還沒寫就中斷時，記號不可信，不能拿舊內容解鎖。
        val mustPull = conflicting || vault.setting(refreshKey(draftId)) == "1"
        if (mustPull && !pullEntity(vault.syncEntityId(row), draftId)) {
            return null
        }
        // 首次送出與「結果不明」（斷線、回應遺失）一律沿用原 id：雲端可能已經套用了，換 id 會生效兩次。
        // 只有雲端明確回過版本衝突才換新 id：拒絕回執綁在原 id 上，同一個 id 再送只會拿回同一張衝突。
        // base 不必另外寫：preimage 已在上面補拉成雲端那一版，送出端的 base 從它算。
        val id = if (conflicting) ids.nextClientMutationId() else clientMutationId
        val queued = vault.transactionResult {
            if (vault.legacyWrite(clientMutationId)?.status != LegacyWriteStatus.REJECTED) return@transactionResult null
            if (id == clientMutationId) {
                vault.resetLegacyWrite(clientMutationId, clock.nowMs())
            } else {
                vault.retryLegacyWrite(clientMutationId, id, clock.nowMs())
            }
            // 跟解鎖同一個交易、在送出之前回報：之後的回執一定對得到這一筆。
            val row = vault.legacyWrite(id)
            if (row != null && row.isReply() && newestReply(row.entityId)?.clientMutationId == id) {
                replyTextOf(row.route, row.bodyJson)?.let { onReplyQueued(row.entityId, id, it) }
            }
            QueuedRetry(id, vault.legacyWrite(id)?.let(::confirmedRevisionOf))
        } ?: return null
        scheduleSend(0)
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
            val confirmedRevision = vault.legacyWritesForSyncEntity(entity).firstOrNull()?.let { confirmedRevisionOf(it) }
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
        val row = vault.legacyWrite(clientMutationId) ?: return@transactionResult null
        if (row.status != LegacyWriteStatus.REJECTED) return@transactionResult null
        val rows = vault.legacyWritesForSyncEntity(vault.syncEntityId(row))
        val oldest = rows.firstOrNull() ?: return@transactionResult null
        val draftId = draftIdOf(oldest) ?: return@transactionResult null
        markRefreshNeeded(draftId)
        restorePreimage(oldest)
        if (oldest.route == MutationRoute.TODO_ACTION) vault.forgetPassedReminder(oldest.entityId)
        for (other in rows) {
            if (other.route == MutationRoute.SUGGESTION_DECISION) {
                vault.suggestion(other.entityId)?.let {
                    vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                }
            }
            vault.deleteLegacyWrite(other.clientMutationId)
        }
        draftId
    }

    // ---------------------------------------------------------------- 已確認內容、套用與重算

    /** 已確認內容：佇列空時就是卡片；不空時是最舊那筆的 preimage（內容與版本成對）。 */
    private fun confirmedLetter(letterId: String): Letter? {
        val rows = vault.legacyWritesForSyncEntity(letterId)
        return if (rows.isEmpty()) vault.letter(letterId) else letterOf(rows.first().preImageJson)
    }

    private fun confirmedRevisionOf(row: LegacyWrite): Long = when (row.route) {
        MutationRoute.TODO_ACTION -> todoOf(row.preImageJson).revision
        MutationRoute.PENDING_ANSWER -> requireNotNull(PendingCard.questionOf(row.preImageJson)).revision
        MutationRoute.DRAFT_ASSIGN ->
            com.toptomcruise.missy.v2.data.deal.AssignmentState.parse(row.preImageJson)?.revision ?: 0L
        else -> letterOf(row.preImageJson).revision
    }

    private fun letterOf(json: String): Letter =
        Letter.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun todoOf(json: String): TodoCard =
        TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    /** 已確認的待查卡：佇列空就是存著的那張；不空就是最舊那筆的 preimage（整張，含答案）。 */
    private fun confirmedPending(pendingId: String): PendingCard? {
        val rows = vault.legacyWritesForSyncEntity(pendingId)
        return if (rows.isEmpty()) vault.pendingCard(pendingId) else pendingCardOf(rows.first().preImageJson)
    }

    /** 讀佇列快照：新格式直接有答案；舊格式（直接是 PendingQuestion）照規則從本機草稿取。 */
    private fun pendingCardOf(json: String): PendingCard? {
        val (question, answer) = PendingCard.fromPreImage(json) ?: return null
        return PendingCard(question, answer ?: vault.answerFromFact(question))
    }

    private fun rebaseRows(entity: String, confirmedJson: String) {
        for (row in vault.legacyWritesForSyncEntity(entity)) vault.updateLegacyWritePreImage(row.clientMutationId, confirmedJson)
    }
    /** 一個純函式：把一筆 mutation 套到一張信稿上；編輯、復原、放棄、補拉與回執都共用。 */
    private fun applyLetter(source: Letter, row: LegacyWrite): Letter = when (row.route) {
        MutationRoute.LETTER_EDIT -> {
            val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            applyLetterField(source, edit.field, edit.text, edit.recipientsList, edit.paragraphIndex)
        }
        MutationRoute.LETTER_ATTACHMENT -> {
            val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            applyLetterAttachment(source, edit.attachmentId, edit.action, edit.attachment)
        }
        MutationRoute.SUGGESTION_DECISION -> {
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            val suggestion = vault.suggestion(decision.suggestionId)
            if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT &&
                suggestion != null && suggestion.baseRevision == source.revision
            ) applySuggestion(source, suggestion) else source
        }
        MutationRoute.DRAFT_ASSIGN -> source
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


    private fun applyTodo(source: TodoCard, row: LegacyWrite): TodoCard {
        val body = TodoAction.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
        return when (body.kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> source.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build()
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> TodoSnooze.snoozed(source, body.snoozeUntil)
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

    private fun applyPending(source: PendingCard, row: LegacyWrite): PendingCard {
        val body = PendingAnswer.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
        return when (body.kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> source.answeredBy(body.kind, "")
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT -> source.answeredBy(body.kind, body.text)
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED ->
                source.withStatus(PendingStatus.PENDING_STATUS_NOT_DISCUSSED).withAnswer("")
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN ->
                source.withStatus(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN).withAnswer("")
            else -> source
        }
    }

    private fun recomputeLetter(letterId: String) {
        val rows = vault.legacyWritesForSyncEntity(letterId)
        val confirmed = if (rows.isEmpty()) vault.letter(letterId) ?: return else letterOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyLetter(screen, row)
        vault.saveLetter(screen.toBuilder().setRevision(confirmed.revision).build())
    }

    private fun recomputeTodo(todoId: String, preserveReminder: Boolean = false) {
        val rows = vault.legacyWritesForSyncEntity(todoId)
        val confirmed = if (rows.isEmpty()) vault.todo(todoId) ?: return else todoOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyTodo(screen, row)
        vault.saveTodo(screen.toBuilder().setRevision(confirmed.revision).build(), preserveReminderOnRestore = preserveReminder)
    }

    private fun recomputePending(pendingId: String) {
        val rows = vault.legacyWritesForSyncEntity(pendingId)
        val confirmed = confirmedPending(pendingId) ?: return
        var screen = confirmed
        for (row in rows) screen = applyPending(screen, row)
        vault.updatePending(screen)
    }

    /** 放棄：preimage 已經是完整快照，版本號照它自己的；補拉成功後才會變成雲端版本。 */
    private fun restorePreimage(row: LegacyWrite, preserveReminder: Boolean = false) {
        when (row.route) {
            MutationRoute.PENDING_ANSWER -> vault.updatePending(pendingCardOf(row.preImageJson) ?: return)
            MutationRoute.TODO_ACTION -> vault.saveTodo(todoOf(row.preImageJson), preserveReminderOnRestore = preserveReminder)
            MutationRoute.LETTER_EDIT, MutationRoute.LETTER_ATTACHMENT, MutationRoute.SUGGESTION_DECISION ->
                vault.saveLetter(letterOf(row.preImageJson))
            MutationRoute.DRAFT_ASSIGN -> Unit
        }
    }

    private fun draftIdOf(mutation: LegacyWrite): String? = when (mutation.route) {
        MutationRoute.LETTER_EDIT, MutationRoute.LETTER_ATTACHMENT -> vault.letterDraftId(mutation.entityId)
        MutationRoute.PENDING_ANSWER -> vault.pendingDraftId(mutation.entityId)
        MutationRoute.TODO_ACTION -> vault.todoDraftId(mutation.entityId)
        MutationRoute.SUGGESTION_DECISION -> vault.suggestionDraftId(mutation.entityId)
        MutationRoute.DRAFT_ASSIGN -> mutation.entityId
    }

    /**
     * 從雲端補拉一份草稿：佇列空著的實體換成雲端版本；還有等待中的實體先不動（留待補拉記號）；
     * 只有停住（被拒）的實體可以把雲端內容換成新的已確認版本，後面照順序重算畫面。
     */
    suspend fun refresh(draftId: String) {
        if (vault.isDraftDeleted(draftId)) return
        // 這份草稿還有樂觀歸案在佇列裡：先不和雲端舊歸屬對撞，等回執或衝突處理完再補。
        if (vault.legacyWritesForSyncEntity(draftId).any { it.route == MutationRoute.DRAFT_ASSIGN && it.status == LegacyWriteStatus.PENDING }) {
            markRefreshNeeded(draftId)
            return
        }
        // 先記下「這一刻之後的卡要以雲端為準」：GET 途中被殺或斷網，下次仍會重補。
        markRefreshNeeded(draftId)
        val server = api.getDraft(draftId)
        // 在途期間已被標成私人刪除：晚到的雲端快照直接丟掉，不重建草稿。
        if (vault.isDraftDeleted(draftId)) return
        // 記號跟新內容在同一個交易清；GET 前先留，途中被殺或斷網才會再補。
        vault.saveDraftPrepared(draftId) { mergeFromServer(draftId, server) }
        if (vault.isDraftDeleted(draftId)) return
        if (server.namesPending) {
            markRefreshNeeded(draftId)
            onNamesPending(draftId)
        }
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
        val localDraft = runCatching { vault.draft(draftId) }.getOrNull()
        val pendingAssignment = vault.legacyWritesForSyncEntity(draftId).any {
            it.route == MutationRoute.DRAFT_ASSIGN && it.status == LegacyWriteStatus.PENDING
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
        // 這份草稿還有未確認的修改（升級前留下的舊列或連網動作）雲端這次偏偏沒給那張卡：
        // 卡片與補拉記號都要留著。留不住的話使用者的字、重試與放棄的入口一起消失，
        // 連「這一列屬於哪份草稿」都反查不到（連網動作沒有佇列列可以靠，要算進來）。
        // 信稿例外：雲端沒給這封信就是「已經刪掉了」（票 #110），照該規則收動作、留本機打的字。
        val busy = buildSet {
            vault.legacyWrites().filter { draftIdOf(it) == draftId }.forEach { add(vault.syncEntityId(it)) }
            addAll(onlineBusy)
            addAll(onlinePendingBusy)
            addAll(onlineLetterBusy)
        }
        var held = false
        for (letter in server.lettersList) {
            if (letter.letterId in onlineLetterBusy || letter.letterId in onlineLetterEditBusy) {
                held = true
                continue
            }
            val rows = vault.legacyWritesForSyncEntity(letter.letterId)
            val local = vault.letter(letter.letterId)
            if (local != null && local.revision > letter.revision) held = true
            if (rows.isEmpty()) continue
            val confirmed = letterOf(rows.first().preImageJson).revision
            if (rows.any { it.status == LegacyWriteStatus.PENDING } || letter.revision < confirmed) {
                held = true
            } else if (letter.revision > confirmed) {
                rebaseRows(letter.letterId, ProtoJson.write(letter))
                recomputeLetter(letter.letterId)
            }
        }
        for (todo in server.todosList) {
            val rows = vault.legacyWritesForSyncEntity(todo.todoId)
            val local = vault.todo(todo.todoId)
            if (local != null && local.revision > todo.revision) held = true
            if (rows.isEmpty()) {
                if (todo.todoId in onlineBusy) held = true
                continue
            }
            val confirmed = todoOf(rows.first().preImageJson).revision
            if (rows.any { it.status == LegacyWriteStatus.PENDING } || todo.revision < confirmed) {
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
            val rows = vault.legacyWritesForSyncEntity(pending.pendingId)
            val local = vault.pendingCard(pending.pendingId)
            if (local != null && local.revision > pending.revision) held = true
            if (rows.isEmpty()) continue
            val confirmed = pendingCardOf(rows.first().preImageJson)?.revision ?: 0
            if (rows.any { it.status == LegacyWriteStatus.PENDING } || pending.revision < confirmed) {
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
            merged.setAutoAssignmentState(localDraft.autoAssignmentState)
            merged.setSuggestedDealShortName(localDraft.suggestedDealShortName)
            merged.setRevision(localDraft.revision)
            // 送出中：補拉記號要留著，程序被殺重開才知道雲端可能已套用（與待辦、待查同一條）。
            // 失敗等重試不用留：這一版除了歸案欄位都已經套進來，那一筆由同一個 id 的重試收尾；
            // 一直留著只會讓每一輪背景工作都白白補拉同一份（票 #162 退修第 1 輪第 1 項的同一條）。
            val assignmentDiffers = localDraft.dealId != server.dealId ||
                localDraft.dealShortName != server.dealShortName ||
                localDraft.assignmentStatus != server.assignmentStatus ||
                localDraft.autoAssignmentState != server.autoAssignmentState ||
                localDraft.revision != server.revision
            // 等待重試的歸案跟雲端那一版不同：記號留到真的對過帳，重開才換得到雲端那一版。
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
                    // 第 0 段在雲端指整封內文：只有一段時就是那一段。
                    if ((index > 0 || paragraphsCount == 1) && index < paragraphsCount) {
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

/** 本機稿名分欄的記號：這一版被復原掉了。跟 client_mutation_id 不會撞。 */
private const val UNDONE_LETTER_DRAFT = "undone"

/** 這份草稿要向雲端重抓的記號；別的元件改了品牌，也在自己的交易裡留同一個記號。 */
internal fun draftRefreshKey(draftId: String) = "draft_needs_refresh:$draftId"

/** 票 #543：Missy 依會議把這件收掉的；跟「更新狀況」收掉的分得開。 */
internal fun closedByMissy(todo: TodoCard): Boolean =
    todo.state == TodoState.TODO_STATE_DONE && todo.closeSource.suggestionId.startsWith(MISSY_CLOSE_PREFIX)

internal const val MISSY_CLOSE_PREFIX = "missy:"
