package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealShortNameRules
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyInPlaceSwap
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.missyDashedBorder
import com.toptomcruise.missy.v2.designsystem.missySharedBounds
import com.toptomcruise.missy.v2.designsystem.missySharedElement
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.delay

/** 可點選列：水平拖曳超過 touch slop 就取消點擊，避免滑動被當成選案／確認。 */
internal fun Modifier.tapWithoutDrag(role: Role, onClick: () -> Unit): Modifier =
    this
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val slop = viewConfiguration.touchSlop
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) change.consume()
                }
            }
        }
        .clickable(role = role, onClick = onClick)

/**
 * 會後草稿頂端的歸案卡（S1 系統先猜、S2 已歸到、S3 未歸案）。
 * 右滑確認、左滑稍後與按鈕同義；改選與開新案都在原地展開，不跳頁。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DealAssignmentCard(
    deal: DraftDealView,
    draftId: String,
    actions: T1Actions,
    /** 沒網路時別的品牌組變灰：跨品牌選案要連網，同品牌照原路排隊。 */
    online: Boolean = true,
    /** 示意稿／測試用：一開始就開著共用選品牌面板與指定狀態。 */
    brandPickerSeed: BrandPickerSeed? = null,
    /** 通話草稿頁由 CallMatchSync 顯示同一組跨品牌重試／放棄入口，避免同畫面重複兩組。 */
    showCrossBrandSync: Boolean = true,
) {
    var expand by remember(draftId) { mutableStateOf<String?>(null) }
    // 票 #111：打的名字存在本機（資料層給的最新一份），斷網或 App 被殺再開都還在。
    var newName by remember(draftId) { mutableStateOf(deal.newDealName) }
    var pickerOpen by remember(draftId) { mutableStateOf(brandPickerSeed != null) }
    // 沒網路時試著滑：只閃一下離線圖示，不新增說明文字。
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }

    // 打字與存檔一起做：畫面用這一刻的字，本機記住的是同一份。
    fun rememberName(name: String) {
        newName = name
        actions.rememberDealName(draftId, name)
    }

    LaunchedEffect(deal.status, deal.dealId) {
        if (deal.status == DealAssignmentStateUi.CONFIRMED) expand = null
    }

    when (deal.status) {
        DealAssignmentStateUi.SUGGESTED -> {
            if (deal.snoozedLabel != null) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = MissySpacing.x16)
                        .clip(RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                        .padding(MissySpacing.x16)
                        .testTag("deal-snoozed"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text("稍後", MissyType.label, MissyColors.textSecondary)
                        T1Text("${deal.snoozedLabel} 再問你一次", MissyType.titleRow, modifier = Modifier.weight(1f))
                    }
                    SmallPillButton("復原", onClick = { actions.restoreDeal(draftId) }, modifier = Modifier.testTag("deal-restore-later"))
                    if (showCrossBrandSync) DealCrossBrandSync(deal, actions)
                }
            } else {
                SwipeCard(
                    rightLabel = "確認歸入",
                    leftLabel = "稍後",
                    onRight = { actions.confirmDeal(draftId) },
                    onLeft = { actions.snoozeDeal(draftId) },
                    // 票 #111：確認是連網送出。手勢與 TalkBack 自訂動作跟按鈕同一個答案。
                    rightBlocked = !deal.actions.confirm,
                    onGestureBlocked = { if (!online) offlineFlash = true },
                    tag = "deal-action-swipe:$draftId",
                    swipeEnabled = expand == null,
                    corner = MissyRadii.card,
                    modifier = Modifier.padding(bottom = MissySpacing.x16),
                ) {
                    Box {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MissyRadii.card))
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                                .padding(MissySpacing.x16)
                                .testTag("deal-card"),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            T1Text("這場是", MissyType.label, MissyColors.textSecondary)
                            T1Text(deal.fullLabel, MissyType.titleCard, modifier = Modifier.testTag("deal-label"))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                SmallPillButton(
                                    "稍後",
                                    onClick = { actions.snoozeDeal(draftId) },
                                    modifier = Modifier.testTag("deal-later"),
                                )
                                SmallPillButton(
                                    "改選",
                                    onClick = { expand = if (expand == "pick") null else "pick" },
                                    modifier = Modifier.testTag("deal-change"),
                                )
                                SmallPillButton(
                                    "開新案",
                                    onClick = {
                                        if (expand == "new") {
                                            expand = null
                                        } else {
                                            expand = "new"
                                            if (newName.isBlank()) rememberName(deal.suggestedShortName)
                                        }
                                    },
                                    modifier = Modifier.testTag("deal-new"),
                                )
                                SmallPillButton(
                                    "確認",
                                    onClick = { actions.confirmDeal(draftId) },
                                    filled = true,
                                    enabled = deal.actions.confirm,
                                    modifier = Modifier.testTag("deal-action:CONFIRM:$draftId"),
                                )
                            }
                            MissyFoldContainer(expanded = expand == "pick") {
                                DealPickPanel(deal, draftId, actions, onOpenNew = { expand = "new" })
                            }
                            MissyFoldContainer(expanded = expand == "new") {
                                DealNewPanel(
                                    deal = deal,
                                    draftId = draftId,
                                    newName = newName,
                                    enabled = deal.actions.allows(DealAssignKind.NEW, newName),
                                    onNameChange = { rememberName(it) },
                                    onSuggestion = { rememberName(it) },
                                    onClose = { expand = null },
                                    onCreate = { actions.createDealForDraft(draftId, newName) },
                                    unassigned = false,
                                )
                            }
                            DealAssignmentSync(deal, actions)
                            if (showCrossBrandSync) DealCrossBrandSync(deal, actions)
                        }
                        // 沒網路時試著滑：只閃一下圖示，不加說明文字。
                        androidx.compose.animation.AnimatedVisibility(
                            visible = offlineFlash,
                            modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                            enter = androidx.compose.animation.fadeIn(),
                            exit = androidx.compose.animation.fadeOut(),
                        ) {
                            OfflineFlashIcon(Modifier.testTag("deal-confirm-offline"))
                        }
                    }
                }
            }
        }

        DealAssignmentStateUi.CONFIRMED -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = MissySpacing.x16)
                    .testTag("deal-confirmed"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.doneTint)
                        .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Chip("已歸到", MissyColors.doneTint, MissyColors.done)
                    T1Text(
                        deal.fullLabel,
                        MissyType.titleRow,
                        modifier = Modifier
                            .weight(1f)
                            .missySharedBounds(
                                key = "deal-short:${deal.dealId}",
                                tag = "shared-deal-short:${deal.dealId}",
                            ),
                    )
                }
                if (deal.brandId.isNotBlank()) {
                    val total = (deal.choices.size + 1).coerceAtLeast(1)
                    val rowText = if (total == 2) "看這兩個案子" else "看所有案子"
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clip(RoundedCornerShape(MissyRadii.row))
                            .background(MissyColors.raised)
                            .clickable(role = Role.Button) { actions.openBrand(deal.brandId) }
                            .testTag("deal-open-brand")
                            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        T1Text(rowText, MissyType.titleRow, modifier = Modifier.weight(1f))
                        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                    }
                }
                deal.previousDeal?.let { previous ->
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        T1Text("原本猜的案子", MissyType.label, MissyColors.textSecondary)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MissyRadii.card))
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                                .padding(MissySpacing.x16)
                                .testTag("deal-previous"),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            T1Text(previous.shortName, MissyType.titleRow)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                Chip("已移走", MissyColors.sunken, MissyColors.textPrimary)
                                T1Text("這裡沒有這場的草稿或待辦", MissyType.meta, modifier = Modifier.weight(1f))
                            }
                            DealSummaryRows(previous)
                        }
                    }
                }
                DealAssignmentSync(deal, actions)
                if (showCrossBrandSync) DealCrossBrandSync(deal, actions)
            }
        }

        DealAssignmentStateUi.UNASSIGNED, DealAssignmentStateUi.UNSPECIFIED -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = MissySpacing.x16)
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                    .padding(MissySpacing.x16)
                    .testTag("deal-unassigned"),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    Box(
                        Modifier
                            .size(40.dp)
                            .missyDashedBorder(MissyColors.borderUi, cornerRadius = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        T1Text("?", MissyType.titleRow, MissyColors.textSecondary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        T1Text("第一次看到這個品牌", MissyType.label, MissyColors.textSecondary)
                        T1Text("這場是哪個案子？", MissyType.titleCard)
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(
                        "選品牌或案子",
                        onClick = {
                            pickerOpen = true
                            actions.loadAllDeals()
                        },
                        modifier = Modifier.testTag("deal-pick"),
                    )
                    SmallPillButton(
                        "開新案",
                        onClick = {
                            if (expand == "new") {
                                expand = null
                            } else {
                                expand = "new"
                                if (newName.isBlank()) rememberName(deal.suggestedShortName)
                            }
                        },
                        modifier = Modifier.testTag("deal-new"),
                    )
                }
                MissyFoldContainer(expanded = expand == "new") {
                    DealNewPanel(
                        deal = deal,
                        draftId = draftId,
                        newName = newName,
                        enabled = deal.actions.allows(DealAssignKind.NEW, newName),
                        onNameChange = { rememberName(it) },
                        onSuggestion = { rememberName(it) },
                        onClose = { expand = null },
                        onCreate = { actions.createDealForDraft(draftId, newName) },
                        unassigned = true,
                    )
                }
                DealAssignmentSync(deal, actions)
                if (showCrossBrandSync) DealCrossBrandSync(deal, actions)
            }
            if (pickerOpen) {
                val seed = brandPickerSeed ?: if (deal.newBrandName.isNotBlank() || deal.newBrandError != null) {
                    BrandPickerSeed(
                        query = deal.newBrandName,
                        confirming = deal.newBrandName.isNotBlank(),
                        error = deal.newBrandError,
                    )
                } else {
                    null
                }
                BrandPickerSheet(
                    brands = deal.brandGroups.map { group ->
                        BrandPickerBrand(
                            brandId = group.brandId,
                            displayName = group.brandDisplayName,
                            deals = group.deals.map { BrandPickerDeal(it.dealId, it.shortName) },
                        )
                    },
                    currentBrandId = deal.brandId,
                    online = online,
                    // 同品牌的案子也走連網送出：能不能按只問資料層那一個答案。
                    sameBrandEnabled = deal.actions.pick,
                    onPickBrand = { brandId ->
                        pickerOpen = false
                        if (brandId != deal.brandId) {
                            actions.assignDealToBrand(draftId, brandId, "")
                        }
                    },
                    onPickDeal = { brandId, dealId ->
                        pickerOpen = false
                        if (brandId == deal.brandId) {
                            actions.assignDeal(draftId, dealId)
                        } else {
                            // 別的品牌的案子：品牌、案子、這一場的待辦與事實一起搬過去。
                            actions.assignDealToBrand(draftId, brandId, dealId)
                        }
                    },
                    onCreateBrand = { name -> actions.createBrandForDraft(draftId, name) },
                    onDismiss = { pickerOpen = false },
                    seed = seed,
                )
            }
        }
    }
}

