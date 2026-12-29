package com.toptomcruise.missy.v2.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** 蓋住整個螢幕的收音畫面（含對話面板那個視窗之上）；只有返回鍵和畫面上的鈕能關。 */
@Composable
fun MissyRecordingDialog(onDismissRequest: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false, dismissOnClickOutside = false),
        content = content,
    )
}
