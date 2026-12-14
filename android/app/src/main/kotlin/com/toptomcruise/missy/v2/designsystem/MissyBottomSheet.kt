package com.toptomcruise.missy.v2.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.R
import kotlinx.coroutines.launch

/** DESIGN.md §6: a sheet that was not dragged far enough slides back in 200ms. */
private const val SETTLE_MILLIS = 200

/**
 * 底部面板內容要避開系統導覽列／鍵盤；由共用 T1InsetsFrame 提供目前螢幕的 bottom inset，
 * 面板在另一個視窗也能拿到同一個值。預覽預設 0。
 */
val LocalMissySheetBottomInset = staticCompositionLocalOf { 0.dp }

/** 高面板可能頂到狀態列；T1InsetsFrame 提供 top inset，面板內容才不會被狀態列蓋住。 */
val LocalMissySheetTopInset = staticCompositionLocalOf { 0.dp }

/**
 * DESIGN.md §5.5 bottom panel: raised fill, 36×4dp handle, 24dp top corners, 48dp close at the top right, scrim
 * behind, and a drag past 110dp closes it. The handle and title row are the drag zone so the body can scroll.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MissyBottomSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val threshold = with(LocalDensity.current) { MissySizes.sheetDismissDrag.toPx() }
    val close: () -> Unit = {
        scope.launch { sheetState.hide() }.invokeOnCompletion { if (!sheetState.isVisible) onDismissRequest() }
    }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        sheetGesturesEnabled = false,
        shape = MissyRadii.sheetTop,
        containerColor = MissyColors.raised,
        contentColor = MissyColors.textPrimary,
        tonalElevation = 0.dp,
        scrimColor = MissyColors.scrim,
        dragHandle = null,
    ) {
        MissySheetLayout(
            title = title,
            onClose = close,
            closeEnabled = dismissEnabled,
            modifier = Modifier.graphicsLayer { translationY = offset.value },
            dragZone = Modifier.draggable(
                state = rememberDraggableState { delta ->
                    scope.launch { offset.snapTo((offset.value + delta).coerceAtLeast(0f)) }
                },
                orientation = Orientation.Vertical,
                onDragStopped = {
                    if (offset.value > threshold) close() else offset.animateTo(0f, tween(SETTLE_MILLIS))
                },
            ),
            content = content,
        )
    }
}

/** Sheet chrome without the window, shared by [MissyBottomSheet] and its preview. */
@Composable
internal fun MissySheetLayout(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    closeEnabled: Boolean = true,
    dragZone: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 面板是另一個視窗：鍵盤高度從這個視窗自己的 ime inset 來，面板才不會被鍵盤蓋住。
    val keyboard = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    Column(
        modifier
            .fillMaxWidth()
            .padding(
                top = LocalMissySheetTopInset.current,
                bottom = LocalMissySheetBottomInset.current + keyboard,
            ),
    ) {
        Column(dragZone.fillMaxWidth()) {
            Box(
                Modifier
                    .padding(top = MissySpacing.x8, bottom = MissySpacing.x4)
                    .size(MissySizes.sheetHandleWidth, MissySizes.sheetHandleHeight)
                    .background(MissyColors.borderStrong, RoundedCornerShape(percent = 50))
                    .align(Alignment.CenterHorizontally),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .padding(start = MissySpacing.x16, end = MissySpacing.x4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = noOrphan(title),
                    style = MissyType.titleSection,
                    color = MissyColors.textPrimary,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(onClick = onClose, enabled = closeEnabled, modifier = Modifier.size(MissySizes.minTouch)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.missy_close),
                        tint = MissyColors.textPrimary,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(MissyBorders.glass).background(MissyColors.borderSubtle))
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = MissySpacing.x16,
                    end = MissySpacing.x16,
                    top = MissySpacing.x16,
                    bottom = MissySpacing.x24,
                ),
            content = content,
        )
    }
}

@MissyPreviews
@Composable
private fun MissyBottomSheetPreview() = PreviewCanvas {
    Box(Modifier.background(MissyColors.raised, MissyRadii.sheetTop)) {
        MissySheetLayout(title = "選擇品牌", onClose = {}) {
            Text(
                text = noOrphan("選好品牌後，這張卡會收進該品牌的往來時間線。"),
                style = MissyType.body,
                color = MissyColors.textPrimary,
            )
            SmallPillButton("和山嵐", onClick = {})
        }
    }
}
