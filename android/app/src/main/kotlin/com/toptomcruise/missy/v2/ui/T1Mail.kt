package com.toptomcruise.missy.v2.ui

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.LetterBody
import com.toptomcruise.missy.v2.data.draft.RewriteChoice
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.noOrphan
import java.util.UUID

@Composable
fun MailTab(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    val email = draft.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
    val line = draft.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_LINE }
    MailModeControl(session.mailMode) {
        session.mailMode = it
        actions.setMailMode(it)
    }
    if (session.mailMode == MailMode.Line && line != null) {
        LineLetterCard(line, draft.letterSync[line.id] ?: MutationSyncView.Synced, ui.sync.online, session, actions)
        return
    }
    if (email == null) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .padding(MissySpacing.x20),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            RowText("這場沒有信稿")
            Meta("有信稿時會出現在這裡。")
        }
        return
    }
    LaunchedEffect(session.edit) {
        if (session.edit == LetterFieldUi.Body && session.bodyDraft == null) {
            session.bodyDraft = actions.letterDraft(email.id, LetterField.LETTER_FIELD_BODY) ?: letterBody(email)
        }
    }
    val letterSync = draft.letterSync[email.id] ?: MutationSyncView.Synced
    val mailShape = RoundedCornerShape(MissyRadii.card)
    val innerCorner = concentricRadius(MissyRadii.card, MissySpacing.x16)
    val mail = ui.mailContacts?.takeIf { it.letterId == email.id }
    val startDirect: () -> Unit = {
        session.toDraft = actions.letterDraft(email.id, LetterField.LETTER_FIELD_TO) ?: recipientsText(email)
        session.edit = LetterFieldUi.To
    }
    val emailCard: @Composable () -> Unit = {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(mailShape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, mailShape)
            .padding(MissySpacing.x16)
            .testTag("letter-card:${email.id}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Text("信稿${NO_BREAK_SPACE}·${NO_BREAK_SPACE}Email", MissyType.micro)
            if (email.editedByHuman && letterSync.state == MutationSyncStateUi.SYNCED) {
                Chip("已修改", MissyColors.sunken, MissyColors.textPrimary)
            }
            Spacer(Modifier.weight(1f))
            T1MoreIcon(
                onClick = {
                    session.moreKind = "mail"
                    session.moreId = email.id
                    session.sheet = SheetKind.More
                },
                modifier = Modifier.testTag("letter-more:${email.id}"),
            )
        }
        MutationSyncBlock(
            letterSync,
            actions,
            online = ui.sync.online,
            corner = innerCorner,
            retryTag = "letter-sync-retry:${email.id}",
            discardTag = "letter-sync-discard:${email.id}",
        )
        // 有沒有新建議只看存下的待決建議。正在改字時才到的，只出提示條、點了才攤開。
        val suggestion = draft.suggestions.firstOrNull { it.letterId == email.id }
        val suggestionWaits = suggestion != null && session.edit != null && session.revealedSuggestionId != suggestion.id
        if (suggestion != null && suggestionWaits) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                SecondaryPillButton("有新建議${NO_BREAK_SPACE}·${NO_BREAK_SPACE}點此查看", onClick = {
                    session.revealedSuggestionId = suggestion.id
                })
            }
        }
        if (!ui.sync.online && session.edit != null) {
            Row(Modifier.fillMaxWidth()) {
                Chip("離線${NO_BREAK_SPACE}·${NO_BREAK_SPACE}改好的內容先存在手機", MissyColors.raised, MissyColors.textPrimary, outlined = true)
            }
        }
        if (mail != null && session.edit != LetterFieldUi.To) {
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                mail.recipients.forEach { row ->
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        ContactRecipientRow(
                            email = email,
                            row = row,
                            onOpen = {
                                if (row.noEmail) actions.openMailRowRecipientPicker(email.id, row.index)
                                else actions.openMailRecipientPicker(email.id)
                            },
                        )
                        if (row.editingEmail) {
                            ContactRowEmailEditor(email = email, row = row, actions = actions)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    SmallPillButton(
                        "加收件人",
                        onClick = { actions.openMailRecipientPicker(email.id) },
                        modifier = Modifier.testTag("letter-add-recipient:${email.id}"),
                    )
                }
                if (mail.recipients.none { it.updateFailed != null }) {
                    mail.updateFailed?.let { message ->
                        Meta(message, color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-mail-update-failed"))
                    }
                }
                mail.changedNotice?.let { message ->
                    Meta(message, color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-recipient-changed"))
                }
            }
        } else {
            MailField(
                label = "收件人",
                value = if (session.edit == LetterFieldUi.To) session.toDraft else recipientsText(email),
                isEditing = session.edit == LetterFieldUi.To,
                onChange = {
                    session.toDraft = it
                    actions.setLetterDraft(email.id, LetterField.LETTER_FIELD_TO, it)
                },
                onStart = startDirect,
                autoFocus = session.edit == LetterFieldUi.To,
                keyboardTypeEmail = true,
                openTag = "letter-open:TO:${email.id}",
            )
        }
        MailField(
            label = "主旨",
            value = if (session.edit == LetterFieldUi.Subject) session.subjectDraft else email.subject,
            isEditing = session.edit == LetterFieldUi.Subject,
            onChange = {
                session.subjectDraft = it
                actions.setLetterDraft(email.id, LetterField.LETTER_FIELD_SUBJECT, it)
            },
            onStart = {
                session.subjectDraft = actions.letterDraft(email.id, LetterField.LETTER_FIELD_SUBJECT) ?: email.subject
                session.edit = LetterFieldUi.Subject
            },
            autoFocus = session.edit == LetterFieldUi.Subject,
            openTag = "letter-open:SUBJECT:${email.id}",
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
        if (session.edit == LetterFieldUi.Body) {
            T1Input(
                value = session.bodyDraft.orEmpty(),
                onValueChange = {
                    session.bodyDraft = it
                    actions.setLetterDraft(email.id, LetterField.LETTER_FIELD_BODY, it)
                },
                placeholder = "信件內文",
                minHeight = 240.dp,
                maxLines = 30,
                autoFocus = true,
                // 長信留在一個視窗高的範圍內自己捲，游標那一行才留得住。
                modifier = Modifier.heightIn(max = 360.dp).testTag("letter-body-input:${email.id}"),
            )
        } else {
            Column(Modifier.fillMaxWidth()) {
                email.paragraphs.forEach { paragraph ->
                    if (paragraph.text.isNotBlank()) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MissySizes.minTouch)
                                .clip(RoundedCornerShape(MissyRadii.chip))
                                .testTag("letter-open:BODY:${email.id}")
                                .clickable(role = Role.Button) {
                                    session.bodyDraft = actions.letterDraft(email.id, LetterField.LETTER_FIELD_BODY)
                                        ?: letterBody(email)
                                    session.edit = LetterFieldUi.Body
                                }
                                .padding(vertical = MissySpacing.x8),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Body(paragraph.text, color = MissyColors.textPrimary)
                        }
                    }
                    paragraph.pendingId?.let { pendingId ->
                        val pending = draft.pending.firstOrNull { it.id == pendingId }
                        if (pending != null) PendingBlock(pending, paragraph.text, ui, session, actions, corner = innerCorner)
                    }
                }
            }
        }
        val rewriting = draft.rewriting[email.id]
        // 改第 2 段；只有一段的信改整封（雲端的第 0 段）。「重新改寫」也照現在的內容走同一條。
        val rewrite: (RewriteChoice) -> Unit = { choice ->
            val paragraph = if (email.paragraphs.size > 1) 1 else 0
            actions.rewrite(email.id, LetterField.LETTER_FIELD_BODY, paragraph, choice.key)
        }
        if (suggestion != null && !suggestionWaits) {
            SideEffect { session.revealedSuggestionId = suggestion.id }
            SuggestionDiff(
                suggestion = suggestion,
                availability = ui.draft?.suggestionActions?.get(suggestion.id) ?: SuggestionDecisionAvailability.None,
                onKeep = {
                    actions.decideSuggestion(suggestion.id, false)?.let {
                        session.notice = NoticeView("保留你的原文", UndoView(it, "保留你的原文"))
                    }
                },
                onAccept = {
                    actions.decideSuggestion(suggestion.id, true)?.let {
                        session.notice = NoticeView("已採用這段改寫", UndoView(it, "已採用這段改寫"))
                        // 開著內文但沒改字：收起來，不讓按「完成」把舊內文蓋回去。改過字的留著給人決定。
                        if (session.edit == LetterFieldUi.Body && session.bodyDraft.let { text -> text == null || text == letterBody(email) }) {
                            session.edit = null
                            session.bodyDraft = null
                        }
                    }
                },
                onRewriteAgain = suggestion.ask?.let { choice -> { rewrite(choice) } },
                busy = rewriting != null,
            )
        }
        if (rewriting != null) {
            val label = RewriteChoice.entries.firstOrNull { it.key == rewriting }?.label ?: rewriting
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Box(Modifier.size(8.dp).background(MissyColors.missy, RoundedCornerShape(percent = 50)))
                Meta("Missy 正在照「$label」改寫", color = MissyColors.textPrimary)
            }
        }
        if (session.edit != null) {
            val kind = when (session.edit) {
                LetterFieldUi.To -> LetterActionKind.TO
                LetterFieldUi.Subject -> LetterActionKind.SUBJECT
                else -> LetterActionKind.BODY
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PrimaryPillButton(
                    "完成",
                    onClick = { commitEmail(session, email, actions) },
                    modifier = Modifier.testTag("letter-action:${kind.name}:${email.id}"),
                    // 亮不亮只由資料層那一個答案決定（亮著 ⇔ 按下去會收下）。
                    enabled = email.actions.allows(kind),
                )
            }
        }
        email.attachments.filter { it.id.isNotEmpty() }.forEach { attachment ->
            AttachmentChip(
                attachment,
                removable = true,
                enabled = email.actions.allows(LetterActionKind.ATTACHMENT_REMOVE, attachment.id),
                removeTag = "letter-action:ATTACHMENT_REMOVE:${email.id}:${attachment.id}",
            ) {
                actions.removeAttachment(email.id, attachment.id)
            }
        }
        RevisionBox(
            busy = rewriting != null,
            tagPrefix = "letter-rewrite:${email.id}",
            onRewrite = rewrite,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
        ) {
            AttachmentPicker(email, actions, enabled = email.actions.allows(LetterActionKind.ATTACHMENT_ADD)) {
                SecondaryPillButton(
                    "上傳附件",
                    onClick = it,
                    modifier = Modifier.testTag("letter-action:ATTACHMENT_ADD:${email.id}"),
                    enabled = email.actions.allows(LetterActionKind.ATTACHMENT_ADD),
                )
            }
        }
    }
    }
    emailCard()
    if (mail != null && mail.pickerOpen) {
        RecipientPickerSheet(
            mail = mail,
            onPick = { contactId -> actions.pickMailRecipient(email.id, contactId) },
            onDirect = {
                actions.dismissMailRecipientPicker()
                startDirect()
            },
            onDismiss = actions::dismissMailRecipientPicker,
        )
    }
}