/**
 * 歸案的送出狀態（票 #111）：送出中一行字；被拒或斷線回到原狀，給重試與放棄兩顆 48dp 圖示。
 * 跟待辦、跨品牌選案共用同一列；重試能不能按只看資料層那一個答案（`retryEnabled`）。
 */
@Composable
private fun DealAssignmentSync(deal: DraftDealView, actions: T1Actions) {
    OnlineActionSyncRow(
        sync = deal.assignment,
        onRetry = actions::retryDealAssignment,
        onDiscard = actions::discardDealAssignment,
        retryTag = "deal-assignment-retry",
        discardTag = "deal-assignment-discard",
        modifier = Modifier.testTag("deal-assignment-sending"),
    )
}

/**
 * 跨品牌選案的送出狀態（只在連網送出這條路上出現，同品牌歸案不會有）：
 * 跟待辦的連網送出共用同一列——送出中一行字；被拒或斷線回到原狀，給重試與放棄兩顆 48dp 圖示。
 */
@Composable
private fun DealCrossBrandSync(deal: DraftDealView, actions: T1Actions) {
    val errorText = deal.crossBrandError
    if (errorText == null) {
        OnlineActionSyncRow(
            sync = deal.crossBrand,
            onRetry = actions::retryCrossBrand,
            onDiscard = actions::discardCrossBrand,
            retryTag = "deal-cross-retry",
            discardTag = "deal-cross-discard",
            modifier = Modifier.testTag("deal-cross-sending"),
        )
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth().testTag("deal-cross-sending"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Meta(errorText, color = MissyColors.highlighterText, modifier = Modifier.testTag("deal-cross-error"))
        OnlineActionSyncRow(
            sync = deal.crossBrand,
            onRetry = actions::retryCrossBrand,
            onDiscard = actions::discardCrossBrand,
            retryTag = "deal-cross-retry",
            discardTag = "deal-cross-discard",
        )
    }
}

/** 離線圖示：一朵打了斜線的雲（跟其他圖示一樣是 24dp 網格、1.8 線寬）。 */
@Composable
internal fun OfflineIcon(size: Dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        val s = this.size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val cloud = Path().apply {
            moveTo(7f * s, 17f * s)
            lineTo(6f * s, 17f * s)
            cubicTo(4.4f * s, 17f * s, 3f * s, 15.9f * s, 3f * s, 14f * s)
            cubicTo(3f * s, 12.3f * s, 4.1f * s, 11.1f * s, 5.6f * s, 10.8f * s)
            moveTo(8.6f * s, 6.4f * s)
            cubicTo(9.7f * s, 4.9f * s, 11.9f * s, 4.1f * s, 13.9f * s, 4.9f * s)
            cubicTo(15.2f * s, 5.4f * s, 15.9f * s, 6.3f * s, 16.2f * s, 7.4f * s)
            cubicTo(18.4f * s, 7.8f * s, 20f * s, 9.8f * s, 20f * s, 12.2f * s)
            cubicTo(20f * s, 13.9f * s, 19.2f * s, 15.5f * s, 18f * s, 16.5f * s)
        }
        drawPath(cloud, MissyColors.iconMuted, style = stroke)
        drawLine(
            color = MissyColors.iconMuted,
            start = Offset(4f * s, 4f * s),
            end = Offset(20f * s, 20f * s),
            strokeWidth = 1.8f * s,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun DealPickPanel(
    deal: DraftDealView,
    draftId: String,
    actions: T1Actions,
    onOpenNew: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag("deal-pick-panel"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("同品牌另一案", MissyType.label, MissyColors.textSecondary)
        if (deal.choices.isEmpty()) {
            Meta("這個品牌還沒有其他案子")
        }
        deal.choices.forEach { choice ->
            val pickEnabled = deal.actions.pick
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
                    .then(if (pickEnabled) Modifier else Modifier.semantics { disabled() })
                    .tapWithoutDrag(role = Role.Button) {
                        if (pickEnabled) actions.assignDeal(draftId, choice.dealId)
                    }
                    .testTag("deal-action:PICK:${choice.dealId}")
                    .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                BrandMonogram(choice.shortName.take(1), 28)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    RowText(choice.shortName)
                    Meta(
                        if (choice.factCount + choice.todoCount > 0) {
                            "另有 ${numberWithUnit(choice.factCount, "項事實")}與 ${numberWithUnit(choice.todoCount, "張待辦")}"
                        } else {
                            "同品牌另一個案子"
                        },
                    )
                }
                Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(RoundedCornerShape(concentricRadius(MissyRadii.card, MissySpacing.x16)))
                .clickable(role = Role.Button, onClick = onOpenNew)
                .testTag("deal-pick-new")
                .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(18.dp))
            }
            T1Text("開新案", MissyType.titleRow, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
    }
}

@Composable
private fun DealNewPanel(
    deal: DraftDealView,
    draftId: String,
    newName: String,
    /** 建立新案能不能按：資料層那一個答案（含名字有效與否），不在這裡另算一套。 */
    enabled: Boolean,
    onNameChange: (String) -> Unit,
    onSuggestion: (String) -> Unit,
    onClose: () -> Unit,
    onCreate: () -> Unit,
    unassigned: Boolean,
) {
    val showError = newName.isNotBlank() && !DealShortNameRules.isValid(newName)
    Column(
        Modifier.fillMaxWidth().testTag("deal-new-panel"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        if (!unassigned) {
            T1Text("開新案", MissyType.label, MissyColors.textSecondary)
        }
        if (deal.suggestedShortName.isNotBlank()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Chip("Missy 建議", MissyColors.sunken, MissyColors.textPrimary)
                SmallPillButton(
                    deal.suggestedShortName,
                    onClick = { onSuggestion(deal.suggestedShortName) },
                    modifier = Modifier.testTag("deal-suggest"),
                )
            }
        }
        T1Text("短名稱", MissyType.label, MissyColors.textSecondary)
        T1Input(
            value = newName,
            onValueChange = onNameChange,
            singleLine = true,
            error = showError,
            modifier = Modifier.fillMaxWidth().testTag("deal-new-input"),
            placeholder = "例：門市導入",
        )
        if (unassigned) {
            PrimaryPillButton(
                text = "建立新案並歸入",
                onClick = onCreate,
                enabled = enabled,
                fill = true,
                modifier = Modifier.testTag("deal-action:NEW:$draftId"),
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                SmallPillButton("收起", onClick = onClose, modifier = Modifier.testTag("deal-new-close"))
                SmallPillButton(
                    "建立新案",
                    onClick = onCreate,
                    filled = false,
                    enabled = enabled,
                    modifier = Modifier.testTag("deal-action:NEW:$draftId"),
                )
            }
        }
    }
}

@Composable
fun DealSummaryRows(summary: DealSummaryView, showFacts: Boolean = true, showTodos: Boolean = true) {
    if (showFacts) {
        T1Text("最新事實", MissyType.label, MissyColors.textSecondary)
        if (summary.facts.isEmpty()) {
            Meta("還沒有事實")
        }
        summary.facts.forEach { fact -> FactCompactRow(fact) }
    }
    if (showTodos) {
        T1Text("待辦", MissyType.label, MissyColors.textSecondary)
        if (summary.todos.isEmpty()) {
            Meta("還沒有待辦")
        }
        summary.todos.forEach { todo ->
            if (todo.closedByUpdate) {
                TodoReceiptRow(todo)
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        Modifier
                            .padding(top = 3.dp)
                            .size(18.dp)
                            .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(4.dp)),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        T1Text(todo.text, MissyType.titleRow)
                        Meta(todo.dueLabel)
                    }
                }
            }
        }
    }
}

