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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Warning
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
import com.toptomcruise.missy.v2.data.draft.LetterBody
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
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
            session.bodyDraft = letterBody(email)
        }
    }
    val sending = session.sendStage == SendStage.Sending
    if (session.sendStage == SendStage.Sent) {
        ReceiptBlock(email, session.receiptOpen) { session.receiptOpen = !session.receiptOpen }
        return
    }
    if (session.sendStage == SendStage.Hold) {
        HoldBlock()
        val effective = effectiveLetter(email, session)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                .padding(MissySpacing.x16),
        ) {
            T1Text("寄出的版本（唯讀）", MissyType.micro)
            Spacer(Modifier.height(MissySpacing.x8))
            ReviewRows(effective, draft.audioUntilLabel, corner = concentricRadius(MissyRadii.card, MissySpacing.x16))
        }
        return
    }
    if (sending) {
        // 寄出中時面板鎖住；底下仍保留凍結稿。
    }
    val letterSync = draft.letterSync[email.id] ?: MutationSyncView.Synced
    val mailShape = RoundedCornerShape(MissyRadii.card)
    val innerCorner = concentricRadius(MissyRadii.card, MissySpacing.x16)
    val emailCard: @Composable () -> Unit = {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(mailShape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, mailShape)
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Text("信稿${NO_BREAK_SPACE}·${NO_BREAK_SPACE}Email", MissyType.micro)
            if (email.editedByHuman && letterSync.state == MutationSyncStateUi.SYNCED) {
                Chip("已修改", MissyColors.sunken, MissyColors.textPrimary)
            }
            Spacer(Modifier.weight(1f))
            T1MoreIcon(onClick = {
                session.moreKind = "mail"
                session.moreId = email.id
                session.sheet = SheetKind.More
            })
        }
        MutationSyncBlock(letterSync, actions, online = ui.sync.online, corner = innerCorner)
        if (session.newSuggestion) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                SecondaryPillButton("有新建議${NO_BREAK_SPACE}·${NO_BREAK_SPACE}點此查看", onClick = {
                    session.newSuggestion = false
                    session.suggestion = draft.suggestions.firstOrNull()
                    if (session.suggestion == null) actions.notice("目前沒有可查看的新建議")
                })
            }
        }
        if (!ui.sync.online && session.edit != null) {
            Row(Modifier.fillMaxWidth()) {
                Chip("離線${NO_BREAK_SPACE}·${NO_BREAK_SPACE}改好的內容先存在手機", MissyColors.raised, MissyColors.textPrimary, outlined = true)
            }
        }
        MailField(
            label = "收件人",
            value = if (session.edit == LetterFieldUi.To) session.toDraft else email.to.joinToString(", ") { recipientLabel(it) },
            isEditing = session.edit == LetterFieldUi.To,
            onChange = { session.toDraft = it },
            onStart = {
                session.toDraft = email.to.joinToString(", ") { recipientLabel(it) }
                session.edit = LetterFieldUi.To
            },
            autoFocus = session.edit == LetterFieldUi.To,
            keyboardTypeEmail = true,
        )
        val touched = true
        if (touched && !validRecipients(session.toDraft) && session.edit != LetterFieldUi.To) {
            Meta("收件人還沒有 Email，補上才能寄出", color = MissyColors.highlighterText)
        }
        MailField(
            label = "主旨",
            value = if (session.edit == LetterFieldUi.Subject) session.subjectDraft else email.subject,
            isEditing = session.edit == LetterFieldUi.Subject,
            onChange = { session.subjectDraft = it },
            onStart = {
                session.subjectDraft = email.subject
                session.edit = LetterFieldUi.Subject
            },
            autoFocus = session.edit == LetterFieldUi.Subject,
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
        if (session.edit == LetterFieldUi.Body) {
            T1Input(
                value = session.bodyDraft.orEmpty(),
                onValueChange = { session.bodyDraft = it },
                placeholder = "信件內文",
                minHeight = 240.dp,
                maxLines = 30,
                autoFocus = true,
                // 長信留在一個視窗高的範圍內自己捲，游標那一行才留得住。
                modifier = Modifier.heightIn(max = 360.dp),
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
                                .clickable(role = Role.Button) {
                                    session.bodyDraft = letterBody(email)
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
        session.suggestion?.let { suggestion ->
            val availability = ui.draft?.suggestionActions?.get(suggestion.id) ?: SuggestionDecisionAvailability.None
            SuggestionDiff(
                suggestion = suggestion,
                availability = availability,
                onKeep = {
                    actions.decideSuggestion(suggestion.id, false)
                    session.suggestion = null
                    session.notice = NoticeView("保留你的原文")
                },
                onAccept = {
                    val id = actions.decideSuggestion(suggestion.id, true)
                    session.suggestion = null
                    session.notice = NoticeView(
                        "已採用這段改寫",
                        id?.let { UndoView(it, "已採用這段改寫") },
                    )
                },
            )
        }
        if (session.rewriting != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Box(Modifier.size(8.dp).background(MissyColors.missy, RoundedCornerShape(percent = 50)))
                Meta("Missy 正在照「${session.rewriting}」改寫", color = MissyColors.textPrimary)
            }
        }
        if (session.edit != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PrimaryPillButton("完成", onClick = { commitEmail(session, email, actions) })
            }
        }
        email.attachments.filter { it.id.isNotEmpty() }.forEach { attachment ->
            AttachmentChip(attachment, removable = true) {
                actions.removeAttachment(email.id, attachment.id)
            }
        }
        RevisionBox(
            rewriting = session.rewriting,
            onRewrite = { ask ->
                if (session.rewriting != null) return@RevisionBox
                session.rewriting = ask
                actions.rewrite(email.id, LetterField.LETTER_FIELD_BODY, 1, ask)
            },
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
        ) {
            AttachmentPicker(email, actions) {
                SecondaryPillButton("上傳附件", onClick = it)
            }
            if (session.edit != null) {
                SecondaryPillButton("寄出", enabled = validRecipients(session.toDraft) && ui.sync.online, onClick = {
                    commitEmail(session, email, actions)
                    if (!validRecipients(session.toDraft)) {
                        actions.notice("收件人還沒有 Email，補上才能寄出")
                    } else if (!ui.sync.online) {
                        actions.notice("沒有網路，連上網路才能寄出")
                    } else {
                        session.sendStage = SendStage.Review
                    }
                })
            } else {
                PrimaryPillButton(
                    "寄出",
                    enabled = validRecipients(session.toDraft) && ui.sync.online,
                    onClick = {
                        if (!validRecipients(session.toDraft)) {
                            actions.notice("收件人還沒有 Email，補上才能寄出")
                        } else if (!ui.sync.online) {
                            actions.notice("沒有網路，連上網路才能寄出")
                        } else {
                            session.sendStage = SendStage.Review
                        }
                    },
                )
            }
        }
        if (!ui.sync.online) {
            Meta("沒有網路，連上網路才能寄出；可以先改稿")
        } else if (!validRecipients(session.toDraft)) {
            Meta("收件人還沒有 Email，補上才能寄出")
        }
    }
    }
    if (session.edit == null && session.sendStage == null) {
        SwipeCard(
            rightLabel = "核對寄出",
            leftLabel = null,
            onRight = {
                if (!validRecipients(session.toDraft)) {
                    actions.notice("收件人還沒有 Email，補上才能寄出")
                } else if (!ui.sync.online) {
                    actions.notice("沒有網路，連上網路才能寄出")
                } else {
                    session.sendStage = SendStage.Review
                }
            },
            onLeft = null,
            corner = MissyRadii.card,
        ) { emailCard() }
    } else {
        emailCard()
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
private fun RevisionBox(rewriting: String?, onRewrite: (String) -> Unit) {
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
            SmallPillButton("短一點", onClick = { onRewrite("短一點") }, enabled = rewriting == null)
            SmallPillButton("語氣正式一點", onClick = { onRewrite("語氣正式一點") }, enabled = rewriting == null)
        }
    }
}

