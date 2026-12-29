package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DealProgressDecision
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.deal.DraftProgressRow
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan

/*
 * 票 #413：會後草稿的「推進項目」，搬自 V0 `ui/ProgressSection.kt` 的候選卡。
 * 一頁只留一顆實心主鈕（DESIGN §1），這裡的確認一律外框。
 */

@Composable
internal fun DraftProgressSection(draftId: String, rows: List<DraftProgressRow>, enabled: Boolean, online: Boolean, actions: T1Actions) {
    // 票 #509：Missy 直接記的推進收進「Missy 做了什麼」摘要；這裡留待按、衝突與人工決定的。
    val known = rows
        .filter { it.autoState == DraftAutoState.DRAFT_AUTO_STATE_UNSPECIFIED }
        .mapNotNull { row -> PROGRESS_ITEMS.firstOrNull { it.id == row.itemId }?.let { it.label to row } }
    if (known.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().testTag("draft-progress"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text("推進項目", MissyType.titleSection, modifier = Modifier.padding(top = MissySpacing.x12))
        known.forEach { (label, row) ->
            CandidateCard(label, row, enabled) { decision ->
                actions.decideProgressCandidate(row.dealId, draftId, row.itemId, decision, row.revision)
            }
        }
        if (!online) Meta("沒有網路，連上後才能改")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CandidateCard(label: String, row: DraftProgressRow, enabled: Boolean, decide: (DealProgressDecision) -> Unit) {
    val state = row.state
    val pending = state == DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING
    val kept = state == DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_KEPT
    val rejected = state == DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_REJECTED
    val conflict = pending && row.term != null && row.currentTerm != null && row.currentTerm != row.term
    val tag = "draft-progress:${row.itemId}"
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .padding(MissySpacing.x16)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Meta(label)
        if (conflict) {
            ValueRow("目前", termText(row.currentTerm))
            ValueRow("這次", termText(row.term))
        } else {
            T1Text(
                noOrphan(termText(if (kept) row.currentTerm else row.term)),
                MissyType.titleRow,
                if (rejected) MissyColors.textSecondary else MissyColors.textPrimary,
            )
        }
        if (row.quote.isNotBlank()) Meta(noOrphan("「${row.quote}」"), color = MissyColors.textPrimary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            if (pending) {
                SmallPillButton(
                    if (conflict) "留目前" else "不採用",
                    onClick = {
                        decide(
                            if (conflict) DealProgressDecision.DEAL_PROGRESS_DECISION_KEEP
                            else DealProgressDecision.DEAL_PROGRESS_DECISION_REJECT,
                        )
                    },
                    modifier = Modifier.testTag("$tag:no"),
                    enabled = enabled,
                )
                SmallPillButton(
                    if (conflict) "用這次" else "確認",
                    onClick = { decide(DealProgressDecision.DEAL_PROGRESS_DECISION_CONFIRM) },
                    modifier = Modifier.testTag("$tag:yes"),
                    enabled = enabled,
                )
            } else {
                when {
                    kept -> Meta("留目前的值", Modifier.padding(vertical = MissySpacing.x12))
                    rejected -> Meta("不採用", Modifier.padding(vertical = MissySpacing.x12))
                    else -> Meta("已記到商機", Modifier.padding(vertical = MissySpacing.x12), MissyColors.done)
                }
                SmallPillButton(
                    "復原",
                    onClick = { decide(DealProgressDecision.DEAL_PROGRESS_DECISION_RESTORE) },
                    modifier = Modifier.testTag("$tag:restore"),
                    enabled = enabled,
                )
            }
        }
    }
}

/** 票 #509：沿用原本推進卡的「已記到商機／復原」，用在 Missy 直接記到商機的項目。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DraftAutoProgressCard(action: DraftAutoAction, online: Boolean, busy: Boolean, actions: T1Actions) {
    val label = PROGRESS_ITEMS.firstOrNull { it.id == action.itemId }?.label ?: action.itemId
    val value = when {
        action.hasTerm() -> progressTermDisplay(action.term) { T1Format.date(it) }
        action.hasDone() && action.done -> "完成"
        else -> "未完成"
    }
    val tag = "draft-progress:${action.itemId}"
    val enabled = online && !busy
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .padding(MissySpacing.x16)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Meta(label)
        T1Text(noOrphan(value), MissyType.titleRow)
        if (action.quote.isNotBlank()) Meta(noOrphan("「${action.quote}」"), color = MissyColors.textPrimary)
        when (action.state) {
            DraftAutoState.DRAFT_AUTO_STATE_APPLIED -> {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    Meta("已記到商機", Modifier.padding(vertical = MissySpacing.x12), MissyColors.done)
                    SmallPillButton(
                        "復原",
                        onClick = { actions.undoDraftProgress(action.draftId, action.itemId) },
                        modifier = Modifier.testTag("$tag:restore"),
                        enabled = enabled,
                    )
                }
            }
            DraftAutoState.DRAFT_AUTO_STATE_UNDONE -> Meta("已復原", Modifier.padding(vertical = MissySpacing.x12))
            DraftAutoState.DRAFT_AUTO_STATE_KEPT -> Meta("你後來改過，留著不動", Modifier.padding(vertical = MissySpacing.x12))
            DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED -> Meta("已由新會議或你的選擇取代", Modifier.padding(vertical = MissySpacing.x12))
            else -> Unit
        }
    }
}

private fun termText(value: DealTermValue?): String =
    if (value == null) "完成" else progressTermDisplay(value) { T1Format.date(it) }

@Composable
private fun ValueRow(name: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
        T1Text(name, MissyType.meta, MissyColors.textSecondary, Modifier.padding(top = 2.dp))
        T1Text(noOrphan(value), MissyType.titleRow, modifier = Modifier.weight(1f))
    }
}
