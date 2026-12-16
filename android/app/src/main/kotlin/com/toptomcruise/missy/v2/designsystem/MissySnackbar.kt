package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.R
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** DESIGN.md §5.5: a plain notice stays 2 seconds; an undoable one stays 4 seconds with 「復原」. */
object MissySnackbarTiming {
    const val NOTICE_MILLIS = 2_000L
    const val UNDOABLE_MILLIS = 4_000L

    fun durationMillis(undoable: Boolean): Long = if (undoable) UNDOABLE_MILLIS else NOTICE_MILLIS
}

/** 票 #72 / DESIGN.md §5.5：深墨紫、16dp 圓角，離安全底邊 16dp。 */
private val SnackbarCorner = 16.dp
private val SnackbarBottomGap = 16.dp
/** 首頁／品牌頁底部導覽列高 80dp（64dp 中央入口＋上下各 8dp），快訊要讓開它。 */
private val SnackbarBottomNavClearance = 80.dp
private const val PROGRESS_TICK_MILLIS = 16L

internal const val SNACKBAR_TAG = "missy-snackbar"
internal const val SNACKBAR_TIMER_TAG = "missy-snackbar-timer"

internal class MissySnackbarVisuals(
    override val message: String,
    override val actionLabel: String?,
) : SnackbarVisuals {
    override val withDismissAction: Boolean = false
    // M3 Short is 4s and Long 10s; Missy's 2s/4s timer below dismisses it instead.
    override val duration: SnackbarDuration = SnackbarDuration.Indefinite
}

/**
 * Shows one Missy notice and returns whether 「復原」 was pressed. A newer notice replaces the one on screen.
 * Pass [undoLabel] (stringResource(R.string.missy_snackbar_undo)) only for operations that can really be undone.
 */
suspend fun SnackbarHostState.showMissySnackbar(message: String, undoLabel: String? = null): SnackbarResult =
    coroutineScope {
        val visuals = MissySnackbarVisuals(message, undoLabel)
        currentSnackbarData?.dismiss()
        val timer = launch {
            snapshotFlow { currentSnackbarData }.first { it?.visuals === visuals }
            delay(MissySnackbarTiming.durationMillis(undoable = undoLabel != null))
            currentSnackbarData?.takeIf { it.visuals === visuals }?.dismiss()
        }
        try {
            showSnackbar(visuals)
        } finally {
            timer.cancel()
        }
    }

/**
 * Host that renders every notice as the ink [MissySnackbar] at the shared bottom slot.
 * [aboveBottomNav] is true on the screens that show the in-app bottom navigation bar.
 */
@Composable
fun BoxScope.MissySnackbarHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
    aboveBottomNav: Boolean = false,
) {
    MissySnackbarSlot(modifier = modifier, aboveBottomNav = aboveBottomNav) {
        SnackbarHost(hostState = hostState, modifier = Modifier.fillMaxWidth()) { data ->
            val visuals = data.visuals
            val undoable = visuals.actionLabel != null
            key(data) {
                MissySnackbar(
                    message = visuals.message,
                    actionLabel = visuals.actionLabel,
                    onAction = data::performAction,
                    durationMillis = MissySnackbarTiming.durationMillis(undoable = undoable),
                )
            }
        }
    }
}

/**
 * Shared bottom placement for every snackbar/notice: 16dp off the safe bottom edge. Clears the system navigation
 * bar (if the caller is not already inside [T1InsetsFrame]), the in-app bottom navigation bar and the keyboard.
 */
@Composable
fun BoxScope.MissySnackbarSlot(
    modifier: Modifier = Modifier,
    aboveBottomNav: Boolean = false,
    content: @Composable () -> Unit,
) {
    val keyboard = LocalMissyImeBottom.current
    val lift = when {
        keyboard > 0.dp -> keyboard
        aboveBottomNav -> SnackbarBottomNavClearance
        else -> 0.dp
    }
    Box(
        modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = MissySpacing.x12)
            .padding(bottom = lift + SnackbarBottomGap),
    ) { content() }
}

/**
 * In-app notice built on the single [MissySnackbar]: optional reason capsules above it (§5.6) and the undo pill.
 * Use inside [MissySnackbarSlot]; timing and duration come from [MissySnackbarTiming].
 */
@Composable
fun MissyNoticeBar(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    reasons: List<String> = emptyList(),
    onReason: (String) -> Unit = {},
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        if (reasons.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
            ) {
                reasons.forEach { reason ->
                    SmallPillButton(reason, onClick = { onReason(reason) })
                }
            }
        }
        MissySnackbar(message = message, actionLabel = actionLabel, onAction = onAction)
    }
}

/**
 * Deep-ink notice (DESIGN.md §5.5) with inverse text, 16dp corner and the remaining-time bar for undoable notices.
 * The undo action is a [SmallPillButton] because plain text is never an action entry (§1.1).
 */
@Composable
fun MissySnackbar(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
    durationMillis: Long = MissySnackbarTiming.UNDOABLE_MILLIS,
) {
    val progress = remember { mutableFloatStateOf(if (actionLabel != null) 1f else 0f) }
    LaunchedEffect(message, actionLabel, durationMillis) {
        if (actionLabel != null) {
            val total = durationMillis.coerceAtLeast(1L)
            progress.floatValue = 1f
            var elapsed = 0L
            while (elapsed < total) {
                val step = minOf(PROGRESS_TICK_MILLIS, total - elapsed)
                delay(step)
                elapsed += step
                progress.floatValue = (total - elapsed).toFloat() / total
            }
        }
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.minTouch)
            .background(MissyColors.textPrimary, RoundedCornerShape(SnackbarCorner))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag(SNACKBAR_TAG),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = MissySpacing.x16, end = MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Text(
                text = noOrphan(message),
                style = MissyType.meta,
                color = MissyColors.textInverse,
                modifier = Modifier.weight(1f).padding(vertical = MissySpacing.x12),
            )
            actionLabel?.let { SmallPillButton(it, onClick = onAction) }
        }
        if (actionLabel != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = MissySpacing.x16)
                    .padding(bottom = MissySpacing.x4)
                    .height(2.dp)
                    .background(MissyColors.textInverse.copy(alpha = 0.25f), RoundedCornerShape(percent = 50))
                    .testTag(SNACKBAR_TIMER_TAG),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = progress.floatValue
                            transformOrigin = TransformOrigin(0f, 0.5f)
                        }
                        .background(MissyColors.textInverse, RoundedCornerShape(percent = 50)),
                )
            }
        }
    }
}

@MissyPreviews
@Composable
private fun MissySnackbarPreview() = PreviewCanvas {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        MissySnackbar(message = "已加入待辦")
        MissySnackbar(message = "已移除這張建議卡", actionLabel = stringResource(R.string.missy_snackbar_undo))
    }
}
