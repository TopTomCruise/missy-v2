package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog

/**
 * DESIGN.md §5.5 confirm dialog: every action is a [SmallPillButton] (M3 `TextButton` is banned); the confirm pill is
 * the filled one. Layout (24dp corner, 20dp padding, 12dp gaps, end-aligned actions 8dp apart) follows the approved
 * mock `design/plan-a-mock/mobile-mock.html` `.missy-dialog`.
 */
@Composable
fun MissyAlertDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismissLabel: String? = null,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        MissyAlertDialogContent(title, confirmLabel, onConfirm, modifier, text, dismissLabel, onDismissRequest)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MissyAlertDialogContent(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismissLabel: String? = null,
    onDismiss: () -> Unit = {},
) {
    val shape = RoundedCornerShape(MissyRadii.hero)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MissyColors.raised, shape)
            .semantics { paneTitle = title }
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Text(
            text = noOrphan(title),
            style = MissyType.titleSection,
            color = MissyColors.textPrimary,
            modifier = Modifier.semantics { heading() },
        )
        text?.let {
            Text(text = noOrphan(it), style = MissyType.body, color = MissyColors.textPrimary)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = MissySpacing.x8),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, androidx.compose.ui.Alignment.End),
        ) {
            dismissLabel?.let { SmallPillButton(it, onClick = onDismiss) }
            SmallPillButton(confirmLabel, onClick = onConfirm, filled = true)
        }
    }
}

@MissyPreviews
@Composable
private fun MissyAlertDialogPreview() = PreviewCanvas {
    MissyAlertDialogContent(
        title = "放棄這次的修改？",
        text = "還沒存的修改會消失。",
        confirmLabel = "放棄變更",
        dismissLabel = "繼續編輯",
        onConfirm = {},
    )
}
