package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.chat.ChatUnclearValue
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/* 票 #527：對話裡跟檔案有關的泡泡與卡片，照核定示意稿 `design/chat-files-527`。 */

/** 深色泡泡裡那一列檔案。 */
@Composable
internal fun ChatFileRow(file: ChatFileChip) {
    Row(
        Modifier.background(MissyColors.textInverse.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .border(1.dp, MissyColors.textInverse.copy(alpha = 0.3f), RoundedCornerShape(16.dp))
            .padding(8.dp).testTag("chat-file-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FileThumb(file.pdf)
        Column(Modifier.padding(end = 8.dp)) {
            T1Text(file.name, MissyType.titleRow, MissyColors.textInverse, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (file.sub.isNotEmpty()) T1Text(file.sub, MissyType.meta, MissyColors.textInverse)
        }
    }
}

/** 「一天後會清掉」只說一次的那一行。 */
@Composable
internal fun ChatOnceNote(text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("chat-file-note")) {
        Icon(Icons.Rounded.Info, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.padding(top = 2.dp).size(16.dp))
        Meta(text)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatFileBlockView(block: ChatFileBlock, online: Boolean, actions: T1Actions) {
    val files = actions.chatFiles
    when (block) {
        is ChatFileBlock.Reading -> BrandCard(modifier = Modifier.testTag("chat-reading")) {
            CardHead(if (block.total > 0) ChatDocumentIcon else ChatImageIcon, MissyColors.missyTint, MissyColors.textPrimary, "正在讀檔案", block.name) {
                if (block.total > 0) Chip("第 ${block.page} / ${numberWithUnit(block.total, "頁")}", MissyColors.sunken, MissyColors.textPrimary)
            }
            if (block.total > 0) Progress((block.page - 1).coerceAtLeast(0).toFloat() / block.total, MissyColors.textPrimary)
            HorizontalDivider(color = MissyColors.borderSubtle)
            Meta("讀完馬上回你，現在可以先聊別的事。", modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
        }
        is ChatFileBlock.Queued -> BrandCard(modifier = Modifier.testTag("chat-queued")) {
            CardHead(ChatClockIcon, MissyColors.sunken, MissyColors.textSecondary, "排隊中", block.name) {
                Chip("等待中", MissyColors.sunken, MissyColors.textPrimary)
            }
            HorizontalDivider(color = MissyColors.borderSubtle)
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                SmallPillButton("取消排隊", { files.cancelQueued(block.entryId) }, modifier = Modifier.testTag("chat-queue-cancel"))
            }
        }
        is ChatFileBlock.Points -> BrandCard(modifier = Modifier.testTag("chat-file-points:${block.entryId}")) {
            Points(block.entryId, block.points, block.pages, files)
            if (block.canSave) {
                HorizontalDivider(color = MissyColors.borderSubtle)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Meta("目前是只看這次", modifier = Modifier.weight(1f))
                    SmallPillButton(
                        "記成公司資料",
                        { files.choose(block.entryId, save = true) },
                        enabled = online,
                        modifier = Modifier.testTag("chat-file-save:${block.entryId}"),
                    )
                }
            }
        }
        is ChatFileBlock.Partial -> BrandCard(modifier = Modifier.testTag("chat-file-partial:${block.entryId}")) {
            CardHead(Icons.Rounded.Warning, MissyColors.highlighterTint, MissyColors.highlighterText, block.title, block.name)
            Progress(block.fraction, MissyColors.highlighter)
            if (block.points.isNotEmpty()) {
                HorizontalDivider(color = MissyColors.borderSubtle)
                Points(block.entryId, block.points, block.pages, files)
            }
            HorizontalDivider(color = MissyColors.borderSubtle)
            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Buttons {
                    PrimaryPillButton("繼續讀剩下的", { files.resumeReading(block.entryId) }, enabled = online, modifier = Modifier.testTag("chat-file-resume:${block.entryId}"))
                    if (block.canStop) SecondaryPillButton("先不讀了", { files.stopReading(block.entryId) }, modifier = Modifier.testTag("chat-file-stop:${block.entryId}"))
                }
            }
        }
        is ChatFileBlock.Unclear -> UnclearCard(block, files)
        is ChatFileBlock.Ask -> Buttons {
            PrimaryPillButton("記成公司資料", { files.choose(block.entryId, save = true) }, enabled = online, modifier = Modifier.testTag("chat-file-save:${block.entryId}"))
            SecondaryPillButton("只看這次", { files.choose(block.entryId, save = false) }, enabled = online, modifier = Modifier.testTag("chat-file-once:${block.entryId}"))
        }
        is ChatFileBlock.Unsent -> Buttons {
            PrimaryPillButton(block.again, { actions.retryChat(block.entryId) }, enabled = online, modifier = Modifier.testTag("chat-retry:${block.entryId}"))
            SecondaryPillButton("移掉這份", { files.discard(block.entryId) }, modifier = Modifier.testTag("chat-file-discard:${block.entryId}"))
        }
        is ChatFileBlock.Rejected -> Buttons {
            PrimaryPillButton("換一份檔案", files::openPicker, modifier = Modifier.testTag("chat-file-another:${block.entryId}"))
            if (block.retake) SecondaryPillButton("改用拍照", files::takePhoto, modifier = Modifier.testTag("chat-file-retake:${block.entryId}"))
            SecondaryPillButton("移掉這份", { files.discard(block.entryId) }, modifier = Modifier.testTag("chat-file-discard:${block.entryId}"))
        }
    }
}

/** 重點；PDF 的每一句下面接它出自第幾頁，點了看原頁。 */
@Composable
private fun Points(entryId: String, points: List<String>, pages: List<Int>, files: ChatFileActions) {
    points.forEachIndexed { index, point ->
        if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(noOrphan(point), style = MissyType.body, color = MissyColors.textPrimary)
            val page = pages.getOrNull(index)
            if (page != null && page > 0) {
                PenChip("第 ${numberWithUnit(page, "頁")}", { files.openPage(entryId, page) }, Modifier.testTag("chat-file-page:$page"))
            } else if (page == 0) {
                Meta("頁碼不確定")
            }
        }
    }
}

@Composable
private fun Progress(fraction: Float, color: Color) {
    Box(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp).fillMaxWidth().height(8.dp).background(MissyColors.sunken, CircleShape)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(8.dp).background(color, CircleShape))
    }
}

