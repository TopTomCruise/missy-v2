package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.Deal

/** 票 #367：品牌頁手動新增與改名商機的結果。 */
sealed interface DealWriteResult {
    data class Saved(val deal: Deal) : DealWriteResult
    /** 版本對不上：[latest] 是雲端現在的樣子（已寫進本機）。 */
    data class Conflict(val latest: Deal) : DealWriteResult
    data class Failed(val message: String) : DealWriteResult

    companion object {
        const val OFFLINE = "沒有網路，連上後再試"
        const val CREATE_FAILED = "沒有建立成功，請再試一次"
        const val RENAME_FAILED = "改名沒有成功，請再試一次"
        const val STAGE_FAILED = "階段沒有改成，請再試一次"
    }
}
