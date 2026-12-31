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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.LocalDate


/**
 * 同一項只留目前有效的自動項目：已復原或已被取代的舊場次不可遮住還有效的上一場；
 * 待確認的較新建議優先顯示（票 #509 商機頁原地更新）。
 */
internal fun latestAutoAction(
    actions: List<DraftAutoAction>,
    kind: DraftAutoActionKind,
    itemId: String? = null,
): DraftAutoAction? =
    actions
        .filter {
            it.kind == kind &&
                (itemId == null || it.itemId == itemId) &&
                it.state in setOf(
                    DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
                    DraftAutoState.DRAFT_AUTO_STATE_PENDING,
                )
        }
        .maxWithOrNull(
            compareBy<DraftAutoAction>({ it.occurredAt?.seconds ?: 0L }, { it.occurredAt?.nanos ?: 0 })
                .thenBy { it.draftId },
        )

internal fun autoActionUndo(action: DraftAutoAction, actions: T1Actions) {
    when (action.kind) {
        DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS -> actions.undoDraftProgress(action.draftId, action.itemId)
        DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE -> actions.undoDraftStage(action.draftId)
        DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE -> actions.undoDraftExpectedClose(action.draftId)
        DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CARE_ITEM -> actions.undoDraftCareItem(action.draftId, action.itemId)
        else -> Unit
    }
}

/** 票 #509：那一項自己的原話、會議日期、開那一場草稿與復原；平常收在該項裡面。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutoBasisDetail(
    action: DraftAutoAction,
    online: Boolean,
    busy: Boolean,
    actions: T1Actions,
    testTag: String,
    openDraft: (String) -> Unit = { draftId -> actions.openDraftById(draftId, DraftTab.Summary) },
) {
    Column(
        Modifier.fillMaxWidth().testTag("auto-basis:$testTag"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text(
                noOrphan(if (action.quote.isBlank()) "原文已刪" else "「${action.quote}」"),
                MissyType.meta,
                MissyColors.textPrimary,
                Modifier.testTag("auto-quote:$testTag"),
            )
            action.occurredAt?.let { stamp ->
                Meta(T1Format.date(stamp.seconds * 1000), modifier = Modifier.testTag("auto-date:$testTag"))
            }
            if (action.draftId.isNotBlank()) {
                SmallPillButton(
                    "會後草稿",
                    onClick = { openDraft(action.draftId) },
                    modifier = Modifier.testTag("auto-open:$testTag"),
                )
            }
            if (action.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) {
                SmallPillButton(
                    "復原",
                    onClick = { autoActionUndo(action, actions) },
                    modifier = Modifier.testTag("auto-undo:$testTag"),
                    enabled = online && !busy,
                )
            }
        }
        if (!online && action.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) Meta("沒有網路，連上後才能復原")
    }
}

/** 票 #509：階段待確認（成交／流失或你改過的不同階段）直接放在階段進度條旁邊。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StageAutoDecisionCard(action: DraftAutoAction, online: Boolean, busy: Boolean, actions: T1Actions) {
    val phase = autoActionStage(action) ?: return
    val closed = phase == DealPhase.WON || phase == DealPhase.LOST
    val enabled = online && !busy
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = MissySpacing.x8)
            .background(MissyColors.sunken, RoundedCornerShape(16.dp))
            .padding(MissySpacing.x16)
            .testTag("stage-auto-decision"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            T1Text("Missy 建議", MissyType.micro, MissyColors.textSecondary)
            T1Text(noOrphan("改成「${phase.label()}」"), MissyType.titleRow)
        }
        if (action.quote.isNotBlank()) {
            T1Text(noOrphan("「${action.quote}」"), MissyType.meta, MissyColors.textPrimary, Modifier.testTag("stage-auto-quote"))
        }
        action.occurredAt?.let { stamp -> Meta(T1Format.date(stamp.seconds * 1000)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                if (closed) "先不要" else "留目前",
                onClick = { actions.undoDraftStage(action.draftId) },
                modifier = Modifier.testTag("stage-auto-keep"),
                enabled = enabled,
            )
            SmallPillButton(
                if (closed) "確認" else "用這次",
                onClick = { actions.applyDraftStage(action.draftId, phase) },
                modifier = Modifier.testTag("stage-auto-use"),
                enabled = enabled,
            )
        }
        if (!online) Meta("沒有網路，連上後才能改")
    }
}

/** 票 #509：會後直接記到商機的推進、階段、預期成交日共用同一張卡。 */