/** 品牌頁的個案卡（S4）用同一個樣子分辨已確認與客戶希望：標籤＋圖示，不只靠顏色。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FactCompactRow(fact: DealFactView) {
    if (fact.state == DealFactStateUi.CONFIRMED) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = MissyColors.textPrimary,
                modifier = Modifier.padding(top = 1.dp).size(20.dp),
            )
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                T1Text("已確認", MissyType.label, MissyColors.textPrimary)
                T1Text(fact.text, MissyType.body)
            }
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMax))
                .background(MissyColors.highlighterTint)
                .border(
                    MissyBorders.emphasis,
                    MissyColors.highlighterText.copy(alpha = 0.6f),
                    RoundedCornerShape(MissyRadii.compactMax),
                )
                .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalAlignment = Alignment.Top,
        ) {
            HopeFlagIcon(Modifier.padding(top = 2.dp).size(20.dp))
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                T1Text("客戶希望", MissyType.label, MissyColors.highlighterText)
                T1Text(fact.text, MissyType.body)
            }
        }
    }
}

@Composable
private fun DealPreview(summary: DealSummaryView) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        summary.facts.firstOrNull()?.let { fact -> FactCompactRow(fact) }
        summary.todos.firstOrNull()?.let { todo ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    Modifier
                        .padding(top = 3.dp)
                        .size(18.dp)
                        .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(4.dp)),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text(todo.text, MissyType.titleRow)
                    Meta(todo.dueLabel)
                }
            }
        }
    }
}

/** 品牌頁（S4）：同一個品牌底下用短名稱分案；每案點標題原地展開／收合。 */
@Composable
fun BrandScreen(ui: T1Ui, actions: T1Actions) {
    val page = ui.brandPage
    var open by rememberSaveable(page?.brandId) {
        mutableStateOf(page?.deals?.map { it.dealId }?.toSet() ?: emptySet())
    }
    var openedFor by rememberSaveable(page?.brandId) { mutableStateOf<String?>(null) }
    var switching by remember { mutableStateOf(false) }
    // 第一次拿到清單時預設全部展開（和示意稿 S4 相同）；之後使用者點標題就照自己的開合。
    LaunchedEffect(page?.brandId, page?.deals?.map { it.dealId }) {
        val key = page?.deals?.joinToString(",") { it.dealId }.orEmpty()
        if (page != null && openedFor == null) {
            open = page.deals.map { it.dealId }.toSet()
            openedFor = key
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "品牌", recording = ui.home.recording != null)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
            ) {
                if (page == null) {
                    Meta("正在讀取品牌…")
                } else if (page.brandId.isBlank()) {
                    // 票 #264：還沒有任何品牌時不畫假品牌標題、也不留死路；
                    // 新增聯絡人會沿用聯絡人表單一起建立第一個品牌（票 #246）。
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
                        Body("新增聯絡人時，會一起建立第一個品牌。")
                        PrimaryPillButton(
                            "新增聯絡人",
                            onClick = { actions.openAddContact("") },
                            modifier = Modifier.fillMaxWidth().testTag("brand-empty-add-contact"),
                            fill = true,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MissySpacing.x4),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                        verticalAlignment = Alignment.Top,
                    ) {
                        BrandMonogram(
                            page.brandDisplayName.ifBlank { "品牌" }.take(1),
                            52,
                            modifier = Modifier.missySharedElement("brand-monogram", "shared-brand-monogram"),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                        ) {
                            T1Text(
                                page.brandDisplayName.ifBlank { "品牌" },
                                MissyType.titleEntity,
                                modifier = Modifier.testTag("brand-title"),
                            )
                            T1Text(
                                numberWithUnit(page.deals.size, "個案子"),
                                MissyType.titleRow,
                                modifier = Modifier.testTag("brand-count"),
                            )
                        }
                        if (page.allBrands.any { it.brandId != page.brandId }) {
                            SmallPillButton("換品牌", onClick = { switching = true }, modifier = Modifier.testTag("brand-switch"))
                        }
                    }
                    ContactsSection(
                        contacts = page.contacts,
                        onOpen = actions::openEditContact,
                        onRetryDelete = actions::retryContactDelete,
                        onDismissDelete = actions::dismissContactDelete,
                        modifier = Modifier.padding(top = MissySpacing.x8),
                    )
                    if (page.deals.isEmpty()) {
                        Meta("這個品牌底下還沒有案子。")
                    }
                    page.deals.forEach { deal ->
                        val expanded = deal.dealId in open
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MissyRadii.card))
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                                .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
                                .testTag("deal-card:${deal.dealId}"),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MissySizes.rowMinHeight)
                                    .clickable(role = Role.Button) {
                                        open = if (expanded) open - deal.dealId else open + deal.dealId
                                    }
                                    .testTag("deal-card-head:${deal.dealId}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    T1Text("個案", MissyType.label, MissyColors.textSecondary)
                                    T1Text(
                                        deal.shortName,
                                        MissyType.titleCard,
                                        modifier = Modifier.missySharedBounds(
                                            key = "deal-short:${deal.dealId}",
                                            tag = "shared-deal-short:${deal.dealId}",
                                        ),
                                    )
                                }
                                Icon(
                                    if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
                                    contentDescription = if (expanded) "收起" else "展開",
                                    tint = MissyColors.iconMuted,
                                )
                            }
                            Column(Modifier.fillMaxWidth()) {
                                MissyFoldContainer(
                                    expanded = expanded,
                                    modifier = Modifier.testTag("deal-card-body:${deal.dealId}"),
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
                                        DealSummaryRows(deal)
                                        Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .height(MissyBorders.glass)
                                                .background(MissyColors.borderSubtle),
                                        )
                                        CustomerEmailCard(deal.dealId, ui, actions)
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = MissySizes.rowMinHeight)
                                                .clip(RoundedCornerShape(MissyRadii.row))
                                                .clickable(role = Role.Button) { actions.openDeal(deal.dealId) }
                                                .testTag("deal-open-card:${deal.dealId}")
                                                .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                                        ) {
                                            T1Text("看案情卡", MissyType.titleRow, modifier = Modifier.weight(1f))
                                            Icon(
                                                Icons.Rounded.KeyboardArrowRight,
                                                contentDescription = null,
                                                tint = MissyColors.iconMuted,
                                            )
                                        }
                                    }
                                }
                                MissyFoldContainer(
                                    expanded = !expanded,
                                    modifier = Modifier.testTag("deal-card-preview:${deal.dealId}"),
                                ) {
                                    DealPreview(deal)
                                }
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) {
            BottomNav(
                onMissy = actions::openMissy,
                selected = BottomTab.Brands,
                onNext = actions::backHome,
                onBrands = actions::openBrands,
            )
        }
    }
    // 票 #342：Missy 在這一頁也能開始錄音，空間不足的提醒要跟首頁一樣出現。
    HomeSheets(ui, actions)
    if (switching && page != null) {
        BrandPickerSheet(
            brands = page.allBrands,
            currentBrandId = page.brandId,
            // 只換頁、讀本機資料：沒網路一樣能換。
            online = true,
            sameBrandEnabled = true,
            onPickBrand = { brandId ->
                switching = false
                if (brandId != page.brandId) actions.openBrand(brandId)
            },
            onPickDeal = { _, _ -> },
            onDismiss = { switching = false },
            title = "換品牌",
            allowAdd = false,
            markCurrent = true,
        )
    }
}

