package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissyShadowSite
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.missyShadow
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

@Composable
fun HomeScreen(
    ui: T1Ui,
    actions: T1Actions,
    onOpenSettings: () -> Unit = {},
    onRequestMicrophone: () -> Unit = {},
) {
    val home = ui.home
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Sky()
        GhostWord(if (home.draft?.handled == true) "✓" else "1")
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "下一步",
                recording = home.recording != null,
                onCalendar = {},
                onSettings = onOpenSettings,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
            ) {
                OneLiner(
                    when {
                        !home.signedIn -> "先登入才能開始錄音"
                        home.microphoneDenied -> "要先開麥克風才能錄"
                        home.interrupted != null -> "上一場錄音中斷了"
                        home.processing?.detail == ProcessingPhases.EmptyTranscript -> "這場錄音沒有聽到說話"
                        home.processing != null && !home.readyDraftVisible() -> "我在整理這場會議"
                        home.draft != null -> "這場會議的草稿好了"
                        home.recording != null -> "正在錄音"
                        home.meetingTitle != null -> "會議要開始了"
                        else -> "目前沒有要錄的會議"
                    },
                )
                HomeCard(ui, actions, onRequestMicrophone, onOpenSettings)
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) { BottomNav() }
        if (ui.notificationVisible) {
            NotificationOverlay(onOpen = { actions.openDraft(DraftTab.Summary); actions.dismissNotification() })
        }
        HomeSheets(ui, actions, onRequestMicrophone)
    }
}

@Composable
private fun Sky() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(380.dp)
            .background(
                Brush.verticalGradient(
                    0f to MissyColors.skyDayStart,
                    0.54f to MissyColors.skyDayEnd,
                    1f to MissyColors.canvas,
                ),
            ),
    )
}

@Composable
private fun GhostWord(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(180.dp)
            .clearAndSetSemantics {},
    ) {
        Text(
            text = text,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = MissySpacing.x24),
            fontSize = 176.sp,
            lineHeight = 176.sp,
            fontWeight = FontWeight.Black,
            color = MissyColors.textPrimary.copy(alpha = 0.05f),
            maxLines = 1,
        )
    }
}

@Composable
private fun OneLiner(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.raisedGlass)
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Box(Modifier.size(8.dp).background(MissyColors.missy, RoundedCornerShape(percent = 50)))
        Body(text)
    }
}

@Composable
private fun HomeCard(ui: T1Ui, actions: T1Actions, onRequestMicrophone: () -> Unit, onOpenSettings: () -> Unit) {
    val home = ui.home
    when {
        !home.signedIn -> {
            if (home.meetingTitle != null) NextMeetingCard(ui, home, actions, onRequestMicrophone) else LoginCard(ui, actions)
        }
        home.microphoneDenied || home.recording?.error != null -> MicFixCard(home, actions, onOpenSettings)
        home.recording != null -> RecordingHomeCard(home, actions)
        home.interrupted != null -> InterruptedCard(home.interrupted, actions)
        home.processing != null && !home.readyDraftVisible() -> ProcessingHomeCard(home.processing, home.online, actions)
        home.draft != null -> {
            if (home.draft.handled) HandledCard(home.draft) else BundleCard(ui, actions)
        }
        home.meetingTitle != null -> NextMeetingCard(ui, home, actions, onRequestMicrophone)
        else -> EmptyCard(actions)
    }
}

/** 處理頁的 READY 與草稿卡指向同一份草稿時，首頁以草稿卡為準。 */
private fun HomeView.readyDraftVisible(): Boolean =
    draft != null && processing?.phase == ProcessingPhases.Ready && processing.draftId == draft.draftId

