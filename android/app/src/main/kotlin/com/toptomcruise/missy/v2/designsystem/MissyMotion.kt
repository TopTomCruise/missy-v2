package com.toptomcruise.missy.v2.designsystem

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * DESIGN.md §6 動效時序。只動 transform 與 opacity；手指驅動的位移用可中斷的彈簧，並接續放手速度。
 * 系統開「移除動畫」時，全部降到 150ms 內的淡入淡出，不做幾何位移。
 *
 * 曲線與 [MissyFoldContainer] 的進出時間沿用 V0 `ui/UiMotion.kt`（Tom 用過的版本），V2 只取這次用得到的部分。
 */
object MissyMotion {
    /** V0 `MissyMotion.Easing`：展開、收合、卡片升起都用這條。 */
    val Easing = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)

    /** V0 `EmphasizedEasing`：換卡飛出與頁面推入。 */
    val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 卡片展開、收合、置頂、滑回。 */
    const val EXPAND_MILLIS = 200
    /** 收合比展開快一點；沿用 V0 `FOLD_EXIT_MS`。 */
    const val FOLD_EXIT_MILLIS = 160
    /** 按壓 0.97。 */
    const val PRESS_MILLIS = 160
    /** 詳情推入。 */
    const val PUSH_MILLIS = 240
    /** 詳情返回。 */
    const val POP_MILLIS = 200
    /** 票 #374：對話從底部中間的 Missy 圓圈展開；沿用 V0 `MISSY_OPEN_MS`。 */
    const val MISSY_OPEN_MS = 520
    /** 共享品牌字標／水平軸。 */
    const val SHARED_MILLIS = 340
    /** 卡片飛出。 */
    const val CARD_OUT_MILLIS = 260
    /** 下一張升起。 */
    const val CARD_RISE_MILLIS = 380
    /** 合併卡逐件翻、面板升起。 */
    const val RISE_MILLIS = 420
    /** 列收起。 */
    const val ROW_COLLAPSE_MILLIS = 320
    /** 「移除動畫」開啟時的上限。 */
    const val REDUCED_MILLIS = 150
    /** 有滑動的卡第一次出現的輕推：延遲 400ms、移動共 900ms（EmphasizedEasing）；位移照動作名稱的字寬算。 */
    const val NUDGE_DELAY_MILLIS = 400
    const val NUDGE_MILLIS = 900
    /** 輕推停在左右兩端讓人把字讀完的時間（每一側；移除動畫的靜態露出也至少這麼久）。 */
    const val NUDGE_HOLD_MILLIS = 600
    /** 卡片露出這麼高（或整張都露出）才算使用者看得到，才播首次輕推。 */
    val NUDGE_MIN_VISIBLE = 120.dp

    /** 手指放開後的落點收斂：可中斷、接續速度，回彈幅度小。 */
    fun settle() = spring<Float>(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)

    /** 換件後的「升起」：同一個彈簧，阻尼再大一點，不做多餘回彈。 */
    fun rise() = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessMedium)

    /** 逐件翻頁的門檻與快甩：與 V0 `FeedGestures` 相同（40% 卡寬或 900dp/s）。 */
    const val SWIPE_COMMIT_FRACTION = 0.40f
    const val SWIPE_FLING_DP_PER_SEC = 900f
}

/** 系統「移除動畫」開著時為 true。測試與預覽可以直接覆寫。 */
val LocalMissyReducedMotion = compositionLocalOf { false }

/** 只要淡入淡出、不做位移的位移量：0dp。 */
val NoTravel: Dp = 0.dp

@Composable
fun rememberMissyReducedMotion(): Boolean = remember { runCatching { !ValueAnimator.areAnimatorsEnabled() }.getOrDefault(false) }

/** 這一動要跑幾毫秒：移除動畫時一律 ≤ 150ms。 */
fun missyMillis(millis: Int, reduced: Boolean): Int = if (reduced) minOf(millis, MissyMotion.REDUCED_MILLIS) else millis

/** 位移留在原地或整段距離：移除動畫時不位移，只淡入淡出。 */
fun missyTravel(distance: Dp, reduced: Boolean): Dp = if (reduced) NoTravel else distance

/** 時間型動畫；移除動畫時用極短的淡入淡出，避免所有畫面一起瞬移。 */
fun <T> missyTween(millis: Int, reduced: Boolean): FiniteAnimationSpec<T> = tween(missyMillis(millis, reduced))

