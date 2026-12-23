package com.toptomcruise.missy.v2.ui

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
import androidx.compose.material.icons.rounded.KeyboardArrowRight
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.brand.UNNAMED_BRAND_NAME
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 票 #366：按「品牌」先看到所有品牌；點一列進品牌頁，右上直接新增。 */
@Composable
fun BrandListScreen(ui: T1Ui, actions: T1Actions) {
    var query by rememberSaveable { mutableStateOf("") }
    val list = ui.brandList
    val rows = list?.rows.orEmpty()
    // 讀到過、而且真的一個都沒有，才畫空狀態。
    val empty = list != null && list.ready && rows.isEmpty()
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "品牌", recording = ui.home.recording != null)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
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
                        val shown = rows.filter { it.name.contains(needle, ignoreCase = true) }
                        if (shown.isEmpty()) {
                            Meta("找不到「$needle」")
                        } else {
                            BrandCard {
                                shown.forEachIndexed { index, row ->
                                    if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
                                    BrandRow(row, subtitle = brandRowSubtitle(row), tag = "brand-row:${row.brandId}") {
                                        actions.openBrand(row.brandId)
                                    }
                                }
                            }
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
        ui.brandNamePanel?.let { BrandNameSheet(it, actions) }
    }
}

/** 「N 個商機／還沒有商機」；沒取名的品牌再加一句怎麼取名。數量還沒讀到就不寫。 */
internal fun brandRowSubtitle(row: BrandRowView): String = listOfNotNull(
    row.dealCount?.let { if (it > 0) numberWithUnit(it, "個商機") else "還沒有商機" },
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
internal fun BrandCard(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape),
    ) { content() }
}

/** 一個品牌一列；[onClick] 是 null 時只列出來、不能點。 */
@Composable
internal fun BrandRow(row: BrandRowView, subtitle: String, tag: String, onName: (() -> Unit)? = null, onClick: (() -> Unit)?) {
    // 名稱可點時，上下留白算進名稱的點擊區（48dp），字仍與字標頂端對齊。
    val inset = if (onName == null) Modifier else Modifier.padding(top = MissySpacing.x12)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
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
                T1Text(row.name, MissyType.titleRow)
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
        if (onClick != null) {
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted, modifier = inset)
        }
    }
}

/** 票 #366：新增品牌只填名稱；改名同一張面板。同名先列出來，要不要照用由使用者決定。 */
@Composable
internal fun BrandNameSheet(panel: BrandNamePanelView, actions: T1Actions) {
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
                placeholder = "輸入品牌名稱",
                singleLine = true,
                autoFocus = true,
                readOnly = panel.busy,
                modifier = Modifier.fillMaxWidth().testTag("brand-name-input"),
            )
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
                    creating -> if (panel.busy) "建立中…" else "建立"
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
