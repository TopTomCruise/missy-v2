package com.toptomcruise.missy.v2.data.deal

/** 跨品牌選案走到哪裡：只有等復原的那一段在 4 秒窗內，之後都交給雲端。 */
enum class CrossBrandPhase { WAITING_UNDO, SENDING, FAILED, APPLIED }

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
    val notBefore: Long,
    val phase: CrossBrandPhase,
) {
    /** 畫面要不要用使用者的動作蓋掉資料庫的內容：等復原與送出中都算。 */
    val showsTarget: Boolean
        get() = phase == CrossBrandPhase.WAITING_UNDO || phase == CrossBrandPhase.SENDING
}
