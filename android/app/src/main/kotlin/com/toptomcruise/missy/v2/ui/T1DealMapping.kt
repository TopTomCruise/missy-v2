package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.MutationSyncUi

/** 資料層的一個商機轉成畫面用的樣子；[facts] 與 [toSync] 要看 presenter 手上的狀態，由它給。 */
internal fun dealSummaryView(
    summary: DealSummaryUi,
    facts: List<DealFactView>,
    toSync: (MutationSyncUi) -> MutationSyncView,
): DealSummaryView {
    // 稍後中的希望卡照樣列出來，但不排在待決的位置：只有它被移到其他事實後面；原地改成已確認不換位。
    val ordered = facts.filterNot { it.state == DealFactStateUi.CUSTOMER_HOPE && !it.asksNow } +
        facts.filter { it.state == DealFactStateUi.CUSTOMER_HOPE && !it.asksNow }
    return DealSummaryView(
        dealId = summary.dealId,
        shortName = summary.shortName,
        data = summary.data,
        stage = summary.stage,
        stageHistory = summary.stageHistory.asReversed().map { change ->
            DealStageChangeView(
                from = change.fromStage.toPhase(),
                to = change.toStage.toPhase(),
                atMs = change.changedAt.seconds * 1_000,
            )
        },
        facts = ordered,
        todos = summary.todos.map { todo ->
            DealTodoView(
                todoId = todo.todoId,
                text = todo.text,
                dueLabel = dueLabelOf(todo.dueDate),
                dueDate = todo.dueDate,
                done = todo.done,
                closedByUpdate = todo.closeSource != null,
                justClosedByUpdate = todo.justClosedByUpdate,
                revision = todo.revision,
                actions = todo.actions,
                sync = todo.sync?.let(toSync),
                hasWakeTime = todo.hasWakeTime,
            )
        },
    )
}
