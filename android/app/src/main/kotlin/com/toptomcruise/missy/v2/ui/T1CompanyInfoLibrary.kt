package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.CompanyInfoState
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySkeletonCard
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.LocalDate

/** 票 #526：公司資料頁。畫面、文字、順序照核定示意稿 `design/company-info-526/`。 */
@Composable
internal fun CompanyInfoScreen(ui: T1Ui, actions: T1Actions) {
    val view = ui.companyInfo
    // 清單、單則、修改各自記住捲動位置，返回時回原處。
    val pages = rememberSaveableStateHolder()
    // 每一次修改各有自己的一格：放棄或存完，打過的字不帶到下一次。
    val editing = view.edit?.token?.takeIf { view.part == CompanyInfoPart.EDIT } ?: 0
    pages.SaveableStateProvider("${view.part}:${view.selected?.infoId.orEmpty()}:$editing") {
        Column(Modifier.fillMaxSize().background(MissyColors.canvas).testTag("company-info-screen")) {
            val selected = view.selected
            val edit = view.edit
            when {
                view.part == CompanyInfoPart.DELETED -> DeletedPart(ui, view, actions)
                view.part == CompanyInfoPart.EDIT && selected != null && edit != null -> EditPart(ui, view, selected, edit, actions)
                view.part == CompanyInfoPart.DETAIL && selected != null -> DetailPart(ui, view, selected, actions)
                else -> ListPart(ui, view, actions)
            }
        }
    }
}

/** 設定頁最上方那一列。沒讀到清單時不說「還沒有」。 */
@Composable
internal fun CompanyInfoSettingsRow(view: CompanyInfoPageView, actions: T1Actions) {
    androidx.compose.runtime.LaunchedEffect(Unit) { actions.companyPage.refresh() }
    BrandCard(onClick = actions.companyPage::open, modifier = Modifier.testTag("settings-company-info")) {
        LinkRow("公司資料", companyInfoSummary(view) ?: "看 Missy 記了哪些公司資料")
    }
}

internal fun companyInfoSummary(view: CompanyInfoPageView): String? {
    if (!view.loaded) return null
    if (view.items.isEmpty()) return "還沒有"
    fun countOf(state: CompanyInfoState) = view.items.count { it.state == state }
    val review = countOf(CompanyInfoState.COMPANY_INFO_STATE_REVIEW)
    val disabled = countOf(CompanyInfoState.COMPANY_INFO_STATE_DISABLED)
    return listOfNotNull(
        "${numberWithUnit(countOf(CompanyInfoState.COMPANY_INFO_STATE_ACTIVE), "則")}使用中",
        "${numberWithUnit(review, "則")}待確認".takeIf { review > 0 },
        "${numberWithUnit(disabled, "則")}已停用".takeIf { disabled > 0 },
    )
        // 每一段中間接起來，放大字級時只在「、」之後換行，不把「待確認」拆開。
        .joinToString("、") { part -> part.toList().joinToString("\u2060") }
}

// ---------------------------------------------------------------- 清單

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListPart(ui: T1Ui, view: CompanyInfoPageView, actions: T1Actions) {
    var query by rememberSaveable { mutableStateOf(view.seedQuery) }
    val filter = view.filter
    fun search(text: String) {
        query = text
        actions.companyPage.search(text)
    }
    PageBar(ui, "公司資料", actions, actions.companyPage::back)
    PageBody(Modifier.testTag("company-info-library")) {
        if (!view.online) Banner("目前沒有網路", "先顯示手機存好的內容；連上網才能修改、停用或刪除。")
        when {
            !view.loaded -> NotLoaded(view, actions)
            view.items.isEmpty() -> EmptyCard("還沒有公司資料", "在對話裡說一段、貼上文字、貼網址或傳檔案，Missy 會幫你整理進來。") {
                PrimaryPillButton("去對話補充", actions.companyPage::supplement, Modifier.testTag("company-info-supplement"))
            }
            else -> {
                SearchField(query, ::search)
                val hasReview = view.items.any { it.state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    CompanyInfoFilter.entries.filter { it != CompanyInfoFilter.REVIEW || hasReview }.forEach { option ->
                        SmallPillButton(
                            option.label,
                            onClick = { actions.companyPage.show(option) },
                            filled = filter == option,
                            modifier = Modifier.testTag("company-info-filter:${option.name}").semantics { selected = filter == option },
                        )
                    }
                }
                companyInfoSummary(view)?.let { Meta(it) }
                ListRows(view, visibleItems(view, query.trim(), filter), query.trim(), actions) { search("") }
            }
        }
        if (view.deleted.isNotEmpty()) {
            BrandCard(onClick = actions.companyPage::openDeleted, modifier = Modifier.testTag("company-info-deleted-entry")) {
                LinkRow("最近刪除（${view.deleted.size}）", "30\u00A0天內可以復原")
            }
        }
        if (view.items.isNotEmpty()) Meta("平常在對話說、貼、貼網址或傳檔案就會加進來。")
    }
}