@Composable
private fun ContactRecipientRow(email: LetterView, row: MailRecipientRowView, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("收件人", MissyType.meta, modifier = Modifier.width(44.dp))
        Row(
            Modifier
                .weight(1f)
                .heightIn(min = MissySizes.minTouch)
                .testTag("letter-open:TO:${email.id}")
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(vertical = MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Body(row.label, Modifier.weight(1f))
            if (row.noEmail) {
                Chip("沒有 Email", MissyColors.highlighterTint, MissyColors.highlighterText)
            }
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
    }
}

@Composable
private fun ContactRowEmailEditor(
    email: LetterView,
    row: MailRecipientRowView,
    actions: T1Actions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        T1Text("Email", MissyType.label, MissyColors.textSecondary)
        T1Input(
            value = row.emailDraft,
            onValueChange = { actions.setContactMailEmail(email.id, it) },
            singleLine = true,
            placeholder = "直接打 Email",
            modifier = Modifier.fillMaxWidth().testTag("contact-store-email"),
            action = {
                PrimaryPillButton(
                    if (row.saving) "儲存中…" else if (row.updateFailed != null) "再試一次" else "存回",
                    onClick = { actions.storeBackContactEmail(email.id) },
                    enabled = !row.saving && ContactRules.emailValid(row.emailDraft),
                    modifier = Modifier.testTag("letter-open:STORE_BACK:${email.id}"),
                )
            },
        )
        row.emailError?.let { error ->
            Meta(error, color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-email-error"))
        }
        row.updateFailed?.let { message ->
            Meta(message, color = MissyColors.highlighterText, modifier = Modifier.testTag("contact-mail-update-failed"))
        }
        row.cloudNotice?.let { ContactCloudBox("contact-mail-cloud-notice", it) }
    }
}

@Composable
private fun RecipientPickerSheet(
    mail: MailContactsView,
    onPick: (String) -> Unit,
    onDirect: () -> Unit,
    onDismiss: () -> Unit,
) {
    MissyBottomSheet(title = "選收件人", onDismissRequest = onDismiss) {
        Meta("${mail.brandName}的聯絡人")
        Spacer(Modifier.height(MissySpacing.x8))
        Column(Modifier.fillMaxWidth()) {
            if (mail.contacts.isEmpty()) Meta("這個品牌還沒有聯絡人")
            mail.contacts.forEach { contact ->
                val selected = contact.id == mail.recipientContactId || contact.id in mail.selectedContactIds
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MissySizes.rowMinHeight)
                        .clip(RoundedCornerShape(MissyRadii.row))
                        .clickable(role = Role.Button) { onPick(contact.id) }
                        .testTag("recipient-row:${contact.id}")
                        .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    BrandMonogram(contact.name.ifBlank { "?" }.take(1), 36, tone = 1)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                            T1Text(contact.name, MissyType.titleRow)
                            if (contact.title.isNotBlank()) Meta(contact.title)
                        }
                        Meta(contact.email.ifBlank { "沒有 Email" })
                    }
                    if (selected) {
                        Icon(Icons.Rounded.Check, contentDescription = "目前選取", tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
                    } else {
                        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                    }
                }
            }
            Spacer(Modifier.height(MissySpacing.x8))
            SecondaryPillButton("直接打字", onClick = onDirect, fill = true, modifier = Modifier.testTag("recipient-direct"))
        }
    }
}