@Composable
private fun NextMeetingCard(ui: T1Ui, home: HomeView, actions: T1Actions, onRequestMicrophone: () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.hero)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .missyShadow(MissyShadowSite.NextMeetingCard, shape)
            .clip(shape)
            .background(MissyColors.raised)
            .padding(MissySpacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Text("下一場", MissyType.label, MissyColors.nowText)
            T1Text(metaLine(listOf(home.meetingStartLabel, "現在")), MissyType.label)
        }
        T1Text(home.meetingTitle.orEmpty(), MissyType.titleCard)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(percent = 50))
                    .background(MissyColors.raised)
                    .border(MissyBorders.emphasis, MissyColors.borderStrong, RoundedCornerShape(percent = 50))
                    .padding(horizontal = MissySpacing.x8, vertical = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    BrandMonogram(home.meetingBrandLabel?.take(1) ?: "會", 22)
                    T1Text(home.meetingBrandLabel ?: "會議", MissyType.label)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (!home.signedIn) {
                LoginAction(ui, actions)
            } else {
                RecordPillButton("開始錄音", onClick = {
                    if (home.microphoneDenied) onRequestMicrophone() else actions.startRecording()
                })
            }
        }
    }
}

@Composable
private fun LoginAction(ui: T1Ui, actions: T1Actions) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PrimaryPillButton(
                text = if (ui.login.signingIn) "登入中…" else "用 Google 登入",
                onClick = actions::signInWithGoogle,
                enabled = !ui.login.signingIn && ui.login.canSignIn,
            )
        }
        val message = ui.login.message ?: if (!ui.login.canSignIn) "這個版本還沒設定 Google 登入" else null
        message?.let { Meta(it) }
    }
}

@Composable
private fun LoginCard(ui: T1Ui, actions: T1Actions) {
    HomeRaisedCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            BrandMonogram("M", 28)
            Meta("Missy")
        }
        T1Text("登入 Missy", MissyType.titleCard)
        Meta("用 Google 帳號登入，會議會進到你的工作區。")
        LoginAction(ui, actions)
    }
}

@Composable
private fun MicFixCard(home: HomeView, actions: T1Actions, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.highlighterTint)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MissyColors.highlighterText)
            T1Text("沒有麥克風權限，無法錄音", MissyType.titleRow)
        }
        if (home.meetingTitle != null) {
            Meta(metaLine(listOf(home.meetingTitle, home.meetingStartLabel, "開始")), color = MissyColors.textPrimary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SecondaryPillButton("去開啟麥克風", onClick = onOpenSettings)
        }
    }
}

@Composable
private fun RecordingHomeCard(home: HomeView, actions: T1Actions) {
    val recording = home.recording ?: return
    HomeRaisedCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            MissyMark(48.dp, MissyMood.Listen)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RowText("正在錄音")
                Meta(metaLine(listOf("已錄", recording.elapsedLabel, "已存", numberWithUnit(recording.segmentsSaved, "段"))))
            }
            SecondaryPillButton("回到錄音", onClick = actions::openRecording)
        }
    }
}

@Composable
private fun InterruptedCard(interrupted: InterruptedView, actions: T1Actions) {
    HomeRaisedCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            BrandMonogram("會", 28)
            Meta("這場會議")
            Chip("需要你", MissyColors.highlighterTint, MissyColors.highlighterText)
        }
        T1Text(interrupted.interruptedLabel, MissyType.titleCard)
        Body(metaLine(listOf("已存好", interrupted.savedDurationLabel, "不會遺失")))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("用這段整理", onClick = { actions.finishInterrupted(interrupted.recordingId) })
            RecordPillButton("接著錄", onClick = { actions.resumeRecording(interrupted.recordingId) })
        }
    }
}

