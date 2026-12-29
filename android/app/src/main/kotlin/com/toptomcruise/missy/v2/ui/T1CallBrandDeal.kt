package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.missySharedBounds

internal enum class CallBrandDealStep { Brand, Deal, Suggested, Confirmed, Snoozed }

internal data class CallBrandDealState(
    val step: CallBrandDealStep,
    val brandId: String,
    val brandName: String,
    val brandConfirmed: Boolean,
    val brandPending: Boolean,
    val deals: List<DealOptionView>,
)

internal fun resolveCallBrandDealState(match: CallMatchView, deal: DraftDealView): CallBrandDealState {
    val confirmedId = match.chosenBrandId?.takeIf { it.isNotBlank() }
    val pendingId = match.pendingBrandId?.takeIf { it.isNotBlank() }
    val hasPendingBrand = !match.pendingBrandName.isNullOrBlank()
    val hasBrand = hasPendingBrand || confirmedId != null
    val suggestedBrand = match.suggestedBrandName?.takeIf { it.isNotBlank() && it != "未命名品牌" }
    val bothSuggested = !hasBrand && suggestedBrand != null &&
        deal.status == DealAssignmentStateUi.SUGGESTED && deal.dealId.isNotBlank() && deal.shortName.isNotBlank()
    val brandId = when {
        hasPendingBrand -> pendingId.orEmpty()
        confirmedId != null -> confirmedId
        bothSuggested -> deal.brandId
        else -> ""
    }
    val brandName = when {
        hasPendingBrand -> match.pendingBrandName.orEmpty()
        confirmedId != null -> match.chosenBrandName?.takeIf { it.isNotBlank() }
            ?: deal.brandDisplayName.takeIf { it.isNotBlank() && it != "未命名品牌" }.orEmpty()
        bothSuggested -> suggestedBrand.orEmpty()
        else -> ""
    }
    val brandConfirmed = !hasPendingBrand && confirmedId != null
    val brandPending = hasPendingBrand
    // 換品牌還沒收到雲端回覆（或失敗）時，絕不能把新品牌配到舊品牌的商機名稱上。
    val dealMatchesBrand = !hasPendingBrand || (pendingId != null && deal.brandId == pendingId)
    val step = when {
        bothSuggested -> CallBrandDealStep.Suggested
        !hasBrand -> CallBrandDealStep.Brand
        deal.snoozedLabel != null -> CallBrandDealStep.Snoozed
        dealMatchesBrand && deal.status == DealAssignmentStateUi.CONFIRMED && (deal.dealId.isNotBlank() || deal.shortName.isNotBlank()) -> CallBrandDealStep.Confirmed
        dealMatchesBrand && deal.status == DealAssignmentStateUi.SUGGESTED && deal.dealId.isNotBlank() -> CallBrandDealStep.Suggested
        else -> CallBrandDealStep.Deal
    }
    val brandDeals = if (brandId.isBlank()) {
        emptyList()
    } else {
        deal.brandGroups.firstOrNull { it.brandId == brandId }?.deals?.takeIf { it.isNotEmpty() }
            ?: if (deal.brandId == brandId) deal.allChoices.map { DealOptionView(it.dealId, it.shortName) } else emptyList()
    }
    return CallBrandDealState(
        step = step,
        brandId = brandId,
        brandName = brandName,
        brandConfirmed = brandConfirmed,
        brandPending = brandPending,
        deals = brandDeals,
    )
}

