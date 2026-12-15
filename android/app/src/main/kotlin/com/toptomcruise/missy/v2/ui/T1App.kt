package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyScreenSwap
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme

@Composable
fun T1App(
    presenter: T1Presenter,
    onOpenSettings: () -> Unit = {},
) {
    val ui by presenter.ui.collectAsState()
    MissyTheme {
        T1InsetsFrame(dark = ui.screen == T1Screen.Recording) {
            Box(Modifier.fillMaxSize()) {
                MissyScreenSwap(ui.screen, rank = ::screenRank, modifier = Modifier.fillMaxSize()) { screen ->
                    Box(Modifier.fillMaxSize().testTag("missy-screen:${screen.name}")) {
                        when (screen) {
                            T1Screen.Home -> HomeScreen(ui, presenter, onOpenSettings = onOpenSettings)
                            T1Screen.Recording -> RecordingScreen(ui, presenter)
                            T1Screen.Processing -> ProcessingScreen(ui, presenter)
                            T1Screen.Draft -> DraftScreen(ui, presenter)
                            T1Screen.Transcript -> TranscriptOnlyScreen(ui, presenter)
                            T1Screen.Pager -> PagerScreen(ui, presenter)
                            T1Screen.Due -> DueScreen(ui, presenter)
                            T1Screen.Settings -> SettingsScreen(ui, presenter)
                            T1Screen.Brand -> BrandScreen(ui, presenter)
                        }
                    }
                }
                if (ui.screen != T1Screen.Draft && ui.screen != T1Screen.Transcript) {
                    ui.notice?.let { notice ->
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = MissySpacing.x12, vertical = 92.dp),
                        ) {
                            NoticeBar(
                                notice = notice,
                                onUndo = {
                                    notice.undo?.let { presenter.undo(it.clientMutationId) }
                                },
                                onReason = { presenter.notice("已記下原因：$it") },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 頁面深淺：用來決定推入方向。回來時反向，空間連續性才對得上。 */
internal fun screenRank(screen: T1Screen): Int = when (screen) {
    T1Screen.Home, T1Screen.Brand -> 0
    T1Screen.Recording, T1Screen.Processing, T1Screen.Draft, T1Screen.Transcript, T1Screen.Due, T1Screen.Settings -> 1
    T1Screen.Pager -> 2
}
