package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import android.graphics.BitmapFactory
import java.io.FileInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

/** 個案頁與品牌頁共用的聯絡人區塊；兩頁都有新增入口（票 #341）。 */
@Composable
fun ContactsSection(
    contacts: List<ContactCardView>,
    onOpen: (String) -> Unit,
    onRetryDelete: (String) -> Unit,
    onDismissDelete: (String) -> Unit,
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
                SmallPillButton("＋ 加聯絡人", onClick = onAdd, modifier = Modifier.testTag("contact-add"))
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
                    ContactCardRow(contact, onOpen, onRetryDelete, onDismissDelete)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContactCardRow(
    contact: ContactCardView,
    onOpen: (String) -> Unit,
    onRetryDelete: (String) -> Unit,
    onDismissDelete: (String) -> Unit,
) {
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
        if (contact.deleteFailed) {
            Meta("刪除沒有送出，聯絡人還在", color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-delete-failed:${contact.id}"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                SmallPillButton("重試刪除", onClick = { onRetryDelete(contact.id) }, modifier = Modifier.testTag("contact-delete-retry:${contact.id}"))
                SmallPillButton("不刪了", onClick = { onDismissDelete(contact.id) }, modifier = Modifier.testTag("contact-delete-dismiss:${contact.id}"))
            }
        }
    }
}