@Composable
private fun MailField(
    label: String,
    value: String,
    isEditing: Boolean,
    onChange: (String) -> Unit,
    onStart: () -> Unit,
    autoFocus: Boolean,
    keyboardTypeEmail: Boolean = false,
    /** 打開這一欄編輯的入口（測試列舉入口用）。 */
    openTag: String = "",
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(label, MissyType.meta, modifier = Modifier.width(44.dp))
        if (isEditing) {
            T1Input(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                autoFocus = autoFocus,
                modifier = Modifier.weight(1f),
            )
        } else {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = MissySizes.minTouch)
                    .then(if (openTag.isEmpty()) Modifier else Modifier.testTag(openTag))
                    .clickable(role = Role.Button, onClick = onStart)
                    .padding(vertical = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Body(value.ifEmpty { "未填寫" })
            }
        }
    }
}

@Composable
private fun MailModeControl(mode: MailMode, onChange: (MailMode) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMax))
            .background(MissyColors.sunken)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        listOf(MailMode.Email to "Email", MailMode.Line to "LINE").forEach { (value, label) ->
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = MissySizes.minTouch)
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(if (mode == value) MissyColors.raised else MissyColors.sunken)
                    .clickable(role = Role.Tab) { onChange(value) },
                contentAlignment = Alignment.Center,
            ) {
                T1Text(
                    label,
                    MissyType.label,
                    if (mode == value) MissyColors.textPrimary else MissyColors.textSecondary,
                )
            }
        }
    }
    Spacer(Modifier.height(MissySpacing.x12))
}

