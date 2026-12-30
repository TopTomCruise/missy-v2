package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.DraftUi
import com.toptomcruise.missy.v2.data.state.DueUi
import com.toptomcruise.missy.v2.data.state.ProcessingUi

/**
 * 票 #340：返回要回到的那一頁。[visit] 讓畫面端找回同一份捲動位置；
 * 帶著離開時的內容，回去的第一個畫格就有東西可以捲到原位，之後照舊由資料層更新。
 */
internal data class PageRef(
    val screen: T1Screen,
    val visit: Int,
    val draftId: String?,
    val draft: DraftUi?,
    val recordingId: String?,
    val processingId: String?,
    val processing: ProcessingUi?,
    val brandId: String?,
    val brandPage: BrandPageUi?,
    val openedDealId: String?,
    val dueTodoId: String?,
    val due: DueUi?,
    val tab: DraftTab,
    val pagerIndex: Int?,
)

/** 頁面返回鍵和系統返回共用的上一頁紀錄。 */
internal class PageHistory {
    private val pages = ArrayDeque<PageRef>()
    private var issued = 0

    /** 目前這一頁的編號；返回時換回原頁的編號。 */
    var visit = 0
        private set

    /** 從 [from] 走到新的一頁。從首頁出發就是一條新路，舊紀錄丟掉。 */
    fun turned(from: PageRef) {
        if (from.screen == T1Screen.Home) pages.clear()
        pages.addLast(from)
        visit = ++issued
    }

    /** 上一個還打得開的頁；沒有就是 null。 */
    fun back(stillThere: (PageRef) -> Boolean): PageRef? {
        while (pages.isNotEmpty()) {
            val page = pages.removeLast()
            if (stillThere(page)) {
                visit = page.visit
                return page
            }
        }
        return null
    }

    fun clear() = pages.clear()
}

/** 沒有紀錄時（通知打開、重開接回）的上一層。新增頁面沒填這裡編不過。 */
internal fun parentScreen(screen: T1Screen): T1Screen = when (screen) {
    T1Screen.Home, T1Screen.Recording, T1Screen.Processing, T1Screen.Draft, T1Screen.Pager, T1Screen.Transcript,
    T1Screen.Due, T1Screen.Settings, T1Screen.Armed, T1Screen.BrandList, T1Screen.Skipped, T1Screen.MeetingPrep,
    -> T1Screen.Home
    T1Screen.Brand -> T1Screen.BrandList
    T1Screen.Deal -> T1Screen.Brand
    T1Screen.CallRecording, T1Screen.CompanyInfo -> T1Screen.Settings
}

/** 沒有品牌可畫的品牌頁、以及清單本身，一律是清單（不帶上一家的資料）。 */
internal fun PageRef.orBrandList(): PageRef =
    if (screen == T1Screen.BrandList || (screen == T1Screen.Brand && brandId == null)) {
        copy(screen = T1Screen.BrandList, brandId = null, brandPage = null)
    } else {
        this
    }
