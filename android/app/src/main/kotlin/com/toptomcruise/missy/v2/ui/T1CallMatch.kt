package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.designsystem.*

enum class CallSheetKind { Brand, ChangeBrand, Remember, Name }
private fun openItemCount(draft: DraftView): Int = draft.pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN } +
    draft.todos.count {
        it.state != TodoState.TODO_STATE_ADDED && it.state != TodoState.TODO_STATE_DISMISSED &&
            it.state != TodoState.TODO_STATE_SNOOZED && it.state != TodoState.TODO_STATE_DONE
    } + draft.letters.size
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallMatchCard(
    draft: DraftView, match: CallMatchView, onOpenName: () -> Unit, onChangeBrand: () -> Unit, onOpenPager: () -> Unit,
    showChangeBrand: Boolean = true,
    showUndoPrefill: Boolean = true,
    actions: T1Actions = object : T1Actions {},
) {
    val line = match.source == CallSource.LINE_CALL
    val brandResolved = match.chosenBrandId != null
    val brandName = match.chosenBrandName?.takeIf { it.isNotBlank() } ?: if (brandResolved) draft.deal?.brandDisplayName.orEmpty() else ""
    val title = when {
        match.remembered -> if (match.contactName.isNullOrBlank()) "姓名待補" else match.contactName
        match.contactName != null -> match.contactName
        line -> "這通 LINE 通話"
        else -> "這通通話"
    }
    val pendingName = match.remembered && match.contactName.isNullOrBlank()
    val meta = buildList {
        match.contactTitle?.takeIf { it.isNotBlank() }?.let(::add)
        match.lineName?.takeIf { it.isNotBlank() }?.let { add("LINE 名稱 $it") }
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.card)).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16).testTag("call-match-card"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Chip(if (line) "LINE 通話" else draft.callLabel?.directionLabel ?: "來電", MissyColors.sunken, MissyColors.textPrimary, icon = if (line) Icons.Rounded.Phone else Icons.Rounded.Call)
            Meta(metaLine(listOf(draft.dateLabel.orEmpty(), draft.durationLabel.orEmpty()).filter { it.isNotBlank() }))
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            if (brandResolved) BrandMonogram(brandName.ifBlank { "?" }.take(1), 40)
            else Box(Modifier.size(40.dp).missyDashedBorder(MissyColors.borderUi, cornerRadius = 20.dp), contentAlignment = Alignment.Center) {
                T1Text("?", MissyType.titleRow, MissyColors.textSecondary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                T1Text(if (brandResolved) brandName.ifBlank { "品牌" } else "品牌未定", MissyType.label,
                    if (brandResolved) MissyColors.textPrimary else MissyColors.textSecondary)
                T1Text(title, MissyType.titleEntity, if (pendingName) MissyColors.textSecondary else MissyColors.textPrimary, Modifier.testTag("call-match-title"))
                if (meta.isNotEmpty()) Meta(metaLine(meta))
            }
            if (pendingName) SmallPillButton("補姓名", onClick = onOpenName, modifier = Modifier.testTag("call-name-open"))
            else if (match.contactAutoFilled) SmallPillButton("改名", onClick = onOpenName, modifier = Modifier.testTag("call-name-open"))
        }
        if (match.remembered || draft.personalCall || (showChangeBrand && match.canChangeBrand && !match.remembered) || (showUndoPrefill && match.contactAutoFilled)) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (match.contactAutoFilled) Chip("Missy 填的", MissyColors.sunken, MissyColors.textPrimary)
                else if (match.remembered) Chip("已記住", MissyColors.doneTint, MissyColors.done, icon = Icons.Rounded.Check)
                if (draft.personalCall) SuspectedPrivateChip()
                if (showUndoPrefill && match.contactAutoFilled) {
                    SmallPillButton("復原", onClick = { actions.undoCallPrefill(draft.draftId) }, modifier = Modifier.testTag("call-prefill-undo"))
                }
                if (showChangeBrand && match.canChangeBrand && !match.remembered) {
                    SmallPillButton("改品牌", onClick = onChangeBrand, modifier = Modifier.testTag("call-change-brand"))
                }
            }
        }
        if (match.prefillState == com.toptomcruise.missy.v2.data.contact.CallPrefillState.AUTO_DISAMBIGUATE && match.disambiguationContacts.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.sunken).padding(MissySpacing.x12).testTag("call-disambiguate"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                T1Text("是不是這一位？", MissyType.label, MissyColors.textPrimary)
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    match.disambiguationContacts.forEach { option ->
                        val label = listOfNotNull(option.name, option.title?.takeIf { it.isNotBlank() }).joinToString("（")
                            .let { if (option.title.isNullOrBlank()) it else "$it）" }
                        SmallPillButton(
                            label,
                            onClick = { actions.confirmDisambiguatedContact(draft.draftId, option.id) },
                            modifier = Modifier.testTag("call-disambiguate:${option.id}"),
                        )
                    }
                    val fallbackName = match.disambiguationContacts.first().name
                    SmallPillButton(
                        "另一個人",
                        onClick = { actions.createSeparateCallContact(draft.draftId, fallbackName) },
                        modifier = Modifier.testTag("call-disambiguate-new"),
                    )
                }
            }
        } else if (match.suggestedOptions.isNotEmpty() && !match.remembered && match.chosenBrandId != null) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.sunken).padding(MissySpacing.x12).testTag("call-counterpart-options"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                T1Text("不確定是哪一位", MissyType.label, MissyColors.textPrimary)
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    match.suggestedOptions.forEachIndexed { index, option ->
                        SmallPillButton(
                            option,
                            onClick = { actions.pickSuggestedCounterpartOption(draft.draftId, option) },
                            modifier = Modifier.testTag("call-option:$index"),
                        )
                    }
                }
            }
        }
        if (draft.summary.conclusion.isNotBlank()) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.sunken).padding(MissySpacing.x12)) {
                T1Text(draft.summary.conclusion, MissyType.body, MissyColors.textPrimary, Modifier.testTag("call-summary"))
            }
        }
        if (brandResolved && !match.awaitingRemember && openItemCount(draft) > 0) {
            PrimaryPillButton("逐項處理（${numberWithUnit(openItemCount(draft), "項")}）", onClick = onOpenPager, fill = true, modifier = Modifier.testTag("call-open-pager"))
        }
    }
}
@Composable
fun CallMatchQuestionCard(
    match: CallMatchView, online: Boolean, onOpenPicker: () -> Unit, onConfirmSuggested: () -> Unit,
) {
    val line = match.source == CallSource.LINE_CALL
    val suggestion = match.suggestedBrandName?.takeIf { it.isNotBlank() }
    Column(
        Modifier.fillMaxWidth().border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised, RoundedCornerShape(MissyRadii.card)).padding(MissySpacing.x16).testTag("call-brand-question"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text(if (line) "這通 LINE 通話是哪個品牌？" else "這通電話是哪個品牌？", MissyType.titleCard)
        if (match.showCandidates && match.matched) {
            Meta("只列已存聯絡人的品牌，選一個就歸到那裡")
        } else if (suggestion != null) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.sunken).padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                T1Text("Missy 建議", MissyType.micro, MissyColors.textSecondary)
                T1Text(suggestion, MissyType.titleRow)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
            SmallPillButton(if (suggestion != null) "改選" else "選品牌", onClick = onOpenPicker, fill = suggestion == null,
                modifier = Modifier.weight(1f).testTag("call-pick-brand"))
            if (suggestion != null) {
                SmallPillButton("確認", onClick = onConfirmSuggested, filled = true, enabled = online,
                    fill = true, modifier = Modifier.weight(1f).testTag("call-confirm-brand"))
            }
        }
    }
}

