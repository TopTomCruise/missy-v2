package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyItemPager
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.missyImeRoom

/** 票 #224：更新狀況的輸入面板、整理中卡片與建議預覽卡（逐項處理在 B）。 */

@Composable
internal fun StatusUpdateComposeScreen(ui: T1Ui, actions: T1Actions) {
    val compose = ui.statusCompose ?: return
    BackHandler(enabled = !compose.leaveConfirm) { actions.requestLeaveStatusUpdate() }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar("更新狀況", ui.home.recording != null, onBack = actions::requestLeaveStatusUpdate, sub = true)
            Column(Modifier.fillMaxSize().missyImeRoom()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmallPillButton("貼上", onClick = actions::pasteStatusUpdate, modifier = Modifier.testTag("status-paste"))
                    }
                    if (compose.alert != StatusUpdateAlertUi.NONE) StatusUpdateAlertBanner(compose.alert)
                    StatusUpdateTextField(compose.text, actions::setStatusUpdateText, Modifier.fillMaxWidth().weight(1f))
                }
                Box(Modifier.fillMaxWidth().background(MissyColors.canvas).padding(MissySpacing.pageGutter)) {
                    val retry = compose.alert == StatusUpdateAlertUi.OFFLINE ||
                        compose.alert == StatusUpdateAlertUi.FAILED || compose.alert == StatusUpdateAlertUi.EXPIRED
                    PrimaryPillButton(
                        text = if (retry) "重試" else "送出",
                        onClick = actions::submitStatusUpdate,
                        enabled = compose.text.isNotBlank(),
                        fill = true,
                        modifier = Modifier.fillMaxWidth().testTag("status-submit"),
                    )
                }
            }
        }
        if (compose.leaveConfirm) {
            MissyBottomSheet(
                title = "要放棄這段內容嗎？",
                onDismissRequest = actions::keepEditingStatusUpdate,
                actions = {
                    SmallPillButton("放棄內容", onClick = actions::discardStatusUpdate, modifier = Modifier.testTag("status-discard"))
                    PrimaryPillButton("繼續編輯", onClick = actions::keepEditingStatusUpdate, modifier = Modifier.testTag("status-keep"))
                },
            ) { Body("內容還沒送出，離開後不會保留。") }
        }
    }
}

@Composable
private fun StatusUpdateTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focusRequester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    val shape = RoundedCornerShape(MissyRadii.card)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .heightIn(min = 120.dp)
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.emphasis, if (focused) MissyColors.textPrimary else MissyColors.borderStrong, shape)
            .padding(MissySpacing.x16)
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "更新狀況內容" }
            .testTag("status-input"),
        textStyle = MissyType.body.copy(color = MissyColors.textPrimary),
        cursorBrush = SolidColor(MissyColors.textPrimary),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) T1Text("貼上 LINE、Email，或打一句", MissyType.body, MissyColors.textSecondary)
                inner()
            }
        },
    )
}

@Composable
private fun StatusUpdateAlertBanner(alert: StatusUpdateAlertUi) {
    val text = when (alert) {
        StatusUpdateAlertUi.UNCLEAR -> "看不出要更新什麼"
        StatusUpdateAlertUi.OFFLINE -> "沒有網路，內容還在"
        StatusUpdateAlertUi.FAILED -> "整理沒有成功，內容還在"
        StatusUpdateAlertUi.EXPIRED -> "已過期，請重新送出"
        StatusUpdateAlertUi.TOO_LONG -> "內容最多 4000 字，請縮短再送"
        StatusUpdateAlertUi.NONE -> return
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMax)).background(MissyColors.sunken)
            .padding(MissySpacing.x12).semantics { liveRegion = LiveRegionMode.Polite }.testTag("status-alert"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(MissyColors.raised), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MissyColors.textSecondary, modifier = Modifier.size(18.dp))
        }
        T1Text(text, MissyType.titleRow, MissyColors.textPrimary, Modifier.weight(1f))
    }
}

