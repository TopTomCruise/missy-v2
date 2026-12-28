package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

/**
 * 票 #508：草稿上看得到 Missy 自動加入了哪幾件待辦；每一件可單獨復原，也能一次全部復原。
 * 樣式沿用 T1DraftProgress 的「已記到商機／復原」卡；全部復原只有一顆，在歸案卡或這裡其中一邊。
 */
@Composable
internal fun DraftMissyTodoSection(
    draft: DraftView,
    online: Boolean,
    busy: Boolean,
    showUndoAll: Boolean,
    actions: T1Actions,
) {
    val autoTodos = draft.todos.filter {
        it.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED || it.autoState == TodoAutoState.TODO_AUTO_STATE_MODIFIED
    }
    val unresolved = draft.todos.filter {
        (draft.deal?.autoAssigned == true || autoTodos.isNotEmpty()) && it.state == TodoState.TODO_STATE_SUGGESTED &&
            it.autoState == TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED && it.dealLabel.isBlank()
    }
    if (autoTodos.isEmpty() && unresolved.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(bottom = MissySpacing.x16).testTag("draft-auto-todos"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        if (autoTodos.isNotEmpty()) T1Text("Missy 加入的待辦", MissyType.titleSection)
        autoTodos.forEach { todo ->
            val undoable = todo.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16)
                    .testTag("draft-auto-todo:${todo.id}"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                T1Text(todo.text, MissyType.titleRow)
                if (todo.dealLabel.isNotBlank()) {
                    Meta(
                        "歸到 ${todo.dealLabel}",
                        modifier = Modifier.testTag("draft-auto-todo-deal:${todo.id}"),
                        color = MissyColors.textSecondary,
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Meta(
                        if (undoable) "已加入待辦" else "已加入待辦 · 你改過",
                        modifier = Modifier.weight(1f),
                        color = if (undoable) MissyColors.done else MissyColors.textSecondary,
                    )
                    if (undoable) {
                        SmallPillButton(
                            "復原",
                            onClick = { actions.undoDraftTodo(draft.draftId, todo.id) },
                            modifier = Modifier.testTag("draft-auto-todo-undo:${todo.id}"),
                            enabled = online && !busy,
                        )
                    }
                }
            }
        }
        if (unresolved.isNotEmpty()) {
            T1Text("這幾件是哪個商機？", MissyType.titleSection)
            unresolved.forEach { todo ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                        .padding(MissySpacing.x16)
                        .testTag("draft-auto-unresolved:${todo.id}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    T1Text(todo.text, MissyType.titleRow)
                    Meta("先留著，還沒有歸商機")
                }
            }
        }
        if (!online) Meta("沒有網路，連上後才能復原")
        if (showUndoAll) {
            SmallPillButton(
                "全部復原",
                onClick = { actions.undoDraftAutoAll(draft.draftId) },
                modifier = Modifier.testTag("draft-auto-undo-all"),
                enabled = online && !busy,
            )
        }
    }
}
