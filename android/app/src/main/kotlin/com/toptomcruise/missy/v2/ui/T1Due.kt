package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyInPlaceSwap
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.LocalDate

/**
 * 點期限提醒進來的那一件：品牌、期限、完整標題、原話時間碼與「改期限／稍後／移除／完成」。
 * 改期限區長在同一張卡裡；送出後先等雲端讀懂，讀懂才換上新日期並標「已改好」。
 * 稍後／移除跟完成一樣先收起卡片並給 4 秒復原；等雲端回覆被拒絕時卡片回來並顯示沒有送出。
 */
@Composable
fun DueScreen(ui: T1Ui, actions: T1Actions) {
    val due = ui.due ?: return
    var expanded by rememberSaveable(due.todoId) { mutableStateOf(false) }
    var source by remember(due.todoId) { mutableStateOf<SourceView?>(null) }
    // 收合動畫期間還要用最後一次看到的內容，不然一收起就整塊變空白。
    var lastEdit by remember(due.todoId) { mutableStateOf(ui.dueEdit) }
    ui.dueEdit?.let { lastEdit = it }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "待辦",
                recording = ui.home.recording != null,
                onBack = actions::goBack,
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
                    edit = ui.dueEdit,
                    shown = lastEdit,
                )
            }
        }
        SourceSheet(ui, source, onDismiss = { source = null }, actions = actions)
    }
}

private enum class DueStage { Open, Done, Removed, Snoozed }