@Composable
internal fun DealUpdateProcessingCard(view: StatusUpdateProcessingView, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .padding(MissySpacing.x16).testTag("status-processing"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MissyColors.sunken), contentAlignment = Alignment.Center) { NoteGlyph() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Meta("狀況更新")
                T1Text("整理中…", MissyType.titleRow, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        StatusNoteBlock(listOf(view.text), view.timeLabel)
        Column(
            Modifier.fillMaxWidth().semantics { contentDescription = "整理中" },
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            listOf(0.74f, 0.52f, 0.34f).forEach { fraction ->
                Box(Modifier.fillMaxWidth(fraction).height(12.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken))
            }
        }
    }
}

@Composable
internal fun DealUpdateCard(
    card: DealUpdateCardView,
    actions: T1Actions,
    primary: Boolean = true,
    onOpen: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().testTag("deal-update-card:${card.suggestionId}")) {
        if (card.items.size > 1) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = MissySpacing.x16).height(22.dp)
                    .clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.stack2),
            )
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .padding(start = MissySpacing.x8, end = MissySpacing.x8, bottom = MissySpacing.x8).height(24.dp)
                    .clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.stack1)
                    .border(MissyBorders.glass, MissyColors.borderStrong, RoundedCornerShape(MissyRadii.compactMin)),
            )
        }
        val shape = RoundedCornerShape(MissyRadii.hero)
        Column(
            Modifier.fillMaxWidth().padding(bottom = MissySpacing.x20).clip(shape).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x16),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            if (card.items.size > 1) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    T1Text("還有 ${card.items.size - 1}\u00A0件", MissyType.micro, MissyColors.textSecondary)
                }
            }
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(MissyColors.sunken), contentAlignment = Alignment.Center) { NoteGlyph() }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    Meta("狀況更新")
                    T1Text(card.previewTitle, MissyType.titleRow)
                    if (card.quotes.isNotEmpty()) T1Text("「${card.quotes.first()}」", MissyType.meta)
                    Meta("你補充的\u00A0·\u00A0${card.timeLabel}")
                }
            }
            if (onOpen != null) {
                // 限時動態固定兩頁：第 1 件你補充的原文、第 2 件更新建議（示意稿 S8）。
                val label = "逐項處理（${numberWithUnit(2, "項")}）"
                val tag = Modifier.testTag("deal-update-open:${card.suggestionId}")
                if (primary) {
                    PrimaryPillButton(label, onClick = onOpen, fill = true, modifier = tag.semantics { stateDescription = "主要動作" })
                } else {
                    SmallPillButton(label, onClick = onOpen, modifier = tag)
                }
            }
            card.applySync?.let { sync ->
                OnlineActionSyncRow(
                    sync = sync,
                    onRetry = actions::retryStatusUpdateApply,
                    onDiscard = actions::discardStatusUpdateApply,
                    retryTag = "status-apply-retry:${card.suggestionId}",
                    discardTag = "status-apply-discard:${card.suggestionId}",
                    discardDescription = "放棄",
                )
            }
        }
    }
}

@Composable
internal fun StatusNoteBlock(quotes: List<String>, timeLabel: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(MissyRadii.compactMax)
    Column(
        modifier.fillMaxWidth().clip(shape).background(MissyColors.canvas)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        quotes.forEach { if (it.isNotBlank()) T1Text("「$it」", MissyType.body, MissyColors.textPrimary) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Chip("你補充的", MissyColors.sunken, MissyColors.textPrimary)
            Meta(timeLabel)
        }
    }
}

@Composable
internal fun NoteGlyph(modifier: Modifier = Modifier, tint: Color = MissyColors.textPrimary) {
    Canvas(modifier.size(20.dp)) {
        val s = size.minDimension / 24f
        drawRoundRect(
            color = tint,
            topLeft = Offset(5f * s, 4f * s),
            size = androidx.compose.ui.geometry.Size(14f * s, 16f * s),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.5f * s, 2.5f * s),
            style = Stroke(width = 1.8f * s, cap = StrokeCap.Round),
        )
        drawLine(tint, Offset(8f * s, 9f * s), Offset(16f * s, 9f * s), 1.8f * s, StrokeCap.Round)
        drawLine(tint, Offset(8f * s, 13f * s), Offset(14f * s, 13f * s), 1.8f * s, StrokeCap.Round)
    }
}

