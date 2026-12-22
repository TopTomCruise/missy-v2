package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
fun TodoTab(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    // 待辦件數放在內容標題，不放進分頁標籤，分頁寬度才不會跟著件數變。
    T1Text(
        "待辦 ${draft.openTodoIds().size}",
        MissyType.titleSection,
        modifier = Modifier
            .padding(bottom = MissySpacing.x12)
            .testTag("todo-count"),
    )
    // 停住的待辦不論本機已加入、稍後或移除都要看得到，才有地方重試或放棄。
    val stopped = draft.stoppedTodoIds()
    val visible = draft.todos.filter { todo ->
        todo.id in stopped ||
            (todo.state != TodoState.TODO_STATE_DISMISSED &&
                todo.state != TodoState.TODO_STATE_SNOOZED &&
                todo.state != TodoState.TODO_STATE_DONE)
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
            com.toptomcruise.missy.v2.designsystem.SecondaryPillButton("回下一步", onClick = actions::backHome)
        }
        return
    }
    val firstOpen = visible.firstOrNull { it.state != TodoState.TODO_STATE_ADDED }
    // 收掉一張卡時留在原地收合 320ms，下面的卡才補得上來，不是瞬間跳位。
    val visibleIds = visible.map { it.id }.toSet()
    val known = remember { mutableStateMapOf<String, TodoView>() }
    visible.forEach { known[it.id] = it }
    val order = visible.map { it.id } + known.keys.filter { it !in visibleIds }
    order.forEach { id ->
        val todo = known[id] ?: return@forEach
        key(id) {
            val gone = id !in visibleIds
            val visibility = remember { MutableTransitionState(true) }
            visibility.targetState = !gone
            LaunchedEffect(visibility.isIdle) {
                if (visibility.isIdle && !visibility.currentState) {
                    known.remove(id)
                }
            }
            AnimatedVisibility(
                visibleState = visibility,
                exit = shrinkVertically(
                    tween(MissyMotion.ROW_COLLAPSE_MILLIS, easing = MissyMotion.Easing),
                ) + fadeOut(tween(MissyMotion.ROW_COLLAPSE_MILLIS)),
            ) {
                Column {
                    if (todo.state == TodoState.TODO_STATE_ADDED) {
                        // 票 #244：草稿頁「已加入」跟案子頁共用同一個列元件與手勢。
                        TodoSwipeRow(
                            todoId = todo.id,
                            text = todo.text,
                            revision = todo.revision,
                            dueLabel = todo.dueLabel,
                            state = todo.state,
                            hasWakeTime = todo.snoozedUntil != null,
                            availability = todo.actions,
                            sync = draft.todoSync[todo.id] ?: MutationSyncView.Synced,
                            online = ui.sync.online,
                            actions = actions,
                            dueContent = { TodoDue(todo, draft.todoSync[todo.id] ?: MutationSyncView.Synced) },
                            addedStyle = true,
                            initialHalf = session.half && todo.id == visible.firstOrNull()?.id,
                        )
                    } else {
                        TodoCard(
                            todo = todo,
                            primary = todo.id == firstOpen?.id,
                            ui = ui,
                            draft = draft,
                            session = session,
                            actions = actions,
                            initialHalf = session.half && todo.id == visible.firstOrNull()?.id,
                            nudgeKey = if (todo.id == firstOpen?.id) TODO_NUDGE_KEY else null,
                        )
                    }
                    Spacer(Modifier.height(MissySpacing.x12))
                }
            }
        }
    }
}

/**
 * 期限只從資料層來：待辦回覆還沒生效時顯示「等 Missy 確認期限」；
 * 資料層標成 AGENT_FROM_USER_REPLY 才說「已依你的回覆改期限」。
 */
