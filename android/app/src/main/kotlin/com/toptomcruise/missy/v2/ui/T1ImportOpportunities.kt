package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi
import com.toptomcruise.missy.v2.data.brandimport.OpportunityActionKind
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 票 #444：右滑採用、左滑稍後、按鈕移除；皆掛 4 秒復原，移除帶選填原因。 */
internal fun MissyRepository?.startImportOpportunity(
    opportunityId: String,
    kind: OpportunityActionKind,
    notify: (message: String, clientMutationId: String, reasons: List<String>) -> Unit,
) {
    val id = this?.deals?.opportunities?.start(opportunityId, kind) ?: return
    when (kind) {
        OpportunityActionKind.ADOPT -> notify("已採用，加入待辦", id, emptyList())
        OpportunityActionKind.SNOOZE -> notify("明天再提", id, emptyList())
        OpportunityActionKind.REMOVE -> notify("移除了", id, TODO_REMOVAL_REASON_LABELS)
    }
}

internal fun MissyRepository?.retryImportOpportunity(clientMutationId: String, scope: CoroutineScope) {
    val opportunities = this?.deals?.opportunities ?: return
    scope.launch(Dispatchers.IO) { opportunities.retry(clientMutationId) }
}

private val OPPORTUNITY_LADDER = listOf(DealPhase.PROSPECT, DealPhase.PROPOSAL, DealPhase.NEGOTIATION, DealPhase.WON)

/** 核定畫面 design/import-list-mock 第 3 張：最多 5 家；沒有就整段不出現。 */
@Composable
internal fun ImportOpportunitiesSection(
    cards: List<ImportOpportunityCardUi>,
    online: Boolean,
    actions: T1Actions,
) {
    if (cards.isEmpty()) return
    HomeSection(title = "近期有機會（${cards.size}）", meta = numberWithUnit(cards.size, "家"))
    cards.forEach { card ->
        key("impopp:${card.opportunityId}") { ImportOpportunityCard(card, online, actions) }
    }
}

@Composable
private fun ImportOpportunityCard(
    card: ImportOpportunityCardUi,
    online: Boolean,
    actions: T1Actions,
) {
    val onAdopt = { actions.startImportOpportunity(card.opportunityId, OpportunityActionKind.ADOPT) }
    val onSnooze = { actions.startImportOpportunity(card.opportunityId, OpportunityActionKind.SNOOZE) }
    val onRemove = { actions.startImportOpportunity(card.opportunityId, OpportunityActionKind.REMOVE) }
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    Box {
        SwipeCard(
            rightLabel = "採用",
            onRight = onAdopt,
            leftLabel = "明天再提",
            onLeft = onSnooze,
            rightBlocked = !online,
            leftBlocked = !online,
            onGestureBlocked = { offlineFlash = true },
            corner = MissyRadii.card,
            nudge = actions.swipeNudge("brief"),
            tag = "impopp-swipe:${card.opportunityId}",
            extraActions = if (online) listOf(CustomAccessibilityAction("移除") { onRemove(); true }) else emptyList(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .clickable(role = Role.Button, onClickLabel = "看這個商機") {
                        actions.openDealOf(card.brandId, card.dealId)
                    }
                    .swipeCardActions()
                    .testTag("impopp-card:${card.opportunityId}")
                    .padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                T1Text(card.brandName, MissyType.titleRow)
                OpportunityStageLadder(card.suggestedStage)
                Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    T1Text(card.nextStep, MissyType.body)
                    if (card.dueDate.isNotBlank()) {
                        val label = runCatching { LocalDate.parse(card.dueDate) }
                            .getOrNull()
                            ?.let { "${T1Format.date(it)}前" }
                            ?: card.dueDate
                        Meta(label)
                    }
                }
                // DESIGN.md §1 & §3：客戶／檔案原話一律 pen 藍字配 pen.tint 底與「」。
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissySpacing.x12))
                        .background(MissyColors.penTint)
                        .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
                ) {
                    Text(
                        noOrphan("「${card.quote}」"),
                        style = MissyType.meta,
                        color = MissyColors.pen,
                        modifier = Modifier.testTag("impopp-quote:${card.opportunityId}"),
                    )
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    card.failedId?.let { failed ->
                        OnlineActionSyncRow(
                            sync = MutationSyncView(
                                state = MutationSyncStateUi.REJECTED,
                                clientMutationId = failed,
                                onlineAction = true,
                                retryEnabled = online,
                            ),
                            onRetry = actions::retryImportOpportunity,
                        )
                    }
                    SmallPillButton(
                        "移除",
                        onClick = onRemove,
                        enabled = online,
                        modifier = Modifier.testTag("impopp-remove:${card.opportunityId}"),
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = offlineFlash,
            modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            OfflineFlashIcon()
        }
    }
}

/** 核定畫面第 3 張的四階進度梯：潛在 → 提案／報價 → 議價 → 成交。 */
@Composable
private fun OpportunityStageLadder(stage: DealPhase) {
    val active = stageLadderIndex(stage).coerceAtLeast(0)
    Row(Modifier.fillMaxWidth()) {
        OPPORTUNITY_LADDER.forEachIndexed { index, step ->
            val current = index == active
            val reached = index <= active
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                    val cy = size.height / 2f
                    val cx = size.width / 2f
                    val r = 6.dp.toPx()
                    if (index > 0) {
                        val color = if (index <= active) MissyColors.textPrimary else MissyColors.borderStrong
                        drawLine(color, Offset(0f, cy), Offset(cx - r, cy), strokeWidth = 2.dp.toPx())
                    }
                    if (index < OPPORTUNITY_LADDER.lastIndex) {
                        val color = if (index < active) MissyColors.textPrimary else MissyColors.borderStrong
                        drawLine(color, Offset(cx + r, cy), Offset(size.width, cy), strokeWidth = 2.dp.toPx())
                    }
                    if (reached) {
                        drawCircle(MissyColors.textPrimary, r, Offset(cx, cy))
                    } else {
                        drawCircle(MissyColors.canvas, r, Offset(cx, cy))
                        drawCircle(MissyColors.borderStrong, r, Offset(cx, cy), style = Stroke(width = 2.dp.toPx()))
                    }
                }
                Text(
                    formatStageLabel(step),
                    style = MissyType.micro.copy(fontWeight = if (current) FontWeight.Bold else MissyType.micro.fontWeight),
                    color = if (current) MissyColors.textPrimary else MissyColors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
