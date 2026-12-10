package com.toptomcruise.missy.v2.designsystem

import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable

@Composable
fun MissyBottomSheet(onDismissRequest: () -> Unit) { ModalBottomSheet(onDismissRequest = onDismissRequest) { } }