/** 換卡、換頁這種「一層退出、一層進來」的動畫；移除動畫時只剩淡入淡出。 */
@Composable
fun missyTransition(millis: Int): AnimationSpec<Float> = tween(missyMillis(millis, LocalMissyReducedMotion.current))

/**
 * 原地展開／收合共用容器（V0 `MissyFoldContainer`）：卡片明細、待辦原話、收據都走這裡。
 * 展開 200ms、收合 160ms；系統開「移除動畫」時只淡入淡出，不做高度位移。
 */
@Composable
fun MissyFoldContainer(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalMissyReducedMotion.current) {
        // 移除動畫：舊內容直接離場，新內容只做 150ms 淡入，避免並列容器同時佔高度。
        if (!expanded) return
        val alpha = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            alpha.animateTo(
                targetValue = 1f,
                animationSpec = tween(missyMillis(MissyMotion.REDUCED_MILLIS, true)),
            )
        }
        Column(
            modifier = modifier.fillMaxWidth().alpha(alpha.value),
            content = content,
        )
        return
    }
    val enter = expandVertically(tween(MissyMotion.EXPAND_MILLIS, easing = MissyMotion.Easing)) +
        fadeIn(tween(MissyMotion.EXPAND_MILLIS, easing = MissyMotion.Easing))
    val exit = shrinkVertically(tween(MissyMotion.FOLD_EXIT_MILLIS, easing = MissyMotion.Easing)) +
        fadeOut(tween(MissyMotion.FOLD_EXIT_MILLIS, easing = MissyMotion.Easing))
    AnimatedVisibility(visible = expanded, enter = enter, exit = exit, modifier = modifier) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * 系統返回手勢拖到一半的預覽：目前這頁跟著縮一點，放手取消就彈回。
 * 系統「移除動畫」時不做幾何變化，只淡一點。
 */
@Composable
fun Modifier.missyBackPreview(progress: () -> Float): Modifier {
    val reduced = LocalMissyReducedMotion.current
    return graphicsLayer {
        val pulled = progress().coerceIn(0f, 1f)
        if (reduced) {
            alpha = 1f - BACK_PREVIEW_FADE * pulled
        } else {
            val scale = 1f - BACK_PREVIEW_SHRINK * pulled
            scaleX = scale
            scaleY = scale
        }
    }
}

private const val BACK_PREVIEW_SHRINK = 0.1f
private const val BACK_PREVIEW_FADE = 0.2f

