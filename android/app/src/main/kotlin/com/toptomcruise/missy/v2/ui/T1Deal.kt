package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.deal.DealShortNameRules
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.missyDashedBorder
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 可點選列：水平拖曳超過 touch slop 就取消點擊，避免滑動被當成選案／確認。 */
private fun Modifier.tapWithoutDrag(role: Role, onClick: () -> Unit): Modifier =
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val slop = viewConfiguration.touchSlop
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) change.consume()
                }
            }
        }
        .clickable(role = role, onClick = onClick)

/**
 * 會後草稿頂端的歸案卡（S1 系統先猜、S2 已歸到、S3 未歸案）。
 * 右滑確認、左滑稍後與按鈕同義；改選與開新案都在原地展開，不跳頁。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DealAssignmentCard(deal: DraftDealView, draftId: String, actions: T1Actions) {
    var expand by remember(draftId) { mutableStateOf<String?>(null) }
    var newName by remember(draftId) { mutableStateOf("") }
    var pickerOpen by remember(draftId) { mutableStateOf(false) }

    LaunchedEffect(deal.status, deal.dealId) {
        if (deal.status == DealAssignmentStateUi.CONFIRMED) expand = null
    }

    when (deal.status) {
        DealAssignmentStateUi.SUGGESTED -> {
            if (deal.snoozedLabel != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = MissySpacing.x16)
                        .clip(RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                        .padding(MissySpacing.x16)
                        .testTag("deal-snoozed"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text("稍後", MissyType.label, MissyColors.textSecondary)
                        T1Text("${deal.snoozedLabel} 再問你一次", MissyType.titleRow, modifier = Modifier.weight(1f))
                    }
                    SmallPillButton("復原", onClick = { actions.restoreDeal(draftId) }, modifier = Modifier.testTag("deal-restore-later"))
                }
            } else {
                SwipeCard(
                    rightLabel = "確認歸入",
                    leftLabel = "稍後",
                    onRight = { actions.confirmDeal(draftId) },
                    onLeft = { actions.snoozeDeal(draftId) },
                    swipeEnabled = expand == null,
                    corner = MissyRadii.card,
                    modifier = Modifier.padding(bottom = MissySpacing.x16),
                ) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MissyRadii.card))
                            .background(MissyColors.raised)
                            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                            .padding(MissySpacing.x16)
                            .testTag("deal-card"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text("這場是", MissyType.label, MissyColors.textSecondary)
                        T1Text(deal.fullLabel, MissyType.titleCard, modifier = Modifier.testTag("deal-label"))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            SmallPillButton(
                                "稍後",
                                onClick = { actions.snoozeDeal(draftId) },
                                modifier = Modifier.testTag("deal-later"),
                            )
                            SmallPillButton(
                                "改選",
                                onClick = { expand = if (expand == "pick") null else "pick" },
                                modifier = Modifier.testTag("deal-change"),
                            )
                            SmallPillButton(
                                "開新案",
                                onClick = {
                                    if (expand == "new") {
                                        expand = null
                                    } else {
                                        expand = "new"
                                        if (newName.isBlank()) newName = deal.suggestedShortName
                                    }
                                },
                                modifier = Modifier.testTag("deal-new"),
                            )
                            SmallPillButton(
                                "確認",
                                onClick = { actions.confirmDeal(draftId) },
                                filled = true,
                                modifier = Modifier.testTag("deal-confirm"),
                            )
                        }
                        MissyFoldContainer(expanded = expand == "pick") {
                            DealPickPanel(deal, draftId, actions, onOpenNew = { expand = "new" })
                        }
                        MissyFoldContainer(expanded = expand == "new") {
                            DealNewPanel(
                                deal = deal,
                                newName = newName,
                                onNameChange = { newName = it },
                                onSuggestion = { newName = it },
                                onClose = { expand = null },
                                onCreate = { actions.createDealForDraft(draftId, newName) },
                                unassigned = false,
                            )
                        }
                    }
                }
            }
        }

        DealAssignmentStateUi.CONFIRMED -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = MissySpacing.x16)
                    .testTag("deal-confirmed"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.doneTint)
                        .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Chip("已歸到", MissyColors.doneTint, MissyColors.done)
                    T1Text(deal.fullLabel, MissyType.titleRow, modifier = Modifier.weight(1f).testTag("deal-label"))
                }
                if (deal.brandId.isNotBlank()) {
                    val total = (deal.choices.size + 1).coerceAtLeast(1)
                    val rowText = if (total == 2) "看這兩個案子" else "看所有案子"
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clip(RoundedCornerShape(MissyRadii.row))
                            .background(MissyColors.raised)
                            .clickable(role = Role.Button) { actions.openBrand(deal.brandId) }
                            .testTag("deal-open-brand")
                            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text(rowText, MissyType.titleRow, modifier = Modifier.weight(1f))
                        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                    }
                }
                deal.previousDeal?.let { previous ->
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        T1Text("原本猜的案子", MissyType.label, MissyColors.textSecondary)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MissyRadii.card))
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                                .padding(MissySpacing.x16)
                                .testTag("deal-previous"),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            T1Text(previous.shortName, MissyType.titleRow)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                Chip("已移走", MissyColors.sunken, MissyColors.textPrimary)
                                T1Text("這裡沒有這場的草稿或待辦", MissyType.meta, modifier = Modifier.weight(1f))
                            }
                            DealSummaryRows(previous)
                        }
                    }
                }
            }
        }

        DealAssignmentStateUi.UNASSIGNED, DealAssignmentStateUi.UNSPECIFIED -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = MissySpacing.x16)
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16)
                    .testTag("deal-unassigned"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .missyDashedBorder(MissyColors.borderUi, cornerRadius = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        T1Text("?", MissyType.titleRow, MissyColors.textSecondary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        T1Text("第一次看到這個品牌", MissyType.label, MissyColors.textSecondary)
                        T1Text("這場是哪個案子？", MissyType.titleCard)
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(
                        "選品牌或案子",
                        onClick = { pickerOpen = true },
                        modifier = Modifier.testTag("deal-pick"),
                    )
                    SmallPillButton(
                        "開新案",
                        onClick = {
                            if (expand == "new") {
                                expand = null
                            } else {
                                expand = "new"
                                if (newName.isBlank()) newName = deal.suggestedShortName
                            }
                        },
                        modifier = Modifier.testTag("deal-new"),
                    )
                }
                MissyFoldContainer(expanded = expand == "new") {
                    DealNewPanel(
                        deal = deal,
                        newName = newName,
                        onNameChange = { newName = it },
                        onSuggestion = { newName = it },
                        onClose = { expand = null },
                        onCreate = { actions.createDealForDraft(draftId, newName) },
                        unassigned = true,
                    )
                }
            }
            if (pickerOpen) {
                MissyBottomSheet(
                    title = "選品牌或案子",
                    onDismissRequest = { pickerOpen = false },
                    actions = {
                        SmallPillButton("先不選", onClick = { pickerOpen = false }, modifier = Modifier.fillMaxWidth(), fill = true)
                    },
                ) {
                    if (deal.allChoices.isEmpty()) {
                        Meta("還沒有其他案子，可以直接開新案。")
                    }
                    deal.allChoices.forEach { choice ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MissySizes.rowMinHeight)
                                .tapWithoutDrag(role = Role.Button) {
                                    pickerOpen = false
                                    actions.assignDeal(draftId, choice.dealId)
                                }
                                .testTag("deal-pick-row:${choice.dealId}")
                                .padding(vertical = MissySpacing.x8),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            BrandMonogram(choice.shortName.take(1), 28)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                RowText(choice.shortName)
                                Meta(
                                    if (choice.factCount + choice.todoCount > 0) {
                                        "另有 ${numberWithUnit(choice.factCount, "項事實")}與 ${numberWithUnit(choice.todoCount, "張待辦")}"
                                    } else {
                                        "同品牌案子"
                                    },
                                )
                            }
                            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DealPickPanel(
    deal: DraftDealView,
    draftId: String,
    actions: T1Actions,
    onOpenNew: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag("deal-pick-panel"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("同品牌另一案", MissyType.label, MissyColors.textSecondary)
        if (deal.choices.isEmpty()) {
            Meta("這個品牌還沒有其他案子")
        }
        deal.choices.forEach { choice ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
                    .tapWithoutDrag(role = Role.Button) { actions.assignDeal(draftId, choice.dealId) }
                    .testTag("deal-option:${choice.dealId}")
                    .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                BrandMonogram(choice.shortName.take(1), 28)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    RowText(choice.shortName)
                    Meta(
                        if (choice.factCount + choice.todoCount > 0) {
                            "另有 ${numberWithUnit(choice.factCount, "項事實")}與 ${numberWithUnit(choice.todoCount, "張待辦")}"
                        } else {
                            "同品牌另一個案子"
                        },
                    )
                }
                Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
                .clickable(role = Role.Button, onClick = onOpenNew)
                .testTag("deal-pick-new")
                .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(18.dp))
            }
            T1Text("開新案", MissyType.titleRow, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
    }
}

@Composable
private fun DealNewPanel(
    deal: DraftDealView,
    newName: String,
    onNameChange: (String) -> Unit,
    onSuggestion: (String) -> Unit,
    onClose: () -> Unit,
    onCreate: () -> Unit,
    unassigned: Boolean,
) {
    val enabled = DealShortNameRules.isValid(newName)
    val showError = newName.isNotBlank() && !enabled
    Column(
        Modifier.fillMaxWidth().testTag("deal-new-panel"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        if (!unassigned) {
            T1Text("開新案", MissyType.label, MissyColors.textSecondary)
        }
        if (deal.suggestedShortName.isNotBlank()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Chip("Missy 建議", MissyColors.sunken, MissyColors.textPrimary)
                SmallPillButton(
                    deal.suggestedShortName,
                    onClick = { onSuggestion(deal.suggestedShortName) },
                    modifier = Modifier.testTag("deal-suggest"),
                )
            }
        }
        T1Text("短名稱", MissyType.label, MissyColors.textSecondary)
        T1Input(
            value = newName,
            onValueChange = onNameChange,
            singleLine = true,
            error = showError,
            modifier = Modifier.fillMaxWidth().testTag("deal-new-input"),
            placeholder = "例：門市導入",
        )
        if (unassigned) {
            PrimaryPillButton(
                text = "建立新案並歸入",
                onClick = onCreate,
                enabled = enabled,
                fill = true,
                modifier = Modifier.testTag("deal-create"),
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                SmallPillButton("收起", onClick = onClose, modifier = Modifier.testTag("deal-new-close"))
                SmallPillButton(
                    "建立新案",
                    onClick = onCreate,
                    filled = false,
                    enabled = enabled,
                    modifier = Modifier.testTag("deal-create"),
                )
            }
        }
    }
}

@Composable
fun DealSummaryRows(summary: DealSummaryView, showFacts: Boolean = true, showTodos: Boolean = true) {
    if (showFacts) {
        T1Text("最新事實", MissyType.label, MissyColors.textSecondary)
        if (summary.facts.isEmpty()) {
            Meta("還沒有事實")
        }
        summary.facts.forEach { fact ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MissyColors.textPrimary,
                    modifier = Modifier.size(18.dp),
                )
                T1Text(fact, MissyType.body, modifier = Modifier.weight(1f))
            }
        }
    }
    if (showTodos) {
        T1Text("待辦", MissyType.label, MissyColors.textSecondary)
        if (summary.todos.isEmpty()) {
            Meta("還沒有待辦")
        }
        summary.todos.forEach { todo ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    Modifier
                        .padding(top = 3.dp)
                        .size(18.dp)
                        .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(4.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text(todo.text, MissyType.titleRow)
                    Meta(todo.dueLabel)
                }
            }
        }
    }
}

@Composable
private fun DealPreview(summary: DealSummaryView) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        summary.facts.firstOrNull()?.let { fact ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    tint = MissyColors.textPrimary,
                    modifier = Modifier.size(18.dp),
                )
                T1Text(fact, MissyType.body, modifier = Modifier.weight(1f))
            }
        }
        summary.todos.firstOrNull()?.let { todo ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    Modifier
                        .padding(top = 3.dp)
                        .size(18.dp)
                        .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(4.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text(todo.text, MissyType.titleRow)
                    Meta(todo.dueLabel)
                }
            }
        }
    }
}

/** 品牌頁（S4）：同一個品牌底下用短名稱分案；每案點標題原地展開／收合。 */
@Composable
fun BrandScreen(ui: T1Ui, actions: T1Actions) {
    val page = ui.brandPage
    var open by remember(page?.brandId) {
        mutableStateOf(page?.deals?.map { it.dealId }?.toSet() ?: emptySet())
    }
    var openedFor by remember(page?.brandId) { mutableStateOf<String?>(null) }
    // 第一次拿到清單時預設全部展開（和示意稿 S4 相同）；之後使用者點標題就照自己的開合。
    LaunchedEffect(page?.brandId, page?.deals?.map { it.dealId }) {
        val key = page?.deals?.joinToString(",") { it.dealId }.orEmpty()
        if (page != null && openedFor == null) {
            open = page.deals.map { it.dealId }.toSet()
            openedFor = key
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "品牌", recording = ui.home.recording != null)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
            ) {
                if (page == null) {
                    Meta("正在讀取品牌…")
                } else {
                    Column(
                        modifier = Modifier.padding(top = MissySpacing.x4),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        T1Text(
                            page.brandDisplayName.ifBlank { "品牌" },
                            MissyType.titleEntity,
                            modifier = Modifier.testTag("brand-title"),
                        )
                        T1Text(
                            numberWithUnit(page.deals.size, "個案子"),
                            MissyType.titleRow,
                            modifier = Modifier.testTag("brand-count"),
                        )
                    }
                    if (page.deals.isEmpty()) {
                        Meta("這個品牌底下還沒有案子。")
                    }
                    page.deals.forEach { deal ->
                        val expanded = deal.dealId in open
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MissyRadii.card))
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                                .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
                                .testTag("deal-card:${deal.dealId}"),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MissySizes.rowMinHeight)
                                    .clickable(role = Role.Button) {
                                        open = if (expanded) open - deal.dealId else open + deal.dealId
                                    }
                                    .testTag("deal-card-head:${deal.dealId}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    T1Text("個案", MissyType.label, MissyColors.textSecondary)
                                    T1Text(deal.shortName, MissyType.titleCard)
                                }
                                Icon(
                                    if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
                                    contentDescription = if (expanded) "收起" else "展開",
                                    tint = MissyColors.iconMuted,
                                )
                            }
                            Column(Modifier.fillMaxWidth()) {
                                MissyFoldContainer(
                                    expanded = expanded,
                                    modifier = Modifier.testTag("deal-card-body:${deal.dealId}"),
                                ) {
                                    DealSummaryRows(deal)
                                }
                                MissyFoldContainer(
                                    expanded = !expanded,
                                    modifier = Modifier.testTag("deal-card-preview:${deal.dealId}"),
                                ) {
                                    DealPreview(deal)
                                }
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) {
            BottomNav(
                selected = BottomTab.Brands,
                onNext = actions::backHome,
                onBrands = actions::openBrands,
            )
        }
    }
}
