package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRecordingDialog
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.RecordingColors
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import java.util.Locale

/*
 * 票 #527：輸入列（「＋」、檔案、快捷句、用說的）和它開的面板，照核定示意稿 `design/chat-files-527`。
 */

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatComposer(
    text: String,
    onTextChange: (String) -> Unit,
    note: String?,
    attached: ChatFileChip?,
    online: Boolean,
    canSend: Boolean,
    onSend: () -> Unit,
    files: ChatFileActions,
) {
    Column(Modifier.fillMaxWidth().background(MissyColors.raised)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
        Column(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            note?.let {
                Text(noOrphan(it), style = MissyType.meta, color = MissyColors.textSecondary, modifier = Modifier.testTag("chat-composer-note"))
            }
            attached?.let { file ->
                Row(
                    Modifier.fillMaxWidth().background(MissyColors.sunken, RoundedCornerShape(16.dp))
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp).testTag("chat-attached"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FileThumb(attached.pdf)
                    Column(Modifier.weight(1f)) {
                        T1Text(file.name, MissyType.titleRow, MissyColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Meta(file.sub)
                    }
                    T1IconButton("拿掉檔案", files::removeAttached, modifier = Modifier.testTag("chat-attached-remove")) {
                        Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallPillButton("整理重點", { files.quick(save = false) }, enabled = online, modifier = Modifier.testTag("chat-quick-answer"))
                    SmallPillButton("記成公司資料", { files.quick(save = true) }, enabled = online, modifier = Modifier.testTag("chat-quick-save"))
                }
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    Modifier.padding(bottom = 4.dp).size(48.dp).clip(CircleShape)
                        .border(1.dp, MissyColors.borderStrong, CircleShape)
                        .clickable(role = Role.Button, onClickLabel = "加入照片或檔案", onClick = files::openPicker)
                        .testTag("chat-attach"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "加入照片或檔案", tint = MissyColors.textPrimary)
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    placeholder = {
                        Text(
                            if (attached != null) "想問什麼？也可直接送出" else "跟 Missy 說",
                            style = MissyType.body,
                            color = MissyColors.textSecondary,
                        )
                    },
                    trailingIcon = {
                        T1IconButton("用說的", files::startVoice, modifier = Modifier.testTag("chat-mic"), enabled = online) {
                            Icon(ChatMicIcon, contentDescription = null, tint = if (online) MissyColors.textPrimary else MissyColors.iconMuted)
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("chat-input"),
                    shape = RoundedCornerShape(24.dp),
                    maxLines = 4,
                )
                SendCircle(enabled = canSend, onClick = onSend)
            }
        }
    }
}

@Composable
private fun SendCircle(enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.padding(bottom = 4.dp).size(48.dp).clip(CircleShape)
            .background(if (enabled) MissyColors.textPrimary else MissyColors.borderStrong, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag("chat-send"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "送出", tint = MissyColors.textInverse, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun FileThumb(pdf: Boolean = false) {
    Box(
        Modifier.size(40.dp).background(MissyColors.raised, RoundedCornerShape(12.dp))
            .border(1.dp, MissyColors.borderStrong, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (pdf) {
            Text("PDF", style = MissyType.micro, color = MissyColors.textPrimary)
        } else {
            Icon(ChatImageIcon, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
        }
    }
}

/** 選哪裡來的檔案；名片（#376）之後接在同一個面板。 */
@Composable
internal fun ChatPickerSheet(files: ChatFileActions) {
    MissyBottomSheet(title = "加入照片或檔案", onDismissRequest = files::closePicker) {
        Column(Modifier.fillMaxWidth().testTag("chat-picker"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Meta("PDF 或圖片都可以，單檔 50\u00A0MB 以下。")
            PickerRow(ChatCameraIcon, "拍照", "報價單、型錄翻拍都可以", "chat-pick-camera", files::takePhoto)
            PickerRow(ChatImageIcon, "選照片", "JPG、PNG、WebP、HEIC、GIF", "chat-pick-photo", files::pickPhoto)
            PickerRow(ChatDocumentIcon, "選檔案", "PDF、圖檔", "chat-pick-file", files::pickDocument)
        }
    }
}

@Composable
private fun PickerRow(icon: ImageVector, title: String, sub: String, tag: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick).padding(MissySpacing.x12).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Box(Modifier.size(40.dp).background(MissyColors.sunken, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = MissyColors.textPrimary)
        }
        Column(Modifier.weight(1f)) {
            T1Text(title, MissyType.titleRow, MissyColors.textPrimary)
            Meta(sub)
        }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

/** 用說的：局部微暗的收音畫面；說完轉成字就送出。 */
@Composable
internal fun ChatRecordingScreen(voice: ChatVoiceView, attached: ChatFileChip?, files: ChatFileActions) {
    MissyRecordingDialog(onDismissRequest = files::cancelVoice) {
        Column(
            Modifier.fillMaxSize().background(RecordingColors.background).systemBarsPadding().padding(horizontal = 24.dp).testTag("chat-recording"),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!voice.processing) Box(Modifier.size(8.dp).background(RecordingColors.record, CircleShape))
                T1Text(if (voice.processing) "正在聽懂…" else "正在聽你說", MissyType.label, RecordingColors.textPrimary)
            }
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                attached?.let {
                    Row(
                        Modifier.background(RecordingColors.secondaryButton, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(ChatImageIcon, contentDescription = null, tint = RecordingColors.textPrimary, modifier = Modifier.size(16.dp))
                        T1Text(it.name, MissyType.meta, RecordingColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (!voice.processing) {
                    WaveBars(voice.levels, silenced = false)
                    val seconds = voice.elapsedMs / 1000
                    T1Text(String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60), MissyType.displayTimer, RecordingColors.textPrimary)
                    Spoken(if (attached != null) "直接說想問什麼，或說「記成公司資料」。" else "直接說想做什麼。")
                    Spoken(if (attached != null) "這段錄音只會轉成文字，跟檔案一起送出。" else "這段錄音只會轉成文字送出。", RecordingColors.textSecondary)
                }
            }
            if (!voice.processing) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).background(RecordingColors.stopButton, RoundedCornerShape(99.dp))
                        .clickable(role = Role.Button, onClickLabel = "說完了", onClick = files::finishVoice).testTag("chat-voice-stop"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(16.dp).background(RecordingColors.background, RoundedCornerShape(4.dp)))
                    T1Text("說完了", MissyType.titleRow, RecordingColors.background)
                }
            }
            Box(
                Modifier.padding(vertical = 8.dp).heightIn(min = MissySizes.minTouch).widthIn(min = 96.dp)
                    .background(RecordingColors.secondaryButton, RoundedCornerShape(99.dp))
                    .border(1.dp, RecordingColors.secondaryBorder, RoundedCornerShape(99.dp))
                    .clickable(role = Role.Button, onClickLabel = "取消", onClick = files::cancelVoice).padding(horizontal = 24.dp)
                    .testTag("chat-voice-cancel"),
                contentAlignment = Alignment.Center,
            ) {
                T1Text("取消", MissyType.titleRow, RecordingColors.textPrimary)
            }
        }
    }
}

@Composable
private fun Spoken(text: String, color: androidx.compose.ui.graphics.Color = RecordingColors.textPrimary) {
    Text(noOrphan(text), style = MissyType.body, color = color, textAlign = TextAlign.Center)
}
