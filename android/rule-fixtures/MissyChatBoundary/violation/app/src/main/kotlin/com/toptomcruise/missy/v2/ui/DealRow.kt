package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 商機列是共用元件：寫入要走控制器。 */
fun DealRow(data: MissyRepository) {
    data.createBrand("req", "週年慶") // expect: MissyChatBoundary
}
