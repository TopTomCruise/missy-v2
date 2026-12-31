package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissyNoticeBar
import com.toptomcruise.missy.v2.designsystem.MissySkeletonCard
import com.toptomcruise.missy.v2.designsystem.MissySnackbarSlot
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

/**
 * 票 #498：第一次打開的外框。問卷、示範、記第一個真客戶由這裡畫；
 * 其他時候（含示範中走到設定、有錄音在進行）照平常的 [content]。
 */
@Composable
internal fun OnboardingHost(
    onboarding: OnboardingController,
    presenter: T1Presenter,
    repository: MissyRepository?,
    onOpenSettings: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    LaunchedEffect(repository) { onboarding.bind(repository) }
    val activity = LocalContext.current as? android.app.Activity
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // 轉向、切深淺色重建畫面不算離開。
            if (event == Lifecycle.Event.ON_STOP && activity?.isChangingConfigurations != true) onboarding.interruptRecording()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val bound by onboarding.boundWorkspace.collectAsState()
    // 還沒換到這個帳號的那一幀什麼都不畫：不能先閃首頁再跳問卷。
    if (bound != repository?.workspaceId) return
    key(repository?.workspaceId) {
        val view by onboarding.view.collectAsState()
        val home by onboarding.home.collectAsState()
        val ui by presenter.ui.collectAsState()
        val current = view
        val away = ui.screen != T1Screen.Home || ui.home.recording != null
        if (current == null || current is OnboardingView.Demo && away) {
            val guide = home.takeIf { current == null }?.let { shown ->
                HomeGuide(shown.emptyHint, onboarding::demoMissy.takeIf { shown.emptyHint }) {
                    OnboardingHomeBlocks(shown, ui.home.notificationDenied && ui.home.dueTodos.isEmpty(), onboarding, presenter)
                }
            }
            CompositionLocalProvider(LocalHomeGuide provides guide) { content() }
            home?.takeIf { current == null }?.let { OnboardingHomeOverlays(it, onboarding, onOpenSettings) }
            if (current != null) LaunchedEffect(Unit) { onboarding.demoLeft() }
        } else {
            MissyTheme {
                T1InsetsFrame(dark = false) {
                    Box(Modifier.fillMaxSize()) {
                        OnboardingSky()
                        OnboardingPage(current, home, onboarding, presenter, onOpenSettings)
                        ui.notice?.let { notice ->
                            MissySnackbarSlot(aboveBottomNav = current is OnboardingView.Demo) {
                                MissyNoticeBar(notice.message)
                            }
                        }
                        ui.missy?.let { MissySheet(it, presenter) {} }
                    }
                }
            }
        }
    }
}

/** 問卷、示範、記第一個真客戶的其中一頁。 */
@Composable
internal fun OnboardingPage(
    current: OnboardingView,
    home: OnboardingHome?,
    onboarding: OnboardingActions,
    app: T1Actions,
    onOpenSettings: () -> Unit,
) {
    CompositionLocalProvider(LocalKeepWords provides true) {
        when (current) {
            OnboardingView.Startup -> StartupScreen(failed = false, onboarding::retryStartup)
            OnboardingView.StartupFailed -> StartupScreen(failed = true, onboarding::retryStartup)
            is OnboardingView.Questionnaire -> QuestionnaireScreen(current.form, onboarding, app, onOpenSettings)
            is OnboardingView.Demo -> DemoScreen(current, home, onboarding, app)
            is OnboardingView.Capture -> CaptureScreen(current.online, onboarding)
        }
    }
}

@Composable
private fun StartupScreen(failed: Boolean, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(MissySpacing.pageGutter).testTag("onboarding-startup"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16, Alignment.CenterVertically),
    ) {
        MissyMark(64.dp, MissyMood.Idle)
        if (failed) {
            T1Text("打不開。檢查網路後再試一次。", MissyType.body, textAlign = TextAlign.Center)
            PrimaryPillButton("再試一次", onRetry, Modifier.testTag("onboarding-retry"))
        } else {
            T1Text("正在打開 Missy…", MissyType.body, textAlign = TextAlign.Center)
            MissySkeletonCard("正在打開 Missy")
        }
    }
}

