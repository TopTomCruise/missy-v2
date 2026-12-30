package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.CompanyInfoChoice
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.CompanyInfoState

/** 票 #526 的目錄狀態；公司「森川照明」與網址都是虛構（RFC 2606 .example）。 */
internal const val COMPANY_INFO_CATALOG_GROUP = "公司資料"

private val pasted = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_PASTE, "貼上的文字", "", "2026-12-26")
private val spoken = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_SPOKEN, "口述", "", "2026-12-27")
private val catalogFile = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE, "2027_森川照明_型錄報價.pdf", "第 3\u00A0頁", "2026-12-28")
private val support = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL, "官網網址", "senchuan.example/support", "2026-12-22")
private val custom = source(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL, "官網網址", "senchuan.example/custom", "2026-12-28")

private fun source(kind: CompanyInfoSourceKind, label: String, ref: String, date: String): CompanyInfoSource =
    CompanyInfoSource.newBuilder().setKind(kind).setLabel(label).setRef(ref).setDate(date).build()

private fun item(
    id: String,
    category: String,
    content: String,
    from: CompanyInfoSource,
    state: CompanyInfoState = CompanyInfoState.COMPANY_INFO_STATE_ACTIVE,
): CompanyInfoItem = CompanyInfoItem.newBuilder()
    .setInfoId(id)
    .setCategory(category)
    .setContent(content)
    .setSource(from.toBuilder().setExcerpt(content))
    .setState(state)
    .setRevision(1)
    .build()

private val uncertain = item(
    "c_uncertain", "規格", "特殊色溫最小訂量 30 盞，交期約 21\u00A0天。", custom, CompanyInfoState.COMPANY_INFO_STATE_REVIEW,
).toBuilder()
    .addReviewChoices(CompanyInfoChoice.newBuilder().setLabel("最小訂量").addOptions("30 盞").addOptions("50 盞"))
    .addReviewChoices(CompanyInfoChoice.newBuilder().setLabel("交期").addOptions("21\u00A0天").addOptions("24\u00A0天"))
    .build()

private val price = item("c1", "價格", "SL-240 崁燈單價 1,450\u00A0元；SL-510 軌道燈單價 2,800\u00A0元，附電源驅動器，安裝費另計。", catalogFile)
private val payment = item("c8", "付款", "新客戶首單預付 30%，出貨前付清尾款；老客戶可月結 30\u00A0天。", spoken)
private val install = item("c13", "其他", "不提供水電施工，可協助介紹配合工程行或提供接線圖。", support)
private val expired = item(
    "c_old", "價格", "2026\u00A0年 12\u00A0月底前下單滿 20 盞享 88 折（活動已結束）。", pasted, CompanyInfoState.COMPANY_INFO_STATE_DISABLED,
)
private val sample = listOf(uncertain, price, payment, install, expired)
private val removed = item("d_old", "保固", "全系列保固 2\u00A0年，到府檢修另收車馬費 800\u00A0元。", catalogFile)
    .toBuilder().setState(CompanyInfoState.COMPANY_INFO_STATE_DELETED).setDeletedAt("2026-12-20T02:00:00Z").build()

private const val CATALOG_NOW = 1_798_509_720_000L // 2026-12-29 虛構時刻

private val list = CompanyInfoPageView(items = sample, deleted = listOf(removed), loaded = true, nowMs = CATALOG_NOW)

private fun detail(of: CompanyInfoItem, from: CompanyInfoPageView = list) =
    from.copy(part = CompanyInfoPart.DETAIL, selected = of)

private fun editing(draft: String, error: String? = null) = detail(price).copy(
    part = CompanyInfoPart.EDIT,
    edit = CompanyInfoEditView(token = 1, baseRevision = 1, original = price.content, draft = draft, error = error),
)

internal fun companyInfoCatalogUi(id: T1StateId): T1Ui {
    val disabled = price.toBuilder().setState(CompanyInfoState.COMPANY_INFO_STATE_DISABLED).build()
    val view = when (id) {
        T1StateId.CI_LIST_SEARCH -> list.copy(seedQuery = "SL-240")
        T1StateId.CI_LIST_SEARCH_EMPTY -> list.copy(seedQuery = "海外")
        T1StateId.CI_LIST_FILTER_DISABLED -> list.copy(filter = CompanyInfoFilter.DISABLED)
        T1StateId.CI_EMPTY -> CompanyInfoPageView(loaded = true)
        T1StateId.CI_DETAIL -> detail(price)
        T1StateId.CI_DETAIL_URL -> detail(install)
        T1StateId.CI_DETAIL_SPOKEN -> detail(payment)
        T1StateId.CI_SOURCE_PREVIEW -> detail(price).copy(seedSheet = CompanyInfoSheet.SOURCE)
        T1StateId.CI_EDIT -> editing(price.content)
        T1StateId.CI_EDIT_DISCARD -> editing(price.content + " 現金價再另議。").copy(seedSheet = CompanyInfoSheet.DISCARD)
        T1StateId.CI_DETAIL_DISABLED -> detail(disabled, list.copy(items = listOf(disabled)))
        T1StateId.CI_DELETE_CONFIRM -> detail(price).copy(seedSheet = CompanyInfoSheet.DELETE)
        T1StateId.CI_DELETED_TOAST -> list.copy(items = sample - price)
        T1StateId.CI_RECENTLY_DELETED -> list.copy(part = CompanyInfoPart.DELETED)
        T1StateId.CI_DETAIL_UNCERTAIN -> detail(uncertain)
        T1StateId.CI_OFFLINE_LIST -> list.copy(online = false)
        T1StateId.CI_OFFLINE_EDIT -> editing(
            price.content.replace("1,450", "1,500"),
            "沒有網路，還沒存到。你改的字還留著，連上網後再按一次儲存。",
        ).copy(online = false)
        else -> list
    }
    val base = catalogUi(T1StateId.H1)
    return base.copy(
        screen = if (id == T1StateId.CI_SETTINGS) T1Screen.Settings else T1Screen.CompanyInfo,
        companyInfo = view,
        notice = if (id == T1StateId.CI_DELETED_TOAST) {
            NoticeView("已刪除「價格」", UndoView("${COMPANY_INFO_UNDO_PREFIX}c1", "已刪除「價格」"))
        } else {
            null
        },
    )
}
