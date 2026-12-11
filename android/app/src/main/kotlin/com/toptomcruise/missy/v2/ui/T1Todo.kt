package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
fun TodoTab(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    val visible = draft.todos.filter { todo ->
        todo.id !in session.removed &&
            todo.id !in session.later &&
            todo.state != TodoState.TODO_STATE_DISMISSED &&
            todo.state != TodoState.TODO_STATE_SNOOZED
    }
    if (visible.isEmpty()) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = MissySpacing.x24)
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                .padding(MissySpacing.x20),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            RowText("這場的待辦卡都處理好了")
            SecondaryPillButton("回下一步", onClick = actions::backHome)
        }
        return
    }
    val firstOpen = visible.firstOrNull { it.state != TodoState.TODO_STATE_ADDED }
    visible.forEach { todo ->
        val added = todo.state == TodoState.TODO_STATE_ADDED || todo.id in session.added
        if (added) {
            AddedTodoRow(todo, session)
        } else {
            TodoCard(
                todo = todo,
                primary = todo.id == firstOpen?.id,
                ui = ui,
                draft = draft,
                session = session,
                actions = actions,
                initialHalf = session.half && todo.id == visible.firstOrNull()?.id,
            )
        }
        Spacer(Modifier.height(MissySpacing.x12))
    }
}