/** 客戶希望的旗標：24dp 網格、1.8 線寬，沿用示意稿的旗幟形狀（Material 核心沒有旗標）。 */
@Composable
private fun HopeFlagIcon(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val s = size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val flag = Path().apply {
            moveTo(6f * s, 21f * s)
            lineTo(6f * s, 4f * s)
            moveTo(6f * s, 4f * s)
            lineTo(17f * s, 4f * s)
            lineTo(15f * s, 7.5f * s)
            lineTo(17f * s, 11f * s)
            lineTo(6f * s, 11f * s)
        }
        drawPath(flag, MissyColors.highlighterText, style = stroke)
    }
}

private enum class FactStage { Confirmed, Hope, Snoozed, Failed }

/**
 * 個案頁（S9）：最新事實分已確認與客戶希望；希望卡右滑或按鈕改成已確認、左滑或按鈕稍後。
 * 手勢、復原與失敗重試都沿用既有元件：SwipeCard、MissyInPlaceSwap、OnlineActionSyncRow。
 */
@Composable
fun DealScreen(ui: T1Ui, actions: T1Actions) {
    val deal = ui.dealPage ?: return
    if (ui.statusCompose?.dealId == deal.dealId) {
        StatusUpdateComposeScreen(ui, actions)
        return
    }
    if (ui.statusPager?.dealId == deal.dealId) {
        StatusUpdatePagerScreen(ui, actions, ui.statusPager)
        return
    }
    val brandName = ui.brandPage?.brandDisplayName.orEmpty()
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "個案",
                recording = ui.home.recording != null,
                onBack = actions::backToBrand,
                onSettings = actions::openSettings,
                sub = true,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = MissySizes.actionBarClearance),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrandMonogram(brandName.ifBlank { deal.shortName }.take(1), 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (brandName.isNotBlank()) {
                            T1Text(brandName, MissyType.label, MissyColors.textSecondary)
                        }
                        T1Text(deal.shortName, MissyType.titleEntity)
                    }
                }
                T1Text(
                    "最新事實",
                    MissyType.label,
                    MissyColors.textSecondary,
                    Modifier.padding(top = MissySpacing.x8),
                )
                if (deal.facts.isEmpty()) {
                    Meta("還沒有事實")
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    deal.facts.forEach { fact ->
                        key(fact.factId) {
                            DealFactCard(fact, actions, primary = false)
                        }
                    }
                }
                ui.statusProcessing?.takeIf { it.dealId == deal.dealId }?.let { processing ->
                    DealUpdateProcessingCard(processing)
                }
                if (ui.dealUpdates.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("deal-updates"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
                    ) {
                        ui.dealUpdates.forEachIndexed { index, card ->
                            key(card.suggestionId) {
                                DealUpdateCard(
                                    card = card,
                                    actions = actions,
                                    primary = index == 0,
                                    onOpen = { actions.openStatusPager(deal.dealId, card.suggestionId) },
                                )
                            }
                        }
                    }
                }
                if (ui.dealUpdateSkipped.isNotEmpty()) {
                    DealUpdateSkippedCard(ui.dealUpdateSkipped)
                }
                if (deal.todos.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().testTag("deal-todos"),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        T1Text(
                            "待辦",
                            MissyType.label,
                            MissyColors.textSecondary,
                            Modifier.padding(top = MissySpacing.x8),
                        )
                        deal.todos.forEachIndexed { index, todo ->
                            key(todo.todoId) {
                                if (todo.closedByUpdate) {
                                    DealUpdateClosedTodoRow(todo, actions)
                                } else {
                                    DealTodoRow(
                                        todo = todo,
                                        actions = actions,
                                        online = ui.sync.online,
                                        initialHalfRight = ui.stateId == T1StateId.S27H && index == 0,
                                    )
                                }
                            }
                        }
                    }
                }
                if (ui.dealUpdates.isEmpty() && ui.statusProcessing == null && !ui.statusApplyActive) {
                    PrimaryPillButton(
                        text = "更新狀況",
                        onClick = { actions.openStatusUpdate(deal.dealId) },
                        fill = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MissySpacing.x4)
                            .testTag("status-update-open")
                            .semantics { stateDescription = "主要動作" },
                    )
                }
                ui.brandPage?.let { page ->
                    ContactsSection(
                        contacts = page.contacts,
                        onOpen = actions::openEditContact,
                        onRetryDelete = actions::retryContactDelete,
                        onDismissDelete = actions::dismissContactDelete,
                        onAdd = { actions.openAddContact(page.brandId) },
                        modifier = Modifier.padding(top = MissySpacing.x16),
                    )
                }
            }
        }
    }
}

