package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import kotlinx.coroutines.delay

/**
 * 案子頁與草稿頁「已加入」共用的待辦列（票 #244）：
 * - 直接用 [SwipeCard]：右滑完成、左滑稍後，底下露出 done.tint 勾／sunken 時鐘與文字；未過門檻放手彈回。
 * - 同義動作照案情卡（PR #207）的位置與樣式：卡片下方靠右的「稍後」「完成」小膠囊，
 *   加上左側方框本身可點＝完成；手勢的 TalkBack 自訂動作沿用 [SwipeCard]。
 * - 動作一律呼叫既有的 [T1Actions.todo]；能不能按只問資料層給的 [TodoActionAvailability]。
 */
@Composable
internal fun TodoSwipeRow(
    todoId: String,
    text: String,
    dueLabel: String,
    state: TodoState,
    availability: TodoActionAvailability,
    sync: MutationSyncView?,
    online: Boolean,
    actions: T1Actions,
    modifier: Modifier = Modifier,
    /** 草稿頁的期限沿用原本的 TodoDue（回覆等待、已依回覆改期限）；案子頁只寫日期。 */
    dueContent: @Composable () -> Unit = { Meta(dueLabel) },
    /** 草稿頁「已加入」的列：沿用 done.tint 底與「已加入待辦」chip；案子頁照 S27 用白底方框。 */
    addedStyle: Boolean = false,
    /** 一屏只留一顆實心主鈕：第一件待辦的「完成」才實心，其餘同義按鈕用次要膠囊。 */
    primary: Boolean = false,
    initialHalf: Boolean = false,
    initialHalfRight: Boolean = false,
) {
    val hasSync = sync != null && sync.state != MutationSyncStateUi.SYNCED
    val locked = sync?.onlineAction == true || sync?.stopped == true
    val canSwipe = !locked
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }

    SwipeCard(
        rightLabel = if (canSwipe) "完成" else null,
        leftLabel = if (canSwipe) "稍後" else null,
        onRight = if (canSwipe) {
            { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE) }
        } else {
            null
        },
        onLeft = if (canSwipe) {
            { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, nextMondayAtNine()) }
        } else {
            null
        },
        rightBlocked = canSwipe && !availability.complete,
        leftBlocked = canSwipe && !availability.snooze,
        onGestureBlocked = { offlineFlash = true },
        rightIcon = Icons.Rounded.Check,
        leftIcon = TodoClockIcon,
        tag = "todo-action-swipe:$todoId",
        corner = MissyRadii.row,
        swipeEnabled = canSwipe,
        settleHalfOnRelease = false,
        initialHalf = initialHalf,
        initialHalfRight = initialHalfRight,
        description = "待辦，可右滑完成、左滑稍後；也可用下方按鈕",
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxWidth().testTag("todo-row:$todoId")) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .then(
                        if (addedStyle) {
                            Modifier.background(MissyColors.doneTint)
                        } else {
                            Modifier
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                        },
                    )
                    .padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    // 左側方框本身就是「完成」，外層保留 48dp 觸控區。
                    Box(
                        modifier = Modifier
                            .size(MissySizes.minTouch)
                            .clickable(
                                enabled = canSwipe && availability.complete,
                                role = Role.Button,
                                onClick = { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
                            )
                            .semantics { contentDescription = "完成「$text」" }
                            .testTag("todo-action:COMPLETE:$todoId:check"),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        Box(
                            Modifier
                                .padding(top = 4.dp)
                                .size(20.dp)
                                .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(6.dp)),
                        )
                    }
                    Column(
                        Modifier.weight(1f).padding(top = MissySpacing.x4),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        T1Text(text, MissyType.titleRow)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            if (addedStyle && !hasSync) {
                                Chip("已加入待辦", MissyColors.raised, MissyColors.done)
                            }
                            dueContent()
                        }
                    }
                }
                if (!locked) {
                    Row(
                        Modifier.fillMaxWidth().testTag("todo-actions:$todoId"),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallPillButton(
                            "稍後",
                            onClick = {
                                actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, nextMondayAtNine())
                            },
                            enabled = availability.snooze,
                            modifier = Modifier.testTag("todo-action:SNOOZE:$todoId"),
                        )
                        SmallPillButton(
                            "完成",
                            onClick = { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
                            filled = primary,
                            enabled = availability.complete,
                            modifier = Modifier
                                .testTag("todo-action:COMPLETE:$todoId")
                                .then(if (primary) Modifier.semantics { stateDescription = "主要動作" } else Modifier),
                        )
                    }
                }
                sync?.takeIf { it.state != MutationSyncStateUi.SYNCED }?.let { currentSync ->
                    if (currentSync.onlineAction) {
                        OnlineTodoSyncRow(currentSync, actions, Modifier.testTag("todo-sync:$todoId"))
                    } else {
                        MutationSyncBlock(
                            currentSync,
                            actions,
                            online = online,
                            activity = stoppedTodoActivity(state, currentSync),
                            discardWarning = TODO_DISCARD_WARNING,
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = offlineFlash,
                modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                OfflineFlashIcon()
            }
        }
    }
}