// ---------------------------------------------------------------- 問卷

@Composable
private fun QuestionnaireScreen(
    form: OnboardingForm,
    onboarding: OnboardingActions,
    app: T1Actions,
    onOpenSettings: () -> Unit,
) {
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission(), onboarding::micAnswered)
    Column(Modifier.fillMaxSize().missyImeRoom().testTag("onboarding-questionnaire")) {
        TopBar(title = "Missy", recording = false, sub = true)
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
        ) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                MissyMark(64.dp, MissyMood.Idle)
                listOf("先填一下你的公司資料。", "每一題都能用說的或打字，", "沒填也能開始。").forEach {
                    T1Text(it, MissyType.titleRow, textAlign = TextAlign.Center)
                }
            }
            RecordAllButton(enabled = form.online) { onboarding.record(null) }
            if (!form.online) Meta("沒有網路，打字也可以。")
            if (form.listening) Meta("還在聽剛剛那段…")
            form.partly?.let { note ->
                OnboardingCard(Modifier.testTag("onboarding-partly")) {
                    T1Text("只聽懂一部分", MissyType.titleRow)
                    Meta(note)
                }
            }
            form.audioError?.let { error ->
                OnboardingCard(Modifier.testTag("onboarding-audio-error")) {
                    Body(error)
                    PillRow {
                        SmallPillButton("再送一次", onboarding::resendRecording, enabled = form.online)
                        SmallPillButton("刪掉錄音", onboarding::discardRecording)
                    }
                }
            }
            form.notice?.let { Meta(it, Modifier.testTag("onboarding-notice")) }
            OnboardingCard {
                QuestionField(OnboardingField.COMPANY, form.company, form.online, onboarding)
                QuestionField(OnboardingField.SELLS, form.sells, form.online, onboarding)
                QuestionField(OnboardingField.TARGET, form.target, form.online, onboarding)
                Meta("公司資料")
                Meta("有官網或公司簡介就貼上來，沒有也可以直接開始。")
                T1Input(
                    value = form.url,
                    onValueChange = onboarding::editUrl,
                    placeholder = "https://…",
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("onboarding-url").semantics { contentDescription = "公司網址" },
                )
                SecondaryPillButton(
                    "讀網址",
                    onboarding::readUrl,
                    Modifier.fillMaxWidth().testTag("onboarding-read-url"),
                    enabled = form.online && form.url.isNotBlank(),
                    fill = true,
                )
                SecondaryPillButton(
                    "傳檔案",
                    onboarding::openPicker,
                    Modifier.fillMaxWidth().testTag("onboarding-file"),
                    enabled = form.online,
                    fill = true,
                )
                UrlStatus(form, onboarding)
                FileStatus(form)
            }
        }
        SecondaryPillButton(
            "好了，開始",
            onboarding::finishQuestionnaire,
            Modifier.fillMaxWidth().padding(MissySpacing.pageGutter).testTag("onboarding-done"),
            fill = true,
        )
    }
    form.recorder?.let {
        ProfileRecordingScreen(
            it,
            onCancel = if (it.processing) onboarding::hideListening else onboarding::cancelRecording,
            onFinish = onboarding::finishRecording,
            hint = form.recorderHint,
        )
    }
    if (form.picking) {
        ChatPickerSheet(pickerActions(app.chatFiles, onboarding))
    }
    form.fileRejected?.let { title ->
        MissyBottomSheet(title = title, onDismissRequest = onboarding::closePicker) {
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                PrimaryPillButton("重選檔案", onboarding::openPicker, Modifier.fillMaxWidth(), fill = true)
                SecondaryPillButton("改貼網址", onboarding::closePicker, Modifier.fillMaxWidth(), fill = true)
            }
        }
    }
    if (form.micAsk) {
        MissyBottomSheet(title = "要用麥克風", onDismissRequest = onboarding::closeMicSheet) {
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Body("要錄你說話，需要麥克風。")
                PrimaryPillButton(
                    "開啟麥克風",
                    { microphone.launch(android.Manifest.permission.RECORD_AUDIO) },
                    Modifier.fillMaxWidth().testTag("onboarding-mic-allow"),
                    fill = true,
                )
                SecondaryPillButton("先不要", onboarding::closeMicSheet, Modifier.fillMaxWidth(), fill = true)
            }
        }
    }
    if (form.micDenied) {
        MissyBottomSheet(title = "麥克風沒開", onDismissRequest = onboarding::closeMicSheet) {
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Body("打字也可以。")
                PrimaryPillButton("打字", onboarding::closeMicSheet, Modifier.fillMaxWidth(), fill = true)
                SecondaryPillButton("去系統設定", onOpenSettings, Modifier.fillMaxWidth(), fill = true)
            }
        }
    }
}

