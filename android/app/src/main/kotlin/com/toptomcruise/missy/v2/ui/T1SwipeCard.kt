package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.keyframes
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * DESIGN §5.4：拖過卡寬 40% 或快甩才執行；不到門檻停在 128dp 動作區；手勢都有按鈕入口。
 * 收起的卡片不會被手勢誤觸；所有動作也可以從卡上的按鈕或 TalkBack 自訂動作執行。
 * 長按不做任何事：更多動作一律走卡上看得見的 ⋯ 圖示鈕。
 */
@Composable
fun SwipeCard(
    rightLabel: String? = null,
    leftLabel: String? = null,
    onRight: (() -> Unit)? = null,
    onLeft: (() -> Unit)? = null,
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
    /** 非 null 且本機設定尚未播過時，自動向右輕推 44dp 一次（全 App 共用單一 key；移除動畫就不播）。 */
    nudgeKey: String? = null,
    /** 查本機設定：這個 key 是否已播過（跨重啟記住）。 */
    nudgeSeen: () -> Boolean = { false },
    /** 開始播時寫入本機設定（已播過就不再播）。 */
    onNudgePlayed: () -> Unit = {},
    /** TalkBack 的狀態說明（例如「客戶希望卡，可右滑改成已確認、左滑稍後」）。 */
    description: String? = null,
    content: @Composable () -> Unit,
) {
    val rightReady = rightLabel != null && onRight != null
    val leftReady = leftLabel != null && onLeft != null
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
    val nudge = remember { Animatable(0f) }
    var nudgeAnimation by remember { mutableStateOf<Job?>(null) }
    val nudgePx = with(density) { MissyMotion.NUDGE_TRAVEL.toPx() }
    val nudgePeakAt = MissyMotion.NUDGE_DELAY_MILLIS + (MissyMotion.NUDGE_MILLIS * 0.4f).roundToInt()
    val nudgeEndAt = MissyMotion.NUDGE_DELAY_MILLIS + MissyMotion.NUDGE_MILLIS

    // 首次輕推：延遲 400ms 後 900ms 內 0→44dp→0（EmphasizedEasing），整段用 frame clock 驅動。
    LaunchedEffect(nudgeKey, reduced, rightEnabled) {
        nudgeKey ?: return@LaunchedEffect
        if (reduced || !rightEnabled) return@LaunchedEffect
        if (nudgeSeen()) return@LaunchedEffect
        onNudgePlayed()
        nudgeAnimation = launch {
            try {
                nudge.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = nudgeEndAt
                        0f at MissyMotion.NUDGE_DELAY_MILLIS
                        nudgePx at nudgePeakAt using MissyMotion.Emphasized
                        0f at nudgeEndAt
                    },
                )
            } finally {
                nudge.snapTo(0f)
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

    // 動作層只有真的被拖開（offsetX 拉開該側）才可點；靜止、首次輕推的位移都只是意符，不攔截點擊。
    val rightTrayActive = rightEnabled && !firing && offsetX > 0f
    val leftTrayActive = leftEnabled && !firing && offsetX < 0f
    Box(modifier = modifier.fillMaxWidth()) {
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
                    )
                }
                Box(Modifier.weight(1f))
                if (leftEnabled) {
                    TrayAction(
                        label = leftLabel.orEmpty(),
                        icon = leftIcon,
                        background = MissyColors.sunken,
                        ink = MissyColors.textPrimary,
                        edgeStart = false,
                        interactive = leftTrayActive,
                        modifier = Modifier.align(Alignment.CenterVertically),
                        onClick = { fire(-1) },
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset((offsetX + nudge.value).roundToInt(), 0) }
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
                            },
                            orientation = Orientation.Horizontal,
                            onDragStarted = {
                                animation?.cancel()
                                nudgeAnimation?.cancel()
                                nudgeAnimation = null
                                scope.launch { nudge.snapTo(0f) }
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
                                val threshold = widthPx * 0.4f
                                when {
                                    rightEnabled && (offsetX > threshold || (velocity > 600 && offsetX > 60)) -> fire(1)
                                    leftEnabled && (offsetX < -threshold || (velocity < -600 && offsetX < -60)) -> fire(-1)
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
                    customActions = buildList {
                        if (rightEnabled) add(CustomAccessibilityAction(rightLabel.orEmpty()) { onRight?.invoke(); true })
                        if (leftEnabled) add(CustomAccessibilityAction(leftLabel.orEmpty()) { onLeft?.invoke(); true })
                    }
                },
        ) { content() }
    }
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
            T1Text(label, MissyType.label, ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
