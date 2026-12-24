package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.net.ProtoJson

/** 舊版寫入佇列裡的待辦動作是哪一種。 */
internal fun LegacyWrite.todoActionKind(): TodoActionKind? = if (route != MutationRoute.TODO_ACTION) {
    null
} else {
    runCatching { TodoAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().kind }.getOrNull()
}

/** 佇列那一筆是不是「完成」；同一實體的改期限、移除、稍後都不算。 */
internal fun LegacyWrite.isComplete(): Boolean = todoActionKind() == TodoActionKind.TODO_ACTION_KIND_COMPLETE

internal fun LegacyWrite.isRemove(): Boolean = todoActionKind() == TodoActionKind.TODO_ACTION_KIND_REMOVE

internal fun LegacyWrite.isSnooze(): Boolean = todoActionKind() == TodoActionKind.TODO_ACTION_KIND_SNOOZE

/** 已確認內容（preimage）原本是不是已加入；用來分辨首頁要接回的拒絕。 */
internal fun LegacyWrite.preimageTodoState(): TodoState? = runCatching {
    TodoCard.newBuilder().also { ProtoJson.parseInto(preImageJson, it) }.build().state
}.getOrNull()