@Composable
private fun RevisionBox(busy: Boolean, tagPrefix: String, onRewrite: (RewriteChoice) -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("請 Missy 改", MissyType.micro)
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                RewriteChoice.SHORTER.label,
                onClick = { onRewrite(RewriteChoice.SHORTER) },
                enabled = !busy,
                modifier = Modifier.testTag("$tagPrefix:short"),
            )
            SmallPillButton(
                RewriteChoice.MORE_FORMAL.label,
                onClick = { onRewrite(RewriteChoice.MORE_FORMAL) },
                enabled = !busy,
                modifier = Modifier.testTag("$tagPrefix:formal"),
            )
        }
    }
}

@Composable
private fun SuggestionDiff(
    suggestion: SuggestionView,
    availability: SuggestionDecisionAvailability,
    onKeep: () -> Unit,
    onAccept: () -> Unit,
    onRewriteAgain: (() -> Unit)?,
    busy: Boolean,
) {
    val innerCorner = concentricRadius(MissyRadii.card, MissySpacing.x16)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(innerCorner))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(
            suggestion.ask?.let { "Missy 照「${it.label}」改寫${NO_BREAK_SPACE}·${NO_BREAK_SPACE}第 ${suggestion.paragraphIndex + 1} 段" }
                ?: "Missy 的新建議${NO_BREAK_SPACE}·${NO_BREAK_SPACE}第 ${suggestion.paragraphIndex + 1} 段",
            MissyType.label,
        )
        BodyTextDecoration(suggestion.originalText, TextDecoration.LineThrough, MissyColors.textSecondary)
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(concentricRadius(innerCorner, MissySpacing.x12)))
                .background(MissyColors.missyTint)
                .padding(horizontal = 2.dp),
        ) { Body(suggestion.proposedText) }
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                "保留原文",
                onClick = onKeep,
                modifier = Modifier.testTag("suggestion-action:KEEP_ORIGINAL:${suggestion.id}"),
                enabled = availability.allows(SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL),
            )
            if (!availability.outdated) {
                SmallPillButton(
                    "採用這段",
                    onClick = onAccept,
                    modifier = Modifier.testTag("suggestion-action:ACCEPT:${suggestion.id}"),
                    enabled = availability.allows(SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
                    filled = true,
                )
            } else if (onRewriteAgain != null) {
                // 信稿已經改過，這一段對不上了：同一個位置換成對現在的內容再改一次（票 #347）。
                SmallPillButton(
                    "重新改寫",
                    onClick = onRewriteAgain,
                    modifier = Modifier.testTag("suggestion-action:REWRITE_AGAIN:${suggestion.id}"),
                    enabled = !busy,
                    filled = true,
                )
            }
        }
    }
}

