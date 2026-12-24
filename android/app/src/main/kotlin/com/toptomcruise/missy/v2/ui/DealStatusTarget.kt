package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.BrandDealGroupUi

/**
 * 票 #420：對話指了哪一個商機就直接開那一個的更新狀況；沒指、或手機上沒有那一個就讓他挑。
 * 回 false＝還沒有任何商機可以更新。
 */
internal fun updateStatusFor(
    groups: List<BrandDealGroupUi>,
    dealId: String,
    open: (brandId: String, dealId: String) -> Unit,
    choose: () -> Unit,
): Boolean {
    val brand = groups.firstOrNull { group -> group.deals.any { it.dealId == dealId } }
    if (brand != null) open(brand.brandId, dealId) else if (groups.isNotEmpty()) choose()
    return groups.isNotEmpty()
}
