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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.brand.UNNAMED_BRAND_NAME
import com.toptomcruise.missy.v2.data.brandimport.MAX_READ_BYTES
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.BrandSection
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.brandStageCounts
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 票 #366：按「品牌」先看到所有品牌；點一列進品牌頁，右上直接新增。 */
@Composable
fun BrandListScreen(ui: T1Ui, actions: T1Actions) {
    val pickList = rememberListPicker(actions)
    ui.brandList?.import?.takeIf { it.open }?.let {
        BrandImportScreen(it, actions.brandImport, hostActions = actions)
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    val list = ui.brandList
    val rows = list?.rows.orEmpty()
    // 讀到過、而且真的一個都沒有，才畫空狀態。
    val empty = list != null && list.ready && rows.isEmpty()
    val scroll = rememberScrollState()
    var stageFilter by rememberSaveable { mutableStateOf<DealPhase?>(null) }
    var endedOpen by rememberSaveable { mutableStateOf(false) }
    // 每一列的商機數都讀到了，階段才算得準；沒讀到不畫長條，也不分區。
    val staged = rows.isNotEmpty() && rows.all { it.dealCount != null }
    val selected = stageFilter.takeIf { staged }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "品牌", recording = ui.home.recording != null)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                if (staged) {
                    Column {
                        BrandStageBar(
                            counts = brandStageCounts(rows.map { it.stage }),
                            selected = selected,
                            collapsed = scroll.value > 24,
                            onSelect = { stageFilter = it },
                        )
                        selected?.let { stage ->
                            BrandStageFilterChip(stage, rows.count { it.stage == stage }) { stageFilter = null }
                        }
                    }
                }
                if (!empty) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmallPillButton("＋ 新增品牌", onClick = actions::openNewBrand, modifier = Modifier.testTag("brand-add"))
                    }
                }
                when {
                    empty -> EmptyBrands(onAdd = actions::openNewBrand)
                    rows.isEmpty() -> Meta(if (list?.loading != false) "正在讀取品牌…" else "品牌清單讀不到，連上網路後再看。")
                    else -> {
                        T1Input(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = "搜尋品牌",
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("brand-search"),
                        )
                        val needle = query.trim()
                        // 長條與搜尋兩個條件都要符合。
                        val shown = rows.filter {
                            (selected == null || it.stage == selected) && it.name.contains(needle, ignoreCase = true)
                        }
                        when {
                            shown.isEmpty() && selected != null -> Column {
                                Body("這個階段沒有品牌")
                                Meta("切換階段或清除搜尋即可看到其他品牌")
                            }
                            shown.isEmpty() -> Meta("找不到「$needle」")
                            // 只看一個階段時是一份清單，不再分區。
                            selected != null || !staged -> BrandRows(shown, actions)
                            else -> BrandSections(
                                shown,
                                actions,
                                // 搜尋中直接攤開，找到的品牌不會藏在收合裡。
                                searching = needle.isNotEmpty(),
                                endedOpen = endedOpen,
                                onToggleEnded = { endedOpen = !endedOpen },
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) {
            BottomNav(
                selected = BottomTab.Brands,
                onMissy = actions::openMissy,
                onNext = actions::backHome,
                onBrands = actions::openBrands,
            )
        }
        HomeSheets(ui, actions)
        ui.brandNamePanel?.let { BrandNameSheet(it, actions, pickList, unfinished = ui.brandList?.import?.session != null) }
    }
}

/** 票 #442：選檔案。登記在頁面上，面板收掉也收得到結果。 */
@Composable
private fun rememberListPicker(actions: T1Actions): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val resolver = context.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        actions.dismissBrandName()
        actions.brandImport.pickFile(name) { resolver.openInputStream(uri)?.use { it.readNBytes(MAX_READ_BYTES + 1) } }
    }
    return { launcher.launch(arrayOf("*/*")) }
}

