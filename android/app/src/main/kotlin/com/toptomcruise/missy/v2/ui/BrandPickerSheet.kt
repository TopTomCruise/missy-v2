package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.deal.BrandNameResult
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.NewBrandStart
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import kotlinx.coroutines.delay

data class BrandPickerDeal(val dealId: String, val shortName: String)

data class BrandPickerBrand(val brandId: String, val displayName: String, val deals: List<BrandPickerDeal> = emptyList())

data class BrandPickerSeed(val query: String = "", val confirming: Boolean = false, val error: String? = null, val autoFocus: Boolean = false)

/**
 * 共用「選品牌」面板（票 #245）：搜尋、最後一列新增、同名先列、確定後才建立；草稿頁先用。
 */
@Composable
fun BrandPickerSheet(
    brands: List<BrandPickerBrand>,
    currentBrandId: String,
    online: Boolean,
    sameBrandEnabled: Boolean,
    onPickBrand: (brandId: String) -> Unit,
    onPickDeal: (brandId: String, dealId: String) -> Unit,
    onCreateBrand: ((String) -> NewBrandStart)? = null,
    onDismiss: () -> Unit,
    /** 票 #372：歸屬卡的「開新案」收在這裡；非 null 時面板一打開就看得到那一列。 */
    onNewDeal: (() -> Unit)? = null,
    seed: BrandPickerSeed? = null,
    title: String = "選品牌或商機",
    /** 票 #246：多選模式（聯絡人所屬品牌）；點既有品牌只切換選取、不收起面板。 */
    selectedBrandIds: Set<String> = emptySet(),
    onToggleBrand: ((String) -> Unit)? = null,
    /** 票 #246：只把新品牌記在畫面上（聯絡人按「儲存」才真的建立），不呼叫 onCreateBrand。 */
    onStageBrand: ((String) -> Unit)? = null,
    dismissLabel: String = "先不選",
    /** 只挑既有品牌時不給「＋ 新增」。 */
    allowAdd: Boolean = true,
    /** 票 #546：品牌有商機時仍可點品牌列（只選品牌、清掉舊商機，接著在卡上選商機）。 */
    allowPickBrandWithDeals: Boolean = false,
    /** 票 #546：同品牌下的商機列是否可點（改選模式下同品牌本身反灰、但可換同品牌的另一案）。 */
    sameDealEnabled: Boolean = sameBrandEnabled,
) {
    val multiSelect = onToggleBrand != null
    var query by remember(seed) { mutableStateOf(seed?.query.orEmpty()) }
    var confirming by remember(seed) { mutableStateOf(seed?.confirming == true) }
    var submitError by remember(seed) { mutableStateOf(seed?.error) }
    var focusKey by remember(seed) { mutableIntStateOf(if (seed?.autoFocus == true) 1 else 0) }
    var submitting by remember { mutableStateOf(false) }
    var offlineFlash by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(offlineFlash) {
        val flashed = offlineFlash ?: return@LaunchedEffect
        delay(1_200)
        if (offlineFlash == flashed) offlineFlash = null
    }

    val trimmed = query.trim()
    val checked = if (query.isEmpty() && !confirming) null else BrandNameRules.normalize(query)
    val nameError = (checked as? BrandNameResult.Invalid)?.let { BrandNameRules.errorMessage(it.problem) }
    val errorText = submitError ?: if (confirming || query.isNotEmpty()) nameError else null
    val normalizedName = (checked as? BrandNameResult.Ok)?.name.orEmpty()
    val canSubmit = checked is BrandNameResult.Ok && !submitting

    fun submit() {
        if (!canSubmit) return
        submitting = true
        submitError = null
        if (onStageBrand != null) {
            onStageBrand(normalizedName)
            onDismiss()
            return
        }
        val create = onCreateBrand
        if (create == null) {
            submitting = false
            submitError = "現在不能新增品牌"
            return
        }
        when (val result = create(normalizedName)) {
            is NewBrandStart.Started -> onDismiss()
            is NewBrandStart.Invalid -> { submitting = false; submitError = result.message }
            is NewBrandStart.Unavailable -> { submitting = false; submitError = result.message }
            is NewBrandStart.Failed -> { submitting = false; submitError = result.message }
        }
    }

    MissyBottomSheet(
        title = if (confirming) "新增品牌" else title,
        onDismissRequest = onDismiss,
        actions = {
            if (confirming) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmallPillButton("返回", onClick = { confirming = false; submitError = null }, modifier = Modifier.testTag("brand-picker-back"))
                    val sameNameExists = brands.any {
                        checked is BrandNameResult.Ok && BrandNameRules.sameName(it.displayName, checked.name)
                    }
                    SmallPillButton(
                        if (sameNameExists) "還是新增" else "新增品牌",
                        onClick = ::submit,
                        filled = true,
                        enabled = canSubmit,
                        fill = true,
                        modifier = Modifier.weight(1f).testTag("brand-picker-confirm"),
                    )
                }
            } else {
                SmallPillButton(
                    dismissLabel,
                    onClick = onDismiss,
                    fill = true,
                    modifier = Modifier.fillMaxWidth().testTag("brand-picker-dismiss"),
                )
            }
        },
    ) {
        T1Input(
            value = query,
            onValueChange = {
                query = it
                submitError = null
            },
            singleLine = true,
            placeholder = if (confirming) "品牌名稱" else "搜尋品牌",
            error = errorText != null && confirming,
            autoFocus = seed?.autoFocus == true,
            focusKey = focusKey,
            modifier = Modifier.fillMaxWidth().testTag("brand-picker-search"),
        )
        if (confirming && errorText != null) {
            Spacer(Modifier.height(MissySpacing.x4))
            Meta(errorText, color = MissyColors.highlighterText, modifier = Modifier.testTag("brand-picker-add-error"))
        }
        Spacer(Modifier.height(MissySpacing.x8))

        if (onNewDeal != null && !confirming) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .tapWithoutDrag(role = Role.Button, onClick = onNewDeal)
                    .testTag("brand-picker-new-deal")
                    .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text("＋ 新增商機", MissyType.titleRow, modifier = Modifier.weight(1f))
                Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
            }
        }

        val filtered = if (trimmed.isEmpty()) brands else brands.filter {
            it.displayName.contains(trimmed, ignoreCase = true)
        }
        val sameNameBrands = if (confirming && checked is BrandNameResult.Ok) brands.filter { BrandNameRules.sameName(it.displayName, checked.name) } else emptyList()
        val sameNameIds = sameNameBrands.map { it.brandId }.toSet()
        val otherBrands = if (confirming) filtered.filter { it.brandId !in sameNameIds } else filtered

        if (sameNameBrands.isNotEmpty()) {
            sameNameBrands.forEach { brand ->
                val otherBrand = brand.brandId != currentBrandId
                val muted = if (multiSelect) false else if (otherBrand) !online else !sameBrandEnabled
                val dealMuted = if (multiSelect) false else if (otherBrand) !online else !sameDealEnabled
                Column(
                    Modifier.fillMaxWidth().testTag("brand-picker-same-name-group:${brand.brandId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    BrandPickBrandRow(
                        brand = brand,
                        tag = "brand-picker-same-name:${brand.brandId}",
                        muted = muted,
                        offline = offlineFlash == "brand:${brand.brandId}",
                        badge = "已有同名",
                        selected = multiSelect && brand.brandId in selectedBrandIds,
                        onPick = {
                            if (multiSelect) onToggleBrand?.invoke(brand.brandId)
                            else if (muted) offlineFlash = "brand:${brand.brandId}" else onPickBrand(brand.brandId)
                        },
                    )
                    brand.deals.forEach { option ->
                        BrandDealRow(
                            brand = brand,
                            option = option,
                            otherBrand = otherBrand,
                            muted = dealMuted,
                            offline = offlineFlash == "deal:${option.dealId}",
                            onPick = {
                                if (dealMuted) offlineFlash = "deal:${option.dealId}" else onPickDeal(brand.brandId, option.dealId)
                            },
                        )
                    }
                }
            }
        }

        if (brands.isEmpty()) {
            Meta("還沒有品牌，可以直接新增。")
        } else if (otherBrands.isEmpty() && sameNameBrands.isEmpty()) {
            Meta(if (query.isNotBlank()) "沒有符合的品牌" else "還沒有其他商機，可以直接新增商機。")
        }
        otherBrands.forEach { group ->
            val otherBrand = group.brandId != currentBrandId
            val muted = if (multiSelect) false else if (otherBrand) !online else !sameBrandEnabled
            val dealMuted = if (multiSelect) false else if (otherBrand) !online else !sameDealEnabled
            Column(
                Modifier.fillMaxWidth().testTag("deal-pick-group:${group.brandId}"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                if (group.deals.isEmpty() || allowPickBrandWithDeals) {
                    BrandPickBrandRow(
                        brand = group,
                        tag = "brand-pick-brand:${group.brandId}",
                        muted = muted,
                        offline = offlineFlash == "brand:${group.brandId}",
                        selected = multiSelect && group.brandId in selectedBrandIds,
                        onPick = {
                            if (multiSelect) onToggleBrand?.invoke(group.brandId)
                            else if (muted) offlineFlash = "brand:${group.brandId}" else onPickBrand(group.brandId)
                        },
                    )
                } else {
                    T1Text(
                        group.displayName.ifBlank { "未命名品牌" },
                        MissyType.label,
                        MissyColors.textSecondary,
                        Modifier.padding(top = MissySpacing.x4),
                    )
                }
                group.deals.forEach { option ->
                    BrandDealRow(
                        brand = group,
                        option = option,
                        otherBrand = otherBrand,
                        muted = dealMuted,
                        offline = offlineFlash == "deal:${option.dealId}",
                        onPick = {
                            if (dealMuted) offlineFlash = "deal:${option.dealId}" else onPickDeal(group.brandId, option.dealId)
                        },
                    )
                }
            }
        }

        if (!confirming && allowAdd) {
            val addEnabled = query.isEmpty() || checked is BrandNameResult.Ok
            val addText = if (trimmed.isEmpty()) "＋ 新增品牌" else "＋ 新增『$trimmed』"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .then(
                        if (addEnabled) {
                            Modifier.tapWithoutDrag(role = Role.Button) {
                                if (query.isEmpty()) {
                                    focusKey += 1
                                } else {
                                    confirming = true
                                    submitError = null
                                }
                            }
                        } else {
                            Modifier.semantics { disabled() }
                        },
                    )
                    .testTag("brand-picker-add")
                    .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text(
                    addText,
                    MissyType.titleRow,
                    color = if (addEnabled) MissyColors.textPrimary else MissyColors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
            if (query.isNotEmpty() && errorText != null) {
                Meta(errorText, color = MissyColors.highlighterText, modifier = Modifier.testTag("brand-picker-add-error"))
            }
        }
    }
}

