package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * DESIGN §5.4：拖過卡寬 40% 或快甩才執行；不到門檻停在 128dp 動作區，區內可直接點。
 * 一步做得到的事只留一個入口：卡上不放和滑動相同的按鈕；讀屏走 TalkBack 自訂動作。
 * 左滑一律「稍後」、右滑是同意／完成。長按（有 [menuItems] 時）浮起、輕震一次（錄音中不震）並打開選單。
 */
@Composable
fun SwipeCard(
    rightLabel: String? = null,
    onRight: (() -> Unit)? = null,
    /** 左滑在每張卡都是「稍後」（票 #372）；「今天先追」的稍後講明是明天（[leftLabel]，票 #431）。 */
    onLeft: (() -> Unit)? = null,
    leftLabel: String = SWIPE_LEFT_LABEL,
    /** 票 #87：手勢還在，但沒網路時拉不動（回彈），鬆手叫 [onGestureBlocked] 閃一下離線圖示。 */
    rightBlocked: Boolean = false,
    leftBlocked: Boolean = false,
    onGestureBlocked: (() -> Unit)? = null,
    /** 滑開時動作區除了顏色與文字，再露出的圖示（待辦列：完成＝勾、稍後＝時鐘）。 */
    rightIcon: ImageVector? = null,
    leftIcon: ImageVector? = null,
    /** 原有滑卡：未過 40% 但拖過 48dp 停在 128dp 動作區；待辦列要「滑到一半放手彈回」就設 false。 */
    settleHalfOnRelease: Boolean = true,
    /** 示意狀態用：初始就停在右側 128dp 動作區（只影響畫面，不直接執行動作）。 */
    initialHalfRight: Boolean = false,
    /** 票 #108 退修：動作入口的列舉標記（手勢與自訂動作都在同一個節點上）。 */
    tag: String? = null,
    modifier: Modifier = Modifier,
    corner: androidx.compose.ui.unit.Dp = MissyRadii.row,
    initialHalf: Boolean = false,
    /** 展開的面板（輸入框、改選清單）等互動區打開時關掉卡片滑動，避免右滑誤確認。 */
    swipeEnabled: Boolean = true,
    /** 非 null 且本機設定尚未播過時，左右各露出一次、露到動作名稱整個看得到（每種卡一個 key；移除動畫改成靜態露出）。 */
    nudge: SwipeNudge? = null,
    /** 不是滑動、只給 TalkBack 的同卡動作（卡上原本在按鈕或 ⋯ 裡的那些）。 */
    extraActions: List<CustomAccessibilityAction> = emptyList(),
    /** TalkBack 的狀態說明（例如「客戶希望卡，可右滑改成已確認、左滑稍後」）。 */
    description: String? = null,
    /** 票 #536：長按卡片打開的 Material 3 選單項目；空清單代表這張卡不提供長按選單也不震。 */
    menuItems: List<CardMenuItem> = emptyList(),
    content: @Composable () -> Unit,
) {
    val rightReady = rightLabel != null && onRight != null
    val leftReady = onLeft != null
    val rightEnabled = swipeEnabled && rightReady && !rightBlocked
    val leftEnabled = swipeEnabled && leftReady && !leftBlocked
    val canGesture = swipeEnabled && (rightReady || leftReady)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val reduced = LocalMissyReducedMotion.current
    val settleMillis = if (reduced) 120 else 200
    val fireMillis = if (reduced) 120 else 260
    val halfPx = with(density) { 128.dp.toPx() }
    var widthPx by remember { mutableIntStateOf(0) }
    var offsetX by remember {
        mutableFloatStateOf(
            when {
                initialHalf && leftEnabled -> -halfPx
                initialHalfRight && rightEnabled -> halfPx
                else -> 0f
            },
        )
    }
    var animation by remember { mutableStateOf<Job?>(null) }
    var firing by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    // 這一下拖到的是被擋住的方向：鬆手回彈並叫呼叫端閃離線圖示，卡片一秒都不跟著手指走。
    var blockedAttempt by remember { mutableStateOf(false) }
    var armed by remember { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current
    val nudgeOffset = remember { Animatable(0f) }
    var nudgeAnimation by remember { mutableStateOf<Job?>(null) }
    // 動作名稱置中在 128dp 動作區裡：露出寬度要照字寬算，字才不會被卡片蓋住一半。
    var rightLabelPx by remember { mutableIntStateOf(0) }
    var leftLabelPx by remember { mutableIntStateOf(0) }
    // 捲動欄會先組好畫面外的卡；等它真的進到畫面才播、才記成播過。
    // 用 Deferred 直接叫醒輕推，不經畫面狀態：定位回呼裡改狀態要等下一輪才生效。
    val reachedScreen = remember { CompletableDeferred<Unit>() }
    val minShownPx = with(density) { MissyMotion.NUDGE_MIN_VISIBLE.toPx() }

    // 首次輕推：延遲 400ms 後 0→右（停 600ms）→0→左（停 600ms）→0，移動共 900ms；沒有那一側就停在原位、也不加停留。
    LaunchedEffect(nudge?.key, reduced, rightEnabled, leftEnabled) {
        val spec = nudge ?: return@LaunchedEffect
        if (!rightEnabled && !leftEnabled) return@LaunchedEffect
        reachedScreen.await()
        if (spec.seen()) return@LaunchedEffect
        spec.onPlayed()
        val right = if (rightEnabled) (halfPx + rightLabelPx) / 2f else 0f
        val left = if (leftEnabled) -(halfPx + leftLabelPx) / 2f else 0f
        nudgeAnimation = launch {
            try {
                if (reduced) {
                    // 移除動畫：不滑，直接停在露出的位置，左右各一次。
                    val stay = maxOf(MissyMotion.NUDGE_MILLIS / 2, MissyMotion.NUDGE_HOLD_MILLIS).toLong()
                    delay(MissyMotion.NUDGE_DELAY_MILLIS.toLong())
                    nudgeOffset.snapTo(right)
                    delay(stay)
                    nudgeOffset.snapTo(left)
                    delay(stay)
                } else {
                    val quarter = MissyMotion.NUDGE_MILLIS / 4
                    val rightHold = if (rightEnabled) MissyMotion.NUDGE_HOLD_MILLIS else 0
                    val leftHold = if (leftEnabled) MissyMotion.NUDGE_HOLD_MILLIS else 0
                    val start = MissyMotion.NUDGE_DELAY_MILLIS
                    val rightEnd = start + quarter + rightHold
                    val leftStart = rightEnd + quarter * 2
                    val end = leftStart + leftHold + quarter
                    nudgeOffset.animateTo(
                        targetValue = 0f,
                        animationSpec = keyframes {
                            durationMillis = end
                            0f at start
                            right at start + quarter
                            right at rightEnd using MissyMotion.Emphasized
                            0f at rightEnd + quarter
                            left at leftStart
                            left at leftStart + leftHold using MissyMotion.Emphasized
                            0f at end
                        },
                    )
                }
            } finally {
                nudgeOffset.snapTo(0f)
            }
        }
    }

    fun settle(target: Float) {
        animation?.cancel()
        animation = scope.launch {
            animate(offsetX, target, animationSpec = androidx.compose.animation.core.tween(settleMillis)) { value, _ ->
                offsetX = value
            }
        }
    }

    fun fire(direction: Int) {
        if (firing) return
        val action = if (direction > 0) onRight else onLeft
        if (action == null) {
            settle(0f)
            return
        }
        firing = true
        val target = if (direction > 0) widthPx * 1.1f else -widthPx * 1.1f
        animation?.cancel()
        animation = scope.launch {
            try {
                animate(offsetX, target, animationSpec = androidx.compose.animation.core.tween(fireMillis)) { value, _ ->
                    offsetX = value
                }
                offsetX = 0f
            } finally {
                firing = false
            }
            action()
        }
    }

    /** 現在放手會執行哪一邊（1 右、-1 左、0 不會）。震動和放手用同一條判斷。 */
    fun releaseDirection(velocity: Float): Int {
        val threshold = widthPx * 0.4f
        return when {
            blockedAttempt -> 0 // 這一下放手只會回彈。
            rightEnabled && (offsetX > threshold || (velocity > 600 && offsetX > 60)) -> 1
            leftEnabled && (offsetX < -threshold || (velocity < -600 && offsetX < -60)) -> -1
            else -> 0
        }
    }

    /**
     * 票 #448：從「不會執行」變成「放手就執行」的那一刻震一下；停在裡面不重震。
     * 用系統的 CONFIRM（完整的 click 效果，硬體不支援也有通用波形）：tick 類在舊手機常感覺不到。
     * 錄音中不震，以震的當下有沒有在收音為準。
     */
    fun arm(direction: Int) {
        if (direction != 0 && direction != armed && !RecorderState.capturing) {
            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        }
        armed = direction
    }

    fun stopNudge() {
        nudgeAnimation?.cancel()
        nudgeAnimation = null
        scope.launch { nudgeOffset.snapTo(0f) }
    }

    val talkBackActions = buildList {
        if (rightEnabled) add(CustomAccessibilityAction(rightLabel.orEmpty()) { onRight?.invoke(); true })
        if (leftEnabled) add(CustomAccessibilityAction(leftLabel) { onLeft?.invoke(); true })
        addAll(extraActions)
        addAll(menuItems.toAccessibilityActions())
    }
    var menuOpen by remember { mutableStateOf(false) }
    val liftScale = rememberCardLiftScale(menuOpen)
    val cardShape = RoundedCornerShape(corner)

    // 動作層只有真的被拖開（offsetX 拉開該側）才可點；靜止、首次輕推的位移都只是意符，不攔截點擊。
    val rightTrayActive = rightEnabled && !firing && offsetX > 0f
    val leftTrayActive = leftEnabled && !firing && offsetX < 0f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .cardLongPressGesture(
                enabled = true,
                consumeOnLongPress = menuItems.isNotEmpty(),
                onPressStart = {
                    if (nudgeOffset.value != 0f) stopNudge()
                },
                onLongPress = {
                    if (menuItems.isNotEmpty() && !dragging && !firing && offsetX == 0f) {
                        if (!RecorderState.capturing) {
                            haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                        }
                        menuOpen = true
                    }
                },
            )
            .onGloballyPositioned { card ->
                val height = card.size.height.toFloat()
                // boundsInWindow 已扣掉捲動欄裁掉的部分。
                if (height > 0f && card.boundsInWindow().height >= minOf(height, minShownPx)) reachedScreen.complete(Unit)
            },
    ) {
        // 靜止時左右各露 4dp 動作底層邊：動作層比前景卡寬 8dp、置中，外側 4dp 是 border.strong。
        Box(Modifier.matchParentSize()) {
            Row(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val overhang = 4.dp.roundToPx()
                        val width = constraints.maxWidth + overhang * 2
                        val placeable = measurable.measure(
                            constraints.copy(minWidth = width, maxWidth = width),
                        )
                        layout(constraints.maxWidth, placeable.height) {
                            placeable.placeRelative(-overhang, 0)
                        }
                    }
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(corner))
                    .drawBehind { drawRect(MissyColors.sunken) },
            ) {
                if (rightEnabled) {
                    TrayAction(
                        label = rightLabel.orEmpty(),
                        icon = rightIcon,
                        background = MissyColors.doneTint,
                        ink = MissyColors.done,
                        edgeStart = true,
                        interactive = rightTrayActive,
                        modifier = Modifier.align(Alignment.CenterVertically),
                        onClick = { fire(1) },
                        onLabelWidth = { rightLabelPx = it },
                    )
                }
                Box(Modifier.weight(1f))
                if (leftEnabled) {
                    TrayAction(
                        label = leftLabel,
                        icon = leftIcon,
                        background = MissyColors.sunken,
                        ink = MissyColors.textPrimary,
                        edgeStart = false,
                        interactive = leftTrayActive,
                        modifier = Modifier.align(Alignment.CenterVertically),
                        onClick = { fire(-1) },
                        onLabelWidth = { leftLabelPx = it },
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset((offsetX + nudgeOffset.value).roundToInt(), 0) }
                .graphicsLayer {
                    scaleX = liftScale
                    scaleY = liftScale
                }
                .then(
                    if (menuOpen) Modifier.border(MissyBorders.emphasis, MissyColors.textPrimary, cardShape)
                    else Modifier,
                )
                .onSizeChanged { widthPx = it.width }
                .then(
                    if (canGesture) {
                        Modifier.draggable(
                            state = rememberDraggableState { delta ->
                                if (widthPx == 0) return@rememberDraggableState
                                if ((delta > 0 && rightReady && rightBlocked) || (delta < 0 && leftReady && leftBlocked)) {
                                    blockedAttempt = true
                                    return@rememberDraggableState
                                }
                                val maxRight = if (rightEnabled) widthPx * 0.9f else 0f
                                val maxLeft = if (leftEnabled) -widthPx * 0.9f else 0f
                                offsetX = (offsetX + delta).coerceIn(maxLeft, maxRight)
                                arm(releaseDirection(velocity = 0f))
                            },
                            orientation = Orientation.Horizontal,
                            onDragStarted = {
                                animation?.cancel()
                                stopNudge()
                                armed = 0
                                dragging = true
                            },
                            onDragStopped = { velocity ->
                                dragging = false
                                if (blockedAttempt) {
                                    blockedAttempt = false
                                    offsetX = 0f
                                    onGestureBlocked?.invoke()
                                    return@draggable
                                }
                                val direction = releaseDirection(velocity)
                                arm(direction) // 快甩沒過門檻：放手的這一刻才成立。
                                when {
                                    direction != 0 -> fire(direction)
                                    abs(offsetX) > with(density) { 48.dp.toPx() } && settleHalfOnRelease ->
                                        if (offsetX > 0) settle(halfPx) else settle(-halfPx)
                                    else -> settle(0f)
                                }
                            },
                        )
                    } else {
                        Modifier
                    },
                )
                .then(if (tag == null) Modifier else Modifier.testTag(tag))
                .semantics {
                    if (description != null) stateDescription = description
                    customActions = talkBackActions
                },
        ) { CompositionLocalProvider(LocalSwipeActions provides talkBackActions) { content() } }
        if (menuItems.isNotEmpty()) {
            CardDropdownMenu(
                expanded = menuOpen,
                items = menuItems,
                onDismiss = { menuOpen = false },
            )
        }
    }
}

