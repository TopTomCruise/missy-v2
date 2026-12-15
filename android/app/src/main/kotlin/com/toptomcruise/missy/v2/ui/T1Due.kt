package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyInPlaceSwap
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/**
 * 點期限提醒進來的那一件：只有品牌、期限、完整標題、原話時間碼與「完成」。
 * 改期限／稍後／移除是後面的票，這裡只留一列右側的動作位，之後加按鈕不用重排。
 * 卡片原地換成「已完成」；4 秒復原由資料層與共用快訊負責。
 */
@Composable
fun DueScreen(ui: T1Ui, actions: T1Actions) {
    val due = ui.due ?: return
    var expanded by remember(due.todoId) { mutableStateOf(false) }
    var source by remember(due.todoId) { mutableStateOf<SourceView?>(null) }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "待辦",
                recording = ui.home.recording != null,
                onBack = actions::backHome,
                sub = true,
            )
            T1ScrollableContent(
                Modifier.padding(horizontal = MissySpacing.pageGutter),
                bottomPadding = MissySizes.actionBarClearance,
            ) {
                Meta(due.todayLabel, Modifier.padding(top = MissySpacing.x4, bottom = MissySpacing.x8))
                DueStageSwap(
                    due = due,
                    actions = actions,
                    online = ui.sync.online,
                    expanded = expanded,
                    onToggleQuote = { expanded = !expanded },
                    onSource = { source = it },
                )
            }
        }
        SourceSheet(ui, source, onDismiss = { source = null }, actions = actions)
    }
}

private enum class DueStage { Open, Done, Removed }

@Composable
private fun DueStageSwap(
    due: DueView,
    actions: T1Actions,
    online: Boolean,
    expanded: Boolean,
    onToggleQuote: () -> Unit,
    onSource: (SourceView) -> Unit,
) {
    val stage = when {
        due.removed -> DueStage.Removed
        due.done -> DueStage.Done
        else -> DueStage.Open
    }
    MissyInPlaceSwap(target = stage, modifier = Modifier.fillMaxWidth()) { target ->
        when (target) {
            DueStage.Open -> DueOpenCard(due, actions, online, expanded, onToggleQuote, onSource)
            DueStage.Done -> Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
                DueDoneCard(due, actions, online)
                if (due.nextTodoId != null) DueNextRow(due, actions)
            }
            DueStage.Removed -> DueRemovedCard(actions)
        }
    }
}

@Composable
private fun DueOpenCard(
    due: DueView,
    actions: T1Actions,
    online: Boolean,
    expanded: Boolean,
    onToggleQuote: () -> Unit,
    onSource: (SourceView) -> Unit,
) {
    val stopped = due.sync.state == MutationSyncStateUi.REJECTED
    // 沒有原話就沒有東西可展開；只有時間碼時點標題不該長出一塊空白。
    val canExpand = due.quote.isNotBlank()
    SwipeCard(
        rightLabel = if (stopped) null else "完成",
        onRight = if (stopped) null else { { actions.todo(due.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_COMPLETE) } },
        corner = MissyRadii.card,
        modifier = Modifier.testTag("due-swipe"),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("due-card-open")
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                .padding(start = MissySpacing.x16, end = MissySpacing.x12, top = MissySpacing.x12, bottom = MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                BrandMonogram("會", 28)
                Meta("這場會議")
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Chip(due.dueChip, MissyColors.sunken, MissyColors.textPrimary)
                due.dueDateLabel?.let { Meta(it) }
            }
            Row(verticalAlignment = Alignment.Top) {
                Column(
                    Modifier
                        .weight(1f)
                        .then(
                            if (canExpand) {
                                Modifier.clickable(role = Role.Button, onClick = onToggleQuote)
                            } else {
                                Modifier
                            },
                        )
                        .testTag("todo-open:${due.todoId}")
                        .padding(top = MissySpacing.x8),
                ) {
                    T1Text(due.text, MissyType.titleCard)
                }
            }
            if (due.timecode != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    TimecodeChip(due.timecode) {
                        openSource(due.sourceRef, due.timecode, due.quote, draft = null, actions = actions, onOpen = onSource)
                    }
                    Meta("原話")
                }
            }
            MutationSyncBlock(
                due.sync,
                actions,
                online = online,
                invalidInputText = "看不出是哪一天，換個說法再送。",
                activity = stoppedTodoActivity(due.state, due.sync),
                discardWarning = TODO_DISCARD_WARNING,
            )
            MissyFoldContainer(expanded = expanded && canExpand) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .testTag("due-quote")
                        .padding(top = MissySpacing.x4)
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        // sunken 底禁放 pen 藍字（DESIGN §3）；原話用 penTint 底。
                        .background(MissyColors.penTint)
                        .padding(MissySpacing.x12),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    if (due.quote.isNotBlank()) {
                        T1Text("「${due.quote}」", MissyType.body, MissyColors.pen)
                    }
                }
            }
            if (!stopped) {
                Row(
                    Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                ) {
                    SmallPillButton(
                        "完成",
                        onClick = { actions.todo(due.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
                        modifier = Modifier.testTag("due-complete"),
                        filled = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun DueDoneCard(due: DueView, actions: T1Actions, online: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("due-card-done")
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.doneTint)
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Chip("已完成", MissyColors.raised, MissyColors.done)
        T1Text(due.text, MissyType.titleCard)
        Meta("這件不會再提醒。")
        // 線上時還在 4 秒復原窗內，不是「正在送出」；只有真的待送（沒網路）才說。
        if (!online) {
            MutationSyncBlock(
                due.sync,
                actions,
                online = false,
                activity = stoppedTodoActivity(due.state, due.sync),
                discardWarning = TODO_DISCARD_WARNING,
            )
        }
        SecondaryPillButton("回下一步", onClick = actions::backHome)
    }
}

@Composable
private fun DueRemovedCard(actions: T1Actions) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("due-card-removed")
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        RowText("這件已移除")
        Meta("這件不會再提醒。")
        SecondaryPillButton("回下一步", onClick = actions::backHome)
    }
}

/** 已完成底下多一列：同一天還有幾件，點了直接到下一件。 */
@Composable
private fun DueNextRow(due: DueView, actions: T1Actions) {
    DueListRow(
        title = "還有 ${numberWithUnit(due.othersCount, "件")}今天到期",
        onClick = { due.nextTodoId?.let(actions::openTodoById) },
        modifier = Modifier.testTag("due-next"),
    )
}

/**
 * 首頁「今天到期」與單件頁「還有 N 件今天到期」共用的一列一件：
 * 整列可點、列尾 `›`。首頁多品牌字標、日期與沒送出；單件頁只有一句。
 */
@Composable
internal fun DueListRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    monogram: String? = null,
    dateLabel: String? = null,
    notSent: Boolean = false,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        monogram?.let { BrandMonogram(it, 28) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            RowText(title)
            if (dateLabel != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Chip(dateLabel, MissyColors.sunken, MissyColors.textPrimary)
                    if (notSent) Chip("沒有送出", MissyColors.raised, MissyColors.highlighterText)
                }
            }
        }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}