@Composable
private fun TodoCard(
    todo: TodoView,
    primary: Boolean,
    ui: T1Ui,
    draft: DraftView,
    session: DraftSession,
    actions: T1Actions,
    initialHalf: Boolean,
) {
    val due = session.todoDueOverride[todo.id] ?: todo.dueLabel
    val duePending = todo.dueState == TodoDueState.TODO_DUE_STATE_PENDING && session.todoDueOverride[todo.id] == null
    fun add() {
        actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_ADD)
        session.added = session.added + todo.id
        session.notice = NoticeView("已加入待辦")
    }
    fun snooze() {
        val target = nextMondayAtNine()
        val id = actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_SNOOZE, target)
        session.later = session.later + todo.id
        session.localUndo = {
            session.later = session.later - todo.id
            id?.let { actions.undo(it) }
            session.localUndo = null
        }
        session.notice = NoticeView(
            "已移到稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${snoozeLabel(target)} 再出現",
            id?.let { UndoView(it, "已移到稍後") },
        )
    }
    fun remove() {
        val id = actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        session.removed = session.removed + todo.id
        session.localUndo = {
            session.removed = session.removed - todo.id
            id?.let { actions.undo(it) }
            session.localUndo = null
        }
        session.notice = NoticeView(
            "已移除這張待辦卡",
            id?.let { UndoView(it, "已移除這張待辦卡") },
            reasons = listOf("已私下處理", "時機太早", "以後別推這類"),
        )
    }
    SwipeCard(
        rightLabel = "加入待辦",
        leftLabel = "稍後",
        onRight = ::add,
        onLeft = ::snooze,
        onLongPress = {
            session.moreKind = "todo"
            session.moreId = todo.id
            session.sheet = SheetKind.More
        },
        corner = MissyRadii.row,
        initialHalf = initialHalf,
    ) {
        Box {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                    .padding(start = MissySpacing.x16, end = MissySpacing.x12, top = MissySpacing.x12, bottom = MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Column(
                        Modifier
                            .weight(1f)
                            .clickable(role = Role.Button) {
                                session.todoExpanded = if (todo.id in session.todoExpanded) {
                                    session.todoExpanded - todo.id
                                } else {
                                    session.todoExpanded + todo.id
                                }
                            }
                            .padding(top = MissySpacing.x8),
                    ) {
                        RowText(todo.text)
                    }
                    T1MoreIcon(onClick = {
                        session.moreKind = "todo"
                        session.moreId = todo.id
                        session.sheet = SheetKind.More
                    })
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    T1Text(
                        due,
                        MissyType.meta,
                        if (duePending) MissyColors.highlighterText else MissyColors.textSecondary,
                    )
                    todo.timecode?.let { TimecodeChip(it) { openSource(todo.sourceRef, it, todo.quote, draft, session, actions) } }
                }
                if (session.todoDueOverride[todo.id] != null) {
                    T1Text("已依你的回覆改期限", MissyType.meta)
                }
                if (todo.id in session.todoExpanded) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MissyRadii.compactMin))
                            .background(MissyColors.sunken)
                            .padding(MissySpacing.x12),
                    ) {
                        T1Text("「${todo.quote}」", MissyType.body, MissyColors.pen)
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                ) {
                    SmallPillButton("稍後", onClick = ::snooze)
                    SmallPillButton("移除", onClick = ::remove)
                    SmallPillButton("加入待辦", onClick = ::add, filled = primary)
                }
            }
            if (session.stamp == todo.id) {
                Box(
                    Modifier
                        .matchParentSize()
                        .clip(RoundedCornerShape(MissyRadii.row))
                        .background(MissyColors.raised.copy(alpha = 0.78f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .border(2.dp, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.chip))
                            .background(MissyColors.raised, RoundedCornerShape(MissyRadii.chip))
                            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4),
                    ) { T1Text("已收掉", MissyType.titleRow) }
                }
            }
        }
    }
    if (todo.id !in session.added && todo.id !in session.removed) {
        if (todo.acceptsInput && todo.dueState == TodoDueState.TODO_DUE_STATE_PENDING) {
            if (session.other == todo.id) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = MissySpacing.x8)
                        .clip(RoundedCornerShape(MissyRadii.card))
                        .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .padding(MissySpacing.x12),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    T1Input(
                        value = session.otherText,
                        onValueChange = { session.otherText = it },
                        placeholder = "跟 Missy 說怎麼改",
                        modifier = Modifier.weight(1f),
                    )
                    val enabled = session.otherText.isNotBlank()
                    Box(
                        Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(if (enabled) MissyColors.textPrimary else MissyColors.sunken)
                            .clickable(enabled = enabled, role = Role.Button) {
                                actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = session.otherText.trim())
                                session.todoDueOverride = session.todoDueOverride + (todo.id to "已送出，等 Missy 確認期限")
                                session.other = null
                                session.otherText = ""
                            },
                        contentAlignment = Alignment.Center,
                    ) { T1Text("送出", MissyType.micro, if (enabled) MissyColors.textInverse else MissyColors.textSecondary) }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(top = MissySpacing.x4, start = MissySpacing.x4),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    todo.quickReplies.forEach { reply ->
                        SmallPillButton(reply, onClick = {
                            val label = when (reply) {
                                "這週五前" -> T1Format.date(dayAtNine(DayOfWeek.FRIDAY)) + " 前"
                                "下週一前" -> T1Format.date(nextMondayAtNine()) + " 前"
                                else -> reply
                            }
                            actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = reply)
                            session.todoDueOverride = session.todoDueOverride + (todo.id to label)
                            session.notice = NoticeView("已送出「$reply」")
                        })
                    }
                    SmallPillButton("其他", onClick = { session.other = todo.id })
                }
            }
        }
    }
}

@Composable
private fun AddedTodoRow(todo: TodoView, session: DraftSession) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.doneTint)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        RowText(todo.text)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Chip("已加入待辦", MissyColors.raised, MissyColors.done)
            Meta(session.todoDueOverride[todo.id] ?: todo.dueLabel, color = MissyColors.done)
        }
    }
}

fun nextMondayAtNine(): Long {
    val today = LocalDate.now()
    val days = ((DayOfWeek.MONDAY.value - today.dayOfWeek.value + 7) % 7).let { if (it == 0) 7 else it }
    return ZonedDateTime.of(today.plusDays(days.toLong()), LocalTime.of(9, 0), ZoneId.systemDefault())
        .toInstant().toEpochMilli()
}

fun dayAtNine(day: DayOfWeek): Long {
    val today = LocalDate.now()
    val days = ((day.value - today.dayOfWeek.value + 7) % 7)
    return ZonedDateTime.of(today.plusDays(days.toLong()), LocalTime.of(9, 0), ZoneId.systemDefault())
        .toInstant().toEpochMilli()
}

fun snoozeLabel(ms: Long): String = T1Format.date(ms) + " " + T1Format.clock(ms)
