package com.toptomcruise.missy.v2.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.toptomcruise.missy.v2.designsystem.LocalMissySheetBottomInset
import com.toptomcruise.missy.v2.designsystem.LocalMissySheetTopInset
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.RecordingColors

/**
 * App 共用骨架：背景延伸到系統列後面，內容與可點區一次避開狀態列、導覽列、瀏海與鍵盤。
 * 面板在另一個視窗，會透過 LocalMissySheetBottomInset 拿到同一個底部安全距離。
 */
@Composable
fun T1InsetsFrame(
    dark: Boolean,
    modifier: Modifier = Modifier,
    insets: WindowInsets? = null,
    content: @Composable () -> Unit,
) {
    val effective = insets
        ?: WindowInsets.systemBars
            .union(WindowInsets.displayCutout)
            .union(WindowInsets.ime)
    val view = LocalView.current
    val density = LocalDensity.current
    val top = with(density) { effective.getTop(this).toDp() }
    val bottom = with(density) { effective.getBottom(this).toDp() }

    SideEffect {
        val activity = view.context.findActivity() ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.isAppearanceLightStatusBars = !dark
        controller.isAppearanceLightNavigationBars = !dark
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(if (dark) RecordingColors.background else MissyColors.canvas),
    ) {
        CompositionLocalProvider(
            LocalMissySheetBottomInset provides bottom,
            LocalMissySheetTopInset provides top,
        ) {
            Box(modifier.fillMaxSize().windowInsetsPadding(effective)) {
                content()
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
