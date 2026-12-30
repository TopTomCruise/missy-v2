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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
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
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealShortNameRules
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyInPlaceSwap
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySkeletonCard
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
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
 * 右滑確認、左滑稍後（卡上沒有同義按鈕）；「改選」開面板，開新案收在面板裡，名稱表單原地展開，不跳頁。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DealAssignmentCard(
    deal: DraftDealView,
    draftId: String,
    actions: T1Actions,
    /** 沒網路時別的品牌組變灰：跨品牌選案要連網，同品牌照原路排隊。 */
    online: Boolean = true,
    /** 票 #508：Missy 自動復原送出中，按鈕先不給按。 */
    autoBusy: Boolean = false,
    /** 示意稿／測試用：一開始就開著共用選品牌面板與指定狀態。 */
    brandPickerSeed: BrandPickerSeed? = null,
    /** 通話草稿頁由 CallMatchSync 顯示同一組跨品牌重試／放棄入口，避免同畫面重複兩組。 */
    showCrossBrandSync: Boolean = true,
    /** 票 #508：收在草稿摘要的細節裡，不再重複摘要上的標題。 */
    autoEmbedded: Boolean = false,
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
        if (deal.status == DealAssignmentStateUi.CONFIRMED) {
            expand = null
            pickerOpen = false
        }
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
                    nudge = actions.swipeNudge("deal"),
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
                            T1Text(deal.fullLabel, MissyType.titleCard, modifier = Modifier.swipeCardActions().testTag("deal-label"))
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                SmallPillButton(
                                    "改選",
                                    onClick = {
                                        expand = null
                                        pickerOpen = true
                                        actions.loadAllDeals()
                                    },
                                    modifier = Modifier.testTag("deal-change"),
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
                if (deal.autoAssigned) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        if (!autoEmbedded) {
                            Meta("Missy 直接歸到這裡", modifier = Modifier.padding(top = MissySpacing.x8).testTag("deal-auto-note"))
                        }
                        SmallPillButton("改選", onClick = { pickerOpen = true; actions.loadAllDeals() }, modifier = Modifier.testTag("deal-auto-change"))
                        SmallPillButton("復原歸屬", onClick = { actions.undoDraftAssignment(draftId) }, modifier = Modifier.testTag("deal-auto-undo"), enabled = online && !autoBusy)
                    }
                }
                if (deal.brandId.isNotBlank()) {
                    val total = (deal.choices.size + 1).coerceAtLeast(1)
                    val rowText = if (total == 2) "看這兩個商機" else "看所有商機"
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
                        T1Text("原本猜的商機", MissyType.label, MissyColors.textSecondary)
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
                    // 已經歸到某個品牌（只差案子）：一直看得到是哪一家。
                    val knownBrand = deal.brandDisplayName.takeIf {
                        deal.brandId.isNotBlank() && it.isNotBlank() && it != "未命名品牌"
                    }
                    if (knownBrand != null) {
                        BrandMonogram(knownBrand.take(1), 40)
                    } else {
                        Box(
                            Modifier
                                .size(40.dp)
                                .missyDashedBorder(MissyColors.borderUi, cornerRadius = 20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            T1Text("?", MissyType.titleRow, MissyColors.textSecondary)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                        if (knownBrand != null) {
                            T1Text(knownBrand, MissyType.titleRow, modifier = Modifier.testTag("deal-brand-name"))
                        } else {
                            T1Text("第一次看到這個品牌", MissyType.label, MissyColors.textSecondary)
                        }
                        T1Text("這場是哪個商機？", MissyType.titleCard)
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(
                        "選品牌或商機",
                        onClick = {
                            pickerOpen = true
                            actions.loadAllDeals()
                        },
                        modifier = Modifier.testTag("deal-pick"),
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
        }
    }

    // 改選與選品牌或案子是同一張面板：列出所有品牌的案子，這一場目前的品牌排第一組。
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
            // 開新案收在面板裡（票 #372）：選完收面板，名稱表單長在卡上。
            onNewDeal = {
                pickerOpen = false
                expand = "new"
                if (newName.isBlank()) rememberName(deal.suggestedShortName)
            },
            onPickBrand = { brandId ->
                pickerOpen = false
                if (brandId != deal.brandId) {
                    actions.assignDealToBrand(draftId, brandId, "")
                }
            },
            onPickDeal = { brandId, dealId ->
                pickerOpen = false
                if (brandId == deal.brandId && dealId == deal.dealId && deal.status == DealAssignmentStateUi.SUGGESTED) {
                    // 點的就是猜到的那一案：等於按「確認」。
                    actions.confirmDeal(draftId)
                } else if (brandId == deal.brandId) {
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
internal fun DealNewPanel(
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
            T1Text("新增商機", MissyType.label, MissyColors.textSecondary)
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
                text = "建立商機並歸入",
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
                    "建立商機",
                    onClick = onCreate,
                    filled = false,
                    enabled = enabled,
                    modifier = Modifier.testTag("deal-action:NEW:$draftId"),
                )
            }
        }
    }
}

/** 載入中放骨架卡；讀過沒讀到就照實說。 */
@Composable
private fun DealDataNotice(data: DealDataState) {
    if (data == DealDataState.LOADING) {
        MissySkeletonCard(contentDescription = "商機資料載入中", modifier = Modifier.testTag("deal-data-loading"))
    } else {
        Meta("還沒讀到商機資料")
    }
}

@Composable
fun DealSummaryRows(summary: DealSummaryView, showFacts: Boolean = true, showTodos: Boolean = true) {
    // 票 #337：雲端資料還沒讀到時，空的那一段不能寫成「還沒有」。
    val ready = summary.data == DealDataState.READY
    if (!ready && (!showFacts || summary.facts.isEmpty()) && (!showTodos || summary.todos.isEmpty())) {
        DealDataNotice(summary.data)
        return
    }
    if (showFacts && (ready || summary.facts.isNotEmpty())) {
        T1Text("最新事實", MissyType.label, MissyColors.textSecondary)
        if (summary.facts.isEmpty()) {
            Meta("還沒有事實")
        }
        summary.facts.forEach { fact -> FactCompactRow(fact) }
    }
    if (showTodos && (ready || summary.todos.isNotEmpty())) {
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
                T1Text("客戶在意的事", MissyType.label, MissyColors.highlighterText)
                T1Text(fact.text, MissyType.body)
            }
        }
    }
}

