package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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

/** Host that renders every notice as the ink [MissySnackbar]. */
@Composable
fun MissySnackbarHost(hostState: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(hostState = hostState, modifier = modifier) { data ->
        MissySnackbar(
            message = data.visuals.message,
            actionLabel = data.visuals.actionLabel,
            onAction = data::performAction,
        )
    }
}

/**
 * Deep-ink notice (DESIGN.md §5.5) with inverse text. The undo action is a [SmallPillButton] because plain text is
 * never an action entry (§1.1). Corner 14dp and 48dp min height follow the approved mock `.snack`.
 */
@Composable
fun MissySnackbar(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: () -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.minTouch)
            .background(MissyColors.textPrimary, RoundedCornerShape(MissyRadii.compactMax))
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(start = MissySpacing.x16, end = MissySpacing.x8),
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
}

@MissyPreviews
@Composable
private fun MissySnackbarPreview() = PreviewCanvas {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        MissySnackbar(message = "已加入待辦")
        MissySnackbar(message = "已移除這張建議卡", actionLabel = stringResource(R.string.missy_snackbar_undo))
    }
}
