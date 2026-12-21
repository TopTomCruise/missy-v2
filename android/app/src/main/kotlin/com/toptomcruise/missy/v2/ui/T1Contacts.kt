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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.contact.ContactProblem
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.missyImeRoom

/** 個案頁與品牌頁共用的聯絡人區塊；品牌頁不傳 onAdd（入口只有案子頁）。 */
@Composable
fun ContactsSection(
    contacts: List<ContactCardView>,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAdd: (() -> Unit)? = null,
) {
    if (contacts.isEmpty() && onAdd == null) {
        Row(
            modifier.fillMaxWidth().heightIn(min = MissySizes.minTouch).testTag("contacts-empty"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text("聯絡人", MissyType.label, MissyColors.textSecondary, Modifier.weight(1f))
            Meta("還沒有聯絡人")
        }
        return
    }
    Column(modifier.fillMaxWidth().testTag("contacts-section"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = MissySizes.minTouch),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text("聯絡人", MissyType.label, MissyColors.textSecondary, Modifier.weight(1f))
            if (onAdd != null) {
                SmallPillButton("加聯絡人", onClick = onAdd, modifier = Modifier.testTag("contact-add"))
            }
        }
        val shape = RoundedCornerShape(MissyRadii.card)
        if (contacts.isEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
                    .padding(MissySpacing.x16)
                    .testTag("contacts-empty"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Person, contentDescription = null, tint = MissyColors.textSecondary, modifier = Modifier.size(22.dp))
                }
                T1Text("還沒有聯絡人", MissyType.body, MissyColors.textSecondary)
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
                    .testTag("contacts-card"),
            ) {
                contacts.forEachIndexed { index, contact ->
                    if (index > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MissySpacing.x16)
                                .height(1.dp)
                                .background(MissyColors.borderSubtle),
                        )
                    }
                    ContactCardRow(contact, onOpen)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContactCardRow(contact: ContactCardView, onOpen: (String) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onOpen(contact.id) }
            .testTag("contact-card:${contact.id}")
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12), verticalAlignment = Alignment.Top) {
            BrandMonogram(contact.name.ifBlank { "?" }.take(1), 40)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text(contact.name.ifBlank { "未命名" }, MissyType.titleRow, modifier = Modifier.weight(1f))
                    if (contact.title.isNotBlank()) Meta(contact.title)
                }
                if (contact.company.isNotBlank()) Meta(contact.company)
                if (contact.brandNames.isNotEmpty()) {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        contact.brandNames.forEach { name -> Chip(name, MissyColors.sunken, MissyColors.textPrimary) }
                    }
                }
                if (contact.phoneMasked.isNotBlank() || contact.email.isNotBlank()) {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        if (contact.phoneMasked.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                                Icon(Icons.Rounded.Phone, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(16.dp))
                                Meta(contact.phoneMasked)
                            }
                        }
                        if (contact.email.isNotBlank()) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                                Icon(Icons.Rounded.Email, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(16.dp))
                                Meta(contact.email)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 新增／編輯聯絡人全頁：只有這裡能看到電話全碼。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactEditorScreen(ui: T1Ui, actions: T1Actions) {
    val ed = ui.contactEditor ?: return
    var pickerOpen by remember(ed.contactId) { mutableStateOf(false) }
    var brandQuery by remember { mutableStateOf("") }
    BackHandler(enabled = !ed.saving) { actions.requestContactEditorBack() }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas).testTag("contact-editor")) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = if (ed.isAdd) "新增聯絡人" else "編輯聯絡人",
                recording = ui.home.recording != null,
                onBack = actions::requestContactEditorBack,
                sub = true,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .missyImeRoom()
                    .padding(horizontal = MissySpacing.pageGutter),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                if (ed.isAdd && ed.contextBrandName.isNotBlank()) {
                    Meta("加到 ${ed.contextBrandName}", Modifier.padding(top = MissySpacing.x4))
                }
                if (ed.failed) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MissyRadii.compactMin))
                            .background(MissyColors.highlighterTint)
                            .border(1.dp, MissyColors.highlighterText.copy(alpha = 0.6f), RoundedCornerShape(MissyRadii.compactMin))
                            .padding(MissySpacing.x12)
                            .testTag("contact-save-failed"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text("!", MissyType.label, MissyColors.highlighterText)
                        T1Text("沒有儲存，內容都還在。", MissyType.body, MissyColors.highlighterText)
                    }
                }
                ed.existing?.let { existing ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MissyRadii.card))
                            .background(MissyColors.highlighterTint)
                            .border(1.5.dp, MissyColors.highlighterText.copy(alpha = 0.6f), RoundedCornerShape(MissyRadii.card))
                            .padding(MissySpacing.x12)
                            .testTag("contact-existing-panel"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text(existingTitle(ed.existingReason), MissyType.titleRow, MissyColors.highlighterText)
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.raised).padding(MissySpacing.x12),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                        ) {
                            BrandMonogram(existing.name.ifBlank { "?" }.take(1), 28, tone = 1)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                                    T1Text(existing.name, MissyType.titleRow)
                                    if (existing.title.isNotBlank()) Meta(existing.title)
                                }
                                if (existing.email.isNotBlank()) Meta(existing.email)
                                if (existing.phoneMasked.isNotBlank()) Meta(existing.phoneMasked)
                            }
                        }
                        PrimaryPillButton("看既有聯絡人", onClick = actions::showExistingContact, modifier = Modifier.testTag("contact-existing-view"))
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    T1Text("所屬品牌", MissyType.label, MissyColors.textSecondary)
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        ed.selectedBrandIds.forEach { id ->
                            val label = brandLabel(ed, id)
                            Chip(label, MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.Check)
                        }
                        if (ed.knownBrands.size > 1) {
                            SmallPillButton(
                                "＋ 其他品牌",
                                onClick = {
                                    brandQuery = ""
                                    pickerOpen = true
                                },
                                modifier = Modifier.testTag("contact-brands-open"),
                            )
                        }
                    }
                    if (ContactProblem.BRAND_REQUIRED in ed.problems) {
                        Meta("請至少選一個品牌", color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-missing-brand"))
                    }
                }
                val cardShape = RoundedCornerShape(MissyRadii.card)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(MissyColors.raised)
                        .border(MissyBorders.glass, MissyColors.borderSubtle, cardShape)
                        .padding(MissySpacing.x16),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    ContactField("姓名", ed.name, { actions.changeContactField(ContactField.NAME, it) }, "contact-field-name",
                        if (ContactProblem.NAME_REQUIRED in ed.problems) "請填姓名" else null, "contact-missing-name")
                    ContactField("手機", ed.phone, { actions.changeContactField(ContactField.PHONE, it) }, "contact-field-phone")
                    ContactField("LINE 名稱", ed.lineName, { actions.changeContactField(ContactField.LINE_NAME, it) }, "contact-field-lineName")
                    ContactField(
                        "Email", ed.email, { actions.changeContactField(ContactField.EMAIL, it) }, "contact-field-email",
                        when {
                            ContactProblem.CONTACT_METHOD_REQUIRED in ed.problems -> "手機、LINE 名稱或 Email 至少填一項"
                            ContactProblem.EMAIL_INVALID in ed.problems -> "Email 格式不對"
                            else -> null
                        },
                        if (ContactProblem.EMAIL_INVALID in ed.problems && ContactProblem.CONTACT_METHOD_REQUIRED !in ed.problems) {
                            "contact-invalid-email"
                        } else {
                            "contact-missing-method"
                        },
                    )
                    if (ed.moreExpanded) {
                        ContactField("公司", ed.company, { actions.changeContactField(ContactField.COMPANY, it) }, "contact-field-company")
                        ContactField("職稱", ed.title, { actions.changeContactField(ContactField.TITLE, it) }, "contact-field-title")
                        ContactField("公司電話", ed.companyPhone, { actions.changeContactField(ContactField.COMPANY_PHONE, it) }, "contact-field-companyPhone")
                        ContactField("分機", ed.phoneExtension, { actions.changeContactField(ContactField.EXTENSION, it) }, "contact-field-phoneExtension")
                        ContactField("統編", ed.taxId, { actions.changeContactField(ContactField.TAX_ID, it) }, "contact-field-taxId")
                    }
                }
                SecondaryPillButton(
                    if (ed.moreExpanded) "收起欄位" else "更多欄位",
                    onClick = actions::toggleContactMore,
                    enabled = !ed.saving,
                    fill = true,
                    modifier = Modifier.testTag("contact-more"),
                )
                if (!ed.isAdd) {
                    Spacer(Modifier.height(MissySpacing.x4))
                    SecondaryPillButton(
                        "刪除聯絡人",
                        onClick = actions::deleteContact,
                        enabled = !ed.saving,
                        fill = true,
                        modifier = Modifier.testTag("contact-delete"),
                    )
                }
                Spacer(Modifier.height(MissySpacing.x16))
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.canvas)
                    .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                SecondaryPillButton(
                    "取消",
                    onClick = actions::requestContactEditorBack,
                    enabled = !ed.saving,
                    fill = true,
                    modifier = Modifier.weight(1f).testTag("contact-cancel"),
                )
                PrimaryPillButton(
                    if (ed.saving) "儲存中…" else "儲存",
                    onClick = actions::saveContact,
                    enabled = !ed.saving && ed.problems.isEmpty() && ed.existing == null,
                    fill = true,
                    modifier = Modifier.weight(1f).testTag("contact-save"),
                )
            }
        }
        if (pickerOpen) {
            BrandPickerSheet(
                ed = ed,
                query = brandQuery,
                onQuery = { brandQuery = it },
                onToggle = actions::toggleContactBrand,
                onDismiss = { pickerOpen = false },
            )
        }
        ed.existingDetail?.let { ExistingContactSheet(it, actions::dismissExistingContact) }
        if (ed.leaveConfirm) {
            MissyBottomSheet(
                title = "離開編輯？",
                onDismissRequest = actions::dismissContactLeave,
                actions = {
                    SecondaryPillButton("放棄離開", onClick = actions::discardContactLeave, modifier = Modifier.testTag("contact-leave-discard"))
                    PrimaryPillButton("繼續編輯", onClick = actions::dismissContactLeave, modifier = Modifier.testTag("contact-leave-continue"))
                },
            ) {
                Body("還沒儲存的內容會清空。")
            }
        }
    }
}