/** 品牌頁（S4，票 #367）：先列商機（名稱＋下一步），再列聯絡人。 */
@Composable
fun BrandScreen(ui: T1Ui, actions: T1Actions) {
    val page = ui.brandPage
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "品牌", recording = ui.home.recording != null, onBack = actions::goBack)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
            ) {
                if (page == null) {
                    Meta("正在讀取品牌…")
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
                        Row(
                            Modifier
                                .weight(1f)
                                .heightIn(min = MissySizes.minTouch)
                                .clip(RoundedCornerShape(MissyRadii.row))
                                .clickable(role = Role.Button, onClickLabel = "改品牌名稱", onClick = actions::openRenameBrand)
                                .testTag("brand-title"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            T1Text(
                                page.brandDisplayName.ifBlank { "品牌" },
                                MissyType.titleEntity,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(Icons.Rounded.Edit, contentDescription = "改品牌名稱", tint = MissyColors.textPrimary)
                        }
                    }
                    page.note?.let { BrandNoteEntry(it, actions) }
                    BrandDeals(page, actions)
                    ContactsSection(
                        contacts = page.contacts,
                        onOpen = actions::openEditContact,
                        onRetryDelete = actions::retryContactDelete,
                        onDismissDelete = actions::dismissContactDelete,
                        onAdd = { actions.openAddContact(page.brandId) },
                        modifier = Modifier.padding(top = MissySpacing.x8),
                    )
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
    ui.brandNamePanel?.let { BrandNameSheet(it, actions) }
    ui.dealNamePanel?.let { DealNameSheet(it, actions) }
    ui.brandNotePanel?.let { BrandNoteSheet(it, actions) }
}

@Composable
private fun BrandDeals(page: BrandPageView, actions: T1Actions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = MissySizes.minTouch),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text("商機", MissyType.label, MissyColors.textSecondary, Modifier.weight(1f))
            SmallPillButton("＋ 新增商機", onClick = actions::openNewDeal, modifier = Modifier.testTag("deal-add"))
        }
        if (page.deals.isEmpty()) {
            // 清單還沒讀到時不寫「還沒有」。
            if (page.data == DealDataState.READY) Meta("還沒有商機") else DealDataNotice(page.data)
        } else {
            BrandCard {
                page.deals.forEachIndexed { index, deal ->
                    key(deal.dealId) {
                        if (index > 0) {
                            Box(Modifier.fillMaxWidth().height(MissyBorders.glass).background(MissyColors.borderSubtle))
                        }
                        BrandDealRow(deal, actions)
                    }
                }
            }
        }
    }
}