/** 新增／編輯聯絡人全頁：只有這裡能看到電話全碼。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactEditorScreen(ui: T1Ui, actions: T1Actions) {
    val ed = ui.contactEditor ?: return
    val scan = ed.scan
    // 既有聯絡人在卡片上點字就改（票 #375）；整頁表單只剩新增和名片核對。
    if (ed.contactId != null && (scan == null || scan.phase == CardScanPhase.SOURCE)) return ContactCardPage(ui, ed, actions)
    val reviewing = scan?.phase == CardScanPhase.REVIEW
    val recognizing = scan?.phase == CardScanPhase.RECOGNIZING
    var pickerOpen by remember(ed.contactId) { mutableStateOf(false) }
    BackHandler(enabled = !ed.saving) { actions.requestContactEditorBack() }
    val title = when {
        reviewing -> "核對名片"
        recognizing -> "辨識名片"
        scan?.phase == CardScanPhase.PERMISSION_DENIED -> "加聯絡人"
        scan?.phase == CardScanPhase.UNREADABLE -> "新增聯絡人"
        else -> if (ed.isAdd) "新增聯絡人" else "編輯聯絡人"
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas).testTag("contact-editor")) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = title,
                recording = ui.home.recording != null,
                onBack = actions::requestContactEditorBack,
                sub = true,
            )
            when (scan?.phase) {
                CardScanPhase.PERMISSION_DENIED -> CardScanStateContent("沒有相機權限", Modifier.weight(1f)) {
                    PrimaryPillButton("到設定開啟", onClick = actions::openContactCardCameraSettings, fill = true, modifier = Modifier.testTag("card-scan-settings"))
                    SecondaryPillButton("選照片", onClick = actions::requestContactCardPhoto, fill = true, modifier = Modifier.testTag("card-scan-photo"))
                    SecondaryPillButton("自己輸入", onClick = actions::useManualContactInput, fill = true, modifier = Modifier.testTag("card-scan-manual"))
                }
                CardScanPhase.UNREADABLE -> CardScanStateContent("這張照片讀不到", Modifier.weight(1f)) {
                    PrimaryPillButton("重選照片", onClick = actions::requestContactCardPhoto, fill = true, modifier = Modifier.testTag("card-scan-photo"))
                    SecondaryPillButton("自己輸入", onClick = actions::useManualContactInput, fill = true, modifier = Modifier.testTag("card-scan-manual"))
                }
                CardScanPhase.FAILED -> CardScanStateContent("辨識沒有成功", Modifier.weight(1f)) {
                    PrimaryPillButton("再試一次", onClick = actions::retryContactCardRecognition, fill = true, modifier = Modifier.testTag("card-scan-retry"))
                    SecondaryPillButton("自己輸入", onClick = actions::useManualContactInput, fill = true, modifier = Modifier.testTag("card-scan-manual"))
                }
                CardScanPhase.RECOGNIZING -> {
                    CardScanRecognizing(ed, scan, Modifier.weight(1f))
                    Row(
                        Modifier.fillMaxWidth().background(MissyColors.canvas).padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        SecondaryPillButton("取消", onClick = actions::requestContactEditorBack, fill = true, modifier = Modifier.weight(1f).testTag("card-scan-cancel"))
                        SecondaryPillButton("改成自己輸入", onClick = actions::useManualContactInput, fill = true, modifier = Modifier.weight(1f).testTag("card-scan-manual"))
                    }
                }
                else -> {
                    if (reviewing) {
                        CardPhotoStrip(
                            imagePath = scan.imagePath,
                            placeholder = scan.placeholder,
                            scanning = false,
                            modifier = Modifier.padding(horizontal = MissySpacing.pageGutter).padding(top = MissySpacing.x4, bottom = MissySpacing.x8),
                        )
                    }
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
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    T1Text(ed.failedTitle ?: "沒有儲存，內容都還在。", MissyType.body, MissyColors.highlighterText)
                                    if (!ed.saveError.isNullOrBlank()) {
                                        T1Text(ed.saveError, MissyType.body, MissyColors.highlighterText, modifier = Modifier.testTag("contact-save-error"))
                                    }
                                }
                            }
                        }
                        if (ed.goneElsewhere) {
                            ContactWarning("contact-gone") {
                                T1Text("這筆聯絡人已在其他裝置刪除", MissyType.titleRow, MissyColors.highlighterText)
                                T1Text("剛打的內容沒有存。", MissyType.body, MissyColors.highlighterText)
                            }
                        }
                        ed.cloudNotice?.let { cloud ->
                            ContactWarning("contact-cloud-notice") {
                                T1Text("這筆聯絡人已在其他裝置更新，請確認後再存", MissyType.titleRow, MissyColors.highlighterText)
                                ContactCloudContent(cloud)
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
                                ed.pendingNewBrands.forEach { pending ->
                                    Box(Modifier.testTag("contact-new-brand:${pending.requestId}")) {
                                        Chip(pending.name, MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.Check)
                                    }
                                }
                                SmallPillButton("＋ 其他品牌", onClick = { pickerOpen = true }, modifier = Modifier.testTag("contact-brands-open"))
                            }
                            if (ContactProblem.BRAND_REQUIRED in ed.problems) {
                                Meta("請至少選一個品牌", color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-missing-brand"))
                            }
                        }
                        if (!reviewing) {
                            SmallPillButton(
                                "掃描名片",
                                onClick = actions::openContactCardScan,
                                enabled = !ed.saving,
                                modifier = Modifier.testTag("contact-scan-card"),
                            )
                        }
                        if (reviewing && scan.noFieldsRecognized) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                                    .background(MissyColors.sunken)
                                    .padding(MissySpacing.x12)
                                    .testTag("card-scan-no-fields"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                Icon(Icons.Rounded.Edit, contentDescription = null, tint = MissyColors.textSecondary, modifier = Modifier.size(18.dp))
                                T1Text("沒有認出欄位，可以自己填", MissyType.meta, MissyColors.textPrimary)
                            }
                        }
                        val cardShape = RoundedCornerShape(MissyRadii.card)
                        val ph = if (reviewing) "未辨識" else ""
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
                                if (ContactProblem.NAME_REQUIRED in ed.problems) "請填姓名" else null, "contact-missing-name", ph)
                            ContactField("手機", ed.phone, { actions.changeContactField(ContactField.PHONE, it) }, "contact-field-phone", placeholder = ph)
                            ContactField("LINE 名稱", ed.lineName, { actions.changeContactField(ContactField.LINE_NAME, it) }, "contact-field-lineName", placeholder = ph)
                            ContactField(
                                "Email", ed.email, { actions.changeContactField(ContactField.EMAIL, it) }, "contact-field-email",
                                when {
                                    ContactProblem.CONTACT_METHOD_REQUIRED in ed.problems -> "手機、LINE 名稱或 Email 至少填一項"
                                    ContactProblem.EMAIL_INVALID in ed.problems -> "Email 格式不對"
                                    else -> null
                                },
                                if (ContactProblem.EMAIL_INVALID in ed.problems && ContactProblem.CONTACT_METHOD_REQUIRED !in ed.problems) "contact-invalid-email" else "contact-missing-method",
                                ph,
                            )
                            if (reviewing || ed.moreExpanded) {
                                ContactField("公司", ed.company, { actions.changeContactField(ContactField.COMPANY, it) }, "contact-field-company", placeholder = ph)
                                ContactField("職稱", ed.title, { actions.changeContactField(ContactField.TITLE, it) }, "contact-field-title", placeholder = ph)
                                ContactField("公司電話", ed.companyPhone, { actions.changeContactField(ContactField.COMPANY_PHONE, it) }, "contact-field-companyPhone", placeholder = ph)
                                ContactField("分機", ed.phoneExtension, { actions.changeContactField(ContactField.EXTENSION, it) }, "contact-field-phoneExtension", placeholder = ph)
                                ContactField("統編", ed.taxId, { actions.changeContactField(ContactField.TAX_ID, it) }, "contact-field-taxId", placeholder = ph)
                            }
                        }
                        if (!reviewing) {
                            SecondaryPillButton(
                                if (ed.moreExpanded) "收起欄位" else "更多欄位",
                                onClick = actions::toggleContactMore,
                                enabled = !ed.saving,
                                fill = true,
                                modifier = Modifier.testTag("contact-more"),
                            )
                        }
                        if (!ed.isAdd && !reviewing) {
                            Spacer(Modifier.height(MissySpacing.x4))
                            SecondaryPillButton(
                                "刪除聯絡人",
                                onClick = actions::deleteContact,
                                enabled = !ed.saving && !ed.goneElsewhere,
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
                            enabled = !ed.saving && !ed.goneElsewhere && ed.problems.isEmpty() && ed.existing == null,
                            fill = true,
                            modifier = Modifier.weight(1f).testTag("contact-save"),
                        )
                    }
                }
            }
        }
        if (pickerOpen) {
            BrandPickerSheet(
                brands = ed.knownBrands.map { BrandPickerBrand(it.id, it.name) },
                currentBrandId = "",
                online = true,
                sameBrandEnabled = true,
                onPickBrand = {},
                onPickDeal = { _, _ -> },
                onCreateBrand = null,
                onDismiss = { pickerOpen = false },
                title = "所屬品牌",
                selectedBrandIds = ed.selectedBrandIds.toSet(),
                onToggleBrand = actions::toggleContactBrand,
                onStageBrand = actions::stageContactNewBrand,
                dismissLabel = "完成",
            )
        }
        if (scan?.phase == CardScanPhase.SOURCE) CardScanSourceSheet(ed, actions)
        ed.existingDetail?.let { ExistingContactSheet(it, actions::dismissExistingContact) }
        if (ed.leaveConfirm) {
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
    }
}

@Composable
private fun CardScanStateContent(title: String, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = MissySpacing.pageGutter).padding(top = MissySpacing.x16)) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                .padding(MissySpacing.x20)
                .testTag("card-scan-state"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
        ) {
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = MissyColors.textSecondary, modifier = Modifier.size(28.dp))
            }
            T1Text(title, MissyType.titleSection, textAlign = TextAlign.Center)
            actions()
        }
    }
}

@Composable
private fun CardScanRecognizing(ed: ContactEditorView, scan: CardScanView, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        CardPhotoStrip(scan.imagePath, scan.placeholder, scanning = true, modifier = Modifier.padding(horizontal = MissySpacing.pageGutter).padding(top = MissySpacing.x4, bottom = MissySpacing.x8))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = MissySpacing.pageGutter),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            if (ed.contextBrandName.isNotBlank()) Meta("加到 ${ed.contextBrandName}")
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x20)
                    .testTag("card-scan-recognizing"),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Box(Modifier.size(76.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.missyTint), contentAlignment = Alignment.Center) {
                    MissyMark(64.dp, MissyMood.Think)
                }
                T1Text("辨識名片中", MissyType.titleRow)
                CardScanProgress(scan.progress)
                Chip("只在手機上", MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.Lock)
            }
            val shape = RoundedCornerShape(MissyRadii.card)
            Column(
                Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised).border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                repeat(3) {
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        Box(Modifier.fillMaxWidth(0.25f).height(14.dp).background(MissyColors.sunken, RoundedCornerShape(MissyRadii.chip)))
                        Box(Modifier.fillMaxWidth().height(48.dp).background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMin)))
                    }
                }
            }
        }
    }
}

@Composable
private fun CardScanProgress(progress: Float) {
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(MissyColors.sunken)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) }
            .testTag("card-scan-progress"),
    ) {
        Box(Modifier.fillMaxWidth(clamped).fillMaxHeight().background(MissyColors.textPrimary, RoundedCornerShape(percent = 50)))
    }
}

@Composable
private fun CardPhotoStrip(
    imagePath: String?,
    placeholder: CardPreviewPlaceholder,
    scanning: Boolean,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, imagePath) {
        value = if (imagePath == null) null else withContext(Dispatchers.IO) {
            runCatching {
                FileInputStream(imagePath).use { stream -> BitmapFactory.decodeStream(stream)?.asImageBitmap() }
            }.getOrNull()
        }
    }
    val shape = RoundedCornerShape(MissyRadii.compactMax)
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(372f / 212f)
            .clip(shape)
            .background(MissyColors.raised)
            .border(1.dp, MissyColors.borderSubtle, shape)
            .testTag("card-scan-preview"),
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(bitmap = bmp, contentDescription = "名片照片", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else when (placeholder) {
            CardPreviewPlaceholder.SAMPLE_CARD -> FictionalCardArt(Modifier.fillMaxSize())
            CardPreviewPlaceholder.BLANK_PAPER -> Box(Modifier.fillMaxSize().background(MissyColors.raised))
            CardPreviewPlaceholder.NONE -> Box(Modifier.fillMaxSize().background(MissyColors.sunken))
        }
        if (scanning) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(MissyColors.textPrimary.copy(alpha = 0.3f)))
        }
    }
}

@Composable
private fun FictionalCardArt(modifier: Modifier = Modifier) {
    Column(modifier.padding(MissySpacing.x16), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        T1Text("晴禾選品股份有限公司", MissyType.label, MissyColors.textSecondary)
        T1Text("林彥廷", MissyType.titleEntity)
        T1Text("採購經理", MissyType.meta, MissyColors.textSecondary)
        Box(Modifier.fillMaxWidth().padding(vertical = MissySpacing.x4).height(1.dp).background(MissyColors.borderSubtle))
        T1Text("0912-345-678　lin@qinghe.example", MissyType.meta)
        T1Text("LINE 彥廷 Lin　統編 24567891", MissyType.meta, MissyColors.textSecondary)
    }
}

@Composable
internal fun CardScanSourceSheet(ed: ContactEditorView, actions: T1Actions) {
    MissyBottomSheet(title = "加聯絡人", onDismissRequest = actions::dismissContactCardScanSource) {
        Column(Modifier.fillMaxWidth().testTag("card-scan-source"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            if (ed.contextBrandName.isNotBlank()) {
                Meta("加到 ${ed.contextBrandName}", Modifier.padding(bottom = MissySpacing.x8))
            }
            CardScanOption("拍照", "card-scan-camera", 0, actions::requestContactCardCamera)
            CardScanOption("選照片", "card-scan-photo", 1, actions::requestContactCardPhoto)
            CardScanOption("自己輸入", "card-scan-manual", 2, actions::useManualContactInput)
        }
    }
}

@Composable
private fun CardScanOption(label: String, tag: String, kind: Int, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(MissyRadii.card)).clickable(role = Role.Button, onClick = onClick).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken), contentAlignment = Alignment.Center) {
            if (kind == 2) Icon(Icons.Rounded.Edit, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
            else ScanGlyph(kind)
        }
        T1Text(label, MissyType.titleRow, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

@Composable
private fun ScanGlyph(kind: Int) {
    val tint = MissyColors.textPrimary
    Canvas(Modifier.size(20.dp)) {
        val w = 1.8.dp.toPx()
        val stroke = Stroke(width = w)
        if (kind == 0) {
            drawRoundRect(tint, topLeft = Offset(size.width * 0.08f, size.height * 0.3f), size = Size(size.width * 0.84f, size.height * 0.56f), cornerRadius = CornerRadius(3.dp.toPx()), style = stroke)
            drawCircle(tint, radius = size.minDimension * 0.15f, center = center, style = stroke)
            drawLine(tint, Offset(size.width * 0.3f, size.height * 0.3f), Offset(size.width * 0.4f, size.height * 0.16f), strokeWidth = w)
            drawLine(tint, Offset(size.width * 0.4f, size.height * 0.16f), Offset(size.width * 0.6f, size.height * 0.16f), strokeWidth = w)
            drawLine(tint, Offset(size.width * 0.6f, size.height * 0.16f), Offset(size.width * 0.7f, size.height * 0.3f), strokeWidth = w)
        } else {
            drawRoundRect(tint, topLeft = Offset(size.width * 0.1f, size.height * 0.12f), size = Size(size.width * 0.8f, size.height * 0.76f), cornerRadius = CornerRadius(3.dp.toPx()), style = stroke)
            drawCircle(tint, radius = size.minDimension * 0.08f, center = Offset(size.width * 0.68f, size.height * 0.34f))
            drawLine(tint, Offset(size.width * 0.18f, size.height * 0.76f), Offset(size.width * 0.44f, size.height * 0.5f), strokeWidth = w)
            drawLine(tint, Offset(size.width * 0.44f, size.height * 0.5f), Offset(size.width * 0.82f, size.height * 0.82f), strokeWidth = w)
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
    placeholder: String = "",
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        T1Text(label, MissyType.label, MissyColors.textSecondary)
        T1Input(value = value, onValueChange = onChange, singleLine = true, placeholder = placeholder, modifier = Modifier.fillMaxWidth().testTag(tag))
        if (missing != null) {
            Meta(missing, color = MissyColors.highlighterText, modifier = if (missingTag.isEmpty()) Modifier else Modifier.testTag(missingTag))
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

/** 表單上需要使用者看一眼才能決定的提醒（黃底、黃框，跟儲存失敗同一套）。 */
/** 票 #292：雲端現在的內容（白底小卡），放在黃色提醒框裡。 */
@Composable
private fun ContactCloudContent(cloud: ContactCloudNoticeView) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.raised).padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        T1Text("雲端現在的內容", MissyType.label, MissyColors.textSecondary)
        T1Text(cloud.name.ifBlank { "未命名" }, MissyType.titleRow)
        if (cloud.title.isNotBlank()) Meta(cloud.title)
        if (cloud.email.isNotBlank()) Meta(cloud.email)
        if (cloud.brandNames.isNotEmpty()) Meta(cloud.brandNames.joinToString("、"))
    }
}

/** 信稿補 Email 與通話補姓名撞到別的手機修改時用；衝突那句話已在輸入框下方。 */
@Composable
internal fun ContactCloudBox(tag: String, cloud: ContactCloudNoticeView) {
    ContactWarning(tag) { ContactCloudContent(cloud) }
}

@Composable
internal fun ContactWarning(tag: String, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.compactMin)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.highlighterTint)
            .border(1.dp, MissyColors.highlighterText.copy(alpha = 0.6f), shape)
            .padding(MissySpacing.x12)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        content = content,
    )
}
