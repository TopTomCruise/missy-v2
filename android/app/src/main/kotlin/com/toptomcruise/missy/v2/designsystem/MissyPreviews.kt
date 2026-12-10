package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview

/** Every shared component previews at the 360dp narrow width at font scale 1.0 and 2.0 (DESIGN.md §4 防跑版). */
@Preview(name = "360dp\u00A0·\u00A0字級 1.0", widthDp = 360, fontScale = 1f)
@Preview(name = "360dp\u00A0·\u00A0字級 2.0", widthDp = 360, fontScale = 2f)
annotation class MissyPreviews

@Composable
internal fun PreviewCanvas(content: @Composable () -> Unit) {
    MissyTheme {
        Box(Modifier.fillMaxWidth().background(MissyColors.canvas).padding(MissySpacing.pageGutter)) {
            content()
        }
    }
}
