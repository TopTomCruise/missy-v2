package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineActionRecord

/** 歸案卡上的三種動作：確認、改選到別案、開新案（票 #111）。 */
enum class DealAssignKind { CONFIRM, PICK, NEW }

/**
 * 這張歸案卡現在能不能按確認、改選與開新案。
 *
 * 只有 [DealCoordinator.assignmentAvailability] 回答這個問題：畫面拿它決定按鈕與滑動亮不亮，
 * [DealCoordinator.startOnlineAssignment] 拿它決定收不收。兩邊共用同一份答案，
 * 才不會出現「亮著但按了沒反應」。開新案打的字是動作的一部分，所以由同一個 [allows] 一起判斷。
 */
data class DealAssignmentAvailability(
    val confirm: Boolean = false,
    val pick: Boolean = false,
    val create: Boolean = false,
) {
    /** 畫面與 start 都用這一個；`shortName` 是開新案輸入框裡這一刻的字。 */
    fun allows(kind: DealAssignKind, shortName: String = ""): Boolean = when (kind) {
        DealAssignKind.CONFIRM -> confirm
        DealAssignKind.PICK -> pick
        DealAssignKind.NEW -> create && DealShortNameRules.isValid(shortName)
    }

    companion object {
        val None = DealAssignmentAvailability()
    }
}

/**
 * 一筆連網送出的歸案：只存在記憶體，不進離線佇列、也不先寫進本機草稿。
 * 4 秒復原窗內畫面靠這一筆顯示歸到的新案；App 被關掉就整個消失，
 * 重開後草稿就是雲端的歸案（資料庫從頭到尾沒被改過）。
 */
data class OnlineDealAssignment(
    override val clientMutationId: String,
    override val draftId: String,
    val workspaceId: String,
    val kind: DealAssignKind,
    /** CONFIRM 是目前的案子；PICK 是選的那一案；NEW 是空的（雲端才給 id）。 */
    val targetDealId: String,
    /** NEW 是打的新名字；其餘是目標案子的短名稱。 */
    val targetShortName: String,
    val brandId: String,
    val brandDisplayName: String,
    /** 按下時那一場的歸案；送出成功後寫「原本猜的案子」用。 */
    val previousDealId: String,
    val previousDealShortName: String,
    val previousStatus: DraftAssignmentStatus,
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    /** 被拒（版本衝突、找不到等非網路原因）：補拉一次，以雲端最新內容為準。 */
    override val needsRefresh: Boolean = false,
    /** 這一次是同一個 id 的重試：雲端若還是回同一個拒絕，就不再留重試圖示（避免卡死）。 */
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlineDealAssignment> {
    /** 一份草稿同時只有一筆在路上的歸案：共用引擎用 draftId 當鍵。 */
    override val entityId: String get() = draftId

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): OnlineDealAssignment = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
        notBefore = notBefore,
    )

    /** 畫面要不要用使用者的動作蓋掉資料庫的內容：等復原、送出中、等雲端處理完都算。 */
    val showsTarget: Boolean
        get() = phase == OnlineActionPhase.WAITING_UNDO || phase == OnlineActionPhase.SENDING ||
            phase == OnlineActionPhase.WAITING_RETRY

    /** 等復原與送出中顯示的案子；開新案還沒拿到雲端 id，先只顯示名字。 */
    val displayDealId: String
        get() = if (kind == DealAssignKind.NEW) "" else targetDealId

    val displayShortName: String
        get() = targetShortName
}

/** 使用者按重試的結果：畫面照這一個說白話，不再用「有沒有例外」猜。 */
enum class DealAssignmentRetry {
    /** 雲端收下了。 */
    APPLIED,

    /** 斷線或 5xx：還在等重試，畫面留著重試圖示。 */
    STILL_FAILED,

    /** 雲端不收這一筆（4xx、同一個 id 重試仍被拒）：這一筆收掉，畫面回原狀。 */
    REJECTED,

    /** 已經沒有這一筆（送出過、復原過或放棄過）。 */
    GONE,
}

/** 一輪連網送出的歸案：還要等多久，以及哪些成功、哪些被拒。 */
data class OnlineAssignmentFlush(
    val earliestDueInMs: Long? = null,
    /** 這一輪雲端真的收下的動作。 */
    val applied: List<OnlineDealAssignment> = emptyList(),
    /** 這一輪停住等重試的動作。 */
    val rejected: List<OnlineDealAssignment> = emptyList(),
    /** 成功、被拒（非網路原因）與重試後仍是同一個拒絕的草稿。 */
    val refreshDraftIds: Set<String> = emptySet(),
)

/** 開新案打到一半的字存在本機：斷網或 App 被殺再開都還在，成功建立後才清掉。 */
internal fun dealNewNameKey(draftId: String): String = "deal_new_name:$draftId"
