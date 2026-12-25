package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.toptomcruise.missy.v2.R
import com.toptomcruise.missy.v2.designsystem.MissyNoticeBar
import com.toptomcruise.missy.v2.designsystem.MissyScreenSwap
import com.toptomcruise.missy.v2.designsystem.MissySnackbarSlot
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.missyBackPreview

@Composable
fun T1App(
    presenter: T1Presenter,
    onOpenSettings: () -> Unit = {},
) {
    val ui by presenter.ui.collectAsState()
    MissyTheme {
        androidx.compose.runtime.CompositionLocalProvider(LocalArmedStatus provides ui.armed.enabled) {
        T1InsetsFrame(dark = ui.screen == T1Screen.Recording) {
            // 票 #340：放在畫面內容之前註冊，表單、更新狀況自己的返回處理才會排在前面。
            var backProgress by remember { mutableFloatStateOf(0f) }
            PredictiveBackHandler(enabled = ui.screen != T1Screen.Home || ui.contactEditor != null) { events ->
                try {
                    events.collect { backProgress = it.progress }
                    presenter.goBack()
                } finally {
                    backProgress = 0f
                }
            }
            // 換走的頁面留著捲動位置，返回時照編號找回；首頁永遠是同一頁。
            val pages = rememberSaveableStateHolder()
            val page = ui.screen to if (ui.screen == T1Screen.Home) 0 else ui.visit
            Box(Modifier.fillMaxSize().missyBackPreview { backProgress }) {
                if (ui.contactEditor != null) {
                    ContactEditorScreen(ui, presenter)
                } else {
                    MissyScreenSwap(page, rank = { it.second }, modifier = Modifier.fillMaxSize()) { (screen, visit) ->
                        pages.SaveableStateProvider("${screen.name}:$visit") {
                        Box(Modifier.fillMaxSize().testTag("missy-screen:${screen.name}")) {
                            when (screen) {
                                T1Screen.Home -> HomeScreen(ui, presenter, onOpenSettings = onOpenSettings)
                                T1Screen.Recording -> RecordingScreen(ui, presenter)
                                T1Screen.Processing -> ProcessingScreen(ui, presenter)
                                T1Screen.Draft -> DraftScreen(ui, presenter)
                                T1Screen.Transcript -> TranscriptOnlyScreen(ui, presenter)
                                T1Screen.Pager -> PagerScreen(ui, presenter)
                                T1Screen.Due -> DueScreen(ui, presenter)
                                T1Screen.Settings -> {
                                    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as? com.toptomcruise.missy.v2.MissyApp
                                    val vault = app?.container?.account?.vault
                                    var leadMinutes by androidx.compose.runtime.remember(vault) {
                                        androidx.compose.runtime.mutableIntStateOf(
                                            vault?.let { com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore(it).leadMinutes() }
                                                ?: com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.DEFAULT_LEAD_MINUTES,
                                        )
                                    }
                                    SettingsScreen(
                                        ui = ui,
                                        actions = presenter,
                                        meetingPrepLeadMinutes = leadMinutes,
                                        onSaveMeetingPrepLeadMinutes = { minutes ->
                                            leadMinutes = minutes
                                            vault?.let { com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore(it).setLeadMinutes(minutes) }
                                            app?.container?.requestReminderReschedule()
                                        },
                                    )
                                }
                                T1Screen.Armed -> ArmedScreen(ui, presenter)
                                T1Screen.CallRecording -> CallHelperScreen(ui, presenter)
                                T1Screen.BrandList -> BrandListScreen(ui, presenter)
                                T1Screen.Brand -> BrandScreen(ui, presenter)
                                T1Screen.Deal -> DealScreen(ui, presenter)
                                T1Screen.Skipped -> SkippedCallsScreen(ui, presenter)
                                T1Screen.MeetingPrep -> {
                                    val prep by presenter.meetingPrep.state.collectAsState()
                                    MeetingPrepScreen(prep, ui.home.recording != null, ui.armed.enabled, presenter.meetingPrep)
                                }
                            }
                        }
                        }
                    }
                }
                ui.privatePrompt?.let { PrivateCallSheet(it, presenter) }
                // 同一條提示列：平常浮在頁面上；對話打開時它是另一個視窗，提示要畫在面板裡才看得到。
                val noticeBar: @Composable () -> Unit = {
                    ui.notice?.let { notice ->
                        MissyNoticeBar(
                            message = notice.message,
                            actionLabel = notice.undo?.let { stringResource(R.string.missy_snackbar_undo) },
                            onAction = {
                                notice.undo?.let { presenter.undo(it.clientMutationId) }
                            },
                            reasons = notice.reasons,
                            onReason = { reason ->
                                val mapped = suppressionReasonOfLabel(reason)
                                val undo = notice.undo
                                if (undo == null || mapped == null ||
                                    !presenter.recordTodoRemovalReason(undo.clientMutationId, mapped)
                                ) {
                                    presenter.notice("已記下原因：$reason")
                                }
                            },
                        )
                    }
                }
                ui.missy?.let { MissySheet(it, presenter, noticeBar) }
                if (ui.missy == null && ui.screen != T1Screen.Draft && ui.screen != T1Screen.Transcript) {
                    ui.notice?.let {
                        MissySnackbarSlot(aboveBottomNav = ui.screen == T1Screen.Home || ui.screen == T1Screen.BrandList || ui.screen == T1Screen.Brand) {
                            noticeBar()
                        }
                    }
                }
            }
        }
        }
    }
}

/** 頁面深淺：用來決定推入方向。回來時反向，空間連續性才對得上。 */
internal fun screenRank(screen: T1Screen): Int = when (screen) {
    T1Screen.Home, T1Screen.BrandList -> 0
    T1Screen.Brand, T1Screen.Recording, T1Screen.Processing, T1Screen.Draft, T1Screen.Transcript, T1Screen.Due, T1Screen.Settings, T1Screen.Armed, T1Screen.Deal, T1Screen.CallRecording, T1Screen.Skipped, T1Screen.MeetingPrep -> 1
    T1Screen.Pager -> 2
}