@Composable
private fun DueStageSwap(
    due: DueView,
    actions: T1Actions,
    online: Boolean,
    expanded: Boolean,
    onToggleQuote: () -> Unit,
    onSource: (SourceView) -> Unit,
    edit: DueEditView?,
    shown: DueEditView?,
) {
    val stage = when {
        due.removed -> DueStage.Removed
        due.done -> DueStage.Done
        due.snoozed -> DueStage.Snoozed
        else -> DueStage.Open
    }
    MissyInPlaceSwap(target = stage, modifier = Modifier.fillMaxWidth()) { target ->
        when (target) {
            DueStage.Open -> DueOpenCard(due, actions, online, expanded, onToggleQuote, onSource, edit, shown)
            DueStage.Done -> Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
                DueDoneCard(due, actions, online)
                if (due.nextTodoId != null) DueNextRow(due, actions)
            }
            DueStage.Removed -> DueRemovedCard(due, actions, online)
            DueStage.Snoozed -> DueSnoozedCard(due, actions, online)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DueOpenCard(
    due: DueView,
    actions: T1Actions,
    online: Boolean,
    expanded: Boolean,
    onToggleQuote: () -> Unit,
    onSource: (SourceView) -> Unit,
    edit: DueEditView?,
    shown: DueEditView?,
) {
    val rejected = due.sync.state == MutationSyncStateUi.REJECTED
    val phase = edit?.phase
    val done = phase == DueEditPhase.Done
    val textBusy = due.sync.textEdit && due.sync.state != MutationSyncStateUi.SYNCED
    val stopped = rejected && phase != DueEditPhase.Rejected
    val textEdit = rememberTodoTextEditor(due.todoId, due.text, due.revision, actions)
    val canOpenEdit = !stopped && !textBusy &&
        (edit == null || done) &&
        due.state != TodoState.TODO_STATE_DONE &&
        due.state != TodoState.TODO_STATE_DISMISSED
    // 編輯區開著（含送出後等待、被拒絕）或文字編輯中不給滑動；送出中的「完成」由按鈕提供。
    val canSwipe = (edit == null || done) && !textEdit.active && !textBusy
    // 票 #87：完成是連網送出；沒網路時按鈕變灰、手勢拉不動，鬆手閃一下離線圖示。
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            kotlinx.coroutines.delay(700)
            offlineFlash = false
        }
    }
    // 沒有原話就沒有東西可展開；只有時間碼時點標題不該長出一塊空白。
    val canExpand = due.quote.isNotBlank()
    val reduced = LocalMissyReducedMotion.current
    val quoteChevron by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) snap() else tween(MissyMotion.EXPAND_MILLIS, easing = MissyMotion.Easing),
        label = "dueQuoteChevron",
    )
    // 完成的滑動只問資料層那個答案；離線時留著手勢是為了顯示「拉不動」的離線提示。
    val completeSwipe = canSwipe && !stopped && (due.actions.complete || !online)
    SwipeCard(
        rightLabel = if (completeSwipe) "完成" else null,
        onRight = if (completeSwipe) {
            { actions.todo(due.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_COMPLETE) }
        } else {
            null
        },
        rightBlocked = completeSwipe && !due.actions.complete,
        onGestureBlocked = { if (!online) offlineFlash = true },
        leftLabel = if (canSwipe && !stopped) "改期限" else null,
        onLeft = if (canSwipe && !stopped) actions::openDueEdit else null,
        corner = MissyRadii.card,
        modifier = Modifier.testTag("due-swipe"),
        swipeEnabled = canSwipe,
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
            DueChipRow(due, edit)
            Row(verticalAlignment = Alignment.Top) {
                if (textEdit.active) {
                    TodoTextEditor(
                        todoId = due.todoId,
                        value = textEdit.value,
                        onValueChange = textEdit::onValueChange,
                        onDone = { textEdit.commit(due.actions.editText) },
                        doneEnabled = textEdit.doneEnabled(due.actions.editText),
                        tooLong = textEdit.tooLong,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.Top) {
                        T1Text(
                            due.text,
                            MissyType.titleCard,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = MissySizes.minTouch)
                                .then(
                                    if (canOpenEdit) {
                                        Modifier.clickable(role = Role.Button, onClick = textEdit::start)
                                    } else {
                                        Modifier
                                    },
                                )
                                .testTag("todo-open:${due.todoId}")
                                .padding(vertical = MissySpacing.x8),
                        )
                        if (canExpand) {
                            Box(
                                Modifier
                                    .size(MissySizes.minTouch)
                                    .testTag("todo-quote-toggle:${due.todoId}")
                                    .semantics { contentDescription = if (expanded) "收合原話" else "展開原話" }
                                    .clickable(role = Role.Button, onClick = onToggleQuote),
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
            // 改期限區用自己的說法；只有完成等其他變更還走共用的同步說明。
            if (edit == null || done) {
                if (due.sync.onlineAction) {
                    OnlineTodoSyncRow(due.sync, actions)
                } else {
                    MutationSyncBlock(
                        due.sync,
                        actions,
                        online = online,
                        invalidInputText = "看不出是哪一天，換個說法再送。",
                        activity = stoppedTodoActivity(due.state, due.sync, hasWakeTime = due.snoozedUntilMs != null),
                        discardWarning = TODO_DISCARD_WARNING,
                    )
                }
            }
            MissyFoldContainer(expanded = expanded && canExpand) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .testTag("due-quote")
                        .padding(top = MissySpacing.x4)
                        .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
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
            DueEditArea(due, actions, online, edit, shown, phase, stopped, textEditing = textEdit.active)
            // 沒網路時試著滑或按：只閃一下圖示，不加說明文字。
            androidx.compose.animation.AnimatedVisibility(
                visible = offlineFlash,
                modifier = Modifier.align(Alignment.End).padding(MissySpacing.x8),
                enter = androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut(),
            ) {
                OfflineFlashIcon()
            }
        }
    }
}

/** 期限 chip：一般顯示原本期限，讀懂後換成「已改好」與新日期；換的時候原地淡入。 */
@Composable
private fun DueChipRow(due: DueView, edit: DueEditView?) {
    val done = edit?.phase == DueEditPhase.Done
    // 換成「已改好」時，淡出的那一張仍要顯示換之前看到的期限，不能先跳成新日期再淡出。
    var lastChip by remember(due.todoId) { mutableStateOf(due.dueChip) }
    var lastDate by remember(due.todoId) { mutableStateOf(due.dueDateLabel) }
    if (!done) {
        lastChip = due.dueChip
        lastDate = due.dueDateLabel
    }
    MissyInPlaceSwap(target = done, modifier = Modifier.fillMaxWidth()) { changed ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            if (changed) {
                Chip("已改好", MissyColors.doneTint, MissyColors.done)
                due.dueDateIso?.let(::localDateOrNull)?.let { Meta(T1Format.date(it)) }
            } else {
                Chip(lastChip, MissyColors.sunken, MissyColors.textPrimary)
                lastDate?.let { Meta(it) }
            }
        }
    }
}

/** 改期限區：編輯／等待／被拒絕／沒網路／已改好共用同一個原地展開的位置，按鈕列也一起收合。 */
@Composable
private fun DueEditArea(
    due: DueView,
    actions: T1Actions,
    online: Boolean,
    edit: DueEditView?,
    shown: DueEditView?,
    phase: DueEditPhase?,
    stopped: Boolean,
    textEditing: Boolean = false,
) {
    MissyFoldContainer(expanded = edit != null) {
        MissyInPlaceSwap(target = phase) { target ->
            val view = shown ?: return@MissyInPlaceSwap
            when (target) {
                null -> Unit
                DueEditPhase.Done -> {
                    val date = due.dueDateIso?.let(::localDateOrNull)
                    DueNotice(
                        tag = "due-changed",
                        tint = MissyColors.doneTint,
                        title = date?.let { "Missy 讀成 ${T1Format.date(it)}" } ?: "Missy 已經讀懂新的期限",
                        lines = if (date != null && due.remindAgain) {
                            listOf("${T1Format.monthDay(date)}早上再提醒你一次。")
                        } else {
                            emptyList()
                        },
                    )
                }
                DueEditPhase.Waiting -> DueNotice(
                    tag = "due-waiting",
                    tint = MissyColors.missyTint,
                    title = "Missy 正在讀懂你說的期限",
                    lines = listOf(
                        if (view.text in quickOptionLabels(due)) "你選的：${view.text}" else "你打的：${view.text}",
                        if (online) "正在送出" else "已記在手機，連上網就送出",
                    ),
                )
                else -> DueEditorBlock(due, view, actions)
            }
        }
    }
    // 一張卡同一時間只讓一筆改動在路上：等待、被拒絕或文字編輯中，只處理那一筆，其他動作與滑動都收起。
    val textBusy = due.sync.textEdit && due.sync.state != MutationSyncStateUi.SYNCED
    val showActions = (edit == null || phase == DueEditPhase.Done) && !stopped && !textEditing && !textBusy
    MissyFoldContainer(expanded = showActions) {
        DueActions(due, actions)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DueEditorBlock(due: DueView, edit: DueEditView, actions: T1Actions) {
    // 版本衝突只能重送原本的內容；快捷日期會換掉文字，這裡不給，免得按了跟送出的不一致。
    val conflict = edit.phase == DueEditPhase.Rejected && edit.rejection == MutationRejectionUi.VERSION_CONFLICT
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("due-edit")
            .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            T1Text("改期限", MissyType.titleRow)
            T1IconButton("關閉", actions::closeDueEdit) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
            }
        }
        if (!conflict) {
            FlowRow(
                Modifier.fillMaxWidth().testTag("due-quick"),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                quickOptionLabels(due).forEachIndexed { index, label ->
                    SmallPillButton(
                        label,
                        onClick = {
                            actions.setDueText(label)
                            actions.submitDue()
                        },
                        modifier = Modifier.testTag("todo-action:REPLY:due-quick:$index"),
                        // 沒網路時送出鈕與快捷日期一起變灰（連網送出，不排待送）。
                        enabled = due.actions.reply,
                    )
                }
            }
        }
        Meta("或自己打")
        T1Input(
            value = edit.text,
            onValueChange = if (conflict) ({}) else actions::setDueText,
            modifier = Modifier.testTag("due-input"),
            placeholder = "例如：延兩天、12/20",
            readOnly = conflict,
            action = {
                ReplySendButton(
                    enabled = edit.text.isNotBlank() && due.actions.reply,
                    onClick = actions::submitDue,
                    modifier = Modifier.testTag("todo-action:REPLY:due-send"),
                )
            },
        )
        val offline = edit.phase == DueEditPhase.Offline
        val message = when (edit.phase) {
            DueEditPhase.Rejected -> rejectionMessage(edit.rejection, "我還看不出是哪一天", canRetry = conflict)
            DueEditPhase.Offline -> "現在沒有網路"
            else -> null
        }
        if (message != null) {
            DueNotice(
                tag = if (offline) "due-offline" else "due-rejected",
                tint = MissyColors.highlighterTint,
                title = message,
                lines = when {
                    offline -> listOf("你打的字先留著，連上網路再按送出。")
                    edit.rejection == MutationRejectionUi.INVALID_INPUT -> listOf("你打的字先留著，換個說法，或直接選一天。")
                    // × 等於放棄整個同步實體還沒送出的修改：先講清楚會丟掉什麼。
                    else -> listOf(TODO_DISCARD_WARNING)
                },
                outlined = offline,
            )
        }
    }
}