/** 點「第 N 頁」看的原頁。 */
@Composable
internal fun ChatPageSourceSheet(source: ChatPageSourceView, files: ChatFileActions) {
    MissyBottomSheet(title = "來源：第 ${numberWithUnit(source.page, "頁")}", onDismissRequest = files::closePage) {
        Column(Modifier.fillMaxWidth().testTag("chat-page-source")) {
            val image = source.image
            if (image != null) {
                Image(
                    image.asImageBitmap(),
                    contentDescription = "第 ${numberWithUnit(source.page, "頁")}",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().border(1.dp, MissyColors.borderSubtle),
                )
            } else {
                Meta(if (source.failed) "這一頁畫不出來。" else "正在打開…")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun CardHead(icon: ImageVector, tint: Color, ink: Color, title: String, sub: String, chip: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(32.dp).background(tint, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MissyType.titleRow, color = MissyColors.textPrimary, modifier = Modifier.semantics { heading() })
            if (sub.isNotEmpty()) T1Text(sub, MissyType.meta, MissyColors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        chip()
    }
}

@Composable
private fun Chip(text: String, background: Color, ink: Color, icon: ImageVector? = null) {
    Row(
        Modifier.background(background, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        icon?.let { Icon(it, contentDescription = null, tint = ink, modifier = Modifier.size(12.dp)) }
        Text(text, style = MissyType.label, color = ink)
    }
}

/** 看不清楚的值一列一列列出來；點了改字或直接確認。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnclearCard(block: ChatFileBlock.Unclear, files: ChatFileActions) {
    val pending = block.rows.count { !it.confirmed }
    // 還有沒確認的就描一圈，不只靠底色。
    val outline = if (pending > 0) Modifier.border(1.dp, MissyColors.highlighterText.copy(alpha = 0.6f), RoundedCornerShape(MissyRadii.card)) else Modifier
    BrandCard(modifier = outline.testTag("chat-unclear:${block.entryId}")) {
        CardHead(
            icon = if (pending > 0) Icons.Rounded.Warning else Icons.Rounded.Check,
            tint = if (pending > 0) MissyColors.highlighterTint else MissyColors.doneTint,
            ink = if (pending > 0) MissyColors.highlighterText else MissyColors.done,
            title = if (pending > 0) "${numberWithUnit(pending, "欄")}需要確認" else "已全部確認",
            sub = block.name,
        )
        block.rows.forEachIndexed { index, row ->
            HorizontalDivider(color = MissyColors.borderSubtle)
            UnclearRow(row, Modifier.testTag("chat-unclear-row:$index")) { files.openUnclear(block.entryId, index) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnclearRow(row: ChatUnclearValue, modifier: Modifier, onOpen: () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp)
            .background(if (row.confirmed) MissyColors.raised else MissyColors.highlighterTint.copy(alpha = 0.35f))
            .clickable(role = Role.Button, onClickLabel = "確認${row.label}", onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(row.label, style = MissyType.meta, color = MissyColors.textSecondary, modifier = Modifier.widthIn(min = 56.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(noOrphan(row.value), style = MissyType.body, color = MissyColors.textPrimary)
                if (row.confirmed) {
                    Chip("已確認", MissyColors.doneTint, MissyColors.done)
                } else {
                    Chip("看不太清楚", MissyColors.highlighterTint, MissyColors.highlighterText, Icons.Rounded.Warning)
                }
            }
            val hint = located(row.page, if (row.confirmed) "你已確認・點這列可再改" else row.hint)
            if (hint.isNotBlank()) Meta(hint, color = if (row.confirmed) MissyColors.textSecondary else MissyColors.highlighterText)
        }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(20.dp))
    }
}

@Composable
internal fun ChatUnclearSheet(sheet: ChatUnclearSheetView, files: ChatFileActions) {
    var value by rememberSaveable(sheet.entryId, sheet.index) { mutableStateOf(sheet.value) }
    MissyBottomSheet(title = "確認：${sheet.label}", onDismissRequest = files::closeUnclear) {
        Column(Modifier.fillMaxWidth().testTag("chat-unclear-sheet"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            if (sheet.hint.isNotBlank()) {
                Meta(
                    sheet.hint,
                    color = MissyColors.highlighterText,
                    modifier = Modifier.fillMaxWidth().background(MissyColors.highlighterTint, RoundedCornerShape(12.dp)).padding(12.dp),
                )
            }
            Meta("正確的${sheet.label}")
            T1Input(value, { value = it }, modifier = Modifier.testTag("chat-unclear-input"))
            PrimaryPillButton(
                "確認無誤",
                { files.confirmUnclear(value) },
                enabled = value.isNotBlank(),
                fill = true,
                modifier = Modifier.fillMaxWidth().testTag("chat-unclear-confirm"),
            )
        }
    }
}
