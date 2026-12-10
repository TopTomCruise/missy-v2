package com.toptomcruise.missy.v2.feature

import androidx.compose.runtime.Composable
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet

/** Never call ModalBottomSheet or AlertDialog here; "ModalBottomSheet" in a string is only text. */
@Composable
fun GoodSheets() {
    val label = "ModalBottomSheet"
    MissyBottomSheet(onDismissRequest = {})
}
