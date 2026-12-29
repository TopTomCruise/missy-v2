package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun T1IconButton(
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {}

@Composable
fun T1BackIcon(onClick: () -> Unit) {}

@Composable
fun T1MoreIcon(
    onClick: () -> Unit,
    description: String = "更多動作",
    modifier: Modifier = Modifier,
) {}

@Composable
fun RecordPillButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {}

@Composable
fun ReplySendButton(enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {}

@Composable
fun GmailActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    offline: Boolean = false,
    fill: Boolean = true,
) {}

@Composable
fun GmailSmallActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    offline: Boolean = false,
) {}

@Composable
fun MoreRow(
    label: String,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {}