@Composable
private fun SuggestionDiff(
    suggestion: SuggestionView,
    availability: SuggestionDecisionAvailability,
    onKeep: () -> Unit,
    onAccept: () -> Unit,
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
            suggestion.askLabel?.let { "Missy 照「$it」改寫${NO_BREAK_SPACE}·${NO_BREAK_SPACE}第 ${suggestion.paragraphIndex + 1} 段" }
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
            SmallPillButton(
                "採用這段",
                onClick = onAccept,
                modifier = Modifier.testTag("suggestion-action:ACCEPT:${suggestion.id}"),
                enabled = availability.allows(SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT),
                filled = true,
            )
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
fun AttachmentChip(attachment: AttachmentView, removable: Boolean, onRemove: () -> Unit) {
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
            T1IconButton("移除附件 ${attachment.name}", onRemove) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
            }
        } else {
            Spacer(Modifier.width(MissySpacing.x8))
        }
    }
}

@Composable
private fun AttachmentPicker(letter: LetterView, actions: T1Actions, button: (@Composable (() -> Unit) -> Unit)) {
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
    button { launcher.launch(arrayOf("*/*")) }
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
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text("LINE 訊息", MissyType.micro)
        MutationSyncBlock(sync, actions, online = online, corner = concentricRadius(MissyRadii.card, MissySpacing.x16))
        if (session.edit == LetterFieldUi.Body) {
            T1Input(
                value = session.bodyDraft ?: letterBody(letter),
                onValueChange = { session.bodyDraft = it },
                minHeight = 160.dp,
                maxLines = 20,
                autoFocus = true,
                modifier = Modifier.heightIn(max = 260.dp),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                PrimaryPillButton("完成", onClick = {
                    actions.editLetter(letter.id, LetterField.LETTER_FIELD_BODY, session.bodyDraft.orEmpty())
                    session.edit = null
                })
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.minTouch)
                    .clickable(role = Role.Button) {
                        session.bodyDraft = letterBody(letter)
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
            PrimaryPillButton("複製", onClick = {
                actions.copyToClipboard(letterBody(letter))
                actions.notice("已複製 LINE 訊息")
            })
        }
    }
}