@Composable
internal fun PauseGlyph(modifier: Modifier = Modifier, tint: Color = MissyColors.textPrimary) {
    Canvas(modifier.size(20.dp)) {
        val s = size.minDimension / 24f
        drawRoundRect(tint, Offset(7f * s, 5f * s), androidx.compose.ui.geometry.Size(3.5f * s, 14f * s), androidx.compose.ui.geometry.CornerRadius(1.5f * s, 1.5f * s))
        drawRoundRect(tint, Offset(13.5f * s, 5f * s), androidx.compose.ui.geometry.Size(3.5f * s, 14f * s), androidx.compose.ui.geometry.CornerRadius(1.5f * s, 1.5f * s))
    }
}

@Composable
internal fun DealUpdateSkippedCard(views: List<DealUpdateSkippedView>, modifier: Modifier = Modifier) {
    if (views.isEmpty()) return
    val shape = RoundedCornerShape(MissyRadii.compactMax)
    Column(
        modifier.fillMaxWidth().clip(shape).background(MissyColors.sunken).padding(MissySpacing.x12).testTag("status-skipped"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        views.forEach { view ->
            T1Text("沒套用：${view.text}", MissyType.titleRow)
            T1Text(view.reason, MissyType.meta)
        }
    }
}

@Composable
internal fun TodoReceiptRow(todo: DealTodoView, modifier: Modifier = Modifier, onReopen: (() -> Unit)? = null) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMax)).background(MissyColors.doneTint)
            .padding(MissySpacing.x12).testTag("todo-receipt:${todo.todoId}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = MissyColors.done, modifier = Modifier.size(18.dp))
            Chip("已收掉", MissyColors.raised, MissyColors.done)
            T1Text(todo.text, MissyType.titleRow, modifier = Modifier.weight(1f))
        }
        if (todo.missyEvidence.isNotBlank()) Meta("依據：${todo.missyEvidence}")
        if (onReopen != null && todo.actions.reopen) {
            SmallPillButton(text = "復原", onClick = onReopen, modifier = Modifier.testTag("todo-reopen:${todo.todoId}"))
        }
    }
}

@Composable
internal fun DealUpdateClosedTodoRow(todo: DealTodoView, actions: T1Actions, modifier: Modifier = Modifier) {
    if (!todo.justClosedByUpdate) {
        TodoReceiptRow(todo, modifier) { actions.todo(todo.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_ADD) }
        return
    }
    LaunchedEffect(todo.todoId, todo.justClosedByUpdate) {
        if (!todo.justClosedByUpdate) return@LaunchedEffect
        val start = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            if (now - start >= 800_000_000L) {
                actions.finishStatusStamp(todo.todoId)
                break
            }
        }
    }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.row)).testTag("todo-stamp-row:${todo.todoId}")) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.row)).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row)).padding(MissySpacing.x16),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            T1Text(todo.text, MissyType.titleRow)
            Meta(todo.dueLabel)
        }
        Box(
            Modifier.matchParentSize().clip(RoundedCornerShape(MissyRadii.row)).background(MissyColors.raised.copy(alpha = 0.84f)),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.graphicsLayer { rotationZ = -6f }.border(2.dp, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.chip))
                    .background(MissyColors.raised, RoundedCornerShape(MissyRadii.chip))
                    .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4)
                    .testTag("todo-stamp:${todo.todoId}").semantics { contentDescription = "已收掉" },
            ) { T1Text("已收掉", MissyType.titleRow) }
        }
    }
}

