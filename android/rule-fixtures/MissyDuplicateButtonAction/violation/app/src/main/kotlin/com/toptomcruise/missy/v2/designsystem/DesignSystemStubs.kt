package com.toptomcruise.missy.v2.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

interface ColumnScope
interface RowScope

@Composable
fun PrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Boolean = false,
) {}

@Composable
fun SecondaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Boolean = false,
) {}

@Composable
fun SmallPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    fill: Boolean = false,
) {}

@Composable
fun MissyBottomSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    dismissEnabled: Boolean = true,
    actions: (@Composable RowScope.() -> Unit)? = null,
    onBlockedDismiss: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {}

@Composable
fun MissyChatContainer(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {}

@Composable
fun MissyAlertDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    text: String? = null,
    dismissLabel: String? = null,
) {}

annotation class MissyPreviews