/** 改期限區的原地說明：等待、沒網路、被拒絕、已改好共用一個框。 */
@Composable
private fun DueNotice(
    tag: String,
    tint: Color,
    title: String,
    lines: List<String>,
    outlined: Boolean = false,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
            .then(
                if (outlined) {
                    Modifier
                        .background(MissyColors.raised)
                        .border(
                            MissyBorders.glass,
                            MissyColors.borderSubtle,
                            RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)),
                        )
                } else {
                    Modifier.background(tint)
                },
            )
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Body(title)
        lines.forEach { Meta(it) }
    }
}

/** 卡片右下角的動作列：只有沒有其他改動在路上、或已經改好時才出現。 */
@Composable
private fun DueActions(due: DueView, actions: T1Actions) {
    Row(
        Modifier.fillMaxWidth().padding(top = MissySpacing.x4).testTag("due-actions"),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
    ) {
        SmallPillButton("改期限", onClick = actions::openDueEdit, modifier = Modifier.testTag("due-change"))
        SmallPillButton(
            "稍後",
            onClick = {
                actions.todo(due.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_SNOOZE, nextMondayAtNine())
            },
            modifier = Modifier.testTag("todo-action:SNOOZE:due"),
            enabled = due.actions.snooze,
        )
        SmallPillButton(
            "移除",
            onClick = { actions.todo(due.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REMOVE) },
            modifier = Modifier.testTag("todo-action:REMOVE:due"),
            enabled = due.actions.remove,
        )
        SmallPillButton(
            "完成",
            onClick = { actions.todo(due.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
            modifier = Modifier.testTag("todo-action:COMPLETE:due"),
            filled = true,
            enabled = due.actions.complete,
        )
    }
}

private fun quickOptionLabels(due: DueView): List<String> {
    val today = localDateOrNull(due.todayIso) ?: return emptyList()
    return DueQuickDates.options(today, due.dueDateIso?.let(::localDateOrNull)).map { it.label }
}

private fun localDateOrNull(raw: String): LocalDate? = runCatching { LocalDate.parse(raw) }.getOrNull()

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
        // 連網送出中只寫一行；被拒回到原本狀態後這張卡就換回開著的卡，不會停在這裡。
        if (due.sync.onlineAction) {
            OnlineTodoSyncRow(due.sync, actions)
        } else if (!online) {
            // 離線的舊筆還在佇列等送：照佇列的方式說明白。
            MutationSyncBlock(
                due.sync,
                actions,
                online = false,
                activity = stoppedTodoActivity(due.state, due.sync, hasWakeTime = due.snoozedUntilMs != null),
                discardWarning = TODO_DISCARD_WARNING,
            )
        }
        SecondaryPillButton("回下一步", onClick = actions::backHome)
    }
}