@Composable
private fun DealTodoRow(
    todo: DealTodoView,
    actions: T1Actions,
    online: Boolean,
    initialHalfRight: Boolean = false,
) {
    TodoSwipeRow(
        todoId = todo.todoId,
        text = todo.text,
        revision = todo.revision,
        dueLabel = todo.dueLabel,
        state = TodoState.TODO_STATE_ADDED,
        hasWakeTime = todo.hasWakeTime,
        availability = todo.actions,
        sync = todo.sync,
        online = online,
        actions = actions,
        initialHalfRight = initialHalfRight,
    )
}

@Composable
private fun DealFactCard(fact: DealFactView, actions: T1Actions, primary: Boolean) {
    if (fact.state == DealFactStateUi.CONFIRMED && fact.source?.isBusinessSupplement == true) {
        FactSupplementCard(fact)
        return
    }
    val stage = when {
        fact.state == DealFactStateUi.CONFIRMED -> FactStage.Confirmed
        fact.sync?.state == MutationSyncStateUi.REJECTED -> FactStage.Failed
        fact.asksNow -> FactStage.Hope
        else -> FactStage.Snoozed
    }
    Box(Modifier.fillMaxWidth().testTag("fact-slot:${fact.factId}")) {
        MissyInPlaceSwap(
            target = stage,
            modifier = Modifier.fillMaxWidth(),
        ) { target ->
            when (target) {
                FactStage.Confirmed -> FactConfirmedCard(fact, actions)
                FactStage.Hope, FactStage.Snoozed, FactStage.Failed -> FactHopeCard(fact, target, primary, actions)
            }
        }
    }
}