private fun existingTitle(reason: String): String = when (reason) {
    "手機" -> "這個手機已有聯絡人"
    "Email" -> "這個 Email 已有聯絡人"
    else -> "這個手機或 Email 已有聯絡人"
}

private fun brandLabel(ed: ContactEditorView, id: String): String =
    ed.knownBrands.firstOrNull { it.id == id }?.name
        ?: if (id == ed.contextBrandId && ed.contextBrandName.isNotBlank()) ed.contextBrandName else "既有品牌"

@Composable
private fun ContactField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    tag: String,
    missing: String? = null,
    missingTag: String = "",
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        T1Text(label, MissyType.label, MissyColors.textSecondary)
        T1Input(value = value, onValueChange = onChange, singleLine = true, modifier = Modifier.fillMaxWidth().testTag(tag))
        if (missing != null) {
            Meta(missing, color = MissyColors.highlighterText, modifier = if (missingTag.isEmpty()) Modifier else Modifier.testTag(missingTag))
        }
    }
}

@Composable
private fun BrandPickerSheet(
    ed: ContactEditorView,
    query: String,
    onQuery: (String) -> Unit,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MissyBottomSheet(title = "所屬品牌", onDismissRequest = onDismiss) {
        T1Input(
            value = query,
            onValueChange = onQuery,
            singleLine = true,
            placeholder = "搜尋品牌",
            modifier = Modifier.fillMaxWidth().testTag("contact-brand-search"),
        )
        Spacer(Modifier.height(MissySpacing.x8))
        val filtered = ed.knownBrands.filter { query.isBlank() || it.name.contains(query.trim(), ignoreCase = true) }
        Column(Modifier.fillMaxWidth()) {
            if (filtered.isEmpty()) Meta("沒有符合的品牌")
            filtered.forEach { brand ->
                val selected = brand.id in ed.selectedBrandIds
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MissySizes.rowMinHeight)
                        .clickable(role = Role.Button) { onToggle(brand.id) }
                        .testTag("contact-brand-row:${brand.id}")
                        .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    BrandMonogram(brand.name.take(1), 28)
                    T1Text(brand.name, MissyType.titleRow, modifier = Modifier.weight(1f))
                    if (selected) {
                        Icon(Icons.Rounded.Check, contentDescription = "已選取", tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ExistingContactSheet(contact: ContactCardView, onDismiss: () -> Unit) {
    MissyBottomSheet(title = "既有聯絡人", onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().testTag("contact-existing-sheet"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            DetailRow("姓名", contact.name)
            if (contact.title.isNotBlank()) DetailRow("職稱", contact.title)
            if (contact.company.isNotBlank()) DetailRow("公司", contact.company)
            if (contact.brandNames.isNotEmpty()) DetailRow("品牌", contact.brandNames.joinToString("、"))
            if (contact.phoneMasked.isNotBlank()) DetailRow("手機", contact.phoneMasked)
            if (contact.companyPhoneMasked.isNotBlank()) DetailRow("公司電話", contact.companyPhoneMasked)
            if (contact.phoneExtension.isNotBlank()) DetailRow("分機", contact.phoneExtension)
            if (contact.lineName.isNotBlank()) DetailRow("LINE 名稱", contact.lineName)
            if (contact.email.isNotBlank()) DetailRow("Email", contact.email)
            if (contact.taxId.isNotBlank()) DetailRow("統編", contact.taxId)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Meta(label, modifier = Modifier.width(88.dp))
        Body(value, Modifier.weight(1f))
    }
}
