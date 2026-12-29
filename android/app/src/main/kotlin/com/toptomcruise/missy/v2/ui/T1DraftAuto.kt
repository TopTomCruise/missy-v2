package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

/**
 * 票 #508：草稿上用一列很短摘要交代 Missy 直接歸案與加入待辦；細節與逐件復原收在「看細節」。
 * 分不出商機的待辦永遠直接列在摘要下方，每件看得到可按的商機，按了就歸過去並加入。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DraftMissyAutoSection(
    draft: DraftView,
    online: Boolean,
    busy: Boolean,
    includeAssignmentCard: Boolean,
    brandPickerSeed: BrandPickerSeed? = null,
    actions: T1Actions,
) {
    val autoTodos = draft.todos.filter {
        it.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED ||
            it.autoState == TodoAutoState.TODO_AUTO_STATE_MODIFIED ||
            it.autoState == TodoAutoState.TODO_AUTO_STATE_ANSWERED
    }
    val unresolved = draft.todos.filter {
        draft.autoActionsEnabled &&
            it.state == TodoState.TODO_STATE_SUGGESTED &&
            (it.autoState == TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED ||
                it.autoState == TodoAutoState.TODO_AUTO_STATE_UNDONE) &&
            it.dealLabel.isBlank()
    }
    val autoAssigned = draft.deal?.autoAssigned == true
    val autoFields = draft.autoActions.filter {
        it.kind in setOf(
            DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS,
            DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE,
            DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE,
        ) && it.state != DraftAutoState.DRAFT_AUTO_STATE_UNSPECIFIED
    }
    val autoProgress = autoFields.filter { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS }
    val autoStageClose = autoFields.filter { it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS }
    val appliedFields = autoFields.count { it.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED }
    val pendingFields = autoFields.count { it.state == DraftAutoState.DRAFT_AUTO_STATE_PENDING }
    val pendingCount = unresolved.size + pendingFields
    val hasUndoableFields = appliedFields > 0
    if (autoTodos.isEmpty() && unresolved.isEmpty() && !autoAssigned && autoFields.isEmpty()) return
    val showSummary = autoAssigned || autoTodos.isNotEmpty() || autoFields.isNotEmpty()
    var expanded by remember(draft.draftId) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(bottom = MissySpacing.x16).testTag("draft-auto-todos"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        if (showSummary) Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                .padding(MissySpacing.x16)
                .testTag("draft-auto-summary"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    val assignedDeal = draft.deal?.takeIf { autoAssigned }
                    if (assignedDeal != null) {
                        T1Text("Missy 直接歸到這裡", MissyType.label, MissyColors.textSecondary)
                        T1Text(
                            assignedDeal.fullLabel,
                            MissyType.titleRow,
                            modifier = Modifier.testTag("draft-auto-assigned-label"),
                        )
                    } else if (autoTodos.isNotEmpty() && autoFields.isEmpty()) {
                        T1Text("Missy 加入的待辦", MissyType.titleRow)
                    } else {
                        T1Text("Missy 直接做的", MissyType.titleRow)
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        if (autoTodos.isNotEmpty()) Meta("${numberWithUnit(autoTodos.size, "件")}已加入")
                        if (appliedFields > 0) {
                            androidx.compose.foundation.layout.Box(Modifier.testTag("draft-auto-field-count")) {
                                Chip("${numberWithUnit(appliedFields, "項")}已記到商機", MissyColors.doneTint, MissyColors.done)
                            }
                        }
                        if (pendingCount > 0) {
                            androidx.compose.foundation.layout.Box(Modifier.testTag("draft-auto-pending-count")) {
                                Chip("${numberWithUnit(pendingCount, "件")}待確認", MissyColors.highlighterTint, MissyColors.highlighterText)
                            }
                        }
                    }
                }
                SmallPillButton(
                    if (expanded) "收起" else "看細節",
                    onClick = { expanded = !expanded },
                    modifier = Modifier.testTag("draft-auto-expand"),
                )
            }
        }
        MissyFoldContainer(expanded = showSummary && expanded) {
            Column(
                Modifier.fillMaxWidth().testTag("draft-auto-details"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                if (includeAssignmentCard && draft.deal != null) {
                    DealAssignmentCard(
                        draft.deal,
                        draft.draftId,
                        actions,
                        online = online,
                        autoBusy = busy,
                        brandPickerSeed = brandPickerSeed,
                        showCrossBrandSync = true,
                        autoEmbedded = true,
                    )
                }
                autoTodos.forEach { todo ->
                    val undoable = todo.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED ||
                        todo.autoState == TodoAutoState.TODO_AUTO_STATE_ANSWERED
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
                                if (undoable) "已加入待辦" else "已加入待辦${NO_BREAK_SPACE}·${NO_BREAK_SPACE}你改過",
                                modifier = Modifier.weight(1f),
                                color = if (undoable) MissyColors.done else MissyColors.textSecondary,
                            )
                            if (undoable) {
                                SmallPillButton(
                                    "復原這件",
                                    onClick = { actions.undoDraftTodo(draft.draftId, todo.id) },
                                    modifier = Modifier.testTag("draft-auto-todo-undo:${todo.id}"),
                                    enabled = online && !busy,
                                )
                            }
                        }
                    }
                }
                if (autoFields.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().testTag("draft-auto-fields"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        autoProgress.forEach { action -> DraftAutoProgressCard(action, online, busy, actions) }
                        autoStageClose.forEach { action -> AutoActionCard(action, online, busy, actions) }
                    }
                }
                if (autoTodos.isNotEmpty() || autoAssigned || hasUndoableFields) {
                    Column(
                        Modifier.fillMaxWidth().testTag("draft-auto-undo-all-wrap"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        SmallPillButton(
                            "全部復原",
                            onClick = { actions.undoDraftAutoAll(draft.draftId) },
                            modifier = Modifier.testTag("draft-auto-undo-all"),
                            enabled = online && !busy,
                        )
                        Meta(if (hasUndoableFields) "歸屬、待辦與記到商機一起復原" else "歸屬與待辦一起復原")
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
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text(todo.text, MissyType.titleRow)
                    Meta("選一個商機就加入待辦")
                    val choices = draft.deal?.allChoices.orEmpty().filter { it.brandId == draft.deal?.brandId }
                    if (choices.isEmpty()) {
                        Meta("先選品牌或商機")
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            choices.forEach { option ->
                                SmallPillButton(
                                    option.shortName,
                                    onClick = { actions.assignDraftTodoDeal(draft.draftId, todo.id, option.dealId) },
                                    modifier = Modifier.testTag("draft-auto-unresolved-deal:${todo.id}:${option.dealId}"),
                                    enabled = online && !busy,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!online && (autoTodos.isNotEmpty() || unresolved.isNotEmpty() || autoFields.isNotEmpty())) Meta("沒有網路，連上後才能加入或復原")
    }
}