@Composable
private fun BrandDealRow(deal: DealSummaryView, actions: T1Actions) {
    Box(Modifier.fillMaxWidth().testTag("deal-card:${deal.dealId}")) {
        DealRow(
            deal,
            tag = "deal-open-card:${deal.dealId}",
            nameModifier = Modifier.missySharedBounds(
                key = "deal-short:${deal.dealId}",
                tag = "shared-deal-short:${deal.dealId}",
            ),
        ) { actions.openDeal(deal.dealId) }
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
    var openFactSource by remember { mutableStateOf<SourceView?>(null) }
    // 票 #538：打開這一頁時就有的事實。要放在下面幾個子畫面的 return 之前，做完「更新狀況」回來才比得出哪些是新的。
    val factsReady = deal.data == DealDataState.READY
    val factsAtOpen = rememberSaveable(deal.dealId, factsReady) {
        ArrayList(if (factsReady) deal.facts.map(::factContentKey) else emptyList())
    }
    if (ui.statusCompose?.dealId == deal.dealId) {
        StatusUpdateComposeScreen(ui, actions)
        return
    }
    if (ui.statusPager?.dealId == deal.dealId) {
        StatusUpdatePagerScreen(ui, actions, ui.statusPager)
        return
    }
    ui.noteEditor?.takeIf { it.dealId == deal.dealId }?.let { editor ->
        NoteEditorScreen(ui, actions, editor)
        return
    }
    val brandName = ui.brandPage?.brandDisplayName.orEmpty()
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "商機",
                recording = ui.home.recording != null,
                onBack = actions::backToBrand,
                onSettings = actions::openSettings,
                sub = true,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = MissySizes.actionBarClearance),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    // DESIGN.md §2：字標對齊名稱首行頂端；名稱換行時不跟著置中。
                    verticalAlignment = Alignment.Top,
                ) {
                    BrandMonogram(brandName.ifBlank { deal.shortName }.take(1), 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (brandName.isNotBlank()) {
                            T1Text(brandName, MissyType.label, MissyColors.textSecondary)
                        }
                        Row(
                            Modifier
                                .heightIn(min = MissySizes.minTouch)
                                .clip(RoundedCornerShape(MissyRadii.row))
                                .clickable(role = Role.Button, onClickLabel = "改商機名稱", onClick = actions::openRenameDeal)
                                .testTag("deal-title"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            T1Text(deal.shortName, MissyType.titleEntity, modifier = Modifier.weight(1f, fill = false))
                            Icon(Icons.Rounded.Edit, contentDescription = "改商機名稱", tint = MissyColors.textPrimary)
                        }
                    }
                }
                key(deal.dealId) { BrandStageLadder(deal.stage, actions::openDealStage) }
                // 換一個商機就是新的進度條，不把上一個的亮點動畫帶過來。
                val stageAuto = latestAutoAction(deal.autoActions, DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE)
                if (stageAuto?.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmallPillButton(
                            "Missy 記的",
                            onClick = actions::openDealStage,
                            modifier = Modifier.testTag("stage-missy"),
                        )
                    }
                }
                if (stageAuto?.state == DraftAutoState.DRAFT_AUTO_STATE_PENDING) {
                    StageAutoDecisionCard(stageAuto, ui.sync.online, ui.dealProgressBusy, actions)
                }
                // 第一次讀取時，下面每一塊都會被晚到的事實和待辦往下推：先只放骨架，免得手指按下去時已經換了位置。
                if (deal.data == DealDataState.LOADING) {
                    DealDataNotice(deal.data)
                    return@Column
                }
                ExpectedCloseRow(deal, ui.sync.online, ui.expectedCloseBusy, actions)
                // 票 #538：推進清單收在最後；等他決定的放在上面，不用展開也看得到。展開後回到各項旁邊。
                var progressExpanded by rememberSaveable(deal.dealId) { mutableStateOf(false) }
                if (!progressExpanded) DealProgressDecisions(deal, ui.sync.online, ui.dealProgressBusy, actions)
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
                GmailExpiredReminder(deal.dealId, ui, actions)
                DealTimelineSection(deal, actions)
                key(deal.dealId) { DealMeddicSection(deal.meddic, actions::openMeddicSource) }
                DealFactsSection(deal, factsAtOpen, actions, ui.sync.online) { openFactSource = it }
                DealWatchSection(
                    dealId = deal.dealId,
                    watches = ui.watches,
                    online = ui.sync.online,
                    onUpdate = actions::updateWatch,
                    onStop = actions::stopWatch,
                    onResume = actions::resumeWatch,
                )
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
                DealProgressSection(deal, ui.sync.online, ui.dealProgressBusy, actions, progressExpanded) {
                    progressExpanded = !progressExpanded
                }
            }
        }
    }
    ui.dealNamePanel?.let { DealNameSheet(it, actions) }
    ui.dealStagePanel?.let {
        BrandStageSheet(
            it,
            deal.stageHistory,
            actions,
            autoAction = latestAutoAction(deal.autoActions, DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE),
        )
    }
    ui.expectedClosePanel?.let { ExpectedCloseSheet(it, actions) }
    ui.updateRecord?.let { UpdateRecordSheet(it, actions) }
    openFactSource?.let { SourceSheet(ui, it, onDismiss = { openFactSource = null }, actions = actions) }
}