@Composable
private fun ProcessingHomeCard(processing: ProcessingView, online: Boolean, actions: T1Actions) {
    val failed = processing.failedSegments.isNotEmpty()
    val empty = processing.detail == ProcessingPhases.EmptyTranscript
    val failure = (failed || processing.phase == ProcessingPhases.Failed) && !empty
    val headline = when {
        empty -> "這段錄音沒有聽到說話"
        failed -> "有一段轉不出來"
        processing.phase == ProcessingPhases.Quota -> "今天的整理次數用完了"
        processing.phase == ProcessingPhases.Failed -> "摘要還沒整理出來"
        processing.phase == ProcessingPhases.Drafting -> "正在整理摘要與待辦"
        processing.phase == ProcessingPhases.Ready -> "草稿好了"
        !online -> "等網路中"
        else -> "正在轉逐字稿"
    }
    val meta = when {
        empty -> "沒有產生摘要、信稿與待辦"
        failed -> metaLine(listOf("第 ${processing.failedSegments.first() + 1} 段", "點進來重試或略過"))
        processing.phase == ProcessingPhases.Quota -> "逐字稿已存好，明天 00:00 後會自動整理"
        processing.phase == ProcessingPhases.Failed -> metaLine(listOf("逐字稿已存好", "點進來再試一次"))
        processing.phase == ProcessingPhases.Drafting -> "逐字稿好了，雲端整理中"
        processing.phase == ProcessingPhases.Ready -> "點進來打開草稿"
        !online -> "聲音都安全存在手機，連上網路會自動接著轉"
        processing.segmentsTotal <= 0 -> "已存好 ${processing.segmentsSaved} 段"
        else -> {
            val current = (processing.segmentsDone + 1).coerceAtMost(processing.segmentsTotal)
            "第 $current／${processing.segmentsTotal} 段"
        }
    }
    HomeRaisedCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            BrandMonogram("會", 28)
            Meta("這場會議")
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.row))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            MissyMark(48.dp, MissyMood.Think)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RowText(headline)
                Meta(meta)
            }
            SecondaryPillButton(
                if (failure) "處理" else "查看",
                onClick = { actions.openProcessing(processing.recordingId) },
            )        }
    }
}

@Composable
private fun BundleCard(ui: T1Ui, actions: T1Actions) {
    val draft = ui.home.draft ?: return
    val shape = RoundedCornerShape(MissyRadii.hero)
    val items = draft.pendingOpen + draft.todoOpen + draft.letterCount
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .missyShadow(MissyShadowSite.NextMeetingCard, shape)
            .clip(shape)
            .background(MissyColors.raised)
            .padding(MissySpacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            BrandMonogram(draft.brandMonogram, 28)
            Meta(draft.brand ?: "會議")
            Spacer(Modifier.weight(1f))
            T1MoreIcon(onClick = { actions.notice("更多動作") }, description = "草稿卡更多動作")
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.row))
                .background(MissyColors.raised)
                .padding(vertical = MissySpacing.x4),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            T1Text("會後草稿好了", MissyType.titleCard)
            Body(draft.conclusion)
            Meta(
                metaLine(
                    listOf(
                        numberWithUnit(draft.letterCount, "封信稿"),
                        numberWithUnit(draft.todoOpen, "張待辦卡"),
                        numberWithUnit(draft.pendingOpen, "處待查"),
                    ),
                ),
            )
        }
        if (ui.homeExpanded) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.sunken),
            ) {
                BundleRow("待查 ${numberWithUnit(draft.pendingOpen, "處")}", "看還缺哪些資料", { actions.openDraft(DraftTab.Summary) })
                BundleRow("待辦 ${numberWithUnit(draft.todoOpen, "張")}", "逐張決定加入或稍後", { actions.openDraft(DraftTab.Todo) })
                BundleRow("信稿 ${numberWithUnit(draft.letterCount, "封")}", "核對後寄出", { actions.openDraft(DraftTab.Mail) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            if (ui.homeExpanded) {
                SecondaryPillButton("看全文", onClick = { actions.openDraft(DraftTab.Summary) })
            }
            PrimaryPillButton("逐項處理（${numberWithUnit(items, "項")}）", onClick = actions::openPager)
        }
        Row(Modifier.fillMaxWidth()) {
            SecondaryPillButton(
                if (ui.homeExpanded) "收起" else "展開明細",
                onClick = actions::toggleHomeExpand,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun BundleRow(title: String, meta: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            RowText(title)
            Meta(meta)
        }
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

@Composable
private fun HandledCard(draft: DraftCardView) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        DoneChip("已處理")
        RowText("${draft.brand ?: "這場"}都處理好了")
        Meta("待查、待辦與信稿都處理完了。")
    }
}

@Composable
private fun EmptyCard(actions: T1Actions) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        RowText("目前沒有要錄的會議")
        Meta("下一場會議開始前，這裡會出現錄音入口。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            RecordPillButton("開始錄音", onClick = { actions.startRecording() })
        }
    }
}

@Composable
private fun HomeRaisedCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.hero))
            .background(MissyColors.raised)
            .padding(MissySpacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        content = content,
    )
}