@Composable
internal fun TodoDue(todo: TodoView, sync: MutationSyncView, modifier: Modifier = Modifier) {
    val waitingForReply = todo.dueState == TodoDueState.TODO_DUE_STATE_PENDING &&
        sync.state == MutationSyncStateUi.WAITING &&
        sync.replyText != null
    val fromReply = todo.dueSource == TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        when {
            waitingForReply -> Meta("等 Missy 確認期限")
            fromReply -> Box(
                Modifier
                    .clip(RoundedCornerShape(MissyRadii.chip))
                    .background(MissyColors.missyTint)
                    .padding(horizontal = MissySpacing.x8, vertical = 3.dp),
            ) {
                T1Text(todo.dueLabel, MissyType.meta, MissyColors.textPrimary)
            }
            else -> Meta(
                todo.dueLabel,
                color = if (todo.dueState == TodoDueState.TODO_DUE_STATE_PENDING) MissyColors.highlighterText else MissyColors.textSecondary,
            )
        }
        if (fromReply && !waitingForReply) {
            Meta("已依你的回覆改期限")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TodoCard(
    todo: TodoView,
    primary: Boolean,
    ui: T1Ui,
    draft: DraftView,
    session: DraftSession,
    actions: T1Actions,
    initialHalf: Boolean,
    nudgeKey: String?,
) {
    val sync = draft.todoSync[todo.id] ?: MutationSyncView.Synced
    val stopped = sync.stopped
    // 票 #87：三個狀態動作連網送出；送出中或被拒時整張卡先鎖住，只留重試圖示。
    val online = ui.sync.online
    val onlineBusy = sync.onlineAction
    val textBusy = sync.textEdit && sync.state != MutationSyncStateUi.SYNCED
    val locked = stopped || onlineBusy || textBusy
    // 三個狀態動作亮不亮只問資料層那一個答案；不在這裡另外拼 online／queuedBusy。
    val canSnooze = todo.actions.snooze
    val canRemove = todo.actions.remove
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            kotlinx.coroutines.delay(700)
            offlineFlash = false
        }
    }
    val quoteOpen = todo.id in session.todoExpanded
    val reduced = LocalMissyReducedMotion.current
    val quoteChevron by animateFloatAsState(
        targetValue = if (quoteOpen) 180f else 0f,
        animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(MissyMotion.EXPAND_MILLIS, easing = MissyMotion.Easing),
        label = "todoQuoteChevron",
    )
    val textEdit = rememberTodoTextEditor(todo.id, todo.text, todo.revision, actions)
    val canOpenEdit = todo.state != TodoState.TODO_STATE_DONE &&
        todo.state != TodoState.TODO_STATE_DISMISSED &&
        !stopped &&
        !textBusy
    val canSwipe = !locked && !textEdit.active
    val keptReply = sync.replyText ?: session.replyDraft[todo.id]
    LaunchedEffect(sync.state, keptReply, sync.clientMutationId) {
        if (sync.state == MutationSyncStateUi.REJECTED && keptReply != null && session.other == null) {
            session.other = todo.id
            session.otherText = keptReply
        }
    }
    fun sendReply(text: String): String? {
        val id = actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = text)
        if (id != null) session.replyDraft = session.replyDraft + (todo.id to text)
        return id
    }
    fun add() {
        val id = actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_ADD)
        if (id != null) session.notice = NoticeView("已加入待辦")
    }
    fun snooze() {
        val target = nextMondayAtNine()
        val id = actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_SNOOZE, target)
        if (id == null) return
        session.localUndo = {
            actions.undo(id)
            session.localUndo = null
        }
        session.notice = NoticeView(
            "已移到稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${snoozeLabel(target)} 再出現",
            UndoView(id, "已移到稍後"),
        )
    }
    fun remove() {
        val id = actions.todo(todo.id, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        if (id == null) return
        session.localUndo = {
            actions.undo(id)
            session.localUndo = null
        }
        session.notice = NoticeView(
            "已移除這張待辦卡",
            UndoView(id, "已移除這張待辦卡"),
            reasons = TODO_REMOVAL_REASON_LABELS,
        )
    }
    SwipeCard(
        rightLabel = if (canSwipe) "加入待辦" else null,
        leftLabel = if (canSwipe && (canSnooze || !online)) "稍後" else null,
        onRight = if (canSwipe) ::add else null,
        // 沒網路時左滑也要接得住（票 #99）：手勢掛著才擋得下來、閃得出離線圖示。
        onLeft = if (canSwipe && (canSnooze || !online)) ::snooze else null,
        // 票 #108：加入也是連網送出。沒網路時手勢拉不動、鬆手回彈、右上角閃一下離線圖示。
        rightBlocked = canSwipe && !todo.actions.add,
        // 沒網路時手勢拉不動、鬆手回彈，右上角閃一下離線圖示；不進離線佇列。
        leftBlocked = canSwipe && !online,
        // 手勢與 TalkBack 自訂動作是同一個入口：同一個標記列舉，按得到就要跟資料層同一個答案。
        tag = "todo-action-swipe:${todo.id}",
        onGestureBlocked = { offlineFlash = true },
        corner = MissyRadii.row,
        initialHalf = initialHalf,
        swipeEnabled = canSwipe,
        nudgeKey = nudgeKey,
        nudgeSeen = { nudgeKey != null && actions.todoNudgeSeen(nudgeKey) },
        onNudgePlayed = { if (nudgeKey != null) actions.markTodoNudgeSeen(nudgeKey) },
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
                    if (textEdit.active) {
                        TodoTextEditor(
                            todoId = todo.id,
                            value = textEdit.value,
                            onValueChange = textEdit::onValueChange,
                            onDone = { textEdit.commit(todo.actions.editText) },
                            doneEnabled = textEdit.doneEnabled(todo.actions.editText),
                            tooLong = textEdit.tooLong,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.Top) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = MissySizes.minTouch)
                                    .then(
                                        if (canOpenEdit) {
                                            Modifier.clickable(role = Role.Button, onClick = textEdit::start)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .testTag("todo-open:${todo.id}"),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                RowText(todo.text)
                            }
                            Box(
                                Modifier
                                    .size(MissySizes.minTouch)
                                    .testTag("todo-quote-toggle:${todo.id}")
                                    .semantics { contentDescription = if (quoteOpen) "收合原話" else "展開原話" }
                                    .clickable(role = Role.Button) {
                                        session.todoExpanded = if (todo.id in session.todoExpanded) {
                                            session.todoExpanded - todo.id
                                        } else {
                                            session.todoExpanded + todo.id
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = MissyColors.iconMuted,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .graphicsLayer { rotationZ = quoteChevron },
                                )
                            }
                        }
                    }
                    if (!locked && !textEdit.active) {
                        T1MoreIcon(onClick = {
                            session.moreKind = "todo"
                            session.moreId = todo.id
                            session.sheet = SheetKind.More
                        })
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    TodoDue(todo, sync)
                }
                if (onlineBusy) {
                    OnlineTodoSyncRow(sync, actions)
                } else {
                    MutationSyncBlock(
                        sync,
                        actions,
                        online = online,
                        invalidInputText = "看不出是哪一天，換個說法再送。",
                        activity = stoppedTodoActivity(todo, sync),
                        discardWarning = TODO_DISCARD_WARNING,
                        onDiscard = {
                            session.other = null
                            session.otherText = ""
                            session.replyDraft = session.replyDraft - todo.id
                        },
                    )
                }
                MissyFoldContainer(expanded = todo.id in session.todoExpanded) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .testTag("todo-quote")
                            .clip(RoundedCornerShape(concentricRadius(MissyRadii.row, MissySpacing.x12)))
                            // sunken 底禁放 pen 藍字（DESIGN §3）；原話用 penTint 底。
                            .background(MissyColors.penTint)
                            .padding(MissySpacing.x12),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        if (draft?.remoteOnly != true) {
                            todo.timecode?.let {
                                TimecodeChip(it) { openSource(todo.sourceRef, it, todo.quote, draft, session, actions) }
                            }
                        }
                        if (todo.quote.isNotBlank()) {
                            T1Text("「${todo.quote}」", MissyType.body, MissyColors.pen)
                        }
                    }
                }
                if (!locked && !textEdit.active) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                    ) {
                        SmallPillButton(
                            "稍後",
                            onClick = ::snooze,
                            modifier = Modifier.testTag("todo-action:SNOOZE:${todo.id}:card"),
                            enabled = canSnooze,
                        )
                        SmallPillButton(
                            "移除",
                            onClick = ::remove,
                            modifier = Modifier.testTag("todo-action:REMOVE:${todo.id}:card"),
                            enabled = canRemove,
                        )
                        SmallPillButton(
                            "加入待辦",
                            onClick = ::add,
                            modifier = Modifier.testTag("todo-action:ADD:${todo.id}:card"),
                            filled = primary,
                            enabled = todo.actions.add,
                        )
                    }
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
            // 沒網路時試著滑：只閃一下圖示，不加說明文字。
            androidx.compose.animation.AnimatedVisibility(
                visible = offlineFlash,
                modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                enter = androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut(),
            ) {
                OfflineFlashIcon()
            }
        }
    }
    if (!stopped && todo.state != TodoState.TODO_STATE_ADDED) {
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
                    val enabled = session.otherText.isNotBlank() && todo.actions.reply
                    ReplySendButton(
                        enabled = enabled,
                        onClick = {
                            if (sendReply(session.otherText.trim()) != null) {
                                session.other = null
                                session.otherText = ""
                            }
                        },
                    )
                }
            } else {
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = MissySpacing.x4, start = MissySpacing.x4),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    todo.quickReplies.forEachIndexed { index, reply ->
                        SmallPillButton(
                            reply,
                            onClick = { sendReply(reply) },
                            modifier = Modifier.testTag("todo-action:REPLY:${todo.id}:quick:$index"),
                            // 票 #108 退修：回覆等待中／沒網路時，這一列跟送出鈕一樣要變灰。
                            enabled = todo.actions.reply,
                        )
                    }
                    SmallPillButton("其他", onClick = { session.other = todo.id })
                }
            }
        }
    }
}

