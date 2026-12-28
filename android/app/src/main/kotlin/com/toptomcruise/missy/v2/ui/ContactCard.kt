package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.missyImeRoom

/*
 * 票 #375：聯絡人卡。每一欄點字就改，離開那一欄就存；對話裡和聯絡人頁是這同一個。
 * 欄位與順序照原本的聯絡人表單（先四欄，其餘收在「更多欄位」，有內容的一定看得到）。
 */

private val BASIC_FIELDS = listOf(ContactField.NAME, ContactField.PHONE, ContactField.LINE_NAME, ContactField.EMAIL)

internal fun contactFieldLabel(field: ContactField): String = when (field) {
    ContactField.NAME -> "姓名"
    ContactField.PHONE -> "手機"
    ContactField.LINE_NAME -> "LINE 名稱"
    ContactField.EMAIL -> "Email"
    ContactField.COMPANY -> "公司"
    ContactField.TITLE -> "職稱"
    ContactField.COMPANY_PHONE -> "公司電話"
    ContactField.EXTENSION -> "分機"
    ContactField.TAX_ID -> "統編"
}

/** 卡片的內容（不含外框）：呼叫端決定外框，對話要在底下多放一顆「復原」。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ContactCardFields(card: ContactCardState, actions: ContactCardActions, host: String, readOnly: Boolean = false) {
    val shown = ContactField.entries.filter {
        card.expanded || it in BASIC_FIELDS || card.values[it].orEmpty().isNotBlank() || it in card.edits
    }
    Column(Modifier.fillMaxWidth().testTag("contact-fields:${card.contactId}")) {
        ContactBrandRow(card, actions, readOnly)
        shown.forEach { field ->
            HorizontalDivider(color = MissyColors.borderSubtle)
            key(card.contactId, field) { ContactRow(card, field, actions, host, readOnly) }
        }
        if (!readOnly && (card.expanded || shown.size < ContactField.entries.size)) {
            HorizontalDivider(color = MissyColors.borderSubtle)
            Row(Modifier.fillMaxWidth().padding(horizontal = MissySpacing.x12), horizontalArrangement = Arrangement.Start) {
                SmallPillButton(
                    if (card.expanded) "收起欄位" else "更多欄位",
                    onClick = { actions.toggleMore(card.contactId) },
                    modifier = Modifier.testTag("contact-card-more:${card.contactId}"),
                )
            }
        }
    }
}

/** 聯絡人頁用的外框；對話裡的卡片沿用品牌卡的外框。 */
@Composable
internal fun ContactCardBox(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        modifier.fillMaxWidth().clip(shape).background(MissyColors.raised).border(MissyBorders.glass, MissyColors.borderSubtle, shape),
    ) { content() }
}