@Composable
private fun BodyTextDecoration(text: String, decoration: TextDecoration, color: androidx.compose.ui.graphics.Color) {
    androidx.compose.material3.Text(
        text = noOrphan(text),
        style = MissyType.meta,
        color = color,
        textDecoration = decoration,
    )
}

@Composable
fun AttachmentChip(
    attachment: AttachmentView,
    removable: Boolean,
    enabled: Boolean = true,
    removeTag: String = "",
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(MissyRadii.chip))
            .background(MissyColors.sunken)
            .padding(start = MissySpacing.x12)
            .heightIn(min = MissySizes.minTouch),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        T1Text("${attachment.name}${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${attachment.sizeLabel}", MissyType.meta, MissyColors.textPrimary)
        if (removable) {
            T1IconButton(
                description = "移除附件 ${attachment.name}",
                onClick = onRemove,
                modifier = if (removeTag.isEmpty()) Modifier else Modifier.testTag(removeTag),
                enabled = enabled,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
            }
        } else {
            Spacer(Modifier.width(MissySpacing.x8))
        }
    }
}

@Composable
private fun AttachmentPicker(
    letter: LetterView,
    actions: T1Actions,
    enabled: Boolean,
    button: (@Composable (() -> Unit) -> Unit),
) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            var name = "附件"
            var size = 0L
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIndex >= 0) name = cursor.getString(nameIndex) ?: name
                        if (sizeIndex >= 0) size = cursor.getLong(sizeIndex)
                    }
                }
            }
            actions.addAttachment(letter.id, "att_" + UUID.randomUUID().toString().replace("-", ""), name, size)
        }
    }
    button { if (enabled) launcher.launch(arrayOf("*/*")) }
}