/**
 * 頁面推入／返回共用容器：前進推入 240ms、返回 200ms，只動位移與透明度。
 * 呼叫端只決定「這一頁比上一頁深還是淺」，方向與空間連續性都在這裡一致。
 *
 * 外層是 Compose 官方的 [SharedTransitionLayout]；[missySharedElement]／[missySharedBounds]
 * 透過 [LocalMissySharedHost] 接到這頁的 AnimatedVisibilityScope，跨頁共用同一個元素。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun <T> MissyScreenSwap(
    target: T,
    rank: (T) -> Int,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val reduced = LocalMissyReducedMotion.current
    SharedTransitionLayout(modifier = modifier) {
        val sharedScope = this
        AnimatedContent(
            targetState = target,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val forward = rank(targetState) >= rank(initialState)
                if (reduced) {
                    fadeIn(tween(MissyMotion.REDUCED_MILLIS)) togetherWith fadeOut(tween(MissyMotion.REDUCED_MILLIS))
                } else if (forward) {
                    (
                        slideInHorizontally(tween(MissyMotion.PUSH_MILLIS, easing = MissyMotion.Emphasized)) { width -> width } +
                            fadeIn(tween(MissyMotion.PUSH_MILLIS, easing = MissyMotion.Emphasized))
                        ) togetherWith (
                        slideOutHorizontally(tween(MissyMotion.POP_MILLIS, easing = MissyMotion.Emphasized)) { width -> -width / 6 } +
                            fadeOut(tween(MissyMotion.POP_MILLIS, easing = MissyMotion.Emphasized))
                        )
                } else {
                    (
                        slideInHorizontally(tween(MissyMotion.POP_MILLIS, easing = MissyMotion.Emphasized)) { width -> -width / 6 } +
                            fadeIn(tween(MissyMotion.POP_MILLIS, easing = MissyMotion.Emphasized))
                        ) togetherWith (
                        slideOutHorizontally(tween(MissyMotion.POP_MILLIS, easing = MissyMotion.Emphasized)) { width -> width } +
                            fadeOut(tween(MissyMotion.POP_MILLIS, easing = MissyMotion.Emphasized))
                        )
                }.using(SizeTransform(clip = false) { _, _ -> tween<IntSize>(MissyMotion.PUSH_MILLIS) })
            },
            label = "missyScreen",
        ) { state ->
            CompositionLocalProvider(
                LocalMissySharedHost provides MissySharedHost(sharedScope, this, reduced),
            ) {
                content(state)
            }
        }
    }
}

/** 目前畫面的共享元素接頭：官方 SharedTransitionScope ＋ 這一頁在 AnimatedContent 的進出 scope。 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Stable
internal class MissySharedHost(
    val shared: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
    val reduced: Boolean,
)

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalMissySharedHost = compositionLocalOf<MissySharedHost?> { null }

@OptIn(ExperimentalSharedTransitionApi::class)
private fun missySharedBoundsTransform(): BoundsTransform = BoundsTransform { _, _ ->
    tween(MissyMotion.SHARED_MILLIS, easing = MissyMotion.Emphasized)
}

/**
 * 共享元素的語意：只有即將出現或目前這一頁留下一個節點（退場中的那一份不再重複報讀／被測試找到）。
 * 系統「移除動畫」時不套幾何共享，只剩外層 MissyScreenSwap 的 ≤150ms 淡入淡出。
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun Modifier.missySharedSemantics(host: MissySharedHost, tag: String): Modifier =
    if (host.visibility.transition.targetState == EnterExitState.Visible) {
        testTag(tag)
    } else {
        clearAndSetSemantics {}
    }

/** 官方 `sharedElement`：同一元素（例如品牌字標）從上一頁的 bounds 接到下一頁。 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.missySharedElement(key: Any, tag: String): Modifier {
    val host = LocalMissySharedHost.current ?: return this
    val geometry = if (host.reduced) {
        this
    } else {
        with(host.shared) {
            this@missySharedElement.sharedElement(
                sharedContentState = rememberSharedContentState(key),
                animatedVisibilityScope = host.visibility,
                boundsTransform = missySharedBoundsTransform(),
            )
        }
    }
    return geometry.missySharedSemantics(host, tag)
}

/** 官方 `sharedBounds`：bounds 相接、內容交叉淡換（例如案子短名稱由全名接到短名稱）。 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.missySharedBounds(key: Any, tag: String): Modifier {
    val host = LocalMissySharedHost.current ?: return this
    val geometry = if (host.reduced) {
        this
    } else {
        with(host.shared) {
            this@missySharedBounds.sharedBounds(
                sharedContentState = rememberSharedContentState(key),
                animatedVisibilityScope = host.visibility,
                enter = fadeIn(tween(MissyMotion.SHARED_MILLIS, easing = MissyMotion.Emphasized)),
                exit = fadeOut(tween(MissyMotion.SHARED_MILLIS, easing = MissyMotion.Emphasized)),
                boundsTransform = missySharedBoundsTransform(),
            )
        }
    }
    return geometry.missySharedSemantics(host, tag)
}

/** 原地長大／收起（例如「待查」按一下長成輸入框）：200ms、只動透明度與極小的縮放，高度自己補間。 */
@Composable
fun <T> MissyInPlaceSwap(
    target: T,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val reduced = LocalMissyReducedMotion.current
    val enter = tween<Float>(missyMillis(MissyMotion.EXPAND_MILLIS, reduced))
    AnimatedContent(
        targetState = target,
        modifier = modifier,
        transitionSpec = {
            val incoming = fadeIn(enter) +
                scaleIn(enter, initialScale = if (reduced) 1f else 0.98f) +
                slideInVertically(tween<IntOffset>(missyMillis(MissyMotion.EXPAND_MILLIS, reduced))) { height -> if (reduced) 0 else height / 12 }
            val outgoing = fadeOut(tween(missyMillis(120, reduced)))
            (incoming togetherWith outgoing).using(
                SizeTransform(clip = false) { _, _ -> tween<IntSize>(missyMillis(MissyMotion.EXPAND_MILLIS, reduced)) },
            )
        },
        label = "missyInPlace",
    ) { state -> content(state) }
}