@Composable
private fun DueRemovedCard(due: DueView, actions: T1Actions, online: Boolean) {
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
        if (due.sync.onlineAction) {
            OnlineTodoSyncRow(due.sync, actions)
        } else if (!online) {
            // 跟完成一樣：離線的舊筆還在佇列等送，照佇列的方式說明白。
            MutationSyncBlock(
                due.sync,
                actions,
                online = false,
                activity = stoppedTodoActivity(due.state, due.sync, hasWakeTime = due.snoozedUntilMs != null),
                discardWarning = TODO_DISCARD_WARNING,
            )
        }
        SecondaryPillButton("回下一步", onClick = actions::backHome)
    }
}

/** 按稍後：卡片原地收起，寫清楚什麼時候再出現；4 秒內復原回到原本那張卡。 */
@Composable
private fun DueSnoozedCard(due: DueView, actions: T1Actions, online: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("due-card-snoozed")
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        RowText("已移到稍後")
        T1Text(due.text, MissyType.titleCard)
        Meta(due.snoozedUntilMs?.let { "${snoozeLabel(it)} 再出現。" } ?: "時間到會再出現。")
        if (due.sync.onlineAction) {
            OnlineTodoSyncRow(due.sync, actions)
        } else if (!online) {
            MutationSyncBlock(
                due.sync,
                actions,
                online = false,
                activity = stoppedTodoActivity(due.state, due.sync, hasWakeTime = due.snoozedUntilMs != null),
                discardWarning = TODO_DISCARD_WARNING,
            )
        }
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