@Composable
private fun FactSupplementCard(fact: DealFactView) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Box(Modifier.fillMaxWidth().testTag("fact-card:${fact.factId}")) {
        Column(
            Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderStrong, shape).padding(MissySpacing.x16)
                .testTag("fact-supplement:${fact.factId}"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            PauseGlyph(Modifier.size(24.dp))
            T1Text(fact.text, MissyType.titleCard)
            fact.source?.let { source ->
                val sourceShape = RoundedCornerShape(MissyRadii.compactMax)
                Column(
                    Modifier.fillMaxWidth().clip(sourceShape).background(MissyColors.canvas)
                        .border(MissyBorders.glass, MissyColors.borderSubtle, sourceShape).padding(MissySpacing.x12),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text("「${source.quote}」", MissyType.body, MissyColors.textPrimary)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        Chip(source.chip, MissyColors.sunken, MissyColors.textPrimary)
                        if (source.timeLabel.isNotBlank()) Meta(source.timeLabel)
                    }
                }
            }
        }
    }
}

@Composable
private fun FactConfirmedCard(fact: DealFactView, actions: T1Actions) {
    Box(Modifier.fillMaxWidth().testTag("fact-card:${fact.factId}")) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderStrong, RoundedCornerShape(MissyRadii.card))
                .padding(MissySpacing.x16)
                .testTag("fact-confirmed:${fact.factId}"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MissyColors.textPrimary,
                    modifier = Modifier.size(24.dp).testTag("fact-icon-confirmed:${fact.factId}"),
                )
                T1Text("已確認", MissyType.label, MissyColors.textPrimary)
            }
            T1Text(fact.text, MissyType.titleCard)
            FactSyncRow(fact, actions)
        }
    }
}