/** 逐項翻頁給卡片用的控制：翻一件會先飛出、再升起，不是直接換內容。 */
@Stable
class MissyPagerControls internal constructor(
    private val index: Int,
    private val count: Int,
    private val request: (target: Int, direction: Int) -> Unit,
) {
    val canPrev: Boolean get() = index > 0
    val canNext: Boolean get() = index < count - 1
    fun prev() = request(index - 1, -1)
    fun next() = request(index + 1, 1)
}

/**
 * 逐件翻頁共用容器（V0 `OriginItemPager` 的固定順序與穩定 key，加上 `DecisionDeck` 的飛出 260ms／升起 380ms）。
 *
 * 新版手勢意符（票 #78／示意稿 B）：
 * - 目前卡左留 24dp、右讓 40dp 露下一張卡邊緣、卡距 12dp；第 2 件起左緣露上一張 12dp。
 * - 鄰卡不可操作、對無障礙隱藏（只留 testTag 給版面測試）。
 * - 手指拖曳越過 40% 卡寬或快甩才換件；邊界橡皮筋 0.25 倍；放手用可中斷彈簧。
 * - 點左右側非按鈕區翻件：左 28% 邊界內上一件、右 68% 邊界外下一件；按鈕優先。
 * - [enabled] 為 false（鍵盤開著）時，滑動與點左右側都不翻頁。
 */
@Composable
fun MissyItemPager(
    index: Int,
    count: Int,
    enabled: Boolean,
    onRequest: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String = "pager-card",
    content: @Composable (page: Int, controls: MissyPagerControls) -> Unit,
) {
    val reduced = LocalMissyReducedMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var width by remember { mutableIntStateOf(0) }
    val shift = remember { Animatable(0f) }
    val rise = remember { Animatable(1f) }
    val fade = remember { Animatable(1f) }
    var busy by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }

    val leadingPx = with(density) { 24.dp.toPx() }
    val trailingPeekPx = with(density) { 40.dp.toPx() }
    val gapPx = with(density) { 12.dp.toPx() }
    val cardWidthPx = (width - leadingPx - trailingPeekPx - gapPx).coerceAtLeast(0f)
    val stepPx = cardWidthPx + gapPx
    val cardWidth = with(density) { cardWidthPx.toDp() }

    fun request(target: Int, direction: Int) {
        if (!enabled || busy || target !in 0 until count || width == 0) return
        busy = true
        scope.launch {
            if (reduced) {
                // 移除動畫：只淡出、換件、淡入，總長 150ms。
                fade.animateTo(0f, tween(75))
                onRequest(target)
                fade.snapTo(0f)
                fade.animateTo(1f, tween(75))
            } else {
                // 整條軌道滑一格 260ms（舊卡往手指方向離開、下一張接位）。
                dragging = false
                shift.animateTo(
                    -direction * stepPx,
                    tween(MissyMotion.CARD_OUT_MILLIS, easing = MissyMotion.Emphasized),
                )
                onRequest(target)
                // 換件後 index 與 shift 一起變，每一張停在同一個像素位置。
                shift.snapTo(0f)
                // 新卡升起 380ms：淡入、微微放大、往上補位。
                rise.snapTo(0f)
                rise.animateTo(1f, tween(MissyMotion.CARD_RISE_MILLIS, easing = MissyMotion.Emphasized))
            }
            busy = false
        }
    }

    fun settle(velocity: Float) {
        if (width == 0 || busy || cardWidthPx <= 0f) return
        val threshold = cardWidthPx * MissyMotion.SWIPE_COMMIT_FRACTION
        val fling = with(density) { MissyMotion.SWIPE_FLING_DP_PER_SEC.dp.toPx() }
        val direction = when {
            shift.value < -threshold || (velocity < -fling && shift.value < -24f) -> 1
            shift.value > threshold || (velocity > fling && shift.value > 24f) -> -1
            else -> 0
        }
        val target = index + direction
        if (direction != 0 && target in 0 until count && enabled) {
            busy = true
            scope.launch {
                shift.animateTo(-direction * stepPx, MissyMotion.settle(), velocity)
                onRequest(target)
                // 手指一路把下一張帶到定位，換件後它就在原地，不需要再升起。
                shift.snapTo(0f)
                dragging = false
                busy = false
            }
        } else {
            scope.launch {
                shift.animateTo(0f, MissyMotion.settle(), velocity)
                dragging = false
            }
        }
    }

    val controls = remember(index, count, enabled, stepPx) {
        MissyPagerControls(index, count) { target, direction -> request(target, direction) }
    }
    val gestureActions = buildList {
        if (enabled && index > 0) add(CustomAccessibilityAction("上一件") { request(index - 1, -1); true })
        if (enabled && index < count - 1) add(CustomAccessibilityAction("下一件") { request(index + 1, 1); true })
    }
    val riseTravel = with(density) { 24.dp.toPx() }
    val currentAlpha = if (reduced) fade.value else rise.value
    val currentScale = if (reduced) 1f else 0.95f + 0.05f * rise.value
    val currentY = if (reduced) 0 else ((1f - rise.value) * riseTravel).roundToInt()

    Box(
        modifier
            .fillMaxSize()
            .alpha(if (reduced) fade.value else 1f)
            .onSizeChanged { width = it.width },
    ) {
        // 鄰頁：左右露出的意符；不可點、不可被無障礙聚焦，拖曳／換件時跟著軌道移動。
        if (index > 0) {
            PagerLayer(
                tag = "$tagPrefix-${index - 1}",
                x = (leadingPx - stepPx + shift.value).roundToInt(),
                y = 0,
                alpha = 1f,
                scale = 1f,
                cardWidth = cardWidth,
                interactive = false,
            ) { key(index - 1) { content(index - 1, controls) } }
        }
        if (index < count - 1) {
            PagerLayer(
                tag = "$tagPrefix-${index + 1}",
                x = (leadingPx + stepPx + shift.value).roundToInt(),
                y = 0,
                alpha = 1f,
                scale = 1f,
                cardWidth = cardWidth,
                interactive = false,
            ) { key(index + 1) { content(index + 1, controls) } }
        }
        PagerLayer(
            tag = "$tagPrefix-$index",
            x = (leadingPx + shift.value).roundToInt(),
            y = currentY,
            alpha = currentAlpha,
            scale = currentScale,
            cardWidth = cardWidth,
            interactive = true,
            gestureActions = gestureActions,
            tap = if (enabled && count > 1) {
                { offset ->
                    val screenX = leadingPx + offset.x
                    when {
                        screenX < width * 0.28f && index > 0 -> request(index - 1, -1)
                        screenX > width * 0.68f && index < count - 1 -> request(index + 1, 1)
                    }
                }
            } else {
                null
            },
            drag = {
                if (!enabled || count < 2) {
                    Modifier
                } else {
                    Modifier.draggable(
                        state = rememberDraggableState { delta ->
                            if (width == 0 || cardWidthPx <= 0f) return@rememberDraggableState
                            val beyondStart = index == 0 && shift.value > 0f
                            val beyondEnd = index == count - 1 && shift.value < 0f
                            val damp = if (beyondStart || beyondEnd) 0.25f else 1f
                            scope.launch { shift.snapTo(shift.value + delta * damp) }
                        },
                        orientation = Orientation.Horizontal,
                        onDragStarted = {
                            dragging = true
                            scope.launch { shift.stop() }
                        },
                        onDragStopped = { velocity -> settle(velocity) },
                    )
                }
            },
        ) { key(index) { content(index, controls) } }
    }
}