/** 「進行中」「潛在」兩區，底下是收合的「已結束 · N 家」。 */
@Composable
private fun BrandSections(
    rows: List<BrandRowView>,
    actions: T1Actions,
    searching: Boolean,
    endedOpen: Boolean,
    onToggleEnded: () -> Unit,
) {
    val bySection = rows.groupBy { it.section }
    val ended = bySection[BrandSection.ENDED]
    val open = searching || endedOpen
    Column {
        listOf(BrandSection.ACTIVE to "進行中", BrandSection.PROSPECT to "潛在").forEach { (section, title) ->
            bySection[section]?.let {
                BrandGroupLabel(title, Modifier.testTag("brand-section:${section.name}"))
                BrandRows(it, actions)
            }
        }
        if (ended == null) return@Column
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                // 搜尋中一定攤開，這時不給收。
                .then(
                    if (searching) {
                        Modifier
                    } else {
                        Modifier.clickable(
                            onClickLabel = if (open) "收合" else "展開",
                            role = Role.Button,
                            onClick = onToggleEnded,
                        )
                    },
                )
                .testTag("brand-section:${BrandSection.ENDED.name}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text(
                metaLine(listOf("已結束", numberWithUnit(ended.size, "家"))),
                MissyType.label,
                MissyColors.textSecondary,
                Modifier.weight(1f),
            )
            if (!searching) {
                Icon(
                    if (open) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MissyColors.iconMuted,
                )
            }
        }
        MissyFoldContainer(expanded = open) { BrandRows(ended, actions) }
    }
}

/** V0 `BrandGroupLabel`。 */
@Composable
private fun BrandGroupLabel(text: String, modifier: Modifier = Modifier) {
    T1Text(
        text,
        MissyType.label,
        MissyColors.textSecondary,
        modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() },
    )
}

@Composable
private fun BrandRows(rows: List<BrandRowView>, actions: T1Actions) {
    BrandCard {
        rows.forEachIndexed { index, row ->
            if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
            BrandRow(row, subtitle = brandRowSubtitle(row), tag = "brand-row:${row.brandId}", stage = row.stage) {
                actions.openBrand(row.brandId)
            }
        }
    }
}

/** 「N 個商機／還沒有商機」；沒取名的品牌再加一句怎麼取名。數量還沒讀到就不寫。 */
internal fun brandRowSubtitle(row: BrandRowView): String = listOfNotNull(
    row.dealCount?.let { if (it > 0) numberWithUnit(it, "個商機") else "還沒有商機" },
    // 票 #396：清單還沒讀到時，算不到不代表沒聯絡過。
    row.lastContact?.let { "上次聯絡\u00A0${it.monthValue}/${it.dayOfMonth}" }
        ?: "還沒聯絡過".takeIf { row.dealCount != null },
    "點進去取名".takeIf { row.name == UNNAMED_BRAND_NAME },
).joinToString("，")

@Composable
private fun EmptyBrands(onAdd: () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .padding(MissySpacing.x16)
            .testTag("brand-empty"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text("還沒有品牌", MissyType.titleCard, modifier = Modifier.testTag("brand-empty-title"))
        PrimaryPillButton(
            "新增品牌",
            onClick = onAdd,
            modifier = Modifier.fillMaxWidth().testTag("brand-empty-add"),
            fill = true,
        )
    }
}

@Composable
internal fun BrandCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .then(
                if (onClick == null) {
                    Modifier
                } else {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
                },
            )
            .then(modifier),
    ) { content() }
}