@Composable
private fun NotificationOverlay(onOpen: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MissyColors.scrim)
            .padding(horizontal = MissySpacing.x8, vertical = 36.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .padding(MissySpacing.x16),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                Box(
                    Modifier
                        .size(36.dp)
                        .background(MissyColors.missyTint, RoundedCornerShape(percent = 50)),
                    contentAlignment = Alignment.Center,
                ) { MissyMark(28.dp, MissyMood.Done) }
                Column(Modifier.weight(1f)) {
                    T1Text("Missy${NO_BREAK_SPACE}·${NO_BREAK_SPACE}現在", MissyType.micro)
                    T1Text("會後草稿好了", MissyType.titleRow)
                    Meta("點這裡查看")
                }
            }
            Spacer(Modifier.height(MissySpacing.x8))
            SecondaryPillButton("點這裡查看", onClick = onOpen, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun HomeSheets(ui: T1Ui, actions: T1Actions, onRequestMicrophone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    when (ui.sheet?.kind) {
        SheetKind.Consent -> MissyBottomSheet(title = "開始錄音前", onDismissRequest = { actions.dismissSheet() }) {
            Body("第一次錄音，先說清楚聲音會去哪裡。")
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.compactMin))
                    .background(MissyColors.sunken)
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                ConsentLine("原音完整檔只加密存在這支手機。")
                ConsentLine("散會後，聲音片段會加密送去轉逐字稿，轉完不留。")
                ConsentLine("逐字稿文字送到雲端整理摘要，整理完不留。")
                ConsentLine("原音 ${numberWithUnit(7, "天")}、逐字稿 ${numberWithUnit(30, "天")}後自動從手機清除；摘要、信稿和待辦會保留。")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                SecondaryPillButton("先不要", onClick = { actions.dismissSheet() })
                RecordPillButton("開始錄音", onClick = { actions.acceptConsent() })
            }
        }
        SheetKind.Storage -> MissyBottomSheet(title = "手機空間不太夠", onDismissRequest = { actions.dismissSheet() }) {
            Body("手機剩下的空間不多，這場可能錄不完。")
            Meta("空間用完時會自動停止，已錄的部分會保存。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                SecondaryPillButton("先清出空間", onClick = {
                    actions.dismissSheet()
                    runCatching {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
                    }
                })
                PrimaryPillButton("仍要開始", onClick = { actions.startRecordingAnyway() })
            }
        }
        else -> Unit
    }
}

@Composable
private fun ConsentLine(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Box(Modifier.size(18.dp).background(MissyColors.raised, RoundedCornerShape(percent = 50)))
        Body(text)
    }
}

@Composable
fun PagerScreen(ui: T1Ui, actions: T1Actions) {
    val draft = ui.draft
    val items = pagerItems(draft)
    val index = ui.pagerIndex ?: 0
    val session = remember(ui.stateId, draft?.draftId) { DraftSession(ui) }
    var reviewOpen by remember { mutableStateOf(ui.sheet?.kind == SheetKind.Review) }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "逐項處理",
                recording = false,
                onBack = actions::closePager,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                repeat(items.size) { i ->
                    Box(
                        Modifier
                            .weight(1f)
                            .height(4.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(if (i <= index) MissyColors.textPrimary else MissyColors.borderStrong),
                    )
                }
            }
            T1Text(
                if (index >= items.size) "完成" else "第 ${index + 1}／${items.size}${NO_BREAK_SPACE}件",
                MissyType.label,
                modifier = Modifier.fillMaxWidth().padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                textAlign = TextAlign.End,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = MissySpacing.x24),
            ) {
                when {
                    index >= items.size -> DonePager(actions)
                    items[index].kind == PagerKind.Pending -> PendingPagerCard(ui, items[index].id, session, actions)
                    items[index].kind == PagerKind.Todo -> TodoPagerCard(draft, items[index].id, ui.sync.online, actions)
                    else -> MailPagerCard(draft, { reviewOpen = true }, ui.sync.online, actions)
                }
            }
        }
        if (reviewOpen) {
            val letter = draft?.letters?.firstOrNull { it.channel == com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_EMAIL }
            if (letter != null) {
                ReviewSheet(
                    letter = letter,
                    stage = SendStage.Review,
                    revision = letter.revision,
                    onDismiss = { reviewOpen = false },
                    onConfirm = { actions.confirmSend() },
                )
            }
        }
    }
}

