package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * DESIGN §5.4：拖過卡寬 40% 或快甩才執行；不到門檻停在 128dp 動作區；手勢都有按鈕入口。
 * 收起的卡片不會被手勢誤觸；所有動作也可以從卡上的按鈕或 TalkBack 自訂動作執行。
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
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    corner: androidx.compose.ui.unit.Dp = MissyRadii.row,
    initialHalf: Boolean = false,
    /** 展開的面板（輸入框、改選清單）等互動區打開時關掉卡片滑動，避免右滑誤確認。 */
    swipeEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val rightReady = rightLabel != null && onRight != null
    val leftReady = leftLabel != null && onLeft != null
    val rightEnabled = swipeEnabled && rightReady && !rightBlocked
    val leftEnabled = swipeEnabled && leftReady && !leftBlocked
    val canGesture = swipeEnabled && (rightReady || leftReady)
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val reduced = LocalMissyReducedMotion.current
    val settleMillis = if (reduced) 120 else 200
    val fireMillis = if (reduced) 120 else 260
    val halfPx = with(density) { 128.dp.toPx() }
    var widthPx by remember { mutableIntStateOf(0) }
    var offsetX by remember { mutableFloatStateOf(if (initialHalf && leftEnabled) -halfPx else 0f) }
    var animation by remember { mutableStateOf<Job?>(null) }
    var dragging by remember { mutableStateOf(false) }
    // 這一下拖到的是被擋住的方向：鬆手回彈並叫呼叫端閃離線圖示，卡片一秒都不跟著手指走。
    var blockedAttempt by remember { mutableStateOf(false) }

    fun settle(target: Float) {
        animation?.cancel()
        animation = scope.launch {
            animate(offsetX, target, animationSpec = androidx.compose.animation.core.tween(settleMillis)) { value, _ ->
                offsetX = value
            }
        }
    }

    fun fire(direction: Int) {
        val action = if (direction > 0) onRight else onLeft
        if (action == null) {
            settle(0f)
            return
        }
        val target = if (direction > 0) widthPx * 1.1f else -widthPx * 1.1f
        animation?.cancel()
        animation = scope.launch {
            animate(offsetX, target, animationSpec = androidx.compose.animation.core.tween(fireMillis)) { value, _ ->
                offsetX = value
            }
            offsetX = 0f
            action()
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(corner))
                .background(MissyColors.sunken),
        ) {
            if (rightEnabled) {
                TrayAction(
                    label = rightLabel.orEmpty(),
                    background = MissyColors.doneTint,
                    ink = MissyColors.done,
                    modifier = Modifier.align(Alignment.CenterVertically),
                    onClick = { fire(1) },
                )
            }
            Box(Modifier.weight(1f))
            if (leftEnabled) {
                TrayAction(
                    label = leftLabel.orEmpty(),
                    background = MissyColors.sunken,
                    ink = MissyColors.textPrimary,
                    modifier = Modifier.align(Alignment.CenterVertically),
                    onClick = { fire(-1) },
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(offsetX.roundToInt(), 0) }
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
                                    abs(offsetX) > with(density) { 48.dp.toPx() } ->
                                        if (offsetX > 0) settle(halfPx) else settle(-halfPx)
                                    else -> settle(0f)
                                }
                            },
                        )
                    } else {
                        Modifier
                    },
                )
                .semantics {
                    customActions = buildList {
                        if (rightEnabled) add(CustomAccessibilityAction(rightLabel.orEmpty()) { onRight?.invoke(); true })
                        if (leftEnabled) add(CustomAccessibilityAction(leftLabel.orEmpty()) { onLeft?.invoke(); true })
                        onLongPress?.let { add(CustomAccessibilityAction("更多動作") { it(); true }) }
                    }
                }
                .then(
                    if (onLongPress != null) {
                        Modifier.pointerLongPress {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongPress()
                        }
                    } else {
                        Modifier
                    },
                ),
        ) { content() }
    }
}

@Composable
private fun TrayAction(
    label: String,
    background: androidx.compose.ui.graphics.Color,
    ink: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
) {
    Box(
        modifier = modifier
            .width(128.dp)
            .heightIn(min = 96.dp)
            .background(background)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(MissySpacing.x8),
        contentAlignment = Alignment.Center,
    ) {
        T1Text(label, MissyType.label, ink, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** DESIGN §5.4：長按 400ms；拖動超過 touch slop 就取消長按，交給 draggable。 */
private fun Modifier.pointerLongPress(onLongPress: () -> Unit): Modifier =
    this.then(
        Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val released = withTimeoutOrNull(400L) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (change.positionChange().getDistance() > viewConfiguration.touchSlop) break
                    }
                    true
                }
                if (released == null) {
                    onLongPress()
                    waitForUpOrCancellation()
                }
            }
        },
    )