@Composable
private fun FactHopeCard(fact: DealFactView, stage: FactStage, primary: Boolean, actions: T1Actions) {
    val stateTag = when (stage) {
        FactStage.Failed -> "fact-failed:${fact.factId}"
        FactStage.Snoozed -> "fact-snoozed:${fact.factId}"
        else -> "fact-hope:${fact.factId}"
    }
    val canSwipe = stage == FactStage.Hope && fact.sync == null
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    SwipeCard(
        rightLabel = if (canSwipe) "改成已確認" else null,
        leftLabel = if (canSwipe) "稍後" else null,
        onRight = if (canSwipe) ({ actions.promoteFact(fact.factId) }) else null,
        onLeft = if (canSwipe) ({ actions.snoozeFact(fact.factId) }) else null,
        rightBlocked = canSwipe && !fact.actions.promote,
        leftBlocked = canSwipe && !fact.actions.snooze,
        onGestureBlocked = { offlineFlash = true },
        tag = if (canSwipe) "fact-swipe:${fact.factId}" else null,
        corner = MissyRadii.card,
        swipeEnabled = canSwipe,
        description = if (canSwipe) "客戶希望卡，可右滑改成已確認、左滑稍後；也可用下方按鈕" else null,
    ) {
        Box(Modifier.fillMaxWidth().testTag("fact-card:${fact.factId}")) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.highlighterTint)
                    .border(
                        MissyBorders.emphasis,
                        MissyColors.highlighterText.copy(alpha = 0.6f),
                        RoundedCornerShape(MissyRadii.card),
                    )
                    .padding(MissySpacing.x16)
                    .testTag(stateTag),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    HopeFlagIcon(Modifier.size(24.dp).testTag("fact-icon-hope:${fact.factId}"))
                    T1Text("客戶希望", MissyType.label, MissyColors.highlighterText)
                }
                T1Text(fact.text, MissyType.titleCard)
                fact.source?.let { source ->
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MissyRadii.compactMax))
                            .background(MissyColors.raised)
                            .padding(MissySpacing.x12),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        if (source.quote.isNotBlank()) {
                            T1Text(
                                "「${source.quote}」",
                                MissyType.body,
                                if (source.isBusinessSupplement) MissyColors.textPrimary else MissyColors.pen,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                            if (source.isBusinessSupplement) {
                                Chip(source.chip, MissyColors.sunken, MissyColors.textPrimary)
                                if (source.timeLabel.isNotBlank()) Meta(source.timeLabel)
                            } else {
                                Chip(source.chip, MissyColors.penTint, MissyColors.pen)
                            }
                        }
                    }
                }
                if (stage == FactStage.Snoozed) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        Chip("稍後", MissyColors.sunken, MissyColors.textPrimary)
                        T1Text("明天 09:00 再問你一次", MissyType.meta, MissyColors.textSecondary)
                    }
                }
                if (stage == FactStage.Hope && fact.sync == null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SmallPillButton(
                            "稍後",
                            onClick = { actions.snoozeFact(fact.factId) },
                            enabled = fact.actions.snooze,
                            modifier = Modifier.testTag("fact-action:SNOOZE:${fact.factId}"),
                        )
                        SmallPillButton(
                            "改成已確認",
                            onClick = { actions.promoteFact(fact.factId) },
                            // 一屏只能有一顆實心主鈕：第一張待決希望卡才實心，其餘同義按鈕用次要膠囊。
                            filled = primary,
                            enabled = fact.actions.promote,
                            modifier = Modifier
                                .testTag("fact-action:PROMOTE:${fact.factId}")
                                .then(if (primary) Modifier.semantics { stateDescription = "主要動作" } else Modifier),
                        )
                    }
                }
                FactSyncRow(fact, actions)
            }
            AnimatedVisibility(
                visible = offlineFlash,
                modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                OfflineFlashIcon()
            }
        }
    }
}

@Composable
private fun FactSyncRow(fact: DealFactView, actions: T1Actions) {
    val sync = fact.sync ?: return
    OnlineActionSyncRow(
        sync = sync,
        onRetry = actions::retryFactAction,
        onDiscard = actions::discardFactAction,
        retryTag = "fact-retry:${fact.factId}",
        discardTag = "fact-discard:${fact.factId}",
        discardDescription = "放棄",
        modifier = Modifier.testTag("fact-sync:${fact.factId}"),
    )
}
