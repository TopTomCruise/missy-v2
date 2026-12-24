package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 待辦列是共用元件：寫入要走控制器。 */
fun TodoSwipeRow(data: MissyRepository) {
    data.createBrand("req", "寄報價") // expect: MissyChatBoundary
}
