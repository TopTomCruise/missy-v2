package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyAlertDialog
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 票 #463：對話裡「已記成公司資料」卡片。
 * 對齊核定示意稿 `design/company-info-526/screenshots/412-100-Chat_entry.png`：
 * 勾勾圓標＋標題＋綠底則數標＋來源副標＋可點列（類別／內容／›）＋底欄提示與「復原」。
 * #526 的「管理公司資料」與 #527 的「原始檔一天後清掉」不在這張票。
 */
@Composable
internal fun ChatCompanyInfoCard(
    entryId: String,
    card: ChatCompanyInfoCardView,
    canAct: Boolean,
    online: Boolean,
    actions: T1Actions,
) {
    BrandCard(modifier = Modifier.testTag("chat-company-info:$entryId")) {
        Column(Modifier.fillMaxWidth()) {
            // 標題列：綠底勾勾圓標、標題、則數膠囊
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .background(if (card.succeeded) MissyColors.doneTint else MissyColors.sunken, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (card.succeeded) Icons.Rounded.Check else Icons.Rounded.Info,
                        contentDescription = null,
                        tint = if (card.succeeded) MissyColors.done else MissyColors.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        card.title,
                        style = MissyType.titleRow,
                        color = MissyColors.textPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    card.sourceLabel?.let { T1Text(it, MissyType.meta, MissyColors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                card.badge?.let { badge ->
                    Box(
                        Modifier
                            .background(MissyColors.doneTint, RoundedCornerShape(99.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(badge, style = MissyType.label, color = MissyColors.done)
                    }
                }
            }

            // 每一則公司資料列：左欄類別、右欄全文、可點開修改
            card.rows.forEach { row ->
                HorizontalDivider(color = MissyColors.borderSubtle)
                val rowModifier = if (row.clickable && canAct && online) {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "修改${row.category}",
                            onClick = { actions.openCompanyInfoEditor(entryId, row.infoId) },
                        )
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
                        .testTag("company-info-row:${row.infoId}")
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
                        .testTag("company-info-row:${row.infoId}")
                }
                Row(
                    rowModifier,
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        row.category,
                        style = MissyType.meta,
                        color = MissyColors.textSecondary,
                        modifier = Modifier.widthIn(min = 56.dp).padding(top = 2.dp),
                    )
                    Text(
                        noOrphan(row.content),
                        style = MissyType.body,
                        color = MissyColors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    if (row.clickable) {
                        Icon(
                            Icons.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                            modifier = Modifier.size(20.dp).align(Alignment.CenterVertically),
                        )
                    }
                }
            }

            // 底欄：左提示「點任一列可查看或修改」＋右「復原」
            if (card.hint != null || card.note != null || card.canUndo) {
                HorizontalDivider(color = MissyColors.borderSubtle)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    Text(
                        noOrphan(card.note ?: card.hint.orEmpty()),
                        style = MissyType.meta,
                        color = MissyColors.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    if (card.canUndo) {
                        SmallPillButton(
                            "復原",
                            onClick = { actions.undoChatCard(entryId) },
                            enabled = canAct && online,
                            modifier = Modifier.testTag("chat-undo:$entryId"),
                        )
                    }
                }
            }
        }
    }
}

/** 問產品問題後附的 1～2 顆來源出處膠囊；點開看完整內容與來源。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatCompanyCitations(
    entryId: String,
    citations: List<CompanyInfoCitationView>,
    actions: T1Actions,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = MissySpacing.x4).testTag("chat-company-citations:$entryId"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Meta("出處")
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            citations.forEach { citation ->
                SmallPillButton(
                    citation.label,
                    onClick = { actions.openCompanyCitation(citation.id) },
                    modifier = Modifier.testTag("chat-company-citation:${citation.infoId}"),
                )
            }
        }
    }
}

/** 點出處膠囊開的底部面板：顯示該則公司資料全文、來源與日期。 */
@Composable
internal fun CompanyInfoCitationSheet(citation: CompanyInfoCitationView, actions: T1Actions) {
    MissyBottomSheet(
        title = citation.category.ifBlank { "公司資料" },
        onDismissRequest = actions::closeCompanyCitation,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Body(citation.content, modifier = Modifier.testTag("company-citation-content"))
            HorizontalDivider(color = MissyColors.borderSubtle)
            val displayDate = formatCompanyDate(citation.sourceDate)
            val sourceMeta = listOf(citation.sourceLabel, displayDate).filter(String::isNotBlank).joinToString(" ")
            Meta("來源：$sourceMeta")
        }
    }
}

private fun formatCompanyDate(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        val parsed = LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
        "${parsed.year}年${T1Format.monthDay(parsed)}"
    }.getOrDefault(trimmed)
}

/** 點卡片某一列開的修改面板；有未存變更按關閉先問。 */
@Composable
internal fun CompanyInfoEditorSheet(editor: CompanyInfoEditorView, actions: T1Actions) {
    var category by rememberSaveable(editor.token) { mutableStateOf(editor.category) }
    var content by rememberSaveable(editor.token) { mutableStateOf(editor.content) }
    var asking by rememberSaveable(editor.token) { mutableStateOf(false) }
    val dirty = category != editor.category || content != editor.content
    val trimmedCategory = category.trim()
    val trimmedContent = content.trim()
    val categoryTooLong = trimmedCategory.codePointCount(0, trimmedCategory.length) > MAX_COMPANY_INFO_CATEGORY_CHARS
    val contentTooLong = trimmedContent.codePointCount(0, trimmedContent.length) > MAX_COMPANY_INFO_CONTENT_CHARS
    val valid = trimmedContent.isNotEmpty() && !categoryTooLong && !contentTooLong
    MissyBottomSheet(
        title = "修改公司資料",
        onDismissRequest = actions::closeCompanyInfoEditor,
        onBlockedDismiss = if (dirty) ({ asking = true }) else null,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Meta("你改過的內容，之後再貼舊資料也不會被蓋掉。")
            Meta("類別")
            T1Input(
                value = category,
                onValueChange = { category = it },
                readOnly = editor.busy,
                modifier = Modifier.fillMaxWidth().testTag("company-info-category-input").semantics { contentDescription = "類別" },
            )
            if (categoryTooLong) Meta("類別最多 ${numberWithUnit(MAX_COMPANY_INFO_CATEGORY_CHARS, "字")}，請精簡後再存。")
            Meta("內容")
            T1Input(
                value = content,
                onValueChange = { content = it },
                readOnly = editor.busy,
                modifier = Modifier.fillMaxWidth().testTag("company-info-content-input").semantics { contentDescription = "內容" },
            )
            if (contentTooLong) Meta("內容最多 ${numberWithUnit(MAX_COMPANY_INFO_CONTENT_CHARS, "字")}，請拆短再存。")
            editor.error?.let { Body(it, modifier = Modifier.testTag("company-info-error")) }
            if (!editor.online) Meta("沒有網路，連上後再試")
            PrimaryPillButton(
                if (editor.busy) "儲存中…" else "儲存",
                onClick = { actions.saveCompanyInfoEdit(category, content) },
                modifier = Modifier.fillMaxWidth().testTag("company-info-save"),
                enabled = editor.online && !editor.busy && dirty && valid,
                fill = true,
            )
        }
    }
    if (asking) {
        MissyAlertDialog(
            title = "要放棄變更嗎？",
            confirmLabel = "放棄變更",
            onConfirm = actions::closeCompanyInfoEditor,
            onDismissRequest = { asking = false },
            dismissLabel = "繼續編輯",
        )
    }
}