private data class PagerItem(val kind: PagerKind, val id: String)
private enum class PagerKind { Pending, Todo, Mail }

private fun pagerItems(draft: DraftView?): List<PagerItem> {
    if (draft == null) return emptyList()
    val pending = draft.pending.filter { it.status == com.toptomcruise.missy.v2.PendingStatus.PENDING_STATUS_OPEN }
        .map { PagerItem(PagerKind.Pending, it.id) }
    val todos = draft.todos.filter {
        it.state != com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED &&
            it.state != com.toptomcruise.missy.v2.TodoState.TODO_STATE_DISMISSED &&
            it.state != com.toptomcruise.missy.v2.TodoState.TODO_STATE_SNOOZED &&
            it.state != com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE
    }.map { PagerItem(PagerKind.Todo, it.id) }
    val letters = draft.letters.filter { it.channel == com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_EMAIL }
        .map { PagerItem(PagerKind.Mail, it.id) }
    return pending + todos + letters
}

@Composable
private fun DonePager(actions: T1Actions) {
    Column(
        Modifier.fillMaxWidth().padding(top = MissySpacing.x32),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
    ) {
        MissyMark(64.dp, MissyMood.Done)
        T1Text("這場都處理好了", MissyType.titleSection)
        PrimaryPillButton("回首頁", onClick = actions::closePager)
    }
}

@Composable
private fun PendingPagerCard(ui: T1Ui, pendingId: String, session: DraftSession, actions: T1Actions) {
    val pending = ui.draft?.pending?.firstOrNull { it.id == pendingId } ?: return
    PagerCardShell {
        T1Text(pending.label ?: "待查", MissyType.micro)
        T1Text(pending.sentence, MissyType.titleCard)
        PendingBlock(pending, pending.sentence, ui, session, actions, "pager")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            PrimaryPillButton("下一件", onClick = actions::nextPager)
        }
    }
}

@Composable
private fun TodoPagerCard(draft: DraftView?, todoId: String, online: Boolean, actions: T1Actions) {
    val current = draft ?: return
    val todo = current.todos.firstOrNull { it.id == todoId } ?: return
    PagerCardShell {
        T1Text("待辦", MissyType.micro)
        T1Text(todo.text, MissyType.titleCard)
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            TodoDue(todo, current.todoSync[todo.id] ?: MutationSyncView.Synced)
            todo.timecode?.let { TimecodeChip(it) {} }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
        ) { T1Text("「${todo.quote}」", MissyType.body, MissyColors.pen) }
        MutationSyncBlock(
            current.todoSync[todo.id] ?: MutationSyncView.Synced,
            actions,
            online = online,
            invalidInputText = "看不出是哪一天，換個說法再送。",
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("跳過這件", onClick = { actions.nextPager() })
            PrimaryPillButton("加入待辦", onClick = {
                if (actions.todo(todo.id, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_ADD) != null) {
                    actions.nextPager()
                }
            })
        }
    }
}

@Composable
private fun MailPagerCard(draft: DraftView?, onReview: () -> Unit, online: Boolean, actions: T1Actions) {
    val current = draft ?: return
    val letter = current.letters.firstOrNull { it.channel == com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_EMAIL } ?: return
    PagerCardShell {
        T1Text("信稿${NO_BREAK_SPACE}·${NO_BREAK_SPACE}Email", MissyType.micro)
        T1Text(letter.subject, MissyType.titleRow)
        Body(letter.paragraphs.getOrNull(1)?.text ?: letter.paragraphs.firstOrNull()?.text.orEmpty())
        letter.attachments.forEach { AttachmentChip(it, removable = false, onRemove = {}) }
        MutationSyncBlock(current.letterSync[letter.id] ?: MutationSyncView.Synced, actions, online = online)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("跳過這件", onClick = { actions.nextPager() })
            PrimaryPillButton("核對寄出", onClick = onReview)
        }
    }
}

@Composable
private fun PagerCardShell(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.hero)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.raised)
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        content = content,
    )
}
