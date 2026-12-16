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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.toptomcruise.missy.v2.designsystem.LocalMissyImeBottom
import com.toptomcruise.missy.v2.designsystem.LocalMissyImeVisible
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.LocalMissySheetBottomInset
import com.toptomcruise.missy.v2.designsystem.LocalMissySheetTopInset
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.RecordingColors
import com.toptomcruise.missy.v2.designsystem.rememberMissyReducedMotion

/**
 * App 共用骨架：背景延伸到系統列後面，內容與可點區一次避開狀態列、導覽列與瀏海。
 *
 * 鍵盤只由 [LocalMissyImeBottom] 往下傳，不在這裡把整個畫面往上縮：以前把 ime 併進 root padding，
 * 鍵盤一開整個 App（含頂欄）就變矮。現在每個可捲動的頁面把捲動視窗縮到鍵盤上方（[com.toptomcruise.missy.v2.designsystem.missyImeRoom] 放在 verticalScroll 外側），
 * 共用輸入元件負責把游標那一行與送出鍵捲進可見範圍。
 */
@Composable
fun T1InsetsFrame(
    dark: Boolean,
    modifier: Modifier = Modifier,
    insets: WindowInsets? = null,
    imeBottom: Dp? = null,
    content: @Composable () -> Unit,
) {
    val safe = insets ?: WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val view = LocalView.current
    val density = LocalDensity.current
    // 測試與預覽可以直接覆寫成 true；否則照系統「移除動畫」設定。
    val inheritedReducedMotion = LocalMissyReducedMotion.current
    val top = with(density) { safe.getTop(this).toDp() }
    val bottom = with(density) { safe.getBottom(this).toDp() }
    val keyboard = imeBottom ?: with(density) { WindowInsets.ime.getBottom(this).toDp() }
    val keyboardOpen = keyboard > 0.dp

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
            LocalMissyImeBottom provides keyboard,
            LocalMissyImeVisible provides keyboardOpen,
            LocalMissyReducedMotion provides (inheritedReducedMotion || rememberMissyReducedMotion()),
        ) {
            Box(modifier.fillMaxSize().windowInsetsPadding(safe)) {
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