/** 鄰卡只留 testTag 給版面測試，其餘語意全部藏起來；手指事件在 Initial pass 全部吃掉。 */
private fun Modifier.inertLayer(tag: String): Modifier =
    this
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }
        .clearAndSetSemantics { this[SemanticsProperties.TestTag] = tag }

@Composable
private fun PagerLayer(
    tag: String,
    x: Int,
    y: Int,
    alpha: Float,
    scale: Float,
    cardWidth: Dp,
    interactive: Boolean,
    gestureActions: List<CustomAccessibilityAction> = emptyList(),
    tap: ((Offset) -> Unit)? = null,
    drag: @Composable () -> Modifier = { Modifier },
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxHeight()
            .then(if (cardWidth > 0.dp) Modifier.width(cardWidth) else Modifier.fillMaxWidth())
            .offset { IntOffset(x, y) }
            .graphicsLayer {
                this.alpha = alpha
                scaleX = scale
                scaleY = scale
            }
            .then(
                if (interactive) {
                    Modifier
                        .then(
                            if (tap != null) {
                                Modifier.pointerInput(tag) { detectTapGestures { offset -> tap(offset) } }
                            } else {
                                Modifier
                            },
                        )
                        .then(drag())
                        .semantics { if (gestureActions.isNotEmpty()) customActions = gestureActions }
                        .testTag(tag)
                } else {
                    Modifier.inertLayer(tag)
                },
            ),
    ) { content() }
}