/** 商機頁的待辦列；對話卡片用的是同一個（票 #375）。 */
@Composable
internal fun DealTodoRow(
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

private const val DEFAULT_VISIBLE_FACTS = 3

private fun factContentKey(fact: DealFactView) = "${fact.factId}\n${fact.text}"

/**
 * 票 #538：「客戶在意的事」先列 3 件重點，其餘收起；每件點開才看原話與出處。
 * 不收的：送出中／失敗待重試的，以及打開這一頁之後才新增或改過的（更新狀況剛套用、還能復原的那幾件）。
 * 每件各自收合，狀態改變時不換位置。
 */
@Composable
private fun DealFactsSection(
    deal: DealSummaryView,
    atOpen: List<String>,
    actions: T1Actions,
    online: Boolean = true,
    onOpenSource: (SourceView) -> Unit = {},
) {
    var expanded by rememberSaveable(deal.dealId) { mutableStateOf(false) }
    val folded = deal.facts.drop(DEFAULT_VISIBLE_FACTS).filter { it.sync == null && factContentKey(it) in atOpen }
    Column(Modifier.fillMaxWidth().testTag("deal-facts")) {
        T1Text(
            "客戶在意的事",
            MissyType.label,
            MissyColors.textSecondary,
            Modifier.padding(top = MissySpacing.x8),
        )
        if (deal.facts.isEmpty()) {
            if (deal.data == DealDataState.READY) Meta("還沒有客戶在意的事") else DealDataNotice(deal.data)
        }
        deal.facts.forEach { fact ->
            key(fact.factId) {
                val mergeAction = latestAutoAction(
                    deal.autoActions,
                    DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CARE_ITEM,
                    itemId = fact.factId,
                )
                MissyFoldContainer(expanded = expanded || fact !in folded) {
                    Box(Modifier.padding(top = MissySpacing.x12)) {
                        DealFactCard(fact, actions, online, mergeAction, onOpenSource)
                    }
                }
            }
        }
        if (folded.isNotEmpty()) {
            // 收起來的裡面還有等他確認的，要寫出來，免得漏掉。
            val waiting = folded.count { it.state == DealFactStateUi.CUSTOMER_HOPE && it.asksNow }
            val count = numberWithUnit(folded.size, "件")
            val rest = if (waiting > 0) "還有 $count，${numberWithUnit(waiting, "件")}等你確認" else "還有 $count"
            MoreRow(
                label = if (expanded) "收起其餘 $count" else rest,
                expanded = expanded,
                tag = "facts-toggle",
            ) { expanded = !expanded }
        }
    }
}

/** 票 #538：清單底下「還有 N 件」那一列，客戶在意的事與往來共用。 */
@Composable
internal fun MoreRow(label: String, expanded: Boolean, tag: String, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .clickable(role = Role.Button, onClickLabel = if (expanded) "收起" else "展開", onClick = onToggle)
            .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
            .testTag(tag)
            .padding(horizontal = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(label, MissyType.titleRow, modifier = Modifier.weight(1f))
        Icon(
            if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = MissyColors.iconMuted,
        )
    }
}

@Composable
private fun DealFactCard(
    fact: DealFactView,
    actions: T1Actions,
    online: Boolean,
    mergeAction: DraftAutoAction?,
    onOpenSource: (SourceView) -> Unit,
) {
    if (fact.state == DealFactStateUi.CONFIRMED && fact.source?.isBusinessSupplement == true && fact.sources.size <= 1) {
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
                FactStage.Confirmed -> FactConfirmedCard(fact, actions, online, mergeAction, onOpenSource)
                FactStage.Hope, FactStage.Snoozed, FactStage.Failed -> FactHopeCard(fact, target, actions, online, mergeAction, onOpenSource)
            }
        }
    }
}

