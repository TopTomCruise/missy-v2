package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissyType

/** 票 #536：長按卡片與內頁右上角 ⋯ 共用的選單項目。只放滑動做不到的動作。 */
data class CardMenuItem(
    val label: String,
    val enabled: Boolean = true,
    val disabledHint: String? = null,
    val onClick: () -> Unit,
)

internal fun List<CardMenuItem>.toAccessibilityActions(): List<CustomAccessibilityAction> =
    filter { it.enabled }.map { item -> CustomAccessibilityAction(item.label) { item.onClick(); true } }

/** 離線時選單項目停用並寫明原因，讓使用者一眼看出哪些動作暫時不能做。 */
internal fun offlineDisabledHint(online: Boolean): String? = if (!online) "離線時不能用" else null

@Composable
internal fun CardDropdownMenu(
    expanded: Boolean,
    items: List<CardMenuItem>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = MissyColors.raised,
        shape = RoundedCornerShape(MissyRadii.row),
        border = BorderStroke(MissyBorders.glass, MissyColors.borderSubtle),
        modifier = modifier.testTag("card-menu"),
    ) {
        items.forEach { item ->
            DropdownMenuItem(
                text = {
                    Column {
                        T1Text(
                            item.label,
                            MissyType.body,
                            color = if (item.enabled) MissyColors.textPrimary else MissyColors.textSecondary,
                        )
                        if (!item.enabled && !item.disabledHint.isNullOrBlank()) {
                            T1Text(item.disabledHint, MissyType.meta, color = MissyColors.textSecondary)
                        }
                    }
                },
                enabled = item.enabled,
                onClick = {
                    onDismiss()
                    item.onClick()
                },
                modifier = Modifier
                    .heightIn(min = MissySizes.minTouch)
                    .testTag("card-menu-item:${item.label}"),
            )
        }
    }
}

/** 內頁右上角 ⋯ 選單：跟該種卡長按選單放同一組動作。 */
@Composable
internal fun TopBarOverflowMenu(
    items: List<CardMenuItem>,
    description: String = "更多動作",
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        T1MoreIcon(
            onClick = { expanded = true },
            description = description,
            modifier = Modifier.testTag("topbar-more"),
        )
        CardDropdownMenu(
            expanded = expanded,
            items = items,
            onDismiss = { expanded = false },
        )
    }
}

@Composable
internal fun rememberCardLiftScale(lifted: Boolean): Float {
    val reduced = LocalMissyReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (lifted && !reduced) CARD_LIFT_SCALE else 1f,
        animationSpec = tween(
            durationMillis = if (lifted) MissyMotion.PRESS_MILLIS else MissyMotion.FOLD_EXIT_MILLIS,
            easing = MissyMotion.Easing,
        ),
        label = "cardLift",
    )
    return scale
}

private const val CARD_LIFT_SCALE = 1.02f

/**
 * 在 Initial pass 偵測長按：
 * - 放開、移過 touchSlop（水平滑動或垂直捲動）、多指或被吃掉時立即取消，不干擾點擊、滑動與捲動。
 * - 真的滿長按時間才震一下（錄音中不震）、打開選單，並吃掉這次按壓後續事件避免放手誤觸點擊。
 */
@Composable
internal fun Modifier.cardLongPressGesture(
    enabled: Boolean,
    consumeOnLongPress: Boolean = true,
    onPressStart: () -> Unit = {},
    onLongPress: () -> Unit,
): Modifier {
    if (!enabled) return this
    val currentOnPressStart by rememberUpdatedState(onPressStart)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val longPressTimeout = LocalViewConfiguration.current.longPressTimeoutMillis
    val touchSlop = LocalViewConfiguration.current.touchSlop
    return pointerInput(enabled, consumeOnLongPress, longPressTimeout, touchSlop) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            currentOnPressStart()
            if (!consumeOnLongPress) return@awaitEachGesture
            val startPosition = down.position
            val pointerId = down.id
            val interrupted = withTimeoutOrNull(longPressTimeout) {
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == pointerId } ?: return@withTimeoutOrNull true
                    if (!change.pressed || change.isConsumed) return@withTimeoutOrNull true
                    if (event.changes.count { it.pressed } > 1) return@withTimeoutOrNull true
                    if ((change.position - startPosition).getDistance() > touchSlop) return@withTimeoutOrNull true
                }
                @Suppress("UNREACHABLE_CODE")
                true
            }
            if (interrupted == null) {
                currentOnLongPress()
                while (true) {
                    val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                    var anyPressed = false
                    event.changes.forEach {
                        if (it.pressed) anyPressed = true
                        it.consume()
                    }
                    if (!anyPressed) break
                }
            }
        }
    }
}

private val LocalCardMenuActions = compositionLocalOf { emptyList<CustomAccessibilityAction>() }

/** TalkBack 停得到的那一個節點也帶著 [CardLongPressContainer] 的長按選單動作。 */
@Composable
internal fun Modifier.cardMenuActions(): Modifier {
    val actions = LocalCardMenuActions.current
    return if (actions.isEmpty()) this else semantics(mergeDescendants = true) { customActions = actions }
}

/**
 * 沒有左右滑、只用來打開別頁但仍有次要動作的列（例如沒聽到說話的錄音）：
 * 共用同一套長按手勢、浮起動畫、震動（錄音中不震）、M3 選單與 TalkBack 自訂動作。
 */
@Composable
internal fun CardLongPressContainer(
    menuItems: List<CardMenuItem>,
    modifier: Modifier = Modifier,
    corner: Dp = MissyRadii.row,
    tag: String? = null,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    val liftScale = rememberCardLiftScale(menuOpen)
    val shape = RoundedCornerShape(corner)
    val talkBackActions = menuItems.toAccessibilityActions()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = liftScale
                scaleY = liftScale
            }
            .then(
                if (menuOpen) Modifier.border(MissyBorders.emphasis, MissyColors.textPrimary, shape)
                else Modifier,
            )
            .cardLongPressGesture(
                enabled = menuItems.isNotEmpty(),
                onLongPress = {
                    if (!RecorderState.capturing) {
                        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                    }
                    menuOpen = true
                },
            )
            .then(if (tag == null) Modifier else Modifier.testTag(tag))
            .semantics {
                if (talkBackActions.isNotEmpty()) customActions = talkBackActions
            },
    ) {
        CompositionLocalProvider(LocalCardMenuActions provides talkBackActions) {
            content()
        }
        if (menuItems.isNotEmpty()) {
            CardDropdownMenu(
                expanded = menuOpen,
                items = menuItems,
                onDismiss = { menuOpen = false },
            )
        }
    }
}
