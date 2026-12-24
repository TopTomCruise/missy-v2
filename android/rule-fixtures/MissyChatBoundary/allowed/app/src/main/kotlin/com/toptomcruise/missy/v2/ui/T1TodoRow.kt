package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability

/** 能不能按是值；讀得到、按了回報給控制器。 */
fun TodoSwipeRow(availability: TodoActionAvailability, onDone: () -> Unit) {
    if (availability.complete) onDone()
}
