package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Phone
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
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.missyDashedBorder
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

enum class CallSheetKind { Brand, Remember, Name }

private fun openItemCount(draft: DraftView): Int = draft.pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN } +
    draft.todos.count {
        it.state != TodoState.TODO_STATE_ADDED && it.state != TodoState.TODO_STATE_DISMISSED &&
            it.state != TodoState.TODO_STATE_SNOOZED && it.state != TodoState.TODO_STATE_DONE
    } + draft.letters.size

@Composable
fun CallMatchCard(draft: DraftView, match: CallMatchView, onOpenName: () -> Unit, onOpenPager: () -> Unit) {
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
        }
        if (match.remembered || draft.personalCall) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
                if (match.remembered) Chip("已記住", MissyColors.doneTint, MissyColors.done, icon = Icons.Rounded.Check)
                if (draft.personalCall) SuspectedPrivateChip()
            }
        }
        if (draft.summary.conclusion.isNotBlank()) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.sunken).padding(MissySpacing.x12)) {
                T1Text(draft.summary.conclusion, MissyType.body, MissyColors.textPrimary, Modifier.testTag("call-summary"))
            }
        }
        if (brandResolved && !match.awaitingRemember) {
            PrimaryPillButton("逐項處理（${numberWithUnit(openItemCount(draft), "項")}）", onClick = onOpenPager, fill = true, modifier = Modifier.testTag("call-open-pager"))
        }
    }
}

@Composable
fun CallMatchQuestionCard(match: CallMatchView, onOpenPicker: () -> Unit) {
    val line = match.source == CallSource.LINE_CALL
    Column(
        Modifier.fillMaxWidth().border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.canvas, RoundedCornerShape(MissyRadii.card)).padding(MissySpacing.x16).testTag("call-brand-question"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text(if (line) "這通 LINE 通話是哪個品牌？" else "這通電話是哪個品牌？", MissyType.titleCard)
        SmallPillButton("選品牌", onClick = onOpenPicker, fill = true, modifier = Modifier.fillMaxWidth().testTag("call-pick-brand"))
    }
}

@Composable
fun CallMatchSheets(ui: T1Ui, draft: DraftView, sheet: CallSheetKind?, onSheet: (CallSheetKind?) -> Unit, actions: T1Actions) {
    val match = draft.callMatch ?: return
    when (sheet) {
        CallSheetKind.Brand -> {
            val allBrands = (match.allBrands.ifEmpty { draft.deal?.brandGroups?.map { CallBrandOptionView(it.brandId, it.brandDisplayName) }.orEmpty() })
                .map { BrandPickerBrand(it.id, it.name) }
            val seed = if (draft.deal?.newBrandName?.isNotBlank() == true || draft.deal?.newBrandError != null) {
                BrandPickerSeed(draft.deal?.newBrandName.orEmpty(), draft.deal?.newBrandName?.isNotBlank() == true, draft.deal?.newBrandError)
            } else null
            BrandPickerSheet(
                brands = allBrands, currentBrandId = draft.deal?.brandId.orEmpty(), online = ui.sync.online, sameBrandEnabled = true,
                onPickBrand = { brandId -> onSheet(null); actions.pickCallBrand(draft.draftId, brandId) },
                onPickDeal = { brandId, _ -> onSheet(null); actions.pickCallBrand(draft.draftId, brandId) },
                onCreateBrand = { name -> actions.createBrandForDraft(draft.draftId, name) },
                onDismiss = { onSheet(null) }, seed = seed, title = "選品牌", dismissLabel = "先不選",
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
            var name by remember(draft.draftId, sheet) { mutableStateOf("") }
            MissyBottomSheet(
                title = "補姓名", onDismissRequest = { onSheet(null) },
                actions = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
                        SmallPillButton("取消", onClick = { onSheet(null) }, modifier = Modifier.weight(1f).testTag("call-name-cancel"))
                        SmallPillButton("儲存", onClick = { actions.saveCallContactName(draft.draftId, name); onSheet(null) }, filled = true,
                            enabled = name.isNotBlank(), fill = true, modifier = Modifier.weight(1f).testTag("call-name-save"))
                    }
                },
            ) {
                T1Input(value = name, onValueChange = { name = it }, singleLine = true, placeholder = "姓名", modifier = Modifier.fillMaxWidth().testTag("call-name-input"))
            }
        }
        null -> Unit
    }
}
