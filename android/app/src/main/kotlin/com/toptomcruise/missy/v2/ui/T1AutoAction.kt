package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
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
import java.time.LocalDate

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
        val date = action.text.takeIf { it.isNotBlank() }?.let { runCatching { T1Format.date(LocalDate.parse(it)) }.getOrNull() } ?: action.text
        "預期成交日：$date"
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

/** 商機頁的「Missy 直接記到這裡」：附原話、不對就一鍵復原。 */
@Composable
internal fun DealAutoActionsSection(deal: DealSummaryView, online: Boolean, busy: Boolean, actions: T1Actions) {
    val shown = deal.autoActions.filter {
        it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_UNSPECIFIED &&
            it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_ASSIGNMENT &&
            it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_TODO &&
            it.state in setOf(
                DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
                DraftAutoState.DRAFT_AUTO_STATE_PENDING,
                DraftAutoState.DRAFT_AUTO_STATE_KEPT,
            )
    }
    if (shown.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().testTag("deal-auto-actions"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("Missy 直接記到商機", MissyType.label, MissyColors.textSecondary, Modifier.padding(top = MissySpacing.x8))
        shown.forEach { action -> AutoActionCard(action, online, busy, actions) }
    }
}