internal fun autoActionStage(action: DraftAutoAction): DealPhase? =
    DealStage.forNumber(action.stage)?.toPhase()

internal fun autoActionKindLabel(kind: DraftAutoActionKind): String = when (kind) {
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS -> "推進項目"
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE -> "階段"
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE -> "預期成交日"
    else -> ""
}

internal fun autoActionValue(action: DraftAutoAction): String = when (action.kind) {
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS -> {
        val label = PROGRESS_ITEMS.firstOrNull { it.id == action.itemId }?.label ?: action.itemId
        val value = when {
            action.hasTerm() -> progressTermDisplay(action.term) { T1Format.date(it) }
            action.hasDone() && action.done -> "完成"
            else -> "未完成"
        }
        "$label：$value"
    }
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE -> {
        val phase = autoActionStage(action)
        if (phase == null) "階段" else "改成「${phase.label()}」"
    }
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE -> {
        action.text.takeIf { it.isNotBlank() }?.let { runCatching { T1Format.date(LocalDate.parse(it)) }.getOrNull() } ?: action.text
    }
    else -> ""
}

internal fun autoActionTagPart(action: DraftAutoAction): String = when (action.kind) {
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS -> "progress:${action.itemId}"
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE -> "stage"
    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE -> "close"
    else -> "other"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AutoActionCard(
    action: DraftAutoAction,
    online: Boolean,
    busy: Boolean,
    actions: T1Actions,
    modifier: Modifier = Modifier,
) {
    val enabled = online && !busy
    val tagPart = autoActionTagPart(action)
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16)
            .testTag("auto-action:$tagPart"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Meta(autoActionKindLabel(action.kind))
        T1Text(noOrphan(autoActionValue(action)), MissyType.titleRow)
        if (action.quote.isNotBlank()) {
            Meta(noOrphan("「${action.quote}」"), color = MissyColors.textPrimary, modifier = Modifier.testTag("auto-action-quote:$tagPart"))
        }
        when (action.state) {
            DraftAutoState.DRAFT_AUTO_STATE_APPLIED -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Meta("已記到商機", color = MissyColors.done, modifier = Modifier.padding(vertical = MissySpacing.x12))
                    SmallPillButton(
                        "復原",
                        onClick = {
                            when (action.kind) {
                                DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS -> actions.undoDraftProgress(action.draftId, action.itemId)
                                DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE -> actions.undoDraftStage(action.draftId)
                                DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE -> actions.undoDraftExpectedClose(action.draftId)
                                else -> Unit
                            }
                        },
                        modifier = Modifier.testTag("auto-action-undo:$tagPart"),
                        enabled = enabled,
                    )
                }
            }
            DraftAutoState.DRAFT_AUTO_STATE_PENDING -> {
                val target = autoActionStage(action)
                val closed = target == DealPhase.WON || target == DealPhase.LOST
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(
                        if (closed) "先不要" else "留目前",
                        onClick = {
                            when (action.kind) {
                                DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE -> actions.undoDraftStage(action.draftId)
                                DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS -> actions.undoDraftProgress(action.draftId, action.itemId)
                                DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE -> actions.undoDraftExpectedClose(action.draftId)
                                else -> Unit
                            }
                        },
                        modifier = Modifier.testTag("auto-action-keep:$tagPart"),
                        enabled = enabled,
                    )
                    SmallPillButton(
                        if (closed) "確認" else "用這次",
                        onClick = {
                            if (action.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE && target != null) {
                                actions.applyDraftStage(action.draftId, target)
                            }
                        },
                        modifier = Modifier.testTag("auto-action-use:$tagPart"),
                        enabled = enabled && action.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE && target != null,
                    )
                }
            }
            DraftAutoState.DRAFT_AUTO_STATE_UNDONE -> Meta("已復原", color = MissyColors.textSecondary)
            DraftAutoState.DRAFT_AUTO_STATE_KEPT -> Meta("你後來改過，留著不動", color = MissyColors.textSecondary)
            DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED -> Meta("已由新會議或你的選擇取代", color = MissyColors.textSecondary)
            else -> Unit
        }
        if (!online && action.state in setOf(DraftAutoState.DRAFT_AUTO_STATE_APPLIED, DraftAutoState.DRAFT_AUTO_STATE_PENDING)) {
            Meta("沒有網路，連上後才能復原")
        }
    }
}