internal const val SWIPE_LEFT_LABEL = "稍後"

/** 首次輕推要問的本機設定。 */
class SwipeNudge(val key: String, val seen: () -> Boolean, val onPlayed: () -> Unit)

fun T1Actions.swipeNudge(key: String): SwipeNudge =
    SwipeNudge(key, seen = { todoNudgeSeen(key) }, onPlayed = { markTodoNudgeSeen(key) })

private val LocalSwipeActions = compositionLocalOf { emptyList<CustomAccessibilityAction>() }

/**
 * TalkBack 停得到的那一個節點（卡片標題）也帶著整張卡的滑動動作：
 * 卡上不再放同義按鈕，外層容器本身讀屏停不到。
 */
@Composable
fun Modifier.swipeCardActions(): Modifier {
    val actions = LocalSwipeActions.current
    return if (actions.isEmpty()) this else semantics(mergeDescendants = true) { customActions = actions }
}

@Composable
private fun TrayAction(
    label: String,
    icon: ImageVector? = null,
    background: androidx.compose.ui.graphics.Color,
    ink: androidx.compose.ui.graphics.Color,
    edgeStart: Boolean,
    interactive: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onLabelWidth: (Int) -> Unit = {},
) {
    Box(
        modifier = modifier
            .width(128.dp)
            .fillMaxHeight()
            .drawBehind {
                drawRect(background)
                val edge = 4.dp.toPx()
                if (edgeStart) {
                    drawRect(color = MissyColors.borderStrong, size = Size(edge, size.height))
                } else {
                    drawRect(
                        color = MissyColors.borderStrong,
                        topLeft = Offset(size.width - edge, 0f),
                        size = Size(edge, size.height),
                    )
                }
            }
            .testTag("swipe-tray")
            .then(
                if (interactive) {
                    Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
                } else {
                    Modifier
                },
            )
            .padding(MissySpacing.x8),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
            }
            T1Text(
                label,
                MissyType.label,
                ink,
                modifier = Modifier.onSizeChanged { onLabelWidth(it.width) },
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}