/**
 * 票 #546：通話草稿的品牌和商機合成同一張卡，先問品牌再問商機；
 * 已經知道品牌直接從商機開始問；已預填或已定案可直接顯示並改選（為 #541 預留）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallBrandDealCard(
    draftId: String,
    match: CallMatchView,
    deal: DraftDealView,
    online: Boolean,
    autoBusy: Boolean,
    actions: T1Actions,
    onOpenBrandPicker: () -> Unit,
    onChangeBrandPicker: () -> Unit,
    newDealRequestKey: Int = 0,
) {
    val state = resolveCallBrandDealState(match, deal)
    var expand by remember(draftId) { mutableStateOf<String?>(null) }
    var newName by remember(draftId) { mutableStateOf(deal.newDealName) }
    fun rememberName(name: String) {
        newName = name
        actions.rememberDealName(draftId, name)
    }
    LaunchedEffect(newDealRequestKey) {
        if (newDealRequestKey > 0) {
            expand = "new"
            if (newName.isBlank()) rememberName(deal.suggestedShortName)
        }
    }
    LaunchedEffect(deal.dealId) {
        if (deal.dealId.isNotBlank()) expand = null
    }
    LaunchedEffect(state.step) {
        if (state.step == CallBrandDealStep.Brand) expand = null
    }
    val line = match.source == CallSource.LINE_CALL
    val crossWaiting = match.brandSync?.state == MutationSyncStateUi.WAITING
    val crossRejected = match.brandSync?.state == MutationSyncStateUi.REJECTED
    val canPickDeal = online && !crossWaiting && !crossRejected && (
        if (state.brandConfirmed && deal.brandId == state.brandId) deal.actions.pick else state.brandId.isNotBlank()
    )

    when (state.step) {
        CallBrandDealStep.Brand -> {
            val suggestion = match.suggestedBrandName?.takeIf { it.isNotBlank() }
            val suggestedLabel = if (
                suggestion != null &&
                deal.status == DealAssignmentStateUi.SUGGESTED &&
                deal.shortName.isNotBlank() &&
                deal.brandDisplayName == suggestion
            ) {
                "$suggestion・${deal.shortName}"
            } else {
                suggestion
            }
            Column(
                Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12)
                    .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16).testTag("call-brand-question"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                T1Text("第 1 / 2 步", MissyType.label, MissyColors.textSecondary)
                T1Text(if (line) "這通 LINE 通話是哪個品牌？" else "這通電話是哪個品牌？", MissyType.titleCard)
                if (match.showCandidates && match.matched) {
                    Meta("只列已存聯絡人的品牌，選一個就歸到那裡")
                } else if (suggestedLabel != null) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin))
                            .background(MissyColors.sunken).padding(MissySpacing.x12),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        T1Text("Missy 建議", MissyType.micro, MissyColors.textSecondary)
                        T1Text(suggestedLabel, MissyType.titleRow)
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallPillButton(
                        if (suggestedLabel != null) "改選" else "選品牌",
                        onClick = onOpenBrandPicker,
                        fill = suggestedLabel == null,
                        modifier = Modifier.weight(1f).testTag("call-pick-brand"),
                    )
                    if (suggestedLabel != null) {
                        SmallPillButton(
                            "確認",
                            onClick = { actions.confirmSuggestedCallBrand(draftId) },
                            filled = true,
                            enabled = online,
                            fill = true,
                            modifier = Modifier.weight(1f).testTag("call-confirm-brand"),
                        )
                    }
                }
                CallBrandDealSync(match, deal, actions, online)
            }
        }

        CallBrandDealStep.Deal -> {
            Column(
                Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12)
                    .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16).testTag("call-deal-question"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    BrandMonogram(state.brandName.ifBlank { "?" }.take(1), 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        if (!match.matched) {
                            T1Text("第 2 / 2 步", MissyType.label, MissyColors.textSecondary)
                        }
                        if (state.brandName.isNotBlank()) {
                            T1Text(state.brandName, MissyType.titleRow, modifier = Modifier.testTag("deal-brand-name"))
                        }
                        T1Text("這通是哪個商機？", MissyType.titleCard)
                    }
                }
                if (state.deals.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        state.deals.forEach { option ->
                            SmallPillButton(
                                text = option.shortName,
                                onClick = {
                                    if (state.brandConfirmed && deal.brandId == state.brandId && deal.actions.pick) {
                                        actions.assignDeal(draftId, option.dealId)
                                    } else {
                                        actions.assignDealToBrand(draftId, state.brandId, option.dealId)
                                    }
                                },
                                enabled = canPickDeal,
                                modifier = Modifier.testTag("deal-action:PICK:${option.dealId}"),
                            )
                        }
                    }
                } else if (!state.brandPending) {
                    Meta("這個品牌還沒有商機，可以直接新增。")
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(
                        text = if (expand == "new") "收起" else "新增商機",
                        onClick = {
                            if (expand == "new") {
                                expand = null
                            } else {
                                expand = "new"
                                if (newName.isBlank()) rememberName(deal.suggestedShortName)
                            }
                        },
                        enabled = deal.actions.create || expand == "new",
                        modifier = Modifier.testTag("call-new-deal"),
                    )
                    SmallPillButton(
                        text = "改品牌",
                        onClick = onChangeBrandPicker,
                        modifier = Modifier.testTag("call-change-brand"),
                    )
                }
                MissyFoldContainer(expanded = expand == "new") {
                    DealNewPanel(
                        deal = deal,
                        draftId = draftId,
                        newName = newName,
                        enabled = deal.actions.allows(DealAssignKind.NEW, newName),
                        onNameChange = { rememberName(it) },
                        onSuggestion = { rememberName(it) },
                        onClose = { expand = null },
                        onCreate = { actions.createDealForDraft(draftId, newName) },
                        unassigned = false,
                    )
                }
                if (!online && match.brandSync == null && deal.assignment == null) {
                    Meta("沒有網路，連上後才能選商機或新增")
                }
                CallBrandDealSync(match, deal, actions, online)
            }
        }

        CallBrandDealStep.Suggested -> {
            Column(
                Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12)
                    .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16).testTag("call-brand-deal-suggested"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    BrandMonogram(state.brandName.ifBlank { "?" }.take(1), 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        if (state.brandName.isNotBlank()) {
                            T1Text(state.brandName, MissyType.titleRow, modifier = Modifier.testTag("deal-brand-name"))
                        }
                        T1Text(if (match.brandAutoPrefilled) "Missy 填的" else "已先幫你填好", MissyType.label, MissyColors.textSecondary)
                    }
                }
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.sunken).padding(MissySpacing.x12),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    T1Text(if (match.brandAutoPrefilled) "Missy 填的" else "Missy 建議", MissyType.micro, MissyColors.textSecondary)
                    T1Text(deal.shortName, MissyType.titleRow)
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallPillButton(
                        text = "改選",
                        onClick = onChangeBrandPicker,
                        modifier = Modifier.weight(1f).testTag("call-change-brand"),
                    )
                    if (match.brandAutoPrefilled) {
                        SmallPillButton(
                            text = "復原",
                            onClick = { actions.undoCallPrefill(draftId) },
                            enabled = !autoBusy,
                            modifier = Modifier.weight(1f).testTag("call-prefill-undo"),
                        )
                    } else {
                        SmallPillButton(
                            text = "確認",
                            onClick = {
                                if (state.brandConfirmed) actions.confirmDeal(draftId)
                                else actions.confirmSuggestedCallBrand(draftId)
                            },
                            filled = true,
                            enabled = if (state.brandConfirmed) deal.actions.confirm else online,
                            fill = true,
                            modifier = Modifier.weight(1f).testTag(
                                if (state.brandConfirmed) "deal-action:CONFIRM:$draftId" else "call-confirm-brand",
                            ),
                        )
                    }
                }
                CallBrandDealSync(match, deal, actions, online)
            }
        }

        CallBrandDealStep.Confirmed -> {
            val isAuto = deal.autoAssigned || match.canUndoPrefill
            Column(
                Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12).testTag("call-brand-deal-settled"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.doneTint)
                        .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Chip(if (match.canUndoPrefill) "Missy 填的" else "已歸到", if (match.canUndoPrefill) MissyColors.sunken else MissyColors.doneTint, if (match.canUndoPrefill) MissyColors.textPrimary else MissyColors.done)
                    T1Text(
                        listOf(state.brandName, deal.shortName).filter { it.isNotBlank() }.joinToString("・"),
                        MissyType.titleRow,
                        modifier = Modifier.weight(1f).missySharedBounds(
                            key = "deal-short:${deal.dealId}",
                            tag = "shared-deal-short:${deal.dealId}",
                        ),
                    )
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(
                        text = "改選",
                        onClick = onChangeBrandPicker,
                        modifier = Modifier.testTag("call-change-brand"),
                    )
                    if (isAuto) {
                        SmallPillButton(
                            text = if (match.canUndoPrefill) "復原" else "復原歸屬",
                            onClick = {
                                if (match.canUndoPrefill) actions.undoCallPrefill(draftId)
                                else actions.undoDraftAssignment(draftId)
                            },
                            enabled = (match.canUndoPrefill || online) && !autoBusy,
                            modifier = Modifier.testTag(if (match.canUndoPrefill) "call-prefill-undo" else "deal-auto-undo"),
                        )
                    }
                }
                if (deal.brandId.isNotBlank() && state.brandConfirmed) {
                    val total = (deal.choices.size + 1).coerceAtLeast(1)
                    val rowText = if (total == 2) "看這兩個商機" else "看所有商機"
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight)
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
                CallBrandDealSync(match, deal, actions, online)
            }
        }

        CallBrandDealStep.Snoozed -> {
            Column(
                Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12)
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16).testTag("deal-snoozed"),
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
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton("復原", onClick = { actions.restoreDeal(draftId) }, modifier = Modifier.testTag("deal-restore-later"))
                    SmallPillButton("改選", onClick = onChangeBrandPicker, modifier = Modifier.testTag("call-change-brand"))
                }
                CallBrandDealSync(match, deal, actions, online)
            }
        }
    }
    if (state.step != CallBrandDealStep.Brand && state.step != CallBrandDealStep.Deal) {
        MissyFoldContainer(expanded = expand == "new") {
            Column(
                Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12)
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16),
            ) {
                DealNewPanel(
                    deal = deal,
                    draftId = draftId,
                    newName = newName,
                    enabled = deal.actions.allows(DealAssignKind.NEW, newName),
                    onNameChange = { rememberName(it) },
                    onSuggestion = { rememberName(it) },
                    onClose = { expand = null },
                    onCreate = { actions.createDealForDraft(draftId, newName) },
                    unassigned = false,
                )
            }
        }
    }
}

@Composable
private fun CallBrandDealSync(match: CallMatchView, deal: DraftDealView, actions: T1Actions, online: Boolean) {
    if (match.brandSync != null) {
        CallMatchSync(match, actions, online)
    } else if (deal.assignment != null) {
        OnlineActionSyncRow(
            sync = deal.assignment,
            onRetry = actions::retryDealAssignment,
            onDiscard = actions::discardDealAssignment,
            retryTag = "deal-assignment-retry",
            discardTag = "deal-assignment-discard",
            modifier = Modifier.testTag("deal-assignment-sending"),
        )
    }
}