@Composable
internal fun StatusUpdatePagerScreen(ui: T1Ui, actions: T1Actions, pager: StatusUpdatePagerView) {
    // #277 退修：系統返回只關閉逐項看，不改資料、建議留在案子頁。
    BackHandler { actions.closeStatusPager() }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas).testTag("status-pager")) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight)
                    .padding(start = MissySpacing.x16, end = MissySpacing.x4, top = MissySpacing.x4, bottom = MissySpacing.x4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text("狀況更新", MissyType.titleSection, modifier = Modifier.weight(1f).semantics { heading() })
                StatusChip(ui.home.recording != null)
                T1IconButton("關閉", actions::closeStatusPager, Modifier.testTag("status-pager-close")) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
                }
            }
            StatusPagerProgress(pager.index, actions::openStatusPagerAt)
            MissyItemPager(
                index = pager.index,
                count = 2,
                enabled = true,
                onRequest = actions::openStatusPagerAt,
                modifier = Modifier.weight(1f).padding(top = MissySpacing.x8),
                tagPrefix = "status-pager-card",
            ) { page, _ ->
                if (page == 0) StatusNoteSlide(pager) else StatusSuggestionSlide(pager, actions)
            }
            // 翻頁只靠左右滑、點兩側與進度條（票 #372）；「完成」是送出，不是翻頁。
            if (pager.index == 1) {
                PrimaryPillButton(
                    "完成",
                    onClick = { actions.completeStatusUpdate(pager.dealId, pager.suggestionId) },
                    fill = true,
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x12)
                        .testTag("status-pager-complete"),
                )
            }
        }
    }
}

@Composable
private fun StatusPagerProgress(index: Int, onJump: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = MissySpacing.pageGutter),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4), verticalAlignment = Alignment.CenterVertically) {
            repeat(2) { i ->
                val current = i == index
                Box(
                    Modifier.weight(1f).height(MissySizes.minTouch).testTag("status-pager-seg:$i")
                        .clickable(role = Role.Tab) { onJump(i) }
                        .semantics { selected = current; contentDescription = "第 ${i + 1}\u00A0件" + if (current) "，現在這件" else "" },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(percent = 50))
                            .background(if (i <= index) MissyColors.textPrimary else MissyColors.borderStrong),
                    )
                }
            }
        }
        T1Text("第 ${index + 1}／2\u00A0件", MissyType.label, MissyColors.textPrimary, modifier = Modifier.testTag("status-pager-label"))
    }
}

@Composable
private fun StatusNoteSlide(pager: StatusUpdatePagerView) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = MissySpacing.x24)) {
        val shape = RoundedCornerShape(MissyRadii.hero)
        Column(
            Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x20)
                .testTag("status-pager-slide-0"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Chip("你補充的", MissyColors.sunken, MissyColors.textPrimary)
                Meta(pager.timeLabel)
            }
            StatusNoteBlock(pager.quotes, pager.timeLabel)
        }
    }
}