@Composable
fun CallMatchSync(match: CallMatchView, actions: T1Actions, online: Boolean) {
    val cross = match.brandSync ?: return
    val error = match.brandError ?: if (cross.state == MutationSyncStateUi.REJECTED) {
        if (!online || cross.rejection == MutationRejectionUi.OTHER) "沒有網路，連上後再試" else "歸品牌沒有成功，請再試一次"
    } else null
    Column(Modifier.fillMaxWidth().testTag("call-match-sync"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        if (error != null) Meta(error, color = MissyColors.highlighterText, modifier = Modifier.testTag("call-match-error"))
        OnlineActionSyncRow(
            sync = cross, onRetry = actions::retryCrossBrand, onDiscard = actions::discardCrossBrand,
            retryTag = "call-brand-retry", discardTag = "call-brand-discard",
        )
    }
}
@Composable
fun CallMatchSheets(
    ui: T1Ui, draft: DraftView, sheet: CallSheetKind?, onSheet: (CallSheetKind?) -> Unit, actions: T1Actions,
    onNewDeal: (() -> Unit)? = null,
) {
    val match = draft.callMatch ?: return
    // 姓名還沒存好（等雲端或失敗）時面板不收：畫面重建也要接得回來。
    val nameSave = ui.callNameSave?.takeIf { it.draftId == draft.draftId }
    LaunchedEffect(nameSave?.done) {
        if (nameSave?.done == true) {
            actions.dismissCallNameSave()
            onSheet(null)
        }
    }
    when (sheet ?: CallSheetKind.Name.takeIf { nameSave != null && !nameSave.done }) {
        CallSheetKind.Brand, CallSheetKind.ChangeBrand -> {
            val changing = sheet == CallSheetKind.ChangeBrand
            val dealGroups = draft.deal?.brandGroups.orEmpty().associateBy { it.brandId }
            val allBrands = if (match.allBrands.isNotEmpty()) {
                match.allBrands.map { opt ->
                    BrandPickerBrand(opt.id, opt.name, dealGroups[opt.id]?.deals.orEmpty().map { BrandPickerDeal(it.dealId, it.shortName) })
                }
            } else {
                draft.deal?.brandGroups.orEmpty().map { g ->
                    BrandPickerBrand(g.brandId, g.brandDisplayName, g.deals.map { BrandPickerDeal(it.dealId, it.shortName) })
                }
            }
            val pickerBrands = if (!changing && match.candidateBrands.size > 1) {
                val ids = match.candidateBrands.map { it.id }.toSet()
                allBrands.filter { it.brandId in ids }.ifEmpty { match.candidateBrands.map { BrandPickerBrand(it.id, it.name) } }
            } else allBrands
            val seed = if (draft.deal?.newBrandName?.isNotBlank() == true || draft.deal?.newBrandError != null) {
                BrandPickerSeed(draft.deal?.newBrandName.orEmpty(), draft.deal?.newBrandName?.isNotBlank() == true, draft.deal?.newBrandError)
            } else null
            BrandPickerSheet(
                brands = pickerBrands, currentBrandId = match.chosenBrandId ?: draft.deal?.brandId.orEmpty(),
                online = ui.sync.online, sameBrandEnabled = !changing,
                sameDealEnabled = !changing || draft.deal?.actions?.pick == true,
                allowPickBrandWithDeals = draft.deal != null,
                onNewDeal = if (changing && onNewDeal != null) ({ onSheet(null); onNewDeal() }) else null,
                onPickBrand = { brandId -> onSheet(null); if (changing) actions.changeCallBrand(draft.draftId, brandId) else actions.pickCallBrand(draft.draftId, brandId) },
                onPickDeal = { brandId, dealId ->
                    onSheet(null)
                    if (changing && brandId == match.chosenBrandId && brandId == draft.deal?.brandId && draft.deal.actions.pick) {
                        actions.assignDeal(draft.draftId, dealId)
                    } else {
                        actions.assignDealToBrand(draft.draftId, brandId, dealId)
                    }
                },
                onCreateBrand = { name -> actions.createBrandForDraft(draft.draftId, name) },
                onDismiss = { onSheet(null) }, seed = seed, title = if (changing) "改選品牌或商機" else "選品牌或商機",
                dismissLabel = if (changing) "取消" else "先不選",
            )
        }
        CallSheetKind.Remember -> {
            val line = match.source == CallSource.LINE_CALL
            val brandName = match.chosenBrandName?.takeIf { it.isNotBlank() } ?: draft.deal?.brandDisplayName.orEmpty()
            MissyBottomSheet(
                title = if (line) "記住這個 LINE 名稱？" else "記住這支電話？",
                onDismissRequest = { onSheet(null); actions.declineRememberCall(draft.draftId) },
                actions = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
                        SmallPillButton("先不要", onClick = { onSheet(null); actions.declineRememberCall(draft.draftId) }, modifier = Modifier.weight(1f).testTag("call-remember-decline"))
                        SmallPillButton("記住", onClick = { onSheet(null); actions.rememberCallContact(draft.draftId) }, filled = true, fill = true, modifier = Modifier.weight(1f).testTag("call-remember-confirm"))
                    }
                },
            ) {
                Meta("姓名可之後再補")
                Spacer(Modifier.height(MissySpacing.x12))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.sunken).padding(MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    BrandMonogram(brandName.ifBlank { "?" }.take(1), 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        T1Text(brandName.ifBlank { "品牌" }, MissyType.label, MissyColors.textPrimary)
                        T1Text(if (line) "LINE 名稱 ${match.lineName.orEmpty()}" else "新聯絡人", MissyType.titleRow)
                    }
                }
            }
        }
        CallSheetKind.Name -> {
            var name by remember(draft.draftId) { mutableStateOf(nameSave?.name ?: match.contactName.orEmpty()) }
            val editing = !match.contactName.isNullOrBlank()
            val close = { actions.dismissCallNameSave(); onSheet(null) }
            MissyBottomSheet(
                title = if (editing) "改名字" else "補姓名", onDismissRequest = close,
                actions = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
                        SmallPillButton("取消", onClick = close, modifier = Modifier.weight(1f).testTag("call-name-cancel"))
                        SmallPillButton(if (nameSave?.saving == true) "儲存中…" else "儲存", onClick = { actions.saveCallContactName(draft.draftId, name) }, filled = true,
                            enabled = name.isNotBlank() && nameSave?.saving != true, fill = true, modifier = Modifier.weight(1f).testTag("call-name-save"))
                    }
                },
            ) {
                T1Input(value = name, onValueChange = { name = it }, singleLine = true, placeholder = "姓名", modifier = Modifier.fillMaxWidth().testTag("call-name-input"))
                nameSave?.error?.let { error ->
                    Spacer(Modifier.height(MissySpacing.x8))
                    Meta(error, color = MissyColors.highlighterText, modifier = Modifier.testTag("call-name-error"))
                }
                nameSave?.cloudNotice?.let { cloud ->
                    Spacer(Modifier.height(MissySpacing.x8))
                    ContactCloudBox("call-name-cloud-notice", cloud)
                }
            }
        }
        null -> Unit
    }
}