/** 選哪裡來的檔案用對話那一套；差別只在面板由問卷開關。 */
private fun pickerActions(files: ChatFileActions, onboarding: OnboardingActions): ChatFileActions =
    object : ChatFileActions by files {
        override fun closePicker() = onboarding.closePicker()

        override fun takePhoto() {
            onboarding.closePicker()
            files.takePhoto()
        }

        override fun pickPhoto() {
            onboarding.closePicker()
            files.pickPhoto()
        }

        override fun pickDocument() {
            onboarding.closePicker()
            files.pickDocument()
        }
    }

/** 這一頁唯一的重點：實心紅（收音的顏色）。 */
@Composable
private fun RecordAllButton(enabled: Boolean, onClick: () -> Unit) {
    val content = if (enabled) MissyColors.textInverse else MissyColors.textSecondary
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(50))
            .background(if (enabled) MissyColors.record else MissyColors.sunken)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x20, vertical = MissySpacing.x12)
            .testTag("onboarding-record-all"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.CenterHorizontally),
    ) {
        Icon(ChatMicIcon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
        T1Text("一次用說的講完", MissyType.titleRow, content)
    }
}

@Composable
private fun QuestionField(field: OnboardingField, value: String, online: Boolean, onboarding: OnboardingActions) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        Meta(field.label)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            T1Input(
                value = value,
                onValueChange = { onboarding.edit(field, it) },
                placeholder = keepWords(field.placeholder),
                modifier = Modifier.weight(1f).testTag("onboarding-input:${field.key}").semantics { contentDescription = field.label },
            )
            T1IconButton(
                "${field.label}用說的",
                { onboarding.record(field) },
                enabled = online,
                modifier = Modifier.testTag("onboarding-mic:${field.key}"),
            ) {
                Icon(ChatMicIcon, contentDescription = null, tint = if (online) MissyColors.textPrimary else MissyColors.iconMuted)
            }
        }
    }
}

@Composable
private fun UrlStatus(form: OnboardingForm, onboarding: OnboardingActions) {
    val status = form.urlStatus ?: return
    Column(Modifier.testTag("onboarding-url-status:${status.name}"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        when (status) {
            ReadingStatus.READING -> {
                T1Text("正在讀官網…", MissyType.titleRow)
                Meta(form.urlHost)
                Meta("讀好會自己補進公司資料。")
            }
            ReadingStatus.SLOW -> {
                Body("官網讀得比較慢，可以先開始。")
                SmallPillButton("不等了", onboarding::dismissUrlStatus)
            }
            ReadingStatus.FAILED -> Body("官網讀不到。可以改傳檔案，或稍後再試。")
            ReadingStatus.DONE -> Body("官網讀好了，已記進公司資料。")
        }
    }
}

@Composable
private fun FileStatus(form: OnboardingForm) {
    val status = form.fileStatus ?: return
    val name = form.fileName.ifBlank { "檔案" }
    Column(Modifier.testTag("onboarding-file-status:${status.name}"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        when (status) {
            ReadingStatus.READING, ReadingStatus.SLOW -> {
                T1Text("正在讀 $name…", MissyType.titleRow)
                Meta("讀好會放進公司資料，你先做別的。")
            }
            ReadingStatus.FAILED -> Body("$name 沒讀成。可以重傳，或改貼網址。")
            ReadingStatus.DONE -> Body("$name 讀好了，已記進公司資料。")
        }
    }
}