@Composable
private fun NotLoaded(view: CompanyInfoPageView, actions: T1Actions) {
    when {
        view.loading -> Box(Modifier.testTag("company-info-loading")) { MissySkeletonCard("正在讀公司資料") }
        !view.online -> EmptyCard("這支手機還沒存到公司資料", "連上網後就能看到。") {}
        else -> EmptyCard("沒讀到公司資料", "檢查網路後再讀一次。") {
            SmallPillButton("再讀一次", actions.companyPage::refresh, Modifier.testTag("company-info-retry"))
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit) {
    T1Input(
        value = query,
        onValueChange = onChange,
        placeholder = "搜尋內容或來源",
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("company-info-search").semantics { contentDescription = "搜尋公司資料" },
        action = if (query.isEmpty()) null else ({
            T1IconButton("清除搜尋", { onChange("") }) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
            }
        }),
    )
}

private fun matchKey(text: String) = text.lowercase().filterNot(Char::isWhitespace).replace('臺', '台')

private fun visibleItems(view: CompanyInfoPageView, query: String, filter: CompanyInfoFilter): List<CompanyInfoItem> {
    val hits = view.searchHits?.takeIf { it.query == query }?.ids?.toSet()
    val wanted = matchKey(query)
    return view.items
        .filter { item ->
            when (filter) {
                CompanyInfoFilter.ALL -> true
                CompanyInfoFilter.REVIEW -> item.state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW
                CompanyInfoFilter.ACTIVE -> item.state == CompanyInfoState.COMPANY_INFO_STATE_ACTIVE
                CompanyInfoFilter.DISABLED -> item.state == CompanyInfoState.COMPANY_INFO_STATE_DISABLED
            }
        }
        .filter { item ->
            when {
                wanted.isEmpty() -> true
                hits != null -> item.infoId in hits
                else -> wanted in matchKey(item.category + item.content + item.source.label + item.source.ref)
            }
        }
        // 待確認排最前、已停用排最後。
        .sortedBy {
            when (it.state) {
                CompanyInfoState.COMPANY_INFO_STATE_REVIEW -> 0
                CompanyInfoState.COMPANY_INFO_STATE_DISABLED -> 2
                else -> 1
            }
        }
}

@Composable
private fun ListRows(
    view: CompanyInfoPageView,
    items: List<CompanyInfoItem>,
    query: String,
    actions: T1Actions,
    onClearSearch: () -> Unit,
) {
    if (items.isEmpty()) {
        if (query.isNotEmpty()) {
            EmptyCard("找不到「$query」", "換個關鍵字試試，例如產品型號、保固或檔名。") { SmallPillButton("清除搜尋", onClearSearch) }
        } else {
            EmptyCard("這個篩選沒有資料", "切換到「全部」就能看到其他公司資料。") { SmallPillButton("看全部", { actions.companyPage.show(CompanyInfoFilter.ALL) }) }
        }
        return
    }
    BrandCard {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
            ItemRow(item) { actions.companyPage.openDetail(item.infoId) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ItemRow(item: CompanyInfoItem, onClick: () -> Unit) {
    val review = item.state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW
    val disabled = item.state == CompanyInfoState.COMPANY_INFO_STATE_DISABLED
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("company-info-item:${item.infoId}")
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                T1Text(item.category, MissyType.titleRow)
                if (review) Chip("待確認", MissyColors.highlighterTint, MissyColors.highlighterText, icon = Icons.Rounded.Warning)
                if (disabled) Chip("已停用", MissyColors.sunken, MissyColors.textPrimary)
            }
            T1Text(
                noOrphan(item.content),
                MissyType.body,
                if (disabled) MissyColors.textSecondary else MissyColors.textPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            SourceLine(item.source, hint = if (review) "回答暫不用到" else if (disabled) "回答不會用到" else null)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

// ---------------------------------------------------------------- 來源

private fun sourceDay(raw: String): String = runCatching { T1Format.monthDay(LocalDate.parse(raw.trim())) }.getOrDefault("")

/** 來源名稱與定位：檔案看檔名和第幾頁、網址看網址和抓取日期、其他看是誰給的和記下的日期。 */
private fun sourceName(source: CompanyInfoSource): String = when (source.kind) {
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_SPOKEN -> "你說的"
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL -> source.ref.ifBlank { source.label }
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE -> source.label
    else -> "你貼的"
}

private fun sourceDetail(source: CompanyInfoSource): String = when (source.kind) {
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL -> sourceDay(source.date).takeIf(String::isNotEmpty)?.let { "抓於 $it" }.orEmpty()
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE -> source.ref
    else -> sourceDay(source.date)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceLine(source: CompanyInfoSource, hint: String? = null) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Meta(sourceName(source))
        sourceDetail(source).takeIf(String::isNotBlank)?.let { Meta(it) }
        hint?.let { Meta(it, color = MissyColors.textPrimary) }
    }
}

// ---------------------------------------------------------------- 單則

@Composable
private fun DetailPart(ui: T1Ui, view: CompanyInfoPageView, item: CompanyInfoItem, actions: T1Actions) {
    var sheet by rememberSaveable { mutableStateOf(view.seedSheet) }
    val review = item.state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW
    val disabled = item.state == CompanyInfoState.COMPANY_INFO_STATE_DISABLED
    val canWrite = view.online && !view.busy
    PageBar(ui, item.category, actions, actions.companyPage::back)
    PageBody(Modifier.testTag("company-info-detail")) {
        when {
            !view.online -> Banner("目前沒有網路", "連上網才能修改、停用或刪除。")
            review -> ReviewBanner(view, item, actions)
        }
        SectionCard("內容") {
            Body(item.content)
            if (item.edited) Meta("你改過這則，下次再匯入同來源不會覆蓋。")
            if (view.unsavedEditId == item.infoId) Meta("有一段修改還沒存到，按「修改」繼續。")
            SmallPillButton("修改", actions.companyPage::openEdit, Modifier.testTag("company-info-edit-open"), enabled = canWrite)
        }
        SectionCard("來源") {
            Body(sourceName(item.source))
            sourceDetail(item.source).takeIf(String::isNotBlank)?.let {
                val recorded = item.source.kind == CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_PASTE ||
                    item.source.kind == CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_SPOKEN
                Meta(if (recorded) "記於 $it" else it)
            }
            if (item.source.excerpt.isNotBlank()) {
                SmallPillButton(
                    sourceButton(item.source.kind),
                    { sheet = CompanyInfoSheet.SOURCE },
                    Modifier.testTag("company-info-source-open"),
                )
            }
        }
        if (!review) EnabledSwitch(enabled = !disabled, canWrite = canWrite) { actions.setCompanyInfoEnabled(it) }
        SecondaryPillButton(
            "刪除這則",
            { sheet = CompanyInfoSheet.DELETE },
            Modifier.fillMaxWidth().testTag("company-info-delete"),
            enabled = canWrite,
            fill = true,
        )
    }
    when (sheet) {
        CompanyInfoSheet.SOURCE -> SourceSheet(item.source) { sheet = null }
        CompanyInfoSheet.DELETE -> DeleteSheet(item, canWrite, actions) { sheet = null }
        else -> Unit
    }
}

private fun sourceButton(kind: CompanyInfoSourceKind) = when (kind) {
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL -> "看抓取段落"
    CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE -> "看原文"
    else -> "看原話"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewBanner(view: CompanyInfoPageView, item: CompanyInfoItem, actions: T1Actions) {
    // 定不出要改哪一段就不給按，免得按了沒反應或改錯地方。
    val choices = item.reviewChoicesList.takeIf { companyInfoSpans(item.content, it) != null }.orEmpty()
    val hint = if (choices.isEmpty()) "請按下面的「修改」，核對後儲存。" else "哪個數字才對？都不對就按下面的「修改」。"
    Banner("來源讀不清楚，待確認", hint, warning = true) {
        choices.forEachIndexed { group, choice ->
            T1Text(choice.label, MissyType.label)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                choice.optionsList.forEach { option ->
                    val picked = view.picks[group] == option
                    SmallPillButton(
                        option,
                        { actions.pickCompanyInfoChoice(group, option) },
                        Modifier.testTag("company-info-pick:$group:$option").semantics { selected = picked },
                        filled = picked,
                        enabled = !view.busy,
                    )
                }
            }
        }
        val left = choices.filterIndexed { group, _ -> group !in view.picks }
        if (left.size == choices.size && left.size > 1) {
            Meta("每一項都選完就完成確認。")
        } else if (left.isNotEmpty()) {
            Meta("再選「${left.first().label}」就完成確認。")
        }
    }
}

@Composable
private fun EnabledSwitch(enabled: Boolean, canWrite: Boolean, onChange: (Boolean) -> Unit) {
    BrandCard {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = enabled, enabled = canWrite, role = Role.Switch, onValueChange = onChange)
                .testTag("company-info-enabled-switch")
                .padding(MissySpacing.x16),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                T1Text(if (enabled) "讓 Missy 回答時使用" else "已停用", MissyType.titleRow)
                Meta(if (enabled) "關掉就先停用，內容留著，回答不會用到。" else "回答不會用到，內容仍保留；打開就能再用。")
            }
            Switch(checked = enabled, onCheckedChange = null, enabled = canWrite)
        }
    }
}

@Composable
private fun SourceSheet(source: CompanyInfoSource, onClose: () -> Unit) {
    val title = when (source.kind) {
        CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_URL -> "來源：抓取段落"
        CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE -> "來源：${source.ref.ifBlank { "原文" }}"
        else -> "來源：原本內容"
    }
    MissyBottomSheet(title = title, onDismissRequest = onClose) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            SourceLine(source)
            Body(
                "原文：${source.excerpt}",
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.penTint, RoundedCornerShape(MissyRadii.compactMin))
                    .padding(MissySpacing.x12),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeleteSheet(item: CompanyInfoItem, canWrite: Boolean, actions: T1Actions, onClose: () -> Unit) {
    MissyBottomSheet(title = "刪除這則公司資料？", onDismissRequest = onClose) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            T1Text(item.category, MissyType.titleRow)
            Meta("刪除後會從清單移掉，Missy 回答不會再用它。刪完 4\u00A0秒內可以按「復原」，之後也能在「最近刪除」救回。")
            val canDisable = item.state != CompanyInfoState.COMPANY_INFO_STATE_DISABLED
            if (canDisable) Meta("提示：如果只是暫時過期、以後可能還要用，改成停用會把內容留在清單裡。")
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                if (canDisable) {
                    SecondaryPillButton(
                        "改用停用",
                        {
                            onClose()
                            actions.setCompanyInfoEnabled(false, insteadOfDelete = true)
                        },
                        Modifier.testTag("company-info-delete-instead-disable"),
                        enabled = canWrite,
                    )
                }
                PrimaryPillButton(
                    "刪除",
                    {
                        onClose()
                        actions.deleteCompanyInfo()
                    },
                    Modifier.testTag("company-info-delete-confirm"),
                    enabled = canWrite,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- 修改

@Composable
private fun ColumnScope.EditPart(ui: T1Ui, view: CompanyInfoPageView, item: CompanyInfoItem, edit: CompanyInfoEditView, actions: T1Actions) {
    var text by rememberSaveable(edit.token) { mutableStateOf(edit.draft) }
    var asking by rememberSaveable(edit.token) { mutableStateOf(view.seedSheet == CompanyInfoSheet.DISCARD) }
    val trimmed = text.trim()
    val length = trimmed.codePointCount(0, trimmed.length)
    val dirty = trimmed != edit.original.trim()
    // 待確認的那則內容本來就對時，照原樣儲存就是確認。
    val savable = dirty || item.state == CompanyInfoState.COMPANY_INFO_STATE_REVIEW
    val leave = { if (dirty) asking = true else actions.companyPage.back() }
    BackHandler(enabled = dirty) { asking = true }
    PageBar(ui, "修改公司資料", actions, leave)
    PageBody(Modifier.weight(1f)) {
        edit.error?.let { error ->
            Banner("還沒存到", error, warning = true, modifier = Modifier.testTag("company-info-error")) {
                if (edit.changedElsewhere) Meta("目前的內容：${edit.original}")
            }
        }
        SectionCard(item.category) {
            T1Input(
                value = text,
                onValueChange = { text = it },
                readOnly = edit.saving,
                minHeight = 120.dp,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth().testTag("company-info-content-input").semantics { contentDescription = "公司資料內容" },
            )
            Meta("$length / $MAX_COMPANY_INFO_CONTENT_CHARS")
            if (length > MAX_COMPANY_INFO_CONTENT_CHARS) {
                Meta("內容最多 ${numberWithUnit(MAX_COMPANY_INFO_CONTENT_CHARS, "字")}，請拆短再存。")
            }
            Meta("改完後，Missy 回答會用你改過的。之後再匯入同一份來源也不會蓋掉。")
        }
        SectionCard("原本來源") { SourceLine(item.source) }
    }
    PrimaryPillButton(
        when {
            edit.saving -> "儲存中…"
            edit.error != null -> "再存一次"
            else -> "儲存"
        },
        { actions.saveCompanyInfoEdit(text) },
        Modifier.fillMaxWidth().padding(MissySpacing.x16).testTag("company-info-save"),
        enabled = !edit.saving && savable && length in 1..MAX_COMPANY_INFO_CONTENT_CHARS,
        fill = true,
    )
    if (asking) {
        MissyBottomSheet(title = "放棄這次修改？", onDismissRequest = { asking = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                Body("你剛剛改的字還沒儲存，現在離開不會存下來。")
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                ) {
                    SecondaryPillButton("繼續編輯", { asking = false }, Modifier.testTag("company-info-keep-editing"))
                    PrimaryPillButton(
                        "放棄變更",
                        {
                            asking = false
                            actions.companyPage.discardEdit()
                        },
                        Modifier.testTag("company-info-discard"),
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 最近刪除

private fun deletedAgo(deletedAt: String, nowMs: Long): String {
    val at = runCatching { Instant.parse(deletedAt).toEpochMilli() }.getOrNull() ?: return "已刪除"
    val minutes = (nowMs - at) / 60_000
    return when {
        minutes < 1 -> "剛剛刪除"
        minutes < 60 -> "${numberWithUnit(minutes.toInt(), "分鐘")}前刪除"
        minutes < 60 * 24 -> "${numberWithUnit((minutes / 60).toInt(), "小時")}前刪除"
        else -> "${numberWithUnit((minutes / (60 * 24)).toInt(), "天")}前刪除"
    }
}

@Composable
private fun DeletedPart(ui: T1Ui, view: CompanyInfoPageView, actions: T1Actions) {
    PageBar(ui, "最近刪除", actions, actions.companyPage::back)
    PageBody(Modifier.testTag("company-info-deleted")) {
        if (!view.online) Banner("目前沒有網路", "連上網才能復原。")
        Meta("刪除後會留在這裡 30\u00A0天，期間 Missy 回答不會用到。按下「復原這則」就會放回清單。")
        if (view.deleted.isEmpty()) EmptyCard("沒有最近刪除的資料", "刪除後的公司資料會在這裡留 30\u00A0天，方便救回。") {}
        view.deleted.forEach { item ->
            BrandCard {
                Column(Modifier.padding(MissySpacing.x16), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        T1Text(item.category, MissyType.titleRow)
                        Chip("已刪除", MissyColors.sunken, MissyColors.textPrimary)
                    }
                    Body(item.content)
                    Meta(deletedAgo(item.deletedAt, view.nowMs))
                    SmallPillButton(
                        "復原這則",
                        { actions.restoreCompanyInfo(item.infoId) },
                        Modifier.testTag("company-info-restore:${item.infoId}"),
                        enabled = view.online && !view.busy,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- 共用版面

@Composable
private fun PageBar(ui: T1Ui, title: String, actions: T1Actions, onBack: () -> Unit) {
    TopBar(
        title = title,
        recording = ui.home.recording != null,
        onBack = onBack,
        sub = true,
        armed = ui.armed.enabled, onArmed = actions::openArmedPage,
    )
}

@Composable
private fun PageBody(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, top = MissySpacing.x8, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        content = content,
    )
}

@Composable
private fun SectionCard(label: String, content: @Composable ColumnScope.() -> Unit) {
    BrandCard {
        Column(Modifier.padding(MissySpacing.x16), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Text(label, MissyType.label, MissyColors.textSecondary)
            content()
        }
    }
}

@Composable
private fun Banner(
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier
            .fillMaxWidth()
            .background(if (warning) MissyColors.highlighterTint else MissyColors.sunken, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(title, MissyType.titleRow)
        Body(text)
        content()
    }
}

@Composable
private fun EmptyCard(title: String, text: String, action: @Composable () -> Unit) {
    BrandCard {
        Column(
            Modifier.fillMaxWidth().padding(MissySpacing.x24),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text(title, MissyType.titleSection)
            Meta(text)
            action()
        }
    }
}

@Composable
private fun LinkRow(title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight).padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Box(Modifier.size(36.dp).background(MissyColors.sunken, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.AutoMirrored.Rounded.List, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T1Text(title, MissyType.titleRow)
            Meta(subtitle)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}
