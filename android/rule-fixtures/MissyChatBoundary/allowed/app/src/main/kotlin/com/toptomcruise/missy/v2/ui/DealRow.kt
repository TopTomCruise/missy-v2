package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.deal.DealPhase

/** 階段是值；讀得到、點了回報給控制器。 */
fun DealRow(stage: DealPhase, onClick: () -> Unit) {
    if (stage == DealPhase.PROSPECT) onClick()
}