@Composable
private fun ContactRow(
    card: ContactCardState,
    field: ContactField,
    actions: ContactCardActions,
    host: String,
    readOnly: Boolean,
) {
    val id = card.contactId
    val label = contactFieldLabel(field)
    val value = card.values[field].orEmpty()
    val edit = card.edits[field]
    val tag = "contact-value:$id:${field.name}"
    val elsewhere = edit != null && otherCard(edit.host, host)
    if (readOnly || edit == null || edit.saving || elsewhere) {
        val saving = edit?.saving == true
        DisplayRow(
            label = label,
            value = if (saving) edit?.text.orEmpty() else value,
            note = if (saving) "儲存中…" else null,
            tag = tag,
            emphasized = field == ContactField.NAME,
            onClick = if (readOnly || saving) null else ({ actions.edit(id, field, host) }),
        )
        return
    }
    val leave by rememberUpdatedState({ actions.leave(id, field, host) })
    // 捲出畫面、收起對話、換頁都算離開這一欄。
    DisposableEffect(Unit) { onDispose { leave() } }
    var had by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .onFocusChanged {
                if (it.hasFocus) {
                    had = true
                } else if (had) {
                    had = false
                    leave()
                }
            }
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        T1Text(label, MissyType.label, MissyColors.textSecondary)
        T1Input(
            value = edit.text,
            onValueChange = { actions.type(id, field, it) },
            singleLine = true,
            autoFocus = edit.focus && (edit.host == null || edit.host == host),
            error = edit.error != null,
            onDone = { actions.save(id, field) },
            modifier = Modifier.fillMaxWidth().testTag("contact-input:$id:${field.name}"),
            below = {
                Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    edit.error?.let {
                        Meta(it, color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-error:$id:${field.name}"))
                    }
                    EditButtons(
                        confirm = if (edit.error == null) "完成" else "再試一次",
                        onConfirm = { actions.save(id, field) },
                        onCancel = { actions.cancel(id, field) },
                        tag = "$id:${field.name}",
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditButtons(confirm: String, onConfirm: () -> Unit, onCancel: () -> Unit, tag: String) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        SmallPillButton(confirm, onClick = onConfirm, modifier = Modifier.testTag("contact-field-done:$tag"))
        SmallPillButton("不改了", onClick = onCancel, modifier = Modifier.testTag("contact-field-cancel:$tag"))
    }
}

@Composable
private fun DisplayRow(
    label: String,
    value: String,
    note: String?,
    tag: String,
    emphasized: Boolean = false,
    onClick: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "修改$label", onClick = onClick))
            .testTag(tag)
            .heightIn(min = 52.dp)
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text(label, MissyType.meta, MissyColors.textSecondary, Modifier.widthIn(min = 72.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            T1Text(
                value.ifBlank { "點這裡填" },
                if (emphasized) MissyType.titleRow else MissyType.body,
                if (value.isBlank()) MissyColors.textSecondary else MissyColors.textPrimary,
            )
            note?.let { Meta(it) }
        }
    }
}

@Composable
private fun ContactBrandRow(card: ContactCardState, actions: ContactCardActions, readOnly: Boolean) {
    var picking by remember(card.contactId) { mutableStateOf(false) }
    var selected by remember(card.contactId) { mutableStateOf(emptyList<String>()) }
    var added by remember(card.contactId) { mutableStateOf(emptyList<String>()) }
    val edit = card.brandEdit
    val ids = edit?.brandIds ?: card.brandIds
    val names = ids.mapNotNull { id -> card.knownBrands.firstOrNull { it.id == id }?.name } + edit?.newNames.orEmpty()
    DisplayRow(
        label = "品牌",
        value = names.joinToString("、"),
        note = if (edit?.saving == true) "儲存中…" else null,
        tag = "contact-brands:${card.contactId}",
        onClick = if (readOnly || edit?.saving == true) {
            null
        } else {
            {
                selected = ids
                added = edit?.newNames.orEmpty()
                picking = true
            }
        },
    )
    if (readOnly) return
    edit?.error?.let { error ->
        Column(
            Modifier.fillMaxWidth().padding(start = MissySpacing.x16, end = MissySpacing.x16, bottom = MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Meta(error, color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-error:${card.contactId}:BRANDS"))
            EditButtons(
                confirm = "再試一次",
                onConfirm = { actions.setBrands(card.contactId, edit.brandIds, edit.newNames) },
                onCancel = { actions.cancelBrands(card.contactId) },
                tag = "${card.contactId}:BRANDS",
            )
        }
    }
    if (picking) {
        BrandPickerSheet(
            brands = card.knownBrands.map { BrandPickerBrand(it.id, it.name) },
            currentBrandId = "",
            online = true,
            sameBrandEnabled = true,
            onPickBrand = {},
            onPickDeal = { _, _ -> },
            onCreateBrand = null,
            onDismiss = {
                picking = false
                actions.setBrands(card.contactId, selected, added)
            },
            title = "所屬品牌",
            selectedBrandIds = selected.toSet(),
            onToggleBrand = { selected = if (it in selected) selected - it else selected + it },
            onStageBrand = { if (it !in added) added = added + it },
            dismissLabel = "完成",
        )
    }
}

/** 聯絡人頁：同一張卡，下面是掃描名片和刪除。 */
@Composable
internal fun ContactCardPage(ui: T1Ui, ed: ContactEditorView, actions: T1Actions) {
    BackHandler(enabled = !ed.saving) { actions.requestContactEditorBack() }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas).testTag("contact-editor")) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "編輯聯絡人", recording = ui.home.recording != null, onBack = actions::requestContactEditorBack, sub = true)
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // 先讓出鍵盤再捲：捲動區伸到鍵盤後面的話，系統會以為那一欄看得到、不捲。
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                if (ed.failed) {
                    ContactWarning("contact-save-failed") {
                        T1Text(ed.failedTitle ?: "沒有刪除，內容都還在。", MissyType.body, MissyColors.highlighterText)
                        ed.saveError?.let {
                            T1Text(it, MissyType.body, MissyColors.highlighterText, modifier = Modifier.testTag("contact-save-error"))
                        }
                    }
                }
                val card = ui.contactCard
                if (card == null) {
                    ContactWarning("contact-gone") { T1Text("這筆聯絡人已經刪掉了", MissyType.titleRow, MissyColors.highlighterText) }
                } else {
                    ContactCardBox { ContactCardFields(card, actions.contactCards, host = "page") }
                    SmallPillButton("掃描名片", onClick = actions::openContactCardScan, modifier = Modifier.testTag("contact-scan-card"))
                    SecondaryPillButton(
                        "刪除聯絡人",
                        onClick = actions::deleteContact,
                        fill = true,
                        modifier = Modifier.testTag("contact-delete"),
                    )
                }
                Spacer(Modifier.height(MissySpacing.x16))
            }
        }
        if (ed.scan?.phase == CardScanPhase.SOURCE) CardScanSourceSheet(ed, actions)
        if (ed.leaveConfirm) ContactLeaveSheet(reviewing = false, actions)
    }
}

/** 有沒存的字要離開時問一次；表單和卡片頁共用。 */
@Composable
internal fun ContactLeaveSheet(reviewing: Boolean, actions: T1Actions) {
    MissyBottomSheet(
        title = if (reviewing) "離開核對？" else "離開編輯？",
        onDismissRequest = actions::dismissContactLeave,
        actions = {
            SecondaryPillButton("放棄離開", onClick = actions::discardContactLeave, modifier = Modifier.testTag("contact-leave-discard"))
            PrimaryPillButton("繼續編輯", onClick = actions::dismissContactLeave, modifier = Modifier.testTag("contact-leave-continue"))
        },
    ) {
        Body(if (reviewing) "還沒儲存的內容會清空，名片照片也會刪除。" else "還沒儲存的內容會清空。")
    }
}
