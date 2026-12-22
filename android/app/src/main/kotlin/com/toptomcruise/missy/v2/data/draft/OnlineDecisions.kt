package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.SuggestionDecisionKind

/**
 * 這張待查卡現在能不能按「確認無誤」「這場沒談到」「不用再問」與「送出你打的字」（票 #109）。
 *
 * 只有 [DraftEditor.pendingAnswerAvailability] 回答這個問題：畫面拿它決定按鈕亮不亮，
 * [DraftEditor.startOnlinePendingAnswer] 拿它決定收不收。兩邊共用同一份答案，
 * 才不會出現「亮著但按了沒反應」。打字的內容是動作的一部分，所以由同一個 [allows] 一起判斷。
 */
data class PendingAnswerAvailability(
    val confirm: Boolean = false,
    val text: Boolean = false,
    val notDiscussed: Boolean = false,
    val neverAskAgain: Boolean = false,
) {
    /** 畫面與 start 都用這一個；`typed` 是輸入框裡這一刻的字。 */
    fun allows(kind: PendingAnswerKind, typed: String = ""): Boolean = when (kind) {
        PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> confirm
        PendingAnswerKind.PENDING_ANSWER_KIND_TEXT -> text && typed.isNotBlank()
        PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> notDiscussed
        PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> neverAskAgain
        else -> false
    }

    companion object {
        val None = PendingAnswerAvailability()
    }
}

/**
 * 一筆連網送出的待查回答：只存在記憶體，不進離線佇列、也不先寫進本機卡片。
 * 4 秒復原窗內畫面靠這一筆顯示新狀態；App 被關掉就整個消失，
 * 重開後卡片就是雲端的狀態（資料庫從頭到尾沒被改過）。
 */
data class OnlinePendingAnswer(
    override val clientMutationId: String,
    val pendingId: String,
    override val draftId: String,
    val kind: PendingAnswerKind,
    /** 要送給雲端的事實原文；CONFIRM 是可確認的那一句，TEXT 是你打的字，其餘留空。 */
    val text: String,
    /** 收下之後卡片上顯示的答案；只有 TEXT 有字（跟舊佇列列同一個規則）。 */
    val answer: String,
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    /** 被拒（版本衝突、找不到等非網路原因）：補拉一次，卡片以雲端最新內容為準。 */
    override val needsRefresh: Boolean = false,
    /** 這一次是同一個 id 的重試：雲端若還是回同一個拒絕，就不再留重試圖示（避免卡死）。 */
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlinePendingAnswer> {
    /** 一題同時只有一筆在路上的動作：共用引擎用 pendingId 當鍵。 */
    override val entityId: String get() = pendingId

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): OnlinePendingAnswer = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
        notBefore = notBefore,
    )
}

/**
 * 這一段建議現在能不能按「保留原文」與「採用這段」（票 #109）。
 *
 * 只有 [DraftEditor.suggestionDecisionAvailability] 回答：畫面拿它決定按鈕亮不亮，
 * [DraftEditor.startOnlineSuggestionDecision] 拿它決定收不收。
 */
data class SuggestionDecisionAvailability(
    val accept: Boolean = false,
    val keepOriginal: Boolean = false,
    /** 信稿改過，這個建議對不上了：畫面把「採用這段」換成「重新改寫」。 */
    val outdated: Boolean = false,
) {
    fun allows(kind: SuggestionDecisionKind): Boolean = when (kind) {
        SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT -> accept
        SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL -> keepOriginal
        else -> false
    }

    companion object {
        val None = SuggestionDecisionAvailability()
    }
}

/**
 * 一筆連網送出的建議決定（採用／保留原文）：只存在記憶體，不進離線佇列、
 * 也不先改信稿或建議狀態；4 秒復原窗內畫面靠這一筆顯示結果，App 被關掉就整個消失。
 *
 * 一個實體是「那一封信」而不是「那一筆建議」：同一封信同時只讓一個決定上路，
 * 第二個決定會因為版號對不上而在雲端被拒，不如先在這裡擋住。
 */
data class OnlineSuggestionDecision(
    override val clientMutationId: String,
    val suggestionId: String,
    val letterId: String,
    override val draftId: String,
    val kind: SuggestionDecisionKind,
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    override val needsRefresh: Boolean = false,
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlineSuggestionDecision> {
    override val entityId: String get() = letterId

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): OnlineSuggestionDecision = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
        notBefore = notBefore,
    )
}

/** 一輪連網送出的待查回答與建議決定：還要等多久，以及哪些草稿要補拉。 */
data class OnlineDecisionFlush(
    val earliestDueInMs: Long? = null,
    /** 這一輪雲端真的收下的動作（client_mutation_id）。 */
    val applied: List<String> = emptyList(),
    /** 這一輪停住等重試的動作；要補拉的草稿另外列在 [refreshDraftIds]。 */
    val rejected: List<String> = emptyList(),
    /** 成功、被拒（非網路原因）與重試後仍是同一個拒絕的草稿。 */
    val refreshDraftIds: Set<String> = emptySet(),
)
