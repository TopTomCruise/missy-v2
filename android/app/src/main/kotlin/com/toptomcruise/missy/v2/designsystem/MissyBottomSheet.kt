package com.toptomcruise.missy.v2.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.R
import kotlinx.coroutines.launch

/** DESIGN.md §6: a sheet that was not dragged far enough slides back in 200ms. */
private const val SETTLE_MILLIS = 200

/** 測試量面板把手上緣與捲動區，才量得到「邊界只讓一次」。 */
internal const val SHEET_HANDLE_TAG = "missy-sheet-handle"
internal const val SHEET_BODY_TAG = "missy-sheet-body"
/** 固定底部動作列；只有中間內容捲動（DESIGN.md §5.5）。 */
internal const val SHEET_ACTIONS_TAG = "missy-sheet-actions"

/**
 * 面板內容要讓開狀態列與導覽列；由共用 T1InsetsFrame 提供目前螢幕的值，面板在另一個視窗也能拿到同一份。
 * 預覽預設 0。
 */
val LocalMissySheetBottomInset = staticCompositionLocalOf { 0.dp }

/** 高面板可能頂到狀態列；T1InsetsFrame 提供 top inset，面板內容才不會被狀態列蓋住。 */
val LocalMissySheetTopInset = staticCompositionLocalOf { 0.dp }

/**
 * DESIGN.md §5.5 bottom panel: raised fill, 36×4dp handle, 24dp top corners, 48dp close at the top right, scrim
 * behind, and a drag past 110dp closes it.
 *
 * Three fixed sections (票 #72 / PR #76): handle＋title, scrollable middle content, fixed bottom [actions] slot
 * (which keeps clear of the system safe area). Only the middle content scrolls; the primary action never scrolls
 * off screen. The handle and title row are the drag zone so the body can scroll.
 *
 * 每一種邊界只讓一次：鍵盤交給 [ModalBottomSheet] 自己的 imePadding（面板底邊就貼在鍵盤上），
 * 狀態列與導覽列由 [MissySheetLayout] 各補一次。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MissyBottomSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
    /** 有值時任何關閉手勢都不關面板，改呼叫它：沒存的字要先問（DESIGN.md §5）。 */
    onBlockedDismiss: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    val threshold = with(LocalDensity.current) { MissySizes.sheetDismissDrag.toPx() }
    val close: () -> Unit = {
        if (onBlockedDismiss != null) {
            onBlockedDismiss()
            scope.launch { offset.animateTo(0f, tween(SETTLE_MILLIS)) }
        } else {
            scope.launch { sheetState.hide() }.invokeOnCompletion { if (!sheetState.isVisible) onDismissRequest() }
        }
    }
    ModalBottomSheet(
        // 點遮罩與返回鍵由 Material 先收起才通知，被擋下時要再升回來。
        onDismissRequest = {
            if (onBlockedDismiss != null) {
                onBlockedDismiss()
                scope.launch { sheetState.show() }
            } else {
                onDismissRequest()
            }
        },
        modifier = modifier,
        sheetState = sheetState,
        sheetGesturesEnabled = false,
        shape = MissyRadii.sheetTop,
        containerColor = MissyColors.raised,
        contentColor = MissyColors.textPrimary,
        tonalElevation = 0.dp,
        scrimColor = MissyColors.scrim,
        dragHandle = null,
        // 預設值會再補一次安全區，面板就讓了兩次；鍵盤、狀態列、導覽列各有單一來源（見 MissySheetLayout）。
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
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
            actions = actions,
            content = content,
        )
    }
}

/**
 * 票 #374：和 Missy 的對話面板，沿用 V0 `MissyChat.kt` 的樣式（canvas 底、預設把手、可下拉收起）。
 * 內容自己用 [chatKeyboardPadding] 讓開狀態列與導覽列。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MissyChatContainer(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MissyColors.canvas,
        scrimColor = MissyColors.scrim,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) { content() }
}

/** 與 [MissySheetLayout] 同一條規則：鍵盤沒開時才讓導覽列，鍵盤開著時面板底邊已經貼在鍵盤上。 */
@Composable
fun Modifier.chatKeyboardPadding(navBar: androidx.compose.ui.unit.Dp): Modifier {
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    return padding(bottom = (navBar - keyboard).coerceAtLeast(0.dp))
}

/** Sheet chrome without the window, shared by [MissyBottomSheet] and its preview. */
@Composable
internal fun MissySheetLayout(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    closeEnabled: Boolean = true,
    dragZone: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // 鍵盤高度從面板這個視窗自己的 ime inset 來（ModalBottomSheet 已經用它把面板底邊抬到鍵盤上）。
    // 導覽列只在鍵盤沒開、真的露出來的時候才讓；鍵盤開著時再讓一次就多一段固定空白，
    // 面板底邊要貼在鍵盤上，捲動才滑得到最後一顆按鈕。
    val keyboard = with(LocalDensity.current) { WindowInsets.ime.getBottom(this).toDp() }
    val navBar = LocalMissySheetBottomInset.current
    Column(
        modifier
            .fillMaxWidth()
            .padding(
                top = LocalMissySheetTopInset.current,
                bottom = (navBar - keyboard).coerceAtLeast(0.dp),
            ),
    ) {
        // 第一段：把手＋標題固定。
        Column(dragZone.fillMaxWidth()) {
            Box(
                Modifier
                    .padding(top = MissySpacing.x8, bottom = MissySpacing.x4)
                    .size(MissySizes.sheetHandleWidth, MissySizes.sheetHandleHeight)
                    .background(MissyColors.borderStrong, RoundedCornerShape(percent = 50))
                    .testTag(SHEET_HANDLE_TAG)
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
        // 第二段：只有中間內容捲動；內容短時面板維持原高度。
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .testTag(SHEET_BODY_TAG)
                .padding(
                    start = MissySpacing.x16,
                    end = MissySpacing.x16,
                    top = MissySpacing.x16,
                    bottom = MissySpacing.x24,
                ),
            content = content,
        )
        // 第三段：動作列固定底部，系統安全區由外層底部 padding 讓開。
        if (actions != null) {
            Box(Modifier.fillMaxWidth().height(MissyBorders.glass).background(MissyColors.borderSubtle))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(SHEET_ACTIONS_TAG)
                    .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

@MissyPreviews
@Composable
private fun MissyBottomSheetPreview() = PreviewCanvas {
    Box(Modifier.background(MissyColors.raised, MissyRadii.sheetTop)) {
        MissySheetLayout(
            title = "選擇品牌",
            onClose = {},
            actions = { SmallPillButton("先不選", onClick = {}, fill = true) },
        ) {
            Text(
                text = noOrphan("選好品牌後，這張卡會收進該品牌的往來時間線。"),
                style = MissyType.body,
                color = MissyColors.textPrimary,
            )
            SmallPillButton("和山嵐", onClick = {})
        }
    }
}