@Composable
fun ReviewSheet(
    letter: LetterView,
    stage: SendStage,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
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
                onClick = onConfirm,
                enabled = !sending,
            )
        },
    ) {
        ReviewRows(letter, audioUntil = null)
        Meta("確認後寄出的就是上面這一版；之後再改要重新核對。")
    }
}

@Composable
private fun ReceiptBlock(letter: LetterView, open: Boolean, onToggle: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMax))
            .background(MissyColors.doneTint)
            .padding(horizontal = MissySpacing.x12),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clickable(role = Role.Button, onClick = onToggle)
                .padding(vertical = MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text(
                "已寄出${NO_BREAK_SPACE}·${NO_BREAK_SPACE}14:52${NO_BREAK_SPACE}·${NO_BREAK_SPACE}" +
                    (letter.to.firstOrNull()?.let { recipientLabel(it) } ?: "收件人") +
                    "${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${letter.subject}",
                MissyType.meta,
                MissyColors.done,
                Modifier.weight(1f),
            )
            Icon(
                if (open) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MissyColors.done,
            )
        }
        MissyFoldContainer(expanded = open) {
            Column(Modifier.padding(bottom = MissySpacing.x12)) {
                ReviewRows(letter, audioUntil = null, corner = concentricRadius(MissyRadii.compactMax, MissySpacing.x12))
            }
        }
    }
}

@Composable
private fun HoldBlock() {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMax))
            .background(MissyColors.highlighterTint)
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Chip("寄送結果待查", MissyColors.raised, MissyColors.highlighterText)
        RowText("這封可能已寄出")
        T1Text("先到 Gmail 寄件備份確認，不要重寄。", MissyType.meta, MissyColors.textPrimary)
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
        LetterFieldUi.To -> actions.editLetter(
            letter.id,
            LetterField.LETTER_FIELD_TO,
            recipients = parseRecipients(session.toDraft),
        )
        LetterFieldUi.Subject -> actions.editLetter(letter.id, LetterField.LETTER_FIELD_SUBJECT, session.subjectDraft)
        LetterFieldUi.Body -> actions.editLetter(letter.id, LetterField.LETTER_FIELD_BODY, session.bodyDraft.orEmpty())
        else -> Unit
    }
    session.edit = null
    session.bodyDraft = null
}

private fun effectiveLetter(letter: LetterView, session: DraftSession): LetterView = letter.copy(
    to = if (session.edit == LetterFieldUi.To) parseRecipients(session.toDraft) else letter.to,
    subject = if (session.edit == LetterFieldUi.Subject) session.subjectDraft else letter.subject,
    paragraphs = if (session.edit == LetterFieldUi.Body && session.bodyDraft != null) {
        LetterBody.split(session.bodyDraft.orEmpty()).map { ParagraphView(it, null) }
    } else {
        letter.paragraphs.filter { it.text.isNotBlank() }
    },
)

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

fun validRecipients(text: String): Boolean {
    val list = parseRecipients(text)
    if (list.isEmpty()) return false
    val email = Regex("^[^\\s@<>]+@[^\\s@<>]+\\.[a-zA-Z]{2,}$")
    return list.all { email.matches(it.email) }
}
