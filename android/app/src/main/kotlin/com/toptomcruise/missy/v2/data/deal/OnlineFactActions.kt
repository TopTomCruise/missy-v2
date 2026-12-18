package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineActionRecord

/**
 * 客戶希望卡上的兩個動作（票 #58）：改成已確認、稍後。
 * 兩者都連網送出，不進離線佇列；4 秒復原窗內按復原就整筆不送。
 */
enum class FactActionKind { PROMOTE, SNOOZE }

/**
 * 這張希望卡現在能不能按。畫面只問這一個答案，[DealCoordinator.startOnlineFactAction]
 * 也用同一份決定收不收，才不會出現「亮著但按了沒反應」。
 *
 * 稍後還沒到之前（[com.toptomcruise.missy.v2.data.state.DealFactUi.asksNow] 是 false）兩個動作都不亮；
 * 事實本身一直留在案情裡。
 */
data class FactActionAvailability(
    val promote: Boolean = false,
    val snooze: Boolean = false,
) {
    fun allows(kind: FactActionKind): Boolean = when (kind) {
        FactActionKind.PROMOTE -> promote
        FactActionKind.SNOOZE -> snooze
    }

    companion object {
        val None = FactActionAvailability()
    }
}

/**
 * 一筆連網送出的事實動作：只存在記憶體，不進離線佇列、也不先寫進本機。
 * 4 秒復原窗內畫面靠這一筆顯示新狀態；App 被關掉就整個消失，重開後就是雲端的狀態
 * （資料庫在回執回來之前從頭到尾沒被改過）。
 */
data class OnlineFactAction(
    override val clientMutationId: String,
    val factId: String,
    /** 這筆事實所屬的案子（補拉用）；[draftId] 是來源那一場，沒有來源時留空。 */
    val dealId: String,
    override val draftId: String,
    val kind: FactActionKind,
    /** SNOOZE 才用：下一次再問「要不要改成已確認」的時間。 */
    val laterUntilMs: Long?,
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    /** 被拒（版本衝突、找不到等非網路原因）：補拉一次，以雲端最新內容為準。 */
    override val needsRefresh: Boolean = false,
    /** 這一次是同一個 id 的重試：雲端若還是回同一個拒絕，就不再留重試圖示。 */
    override val retried: Boolean = false,
) : OnlineActionRecord<OnlineFactAction> {
    /** 一筆事實同時只有一筆在路上的動作：共用引擎用 factId 當鍵。 */
    override val entityId: String get() = factId

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): OnlineFactAction = copy(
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
}

/** 一輪連網送出的結果：還要等多久，以及哪些成功、哪些停住等重試。 */
data class OnlineFactFlush(
    val earliestDueInMs: Long? = null,
    val applied: List<OnlineFactAction> = emptyList(),
    val rejected: List<OnlineFactAction> = emptyList(),
    /** 需要補拉的案子（版本衝突、找不到這種明確拒絕）。 */
    val refreshDealIds: Set<String> = emptySet(),
)

/** 使用者按重試的結果：畫面照這一個說白話，不用「有沒有例外」猜。 */
enum class FactRetry {
    /** 雲端收下了。 */
    APPLIED,

    /** 斷線或 5xx：還在等重試，畫面留著重試圖示。 */
    STILL_FAILED,

    /** 雲端不收這一筆（4xx、同一個 id 重試仍被拒）：這一筆收掉，畫面回原狀。 */
    REJECTED,

    /** 已經沒有這一筆（送出過、復原過或放棄過）。 */
    GONE,
}