@Composable
private fun StatusSuggestionSlide(pager: StatusUpdatePagerView, actions: T1Actions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = MissySpacing.x24)) {
        val shape = RoundedCornerShape(MissyRadii.card)
        Column(
            Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x16)
                .testTag("status-pager-slide-1"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                BrandMonogram(pager.brandMonogram, 28)
                T1Text(listOf(pager.brandName, pager.shortName).filter { it.isNotBlank() }.joinToString("・"), MissyType.label, MissyColors.textPrimary)
            }
            pager.updatedTodos.forEachIndexed { index, item -> SuggestedUpdateTodoCard(item, pager.timeLabel, index) }
            pager.suggestedFacts.forEachIndexed { index, item -> SuggestedFactCard(item, pager.timeLabel, index) }
            pager.addedTodos.forEachIndexed { index, item -> SuggestedAddTodoCard(item, pager.timeLabel, index) }
            pager.answeredPendings.forEachIndexed { index, item -> SuggestedAnswerPendingCard(item, pager.timeLabel, index) }
            pager.revisedLetters.forEachIndexed { index, item -> SuggestedReviseLetterCard(item, pager.timeLabel, index) }
            pager.renamedBrands.forEachIndexed { index, item -> SuggestedRenameBrandCard(item, pager.timeLabel, index) }
            pager.expectedCloses.forEachIndexed { index, item -> SuggestedExpectedCloseCard(item, pager.timeLabel, index) }
            pager.progressItems.forEach { item ->
                SuggestedProgressCard(item, pager.timeLabel) { useNew -> actions.chooseStatusProgress(pager.suggestionId, item.index, useNew) }
            }
            T1Text("待辦", MissyType.label, MissyColors.textSecondary)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                pager.todos.forEach { todo ->
                    when {
                        todo.todoId in pager.closeTodoIds -> SuggestedCloseTodoRow(todo)
                        todo.closedByUpdate -> TodoReceiptRow(todo)
                        else -> SuggestedTodoRow(todo)
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestedFactCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-suggest-fact:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip(if (item.kind == DealUpdateItemKindUi.REPLACE_FACT) "建議取代" else "建議新增", MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        if (item.kind == DealUpdateItemKindUi.REPLACE_FACT && !item.targetText.isNullOrBlank()) {
            Meta("原本：${item.targetText}")
        }
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

/** 推進清單（票 #413）：已經填了不一樣的，兩個都列出來，沒選就留目前。 */
@Composable
private fun SuggestedProgressCard(item: DealUpdateItemView, timeLabel: String, onChoose: (useNew: Boolean) -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-progress:${item.index}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip(if (item.newText == null) "建議勾選" else "建議填寫", MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        if (item.stale) Meta("這一項別處改過，正在讀目前的值")
        item.targetText?.let { current ->
            Meta("目前已經填了「$current」")
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                StageChoiceRow("留目前", !item.useNew, { onChoose(false) }, Modifier.testTag("status-progress-keep:${item.index}"))
                StageChoiceRow("用這次", item.useNew, { onChoose(true) }, Modifier.testTag("status-progress-use:${item.index}"))
            }
        }
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@Composable
private fun SuggestedExpectedCloseCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-expected-close:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip("建議修改", MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@Composable
private fun SuggestedUpdateTodoCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    val hasText = item.newText != null
    val hasDue = item.dueLabel != null
    val chip = when {
        hasText && hasDue -> "改內容與期限"
        hasText -> "改內容"
        else -> "改期限"
    }
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-update-todo:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip(chip, MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        item.newText?.let { newText -> T1Text("內容：${item.title} → $newText", MissyType.body) }
        item.dueLabel?.let { newDue -> Meta("期限：${item.previousDueLabel ?: "期限待確認"} → $newDue") }
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@Composable
private fun SuggestedAddTodoCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-add-todo:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip("新增待辦", MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        val dueLabel = item.dueLabel ?: "期限待確認"
        Meta(if (dueLabel == "期限待確認") dueLabel else "期限：$dueLabel")
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@Composable
private fun SuggestedAnswerPendingCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-answer-pending:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip("回答待查", MissyColors.sunken, MissyColors.textPrimary)
        }
        Meta("待查的問題")
        T1Text(item.pendingQuestion ?: "待查問題暫時讀不到", MissyType.titleRow)
        Meta("建議的答案")
        T1Text(item.title, MissyType.titleCard)
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@Composable
private fun SuggestedReviseLetterCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-revise-letter:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip("調整信稿", MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        item.reason?.takeIf { it.isNotBlank() }?.let { Meta("為什麼改：$it") }
        item.changes.forEach { change ->
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                Meta(change.label)
                T1Text(change.after, MissyType.body)
                Meta("原本：${change.before}")
            }
        }
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@Composable
private fun SuggestedRenameBrandCard(item: DealUpdateItemView, timeLabel: String, index: Int) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
            .testTag("status-rename-brand:$index"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PauseGlyph(Modifier.size(20.dp))
            Chip("品牌改名", MissyColors.sunken, MissyColors.textPrimary)
        }
        T1Text(item.title, MissyType.titleCard)
        StatusNoteBlock(listOf(item.quote), timeLabel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestedCloseTodoRow(todo: DealTodoView) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = MissySpacing.x4).testTag("status-suggest-close:${todo.todoId}"),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 2.dp).size(20.dp).border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(6.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                T1Text(todo.text, MissyType.titleRow)
                Chip("建議收掉", MissyColors.sunken, MissyColors.textPrimary)
            }
            Meta(todo.dueLabel)
        }
    }
}

@Composable
private fun SuggestedTodoRow(todo: DealTodoView) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = MissySpacing.x4).testTag("status-suggest-todo:${todo.todoId}"),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 2.dp).size(20.dp).border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(6.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T1Text(todo.text, MissyType.titleRow)
            Meta(todo.dueLabel)
        }
    }
}