@Composable
private fun FactSupplementCard(fact: DealFactView) {
    val shape = RoundedCornerShape(MissyRadii.card)
    var sourceExpanded by rememberSaveable(fact.factId) { mutableStateOf(false) }
    val source = fact.source
    val toggleModifier = if (source != null) {
        Modifier
            .clickable(role = Role.Button, onClickLabel = if (sourceExpanded) "收起原文" else "看原文") {
                sourceExpanded = !sourceExpanded
            }
            .semantics { stateDescription = if (sourceExpanded) "已展開" else "已收合" }
            .testTag("fact-toggle:${fact.factId}")
    } else {
        Modifier
    }
    Box(Modifier.fillMaxWidth().testTag("fact-card:${fact.factId}")) {
        Column(
            Modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderStrong, shape)
                .padding(MissySpacing.x16)
                .testTag("fact-supplement:${fact.factId}"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Column(
                Modifier.fillMaxWidth().then(toggleModifier),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    PauseGlyph(Modifier.size(20.dp))
                    Spacer(Modifier.weight(1f))
                    if (source != null) {
                        Icon(
                            if (sourceExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                        )
                    }
                }
                T1Text(fact.text, MissyType.titleRow)
            }
            if (source != null) {
                MissyFoldContainer(expanded = sourceExpanded) {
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
}

@Composable
private fun FactConfirmedCard(
    fact: DealFactView,
    actions: T1Actions,
    online: Boolean,
    mergeAction: DraftAutoAction?,
    onOpenSource: (SourceView) -> Unit,
) {
    var sourceExpanded by rememberSaveable(fact.factId) { mutableStateOf(false) }
    val allSources = fact.sources.ifEmpty { listOfNotNull(fact.source) }
    val hasSources = allSources.isNotEmpty()
    val toggleModifier = if (hasSources) {
        Modifier
            .clickable(role = Role.Button, onClickLabel = if (sourceExpanded) "收起原文" else "看原文") {
                sourceExpanded = !sourceExpanded
            }
            .semantics { stateDescription = if (sourceExpanded) "已展開" else "已收合" }
            .testTag("fact-toggle:${fact.factId}")
    } else {
        Modifier
    }
    Box(Modifier.fillMaxWidth().testTag("fact-card:${fact.factId}")) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderStrong, RoundedCornerShape(MissyRadii.card))
                .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
                .testTag("fact-confirmed:${fact.factId}"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Column(
                Modifier.fillMaxWidth().then(toggleModifier),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MissyColors.textPrimary,
                        modifier = Modifier.size(20.dp).testTag("fact-icon-confirmed:${fact.factId}"),
                    )
                    T1Text("已確認", MissyType.label, MissyColors.textPrimary, modifier = Modifier.weight(1f))
                    if (allSources.size > 1) {
                        Meta("${numberWithUnit(allSources.size, "處")}出處")
                    }
                    if (hasSources) {
                        Icon(
                            if (sourceExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                        )
                    }
                }
                T1Text(fact.text, MissyType.titleRow)
            }
            if (hasSources) {
                MissyFoldContainer(expanded = sourceExpanded) {
                    FactSourcesBlock(fact.factId, allSources, actions, online, mergeAction, onOpenSource)
                }
            }
            FactSyncRow(fact, actions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FactSourcesBlock(
    factId: String,
    sources: List<DealFactSourceView>,
    actions: T1Actions,
    online: Boolean,
    mergeAction: DraftAutoAction?,
    onOpenSource: (SourceView) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMax))
            .background(MissyColors.raised)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        sources.forEachIndexed { index, source ->
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                if (source.quote.isNotBlank()) {
                    T1Text(
                        "「${source.quote}」",
                        MissyType.body,
                        if (source.isBusinessSupplement) MissyColors.textPrimary else MissyColors.pen,
                        Modifier.testTag("fact-quote:$factId:$index"),
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    when {
                        source.isBusinessSupplement -> {
                            Chip(source.chip, MissyColors.sunken, MissyColors.textPrimary)
                            if (source.timeLabel.isNotBlank()) Meta(source.timeLabel)
                        }
                        source.transcriptAvailable && source.sourceRef != null -> {
                            TimecodeChip(source.chip) {
                                openSource(
                                    ref = source.sourceRef,
                                    timecode = source.timecode.ifBlank { source.chip },
                                    text = source.quote,
                                    draft = null,
                                    actions = actions,
                                    onOpen = onOpenSource,
                                )
                            }
                        }
                        else -> {
                            Chip(source.chip, MissyColors.sunken, MissyColors.textSecondary)
                            if (source.transcriptCleared) Meta("逐字稿已清除")
                        }
                    }
                }
            }
        }
        if (mergeAction != null && mergeAction.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Meta("已從新會議更新", modifier = Modifier.weight(1f))
                SmallPillButton(
                    "復原",
                    onClick = { actions.undoDraftCareItem(mergeAction.draftId, mergeAction.itemId) },
                    enabled = online,
                    modifier = Modifier.testTag("fact-undo:$factId"),
                )
            }
        }
    }
}

@Composable
private fun FactHopeCard(
    fact: DealFactView,
    stage: FactStage,
    actions: T1Actions,
    online: Boolean,
    mergeAction: DraftAutoAction?,
    onOpenSource: (SourceView) -> Unit,
) {
    val stateTag = when (stage) {
        FactStage.Failed -> "fact-failed:${fact.factId}"
        FactStage.Snoozed -> "fact-snoozed:${fact.factId}"
        else -> "fact-hope:${fact.factId}"
    }
    val canSwipe = stage == FactStage.Hope && fact.sync == null
    var offlineFlash by remember { mutableStateOf(false) }
    var sourceExpanded by rememberSaveable(fact.factId) { mutableStateOf(false) }
    val allSources = fact.sources.ifEmpty { listOfNotNull(fact.source) }
    val hasSources = allSources.isNotEmpty()
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }
    SwipeCard(
        rightLabel = if (canSwipe) "改成已確認" else null,
        nudge = actions.swipeNudge("fact"),
        onRight = if (canSwipe) ({ actions.promoteFact(fact.factId) }) else null,
        onLeft = if (canSwipe) ({ actions.snoozeFact(fact.factId) }) else null,
        rightBlocked = canSwipe && !fact.actions.promote,
        leftBlocked = canSwipe && !fact.actions.snooze,
        onGestureBlocked = { offlineFlash = true },
        tag = if (canSwipe) "fact-swipe:${fact.factId}" else null,
        corner = MissyRadii.card,
        swipeEnabled = canSwipe,
        description = if (canSwipe) "客戶在意的事卡，可右滑改成已確認、左滑稍後" else null,
    ) {
        val toggleModifier = if (hasSources) {
            Modifier
                .clickable(role = Role.Button, onClickLabel = if (sourceExpanded) "收起原文" else "看原文") {
                    sourceExpanded = !sourceExpanded
                }
                .semantics { stateDescription = if (sourceExpanded) "已展開" else "已收合" }
                .testTag("fact-toggle:${fact.factId}")
        } else {
            Modifier
        }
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
                    .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
                    .testTag(stateTag),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Column(
                    Modifier.fillMaxWidth().then(toggleModifier),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        HopeFlagIcon(Modifier.size(20.dp).testTag("fact-icon-hope:${fact.factId}"))
                        T1Text("客戶在意的事", MissyType.label, MissyColors.highlighterText, modifier = Modifier.weight(1f))
                        if (allSources.size > 1) {
                            Meta("${numberWithUnit(allSources.size, "處")}出處")
                        }
                        if (hasSources) {
                            Icon(
                                if (sourceExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MissyColors.iconMuted,
                            )
                        }
                    }
                    T1Text(fact.text, MissyType.titleRow, modifier = Modifier.swipeCardActions())
                }
                if (hasSources) {
                    MissyFoldContainer(expanded = sourceExpanded) {
                        FactSourcesBlock(fact.factId, allSources, actions, online, mergeAction, onOpenSource)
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