@Composable
private fun BrandPickBrandRow(
    brand: BrandPickerBrand,
    tag: String,
    muted: Boolean,
    offline: Boolean,
    badge: String? = null,
    selected: Boolean = false,
    onPick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .then(if (muted) Modifier.background(MissyColors.sunken) else Modifier)
            .tapWithoutDrag(role = Role.Button, onClick = onPick)
            .testTag(tag)
            .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        BrandMonogram(brand.displayName.ifBlank { "?" }.take(1), 28)
        T1Text(
            brand.displayName.ifBlank { "未命名品牌" },
            MissyType.titleRow,
            color = if (muted) MissyColors.textSecondary else MissyColors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (badge != null) Chip(badge, MissyColors.highlighterTint, MissyColors.highlighterText)
        if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = "已選取", tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
        } else if (offline && muted) {
            OfflineIcon(18.dp, Modifier.testTag("deal-pick-offline"))
        } else {
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
    }
}

@Composable
private fun BrandDealRow(
    brand: BrandPickerBrand,
    option: BrandPickerDeal,
    otherBrand: Boolean,
    muted: Boolean,
    offline: Boolean,
    onPick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .then(if (muted) Modifier.background(MissyColors.sunken) else Modifier)
            .then(if (muted) Modifier.semantics { disabled() } else Modifier)
            .tapWithoutDrag(role = Role.Button, onClick = onPick)
            .testTag(
                if (otherBrand) "deal-pick-row:${option.dealId}" else "deal-action:PICK:${option.dealId}",
            )
            .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        BrandMonogram(option.shortName.take(1), 28)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RowText(option.shortName, color = if (muted) MissyColors.textSecondary else MissyColors.textPrimary)
            Meta(brand.displayName)
        }
        if (offline && muted) {
            OfflineIcon(18.dp, Modifier.testTag("deal-pick-offline"))
        } else {
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
    }
}

