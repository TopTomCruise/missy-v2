package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.draft.MutationRejection

/** 跨品牌選案走到哪裡：只有等復原的那一段在 4 秒窗內，之後都交給雲端。 */
enum class CrossBrandPhase { WAITING_UNDO, SENDING, FAILED, APPLIED }

/** 建立新品牌的開始結果：不合格、沒網路與送出失敗都在畫面上留在面板裡說清楚。 */
sealed interface NewBrandStart {
    data class Started(val clientMutationId: String, val name: String) : NewBrandStart
    data class Invalid(val message: String) : NewBrandStart
    data class Unavailable(val message: String) : NewBrandStart
    data class Failed(val message: String) : NewBrandStart

    companion object {
        const val NO_NETWORK = "沒有網路，連上後再試"
    }
}

/** 使用者按重試的結果：畫面照這一個說白話，不再用「有沒有例外」猜。 */
enum class CrossBrandRetry {
    /** 雲端收下了。 */
    APPLIED,

    /** 斷線或 5xx：還在等重試，畫面留著重試圖示。 */
    STILL_FAILED,

    /** 雲端不收這一筆（4xx）：這次就到這裡，那一筆收掉，畫面回原狀。 */
    REJECTED,

    /** 之後有較新的改動，舊的這一筆不再送（蓋不掉新的）。 */
    STALE,

    /** 已經沒有這一筆（送出過、復原過或放棄過）。 */
    GONE,
}

/**
 * 這次送出去之後這一場留在哪裡：雲端最後寫下的品牌、案子與歸案狀態。
 * 有案子＝已歸到那一案；沒有案子＝未歸案（品牌換了卻沒有案子可放，雲端就是退回未歸，
 * 不會留下「已歸到一個空案子」）。套回執時照這一個寫，不在套用時另外看字串猜。
 */
data class CrossBrandPlacement(
    val brandId: String,
    val brandDisplayName: String,
    val dealId: String,
    val dealShortName: String,
) {
    val status: DraftAssignmentStatus
        get() = if (dealId.isBlank()) {
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
        } else {
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }

    val source: DraftAssignmentSource
        get() = if (dealId.isBlank()) {
            DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED
        } else {
            DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN
        }
}

/**
 * 跨品牌選案：品牌、案子、這一場的待辦與事實用一筆 `AssignDraftBrand` 一起搬過去。
 *
 * 只存在記憶體，不是離線佇列：App 被關掉就整個消失，本機資料從頭到尾沒被改過，
 * 重開看到的就是雲端的狀態（所以 4 秒內按復原，雲端什麼都收不到）。
 * 4 秒窗過了才送出；送出成功才把回執寫回本機，失敗就回原狀、留重試。
 */
data class CrossBrandAssignment(
    val clientMutationId: String,
    val draftId: String,
    val workspaceId: String,
    val targetBrandId: String,
    val targetBrandDisplayName: String,
    val targetDealId: String,
    val targetDealShortName: String,
    /** 這次搬動前那一場的品牌與案子；空白＝原本未歸案（復原就是送回未歸）。 */
    val previousBrandId: String,
    val previousBrandDisplayName: String,
    val previousDealId: String,
    val previousDealShortName: String,
    val previousRevision: Long,
    /**
     * 選案當時的已確認版號：送出與重試都用這一個，不拿當下的。
     * 拿當下的會讓「失敗後使用者又改了別的」被這筆舊選擇蓋掉（base_revision 就擋不住了）。
     */
    val selectionBase: Long,
    val notBefore: Long,
    val phase: CrossBrandPhase,
    /** 被拒或斷線的原因：畫面照實說，也決定重試還要不要留著。 */
    val rejection: MutationRejection? = null,
    /** 這一次是同一個 client_mutation_id 的重試。 */
    val retried: Boolean = false,
    /** 這次是指定名稱建立新品牌（雲端回執才拿到 brand_id）。 */
    val newBrand: Boolean = false,
    /** 新建品牌失敗時照實說的原因（其他跨品牌選案為 null）。 */
    val failureMessage: String? = null,
    /** 票 #546：4 秒內先選品牌再選商機時，復原第二步只退回第一步的品牌選擇。 */
    val restoreOnUndo: CrossBrandAssignment? = null,
    /** 票 #578：換品牌生效後要不要拿去學聽錯字；自動配對送的與送出後的反向指令不學。 */
    val learnTerms: Boolean = true,
) {
    /** 套回執時要寫下的歸案狀態；原本就未歸案的那一場，復原也是回到未歸。 */
    val placement: CrossBrandPlacement
        get() = CrossBrandPlacement(targetBrandId, targetBrandDisplayName, targetDealId, targetDealShortName)

    /** 畫面要不要用使用者的動作蓋掉資料庫的內容：等復原與送出中都算。 */
    val showsTarget: Boolean
        get() = phase == CrossBrandPhase.WAITING_UNDO || phase == CrossBrandPhase.SENDING
}