internal const val TODO_DISCARD_WARNING = "放棄會丟掉這張待辦所有還沒送出的修改。"

/** 被拒絕時說清楚剛才做的是哪個動作；只看本機狀態，不另外解析佇列內容。 */
internal fun stoppedTodoActivity(todo: TodoView, sync: MutationSyncView): String? =
    stoppedTodoActivity(todo.state, sync, hasWakeTime = todo.snoozedUntil != null)

/** 單件頁與草稿頁共用同一句；不要兩邊各寫一份，才不會一邊說完成、一邊說改期限。 */
internal fun stoppedTodoActivity(state: TodoState, sync: MutationSyncView, hasWakeTime: Boolean): String? {
    if (sync.state != MutationSyncStateUi.REJECTED) return null
    return when {
        sync.replyText != null -> "你回了這件待辦的期限，還沒送出。"
        sync.textEdit -> "你改了這件待辦的內容，還沒送出。"
        // 已加入的稍後不換狀態，靠喚回時間認出來。
        state == TodoState.TODO_STATE_SNOOZED || (state == TodoState.TODO_STATE_ADDED && hasWakeTime) ->
            "你把這件待辦改成稍後，還沒送出。"
        state == TodoState.TODO_STATE_ADDED -> "你加入了這件待辦，還沒送出。"
        state == TodoState.TODO_STATE_DISMISSED -> "你移除了這件待辦，還沒送出。"
        state == TodoState.TODO_STATE_DONE -> "你完成了這件待辦，還沒送出。"
        else -> "你改了這件待辦的期限，還沒送出。"
    }
}

fun nextMondayAtNine(): Long {
    val today = LocalDate.now()
    val days = ((DayOfWeek.MONDAY.value - today.dayOfWeek.value + 7) % 7).let { if (it == 0) 7 else it }
    return ZonedDateTime.of(today.plusDays(days.toLong()), LocalTime.of(9, 0), ZoneId.systemDefault())
        .toInstant().toEpochMilli()
}

fun snoozeLabel(ms: Long): String = T1Format.date(ms) + " " + T1Format.clock(ms)