@Composable
private fun LineLetterCard(letter: LetterView, sync: MutationSyncView, online: Boolean, session: DraftSession, actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .padding(MissySpacing.x16)
            .testTag("letter-card:${letter.id}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text("LINE 訊息", MissyType.micro)
        MutationSyncBlock(
            sync,
            actions,
            online = online,
            corner = concentricRadius(MissyRadii.card, MissySpacing.x16),
            retryTag = "letter-sync-retry:${letter.id}",
            discardTag = "letter-sync-discard:${letter.id}",
        )
        if (session.edit == LetterFieldUi.Body) {
            T1Input(
                value = session.bodyDraft ?: actions.letterDraft(letter.id, LetterField.LETTER_FIELD_BODY) ?: letterBody(letter),
                onValueChange = {
                    session.bodyDraft = it
                    actions.setLetterDraft(letter.id, LetterField.LETTER_FIELD_BODY, it)
                },
                minHeight = 160.dp,
                maxLines = 20,
                autoFocus = true,
                modifier = Modifier.heightIn(max = 260.dp).testTag("letter-body-input:${letter.id}"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PrimaryPillButton(
                    "完成",
                    onClick = {
                        session.commitBody(actions, letter)
                    },
                    modifier = Modifier.testTag("letter-action:BODY:${letter.id}"),
                    enabled = letter.actions.allows(LetterActionKind.BODY),
                )
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.minTouch)
                    .testTag("letter-open:BODY:${letter.id}")
                    .clickable(role = Role.Button) {
                        session.bodyDraft = actions.letterDraft(letter.id, LetterField.LETTER_FIELD_BODY) ?: letterBody(letter)
                        session.edit = LetterFieldUi.Body
                    }
                    .padding(vertical = MissySpacing.x8),
            ) { Body(letterBody(letter)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Icon(Icons.Rounded.Email, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(18.dp))
            Meta("由你在 LINE 送出")
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PrimaryPillButton(
                "複製",
                onClick = {
                    actions.copyToClipboard(letterBody(letter))
                    actions.notice("已複製 LINE 訊息")
                },
                modifier = Modifier.testTag("letter-copy:${letter.id}"),
            )
        }
    }
}

@Composable
fun ReviewSheet(
    letter: LetterView,
    stage: SendStage,
    onDismiss: () -> Unit,
    onConfirm: (() -> Unit)? = null,
) {
    val sending = stage == SendStage.Sending
    MissyBottomSheet(
        title = "寄出這封信？",
        onDismissRequest = { if (!sending) onDismiss() },
        dismissEnabled = !sending,
        actions = {
            SecondaryPillButton("取消", onClick = onDismiss, enabled = !sending)
            PrimaryPillButton(
                if (sending) "寄出中…" else "確認寄出",
                onClick = { onConfirm?.invoke() },
                enabled = !sending && onConfirm != null,
            )
        },
    ) {
        ReviewRows(letter, audioUntil = null)
        Meta("確認後寄出的就是上面這一版；之後再改要重新核對。")
    }
}

@Composable
fun ReviewRows(letter: LetterView, audioUntil: String?, corner: Dp = MissyRadii.compactMin) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        ReviewRow("寄件", "你連結的信箱")
        ReviewRow("收件人", letter.to.joinToString("、") { recipientLabel(it) }.ifEmpty { "無" })
        ReviewRow("副本", letter.cc.joinToString("、") { recipientLabel(it) }.ifEmpty { "無" })
        ReviewRow("密件副本", letter.bcc.joinToString("、") { recipientLabel(it) }.ifEmpty { "無" })
        ReviewRow("主旨", letter.subject)
        ReviewRow("附件", letter.attachments.joinToString("、") { it.name }.ifEmpty { "無" })
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(corner))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
        ) { Body(letterBody(letter)) }
    }
}

@Composable
private fun ReviewRow(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        T1Text(label, MissyType.meta, modifier = Modifier.width(64.dp))
        Body(value, Modifier.weight(1f))
    }
}

private fun commitEmail(session: DraftSession, letter: LetterView, actions: T1Actions) {
    when (session.edit) {
        LetterFieldUi.To -> actions.editLetterIfChanged(letter, LetterField.LETTER_FIELD_TO, session.toDraft)
        LetterFieldUi.Subject -> actions.editLetterIfChanged(letter, LetterField.LETTER_FIELD_SUBJECT, session.subjectDraft)
        else -> Unit
    }
    session.commitBody(actions, letter)
}

fun letterBody(letter: LetterView): String = LetterBody.text(letter.paragraphs.map { it.text })

fun parseRecipients(text: String): List<Recipient> =
    text.split(',', ';', '，', '、')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { token ->
            val open = token.indexOf('<')
            val close = token.indexOf('>')
            if (open >= 0 && close > open) {
                Recipient.newBuilder()
                    .setName(token.substring(0, open).trim())
                    .setEmail(token.substring(open + 1, close).trim().lowercase())
                    .build()
            } else {
                Recipient.newBuilder().setEmail(token.lowercase()).build()
            }
        }

fun recipientLabel(recipient: Recipient): String = when {
    recipient.email.isBlank() -> recipient.name
    recipient.name.isBlank() -> recipient.email
    else -> "${recipient.name} <${recipient.email}>"
}