/** 一個品牌一列；[onClick] 是 null 時只列出來、不能點。[stage] 有值且有商機時，列尾畫進度點。 */
@Composable
internal fun BrandRow(
    row: BrandRowView,
    subtitle: String,
    tag: String,
    stage: DealPhase? = null,
    onName: (() -> Unit)? = null,
    nameModifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClickLabel: String? = null,
    onClick: (() -> Unit)?,
) {
    // 名稱可點時，上下留白算進名稱的點擊區（48dp），字仍與字標頂端對齊。
    val inset = if (onName == null) Modifier else Modifier.padding(top = MissySpacing.x12)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .then(
                if (onClick != null) {
                    Modifier.clickable(enabled = enabled, role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .testTag(tag)
            .padding(
                start = MissySpacing.x16,
                end = MissySpacing.x16,
                top = if (onName == null) MissySpacing.x12 else 0.dp,
                bottom = if (onName != null && subtitle.isEmpty()) 0.dp else MissySpacing.x12,
            ),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        verticalAlignment = Alignment.Top,
    ) {
        BrandMonogram(if (row.name == UNNAMED_BRAND_NAME) "？" else row.name, 28, modifier = inset)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (onName == null) MissySpacing.x4 else 0.dp)) {
            if (onName == null) {
                T1Text(row.name, MissyType.titleRow, modifier = nameModifier)
            } else {
                T1Text(
                    row.name,
                    MissyType.titleRow,
                    modifier = Modifier
                        .testTag("chat-brand-name:${row.brandId}")
                        .clickable(role = Role.Button, onClickLabel = "改品牌名稱", onClick = onName)
                        .widthIn(min = MissySizes.minTouch)
                        .padding(vertical = MissySpacing.x12),
                )
            }
            if (subtitle.isNotEmpty()) Meta(subtitle)
        }
        if (stage != null && (row.dealCount ?: 0) > 0) {
            BrandStageDots(stage, inset.testTag("brand-stage-dots:${row.brandId}"))
        }
        if (onClick != null) {
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted, modifier = inset)
        }
    }
}

/** 票 #366：新增品牌只填名稱；改名同一張面板。同名先列出來，要不要照用由使用者決定。 */
@Composable
internal fun BrandNameSheet(
    panel: BrandNamePanelView,
    actions: T1Actions,
    pickList: () -> Unit = {},
    /** 有一份匯入名單還沒做完。 */
    unfinished: Boolean = false,
) {
    val creating = panel.brandId == null
    var text by rememberSaveable(panel.token) { mutableStateOf(panel.initialName) }
    val same = panel.others.filter { BrandNameRules.sameName(it.name, text) }
    MissyBottomSheet(
        title = if (creating) "新增品牌" else "改品牌名稱",
        onDismissRequest = actions::dismissBrandName,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Meta("品牌名稱")
            T1Input(
                value = text,
                onValueChange = { text = it },
                placeholder = if (creating) "輸入品牌名稱，或貼上一整串名單" else "輸入品牌名稱",
                // 票 #442：新增可以貼多行名單。
                singleLine = !creating,
                autoFocus = true,
                readOnly = panel.busy,
                modifier = Modifier.fillMaxWidth().testTag("brand-name-input"),
            )
            if (creating) {
                SmallPillButton("選檔案", onClick = pickList, modifier = Modifier.testTag("import-pick-file"), enabled = !panel.busy)
                if (unfinished) {
                    SmallPillButton(
                        "接著看上次的名單",
                        onClick = {
                            actions.dismissBrandName()
                            actions.brandImport.resume()
                        },
                        modifier = Modifier.testTag("import-resume"),
                    )
                }
            }
            if (same.isNotEmpty()) {
                Meta("已經有同名的品牌")
                BrandCard {
                    same.forEach { row ->
                        BrandRow(
                            row,
                            subtitle = brandRowSubtitle(row),
                            tag = "brand-name-same:${row.brandId}",
                            onClick = if (creating && !panel.busy) ({ actions.openBrand(row.brandId) }) else null,
                        )
                    }
                }
            }
            panel.conflictName?.let {
                Body("這個品牌剛在別處改成「$it」。", modifier = Modifier.testTag("brand-name-conflict"))
            }
            panel.error?.let { Body(it, modifier = Modifier.testTag("brand-name-error")) }
            if (!panel.online) Meta("沒有網路，連上後再試", modifier = Modifier.testTag("brand-name-offline"))
            PrimaryPillButton(
                when {
                    creating -> if (panel.busy) "新增中…" else "新增"
                    panel.busy -> "儲存中…"
                    same.isNotEmpty() -> "還是用這個名稱"
                    else -> "儲存"
                },
                onClick = { actions.submitBrandName(text) },
                modifier = Modifier.fillMaxWidth().testTag("brand-name-submit"),
                enabled = panel.online && !panel.busy && text.isNotBlank(),
                fill = true,
            )
        }
    }
}
