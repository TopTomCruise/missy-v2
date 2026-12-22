package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.toptomcruise.missy.v2.R
import com.toptomcruise.missy.v2.data.domain.HomeRecordingRules
import com.toptomcruise.missy.v2.data.domain.HomeRecordingSlot
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.missySharedElement
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissyShadowSite
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySnackbarHost
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.missyShadow
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.designsystem.missyMillis
import com.toptomcruise.missy.v2.designsystem.showMissySnackbar
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    ui: T1Ui,
    actions: T1Actions,
    onOpenSettings: () -> Unit = {},
    onRequestMicrophone: () -> Unit = {},
) {
    val home = ui.home
    val drafts = home.drafts
    val receiptsToday = home.handledToday
    val receiptsEarlier = home.handledEarlier
    val snoozed = home.snoozedDrafts
    val snoozedWakeLabel = snoozed
        .minByOrNull { it.snoozedUntilMs ?: Long.MAX_VALUE }
        ?.snoozedUntilLabel
    // 展開狀態用 rememberSaveable：點進去再返回，清單長度與捲動位置要跟離開時一樣（票 #340）。
    var expanded by rememberSaveable {
        val target = ui.homeExpandDraftId
        mutableStateOf(if (target != null && drafts.any { it.draftId == target }) setOf(target) else emptySet())
    }
    LaunchedEffect(ui.homeExpandDraftId) {
        val target = ui.homeExpandDraftId ?: return@LaunchedEffect
        if (drafts.any { it.draftId == target }) expanded = expanded + target
        actions.consumeHomeDraftCardExpand()
    }
    var earlierOpen by rememberSaveable { mutableStateOf(false) }
    var snoozedOpen by rememberSaveable { mutableStateOf(false) }
    var dueOpen by rememberSaveable { mutableStateOf(false) }
    var moreFor by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(R.string.missy_snackbar_undo)
    fun snooze(draft: DraftCardView) {
        // 先寫本機設定、畫面 0ms 反應；4 秒內可按復原拿回來。
        actions.snoozeDraft(draft.draftId)
        scope.launch {
            val result = snackbar.showMissySnackbar(
                draftSnoozedMessage(home.nextSnoozeLabel),
                undoLabel = undoLabel,
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                actions.restoreDraft(draft.draftId)
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Sky()
        // 票 #269：沒有任何草稿或處理好的收據時不畫佔位的背景大字，避免空首頁留下灰塊。
        val ghostWord = when {
            drafts.isNotEmpty() -> drafts.size.toString()
            receiptsToday.isNotEmpty() || receiptsEarlier.isNotEmpty() -> "✓"
            else -> null
        }
        if (ghostWord != null) GhostWord(ghostWord)
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "下一步",
                recording = home.recording != null,
                onSettings = actions::openSettings,
                armed = ui.armed.enabled,
                onArmed = actions::openArmedPage,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = MissySpacing.x24),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
            ) {
                homeLine(home)?.let { OneLiner(it) }
                if (home.armedPrompt && home.recording == null && !ui.armed.enabled) ArmedPromptRow(actions)
                // 錄音入口固定在最上面：草稿、處理中、斷網都不會把它擠掉。
                RecordingSlot(ui, actions, onRequestMicrophone, onOpenSettings)
                if (home.processings.isNotEmpty()) {
                    HomeSection(title = "正在處理")
                    home.processings.forEach { processing ->
                        key(processing.recordingId) {
                            ProcessingHomeCard(processing, home.online, actions)
                        }
                    }
                }
                // 今天到期（含更早還沒處理的）：錄音入口與處理中之後、草稿之前。
                if (home.loaded && home.dueTodos.isNotEmpty()) {
                    if (home.notificationDenied) NotificationOffCard(onOpenSettings)
                    val hasToday = home.dueTodos.any { it.today }
                    val hasOverdue = home.dueTodos.any { !it.today }
                    HomeSection(
                        title = when {
                            hasToday && hasOverdue -> "到期"
                            hasToday -> "今天到期"
                            else -> "還沒處理"
                        },
                        meta = numberWithUnit(home.dueTodos.size, "件"),
                    )
                    home.dueTodos.take(DUE_HOME_LIMIT).forEach { due ->
                        key("due:${due.todoId}") { HomeDueRow(due, actions) }
                    }
                    val rest = home.dueTodos.drop(DUE_HOME_LIMIT)
                    if (rest.isNotEmpty()) {
                        GroupRow(
                            title = "還有 ${numberWithUnit(rest.size, "件")}",
                            open = dueOpen,
                            onClick = { dueOpen = !dueOpen },
                        )
                        if (dueOpen) {
                            rest.forEach { due ->
                                key("due-more:${due.todoId}") { HomeDueRow(due, actions) }
                            }
                        }
                    }
                }
                val draftsTitle = when {
                    drafts.isEmpty() -> "今天的草稿"
                    drafts.all { it.startedToday } -> "今天的草稿（${drafts.size}）"
                    else -> "待處理的草稿（${drafts.size}）"
                }
                HomeSection(title = draftsTitle)
                receiptsToday.forEach { draft ->
                    key("receipt:${draft.draftId}") { ReceiptRow(draft, actions) }
                }
                if (receiptsEarlier.isNotEmpty()) {
                    GroupRow(
                        title = "之前處理好的 ${numberWithUnit(receiptsEarlier.size, "場")}",
                        open = earlierOpen,
                        onClick = { earlierOpen = !earlierOpen },
                    )
                    if (earlierOpen) {
                        receiptsEarlier.forEach { draft ->
                            key("earlier:${draft.draftId}") { ReceiptRow(draft, actions) }
                        }
                    }
                }
                if (drafts.isNotEmpty()) {
                    // 換頁共享字標只綁一張卡：要開的草稿那一張；底部導覽開品牌時用最上面那一張。
                    val sharedDraftId = ui.draft?.draftId?.takeIf { id -> drafts.any { it.draftId == id } }
                        ?: drafts.firstOrNull()?.draftId
                    // 進品牌頁才和品牌頁同 key；進草稿頁改用不相干的 key，兩頁各有自己的字標。
                    val sharedMonoKey = if (ui.screen == T1Screen.Draft) {
                        "home-mono:${sharedDraftId.orEmpty()}"
                    } else {
                        "brand-monogram"
                    }
                    drafts.forEach { draft ->
                        key(draft.draftId) {
                            HomeDraftCard(
                                draft = draft,
                                expanded = draft.draftId in expanded,
                                onToggle = {
                                    expanded = if (draft.draftId in expanded) expanded - draft.draftId else expanded + draft.draftId
                                },
                                onSnooze = { snooze(draft) },
                                onMore = { moreFor = draft.draftId },
                                actions = actions,
                                sharedMonogramKey = if (draft.draftId == sharedDraftId) sharedMonoKey else null,
                            )
                        }
                    }
                }
                if (snoozed.isNotEmpty()) {
                    GroupRow(
                        title = "稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${numberWithUnit(snoozed.size, "場")}",
                        meta = when {
                            snoozedWakeLabel == null -> null
                            snoozed.size > 1 -> "最早 $snoozedWakeLabel"
                            else -> snoozedWakeLabel
                        },
                        open = snoozedOpen,
                        onClick = { snoozedOpen = !snoozedOpen },
                    )
                    if (snoozedOpen) {
                        snoozed.forEach { draft ->
                            key("snoozed:${draft.draftId}") {
                                SnoozedDraftRow(draft, onRestore = { actions.restoreDraft(draft.draftId) })
                            }
                        }
                    }
                }
                if (drafts.isEmpty() && receiptsToday.isEmpty() && receiptsEarlier.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(MissyRadii.row))
                            .background(MissyColors.raisedGlass)
                            .padding(MissySpacing.x16),
                    ) {
                        Meta(if (snoozed.isEmpty()) "今天還沒有草稿。" else "草稿都先收起來了。")
                    }
                }
                if (home.skippedCount > 0) SkipEntryRow(home.skippedCount, actions::openSkippedCalls)
            }
            BottomNav(onBrands = actions::openBrands)
        }
        MissySnackbarHost(snackbar, aboveBottomNav = true)
        moreFor?.let { id ->
            val draft = (drafts + snoozed + receiptsToday + receiptsEarlier).firstOrNull { it.draftId == id }
            if (draft != null) {
                MissyBottomSheet(
                    title = "更多動作",
                    onDismissRequest = { moreFor = null },
                    actions = {
                        SecondaryPillButton("取消", onClick = { moreFor = null })
                    },
                ) {
                    HomeSheetRow("看全文", "打開這場的摘要") {
                        moreFor = null
                        actions.openDraftById(draft.draftId, DraftTab.Summary)
                    }
                    HomeSheetRow(
                        if (draft.draftId in expanded) "收起明細" else "展開明細",
                        "留在這頁看結論與數量",
                    ) {
                        moreFor = null
                        expanded = if (draft.draftId in expanded) expanded - draft.draftId else expanded + draft.draftId
                    }
                    HomeSheetRow("逐項處理", "一項一項處理待查、待辦與信稿") {
                        moreFor = null
                        actions.openPagerById(draft.draftId)
                    }
                    HomeSheetRow("稍後", "${home.nextSnoozeLabel} 再回來") {
                        moreFor = null
                        snooze(draft)
                    }
                    if (draft.callDraft) {
                        HomeSheetRow("這是私人通話", "草稿與逐字稿會刪掉") {
                            moreFor = null
                            actions.askCallPrivate(draft.draftId)
                        }
                    }
                }
            }
        }
        if (ui.notificationVisible) {
            NotificationOverlay(onOpen = { actions.openDraft(DraftTab.Summary); actions.dismissNotification() })
        }
        HomeSheets(ui, actions, onRequestMicrophone)
    }
}

/** A1：未啟用且今天還有沒開始的行程；360dp、130% 字級也維持一行。 */
@Composable
private fun ArmedPromptRow(actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.row)
    Row(Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight).border(MissyBorders.glass, MissyColors.borderSubtle, shape).background(MissyColors.raised, shape)
        .padding(start = MissySpacing.x16, end = MissySpacing.x8, top = MissySpacing.x4, bottom = MissySpacing.x4).testTag("home-armed-prompt"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        T1Text("今天有行程要勾選", MissyType.body, modifier = Modifier.weight(1f).testTag("home-armed-prompt-text"), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        SmallPillButton("啟用待錄", onClick = actions::enableArmed, modifier = Modifier.testTag("home-armed-enable"))
    }
}

/** 卡片上方只說其他真的狀態；下一場由卡片自己呈現，不再重複一句「會議要開始了」或假裝沒有會議。 */
private fun homeLine(home: HomeView): String? = when {
    !home.loaded -> "正在讀取首頁…"
    !home.signedIn -> "先登入才能開始錄音"
    // 過期不是登出：資料照讀照改，只是送不出去；一句話說清楚重新登入就會接著送。
    home.expired -> "登入過期了，重新登入就會接著送"
    home.microphoneDenied -> "要先開麥克風才能錄"
    home.recording != null -> "正在錄音"
    home.interrupted != null -> "上一場錄音中斷了"
    home.processings.any { it.detail == ProcessingPhases.EmptyTranscript } -> "這場錄音沒有聽到說話"
    home.processings.isNotEmpty() -> "我在整理這場會議"
    home.drafts.isNotEmpty() -> "今天有 ${numberWithUnit(home.drafts.size, "場")}草稿要處理"
    home.dueTodos.any { it.today } -> "今天有 ${numberWithUnit(home.dueTodos.count { it.today }, "件")}到期。"
    home.handledToday.isNotEmpty() || home.handledEarlier.isNotEmpty() -> "今天的草稿都處理好了"
    else -> null
}

/** 首頁最多先放五件，其餘收進「還有 N 件」原地展開。 */
private const val DUE_HOME_LIMIT = 5

@Composable
private fun RecordingSlot(
    ui: T1Ui,
    actions: T1Actions,
    onRequestMicrophone: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val home = ui.home
    // 資料層說「現在是哪一種槽」，畫面只負責長出對應的入口；不在這裡另寫一套判斷。
    when (HomeRecordingRules.slot(
        loaded = home.loaded,
        signedIn = home.signedIn,
        microphoneDenied = home.microphoneDenied || home.recording?.error != null,
        recording = home.recording != null,
        interrupted = home.interrupted != null,
    )) {
        HomeRecordingSlot.Loading -> LoadingHomeCard()
        HomeRecordingSlot.SignedOut ->
            if (home.nextEvent is HomeNextEvent.Present) NextMeetingCard(ui, home, home.nextEvent, actions, onRequestMicrophone) else LoginCard(ui, actions)
        HomeRecordingSlot.MicrophoneDenied -> MicFixCard(ui, actions, onOpenSettings)
        HomeRecordingSlot.Recording -> RecordingHomeCard(ui, home, actions)
        HomeRecordingSlot.Interrupted -> InterruptedCard(ui, actions)
        HomeRecordingSlot.Start -> when (val next = home.nextEvent) {
            is HomeNextEvent.Present -> NextMeetingCard(ui, home, next, actions, onRequestMicrophone)
            HomeNextEvent.None -> NoneNextSection(ui, home, actions, onRequestMicrophone)
            HomeNextEvent.Absent -> ManualRecordSection(ui, home, actions, onRequestMicrophone)
            HomeNextEvent.Loading -> LoadingHomeCard()
        }
    }
}

/** C2：今天真的沒有下一場了（一句話，不留空卡），下面仍保留手動錄音入口。 */
@Composable
private fun NoneNextSection(ui: T1Ui, home: HomeView, actions: T1Actions, onRequestMicrophone: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
        T1Text(
            "今天沒有下一場了。",
            MissyType.body,
            modifier = Modifier.padding(horizontal = MissySpacing.x4).testTag("home-next-none"),
        )
        ManualRecordRow(home, actions, onRequestMicrophone)
        if (home.expired) LoginAction(ui, actions, primary = false)
    }
}

/** C3：沒有行事曆權限／沒勾行事曆／沒有可用快照：不寫今天沒有，只留手動錄音與過期登入入口。 */
@Composable
private fun ManualRecordSection(ui: T1Ui, home: HomeView, actions: T1Actions, onRequestMicrophone: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
        ManualRecordRow(home, actions, onRequestMicrophone)
        if (home.expired) LoginAction(ui, actions, primary = false)
    }
}

/**
 * 票 #186：行事曆沒有下一場（C2/C3）時仍留著的手動錄音入口。
 * 非實心、整列 ≥56dp、列尾 ›，點下去走既有錄音流程。
 */
@Composable
private fun ManualRecordRow(home: HomeView, actions: T1Actions, onRequestMicrophone: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.raisedGlass)
            .clickable(role = Role.Button) {
                if (home.microphoneDenied) onRequestMicrophone() else actions.startRecording()
            }
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
            .testTag("home-manual-record"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        RowText("現在錄一場", modifier = Modifier.weight(1f))
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MissyColors.iconMuted,
        )
    }
}

@Composable
private fun LoadingHomeCard() {
    HomeRaisedCard {
        RowText("正在讀取首頁…")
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
private fun HomeSection(title: String, meta: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(title, MissyType.titleSection, modifier = Modifier.weight(1f))
        meta?.let { Meta(it) }
    }
}

private data class DraftPreview(val title: String, val meta: String)

/** 每場草稿一張卡：點卡身或右下箭頭展開、收合時露細項第一行淡出預覽；左滑或「稍後」收起。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeDraftCard(
    draft: DraftCardView,
    expanded: Boolean,
    onToggle: () -> Unit,
    onSnooze: () -> Unit,
    onMore: () -> Unit,
    actions: T1Actions,
    sharedMonogramKey: String? = null,
) {
    val items = com.toptomcruise.missy.v2.data.domain.HomeDraftRules.actionableItemCount(
        pendingOpen = draft.pendingOpen,
        todoOpen = draft.todoOpen,
        emailLetterCount = draft.letterCount,
    )
    val pendingTitle = "待查 ${numberWithUnit(draft.pendingOpen, "處")}"
    val todoTitle = "待辦 ${numberWithUnit(draft.todoOpen, "張")}"
    val letterTitle = "信稿 ${numberWithUnit(draft.letterCount, "封")}"
    val preview = when {
        draft.pendingOpen > 0 -> DraftPreview(pendingTitle, "補一句就好")
        draft.todoOpen > 0 -> DraftPreview(todoTitle, "加入後就在待辦清單")
        draft.letterCount > 0 -> DraftPreview(letterTitle, "打開看信稿")
        else -> DraftPreview("看全文", "打開這場的摘要")
    }
    val reduced = LocalMissyReducedMotion.current
    SwipeCard(
        leftLabel = "稍後",
        onLeft = onSnooze,
        corner = MissyRadii.hero,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.hero))
                .background(MissyColors.raised)
                .padding(MissySpacing.draftCardPadding),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = if (expanded) "收起明細" else "展開明細",
                            onClick = onToggle,
                        )
                        .semantics {
                            contentDescription = if (expanded) "收起明細" else "展開明細"
                            stateDescription = if (expanded) "已展開" else "已收合"
                        },
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        BrandMonogram(
                            draft.brandMonogram,
                            28,
                            modifier = if (sharedMonogramKey != null) {
                                Modifier.missySharedElement(sharedMonogramKey, "shared-brand-monogram")
                            } else {
                                Modifier
                            },
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Meta(draft.startedLabel.ifBlank { "這場會議" }, color = MissyColors.textPrimary)
                            T1Text(if (draft.callLabel != null) "通話草稿好了" else "會後草稿好了", MissyType.titleCard)
                            if (draft.meetingTitle != null) {
                                T1Text(
                                    draft.meetingTitle,
                                    MissyType.titleRow,
                                    modifier = Modifier
                                        .padding(top = MissySpacing.x4)
                                        .testTag("draft-meeting-title"),
                                )
                            } else {
                                draft.callLabel?.let { label ->
                                    CallIdentityLine(label, Modifier.padding(top = MissySpacing.x4))
                                }
                            }
                            if (draft.personalCall) {
                                SuspectedPrivateChip(Modifier.padding(top = MissySpacing.x4))
                            }
                        }
                    }
                    Body(draft.conclusion)
                    DraftCounts(draft)
                }
                T1MoreIcon(onClick = onMore, description = "草稿卡更多動作")
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
            MissyFoldContainer(expanded = expanded) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(concentricRadius(MissyRadii.hero, MissySpacing.draftCardPadding)))
                        .background(MissyColors.sunken),
                ) {
                    BundleRow("看全文", "打開這場的摘要") {
                        actions.openDraftById(draft.draftId, DraftTab.Summary)
                    }
                    if (draft.pendingOpen > 0) {
                        BundleRow(pendingTitle, "補一句就好") {
                            actions.openDraftById(draft.draftId, DraftTab.Summary)
                        }
                    }
                    if (draft.todoOpen > 0) {
                        BundleRow(todoTitle, "加入後就在待辦清單") {
                            actions.openDraftById(draft.draftId, DraftTab.Todo)
                        }
                    }
                    if (draft.letterCount > 0) {
                        BundleRow(letterTitle, "打開看信稿") {
                            actions.openDraftById(draft.draftId, DraftTab.Mail)
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = !expanded,
                enter = fadeIn(tween(missyMillis(MissyMotion.FOLD_EXIT_MILLIS, reduced), easing = MissyMotion.Easing)),
                exit = fadeOut(tween(missyMillis(120, reduced))),
            ) {
                DraftPeek(preview)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                verticalAlignment = Alignment.Bottom,
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SecondaryPillButton("稍後", onClick = onSnooze)
                    if (items > 0) {
                        SecondaryPillButton("逐項處理（${numberWithUnit(items, "項")}）", onClick = {
                            actions.openPagerById(draft.draftId)
                        })
                    }
                }
                DraftExpandArrow(expanded = expanded, onClick = onToggle)
            }
        }
    }
}

/** 草稿卡右下 48dp 圓形展開箭頭：展開轉 180°（200ms；移除動畫直接到位）。 */
@Composable
private fun DraftExpandArrow(expanded: Boolean, onClick: () -> Unit) {
    val reduced = LocalMissyReducedMotion.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) snap() else tween(MissyMotion.EXPAND_MILLIS, easing = MissyMotion.Easing),
        label = "draftExpandArrow",
    )
    Box(
        modifier = Modifier
            .size(MissySizes.minTouch)
            .testTag("draft-expand-arrow")
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = if (expanded) "收合草稿細項" else "展開草稿細項",
                onClick = onClick,
            )
            .semantics {
                contentDescription = if (expanded) "收合草稿細項" else "展開草稿細項"
                stateDescription = if (expanded) "箭頭向上" else "箭頭向下"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MissyColors.raised)
                .border(MissyBorders.emphasis, MissyColors.borderStrong, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = MissyColors.textPrimary,
                modifier = Modifier.size(22.dp).graphicsLayer { rotationZ = rotation },
            )
        }
    }
}

/** 收合時露出的細項第一行預覽：下方 70% 淡出遮罩、不可點、對無障礙隱藏。 */
@Composable
private fun DraftPeek(preview: DraftPreview) {
    Box(Modifier.fillMaxWidth().height(36.dp).testTag("draft-peek")) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clipToBounds()
                .clearAndSetSemantics {}
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to MissyColors.raised,
                            0.30f to MissyColors.raised,
                            1f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .wrapContentHeight(align = Alignment.Top, unbounded = true)
                    .padding(top = 2.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text(preview.title, MissyType.titleRow)
                    Meta(preview.meta)
                }
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MissyColors.iconMuted,
                )
            }
        }
    }
}

@Composable
private fun ReceiptRow(draft: DraftCardView, actions: T1Actions) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.doneTint)
            .clickable(role = Role.Button) { actions.openDraftById(draft.draftId, DraftTab.Summary) }
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RowText(draft.conclusion)
            Meta(metaLine(listOf(draft.startedLabel, "已處理")))
            Meta(
                if (draft.letterCount > 0) {
                    "還有 ${numberWithUnit(draft.letterCount, "封信稿")}沒寄"
                } else {
                    "待查與待辦都處理完了"
                },
            )
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

/** 一件一列：品牌字標、待辦文字、日期標籤、列尾 `›`；整列開到那一件。 */
@Composable
private fun HomeDueRow(due: HomeDueView, actions: T1Actions) {
    DueListRow(
        title = due.text,
        onClick = { actions.openTodoById(due.todoId) },
        modifier = Modifier.testTag("home-due:${due.todoId}"),
        monogram = "會",
        dateLabel = due.dateLabel,
        notSent = due.notSent,
    )
}

/** 通知沒開：只說現況與一顆去系統設定的按鈕，不責怪；清單仍在下面。 */
@Composable
private fun NotificationOffCard(onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("通知沒開", MissyType.titleRow)
        Meta("今天到期的事還是會出現在首頁。")
        SecondaryPillButton("去開啟通知", onClick = onOpenSettings)
    }
}

@Composable
private fun GroupRow(title: String, meta: String? = null, open: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.raisedGlass)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(title, MissyType.titleRow, modifier = Modifier.weight(1f))
        meta?.let { Meta(it) }
        Icon(
            if (open) Icons.Rounded.KeyboardArrowDown else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MissyColors.iconMuted,
        )
    }
}

@Composable
private fun SnoozedDraftRow(draft: DraftCardView, onRestore: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.raised)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Meta(draft.startedLabel.ifBlank { "這場會議" }, color = MissyColors.textPrimary)
                T1Text(draft.conclusion, MissyType.titleRow)
            }
            SecondaryPillButton("拿回來", onClick = onRestore)
        }
        DraftCounts(draft)
        draft.snoozedUntilLabel?.let { Meta("$it 再出現") }
    }
}

@Composable
private fun HomeSheetRow(title: String, meta: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            RowText(title)
            Meta(meta)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

/** 只有待查要長出 highlighter 色與 700 字重；0 處時不強調。 */
@Composable
private fun DraftCounts(draft: DraftCardView) {
    Text(
        text = draftCountsText(draft),
        style = MissyType.meta,
        color = MissyColors.textSecondary,
        modifier = Modifier.testTag("draft-counts:${draft.draftId}"),
    )
}

private fun draftCountsText(draft: DraftCardView) = buildAnnotatedString {
    val plain = listOf(
        draft.letterCount.takeIf { it > 0 }?.let { numberWithUnit(it, "封信稿") },
        draft.todoOpen.takeIf { it > 0 }?.let { numberWithUnit(it, "張待辦卡") },
    ).filterNotNull()
    plain.forEachIndexed { index, part ->
        if (index > 0) append("${NO_BREAK_SPACE}·${NO_BREAK_SPACE}")
        append(noOrphan(part))
    }
    if (draft.pendingOpen > 0) {
        if (plain.isNotEmpty()) append("${NO_BREAK_SPACE}·${NO_BREAK_SPACE}")
        withStyle(SpanStyle(color = MissyColors.highlighterText, fontWeight = FontWeight.Bold)) {
            append(noOrphan(numberWithUnit(draft.pendingOpen, "處待查")))
        }
    }
    if (plain.isEmpty() && draft.pendingOpen == 0) append("沒有待處理的項目")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NextMeetingCard(
    ui: T1Ui,
    home: HomeView,
    event: HomeNextEvent.Present,
    actions: T1Actions,
    onRequestMicrophone: () -> Unit,
) {
    val shape = RoundedCornerShape(MissyRadii.hero)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .missyShadow(MissyShadowSite.NextMeetingCard, shape)
            .clip(shape)
            .background(MissyColors.raised)
            .then(
                if (event.updated) {
                    Modifier.border(MissyBorders.emphasis, MissyColors.textPrimary, shape)
                } else {
                    Modifier
                },
            )
            .padding(MissySpacing.cardPadding)
            .testTag(if (event.updated) "home-next-card:updated" else "home-next-card"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            T1Text("下一場", MissyType.label, MissyColors.nowText)
            T1Text(event.countdownLabel, MissyType.label, MissyColors.nowText)
        }
        T1Text(event.title, MissyType.titleCard)
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text(event.timeLabel, MissyType.titleSection)
            Chip(event.calendarName, MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.DateRange)
            if (event.updated) {
                Chip("已更新", MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.Check)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            if (!home.signedIn) {
                LoginAction(ui, actions)
            } else {
                RecordPillButton(
                    "開始錄音",
                    onClick = { actions.startRecordingForOccurrence(event.occurrenceKey) },
                )
            }
        }
        // 過期時登入入口就在錄音卡上：錄音照樣可以開始，登回來就接著送。
        if (home.expired) LoginAction(ui, actions, primary = false)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clip(RoundedCornerShape(concentricRadius(MissyRadii.hero, MissySpacing.cardPadding)))
                .clickable(role = Role.Button) {
                    if (home.microphoneDenied) onRequestMicrophone() else actions.startRecording()
                }
                .padding(horizontal = MissySpacing.x8)
                .testTag("home-next-manual"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
            RowText("不在行事曆上？現在錄一場")
        }
    }
}

/**
 * 登入按鈕。過期時錄音卡上已經有一顆實心主鈕（開始錄音／回到錄音），
 * 所以那一種情況用次要樣式，畫面只留一顆實心主鈕（DESIGN.md §1）。
 */
@Composable
private fun LoginAction(ui: T1Ui, actions: T1Actions, primary: Boolean = true) {
    val text = if (ui.login.signingIn) "登入中…" else "用 Google 登入"
    val enabled = !ui.login.signingIn && ui.login.canSignIn
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            if (primary) {
                PrimaryPillButton(text = text, onClick = actions::signInWithGoogle, enabled = enabled)
            } else {
                SecondaryPillButton(text = text, onClick = actions::signInWithGoogle, enabled = enabled)
            }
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
        LoginAction(ui, actions)
    }
}

@Composable
private fun MicFixCard(ui: T1Ui, actions: T1Actions, onOpenSettings: () -> Unit) {
    val home = ui.home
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
        (home.nextEvent as? HomeNextEvent.Present)?.let { next ->
            Meta(metaLine(listOf(next.title, next.timeLabel)), color = MissyColors.textPrimary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SecondaryPillButton("去開啟麥克風", onClick = onOpenSettings)
        }
        // 過期時一樣看得到登入入口：這一張卡沒有實心主鈕，登入用次要樣式（同過期首頁）。
        if (home.expired) LoginAction(ui, actions, primary = false)
    }
}

@Composable
private fun RecordingHomeCard(ui: T1Ui, home: HomeView, actions: T1Actions) {
    val recording = home.recording ?: return
    HomeRaisedCard {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            MissyMark(48.dp, MissyMood.Listen)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RowText("錄音中")
                Meta(
                    metaLine(
                        listOf(
                            recording.startedLabel,
                            "已錄${NO_BREAK_SPACE}${recording.elapsedLabel}",
                            "已存${NO_BREAK_SPACE}${numberWithUnit(recording.segmentsSaved, "段")}",
                        ),
                    ),
                )
                Meta("已加密存在這支手機。")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("停止", onClick = actions::openStopConfirm)
            RecordPillButton("回到錄音", onClick = actions::openRecording)
        }
        // 錄音中一樣看得到「用 Google 登入」：錄音不會被打斷，登回來再補傳。
        if (home.expired) LoginAction(ui, actions, primary = false)
    }
}

@Composable
private fun InterruptedCard(ui: T1Ui, actions: T1Actions) {
    val home = ui.home
    val interrupted = home.interrupted!!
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
        // 過期時一樣看得到登入入口；這張卡已經有「接著錄」那顆實心主鈕，登入用次要樣式。
        if (home.expired) LoginAction(ui, actions, primary = false)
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
        processing.phase == ProcessingPhases.Judging -> "正在判斷"
        else -> "正在轉逐字稿"
    }
    // 票 #339：判斷中只有第 1 段送出去，也還沒有可以點進去看的東西。
    val judging = processing.phase == ProcessingPhases.Judging && online && !failed
    val meta = when {
        empty -> "沒有產生摘要、信稿與待辦"
        failed -> "第 ${processing.failedSegments.first() + 1} 段"
        processing.phase == ProcessingPhases.Quota -> "逐字稿已存好，明天 00:00 後會自動整理"
        processing.phase == ProcessingPhases.Failed -> "逐字稿已存好"
        processing.phase == ProcessingPhases.Drafting -> "逐字稿好了，雲端整理中"
        processing.phase == ProcessingPhases.Ready -> "草稿好了"
        !online -> "聲音都安全存在手機，連上網路會自動接著轉"
        judging -> "第 1／${processing.segmentsTotal} 段"
        processing.segmentsTotal <= 0 -> "已存好 ${processing.segmentsSaved} 段"
        else -> {
            val current = (processing.segmentsDone + 1).coerceAtMost(processing.segmentsTotal)
            "第 $current／${processing.segmentsTotal} 段"
        }
    }
    HomeRaisedCard {
        if (processing.meetingTitle != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(MissyColors.sunken),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.DateRange,
                        contentDescription = null,
                        tint = MissyColors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    T1Text(processing.meetingTitle, MissyType.titleRow, modifier = Modifier.testTag("processing-meeting-title"))
                    Meta(processing.startedLabel.ifBlank { "這場會議" })
                }
            }
        } else if (processing.callLabel != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(MissyColors.sunken),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Rounded.Phone,
                        contentDescription = null,
                        tint = MissyColors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    CallIdentityLine(processing.callLabel)
                    Meta(processing.startedLabel.ifBlank { "這場通話" })
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                BrandMonogram("會", 28)
                Meta(processing.startedLabel.ifBlank { "這場會議" })
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(concentricRadius(MissyRadii.hero, MissySpacing.cardPadding)))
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
            if (!judging) {
                SecondaryPillButton(
                    if (failure) "處理" else "查看",
                    onClick = { actions.openProcessing(processing.recordingId) },
                )
            }
        }
        val showProgress = processing.segmentsTotal > 0 &&
            !empty &&
            processing.phase != ProcessingPhases.Drafting &&
            processing.phase != ProcessingPhases.Ready
        if (showProgress) {
            ProcessingProgressBar(
                if (judging) {
                    processing.copy(
                        segmentStates = List(processing.segmentsTotal) {
                            if (it == 0) ProcessingCoordinator.PHASE_UPLOADING else ProcessingCoordinator.PHASE_LOCAL
                        },
                    )
                } else {
                    processing
                },
            )
        }
    }
}

/** 真實段數的進度條：每格照該段狀態畫，不從完成總數推算。 */
@Composable
private fun ProcessingProgressBar(processing: ProcessingView) {
    val total = processing.segmentsTotal.coerceAtLeast(0)
    val states = processing.segmentStates
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(total) { index ->
            val state = states.getOrNull(index)
            val isFailed = state == ProcessingCoordinator.PHASE_FAILED
            val draft = RoundedCornerShape(percent = 50)
            val background = when (state) {
                ProcessingCoordinator.PHASE_TRANSCRIBED -> MissyColors.textPrimary
                ProcessingCoordinator.PHASE_FAILED -> MissyColors.highlighter
                ProcessingCoordinator.PHASE_UPLOADING -> MissyColors.missy
                else -> MissyColors.borderStrong
            }
            Box(
                Modifier
                    .weight(1f)
                    .height(8.dp)
                    .clip(draft)
                    .background(background)
                    .then(
                        if (isFailed) {
                            Modifier.border(MissyBorders.emphasis, MissyColors.highlighterText, draft)
                        } else {
                            Modifier
                        },
                    )
                    .testTag("processing-progress:${processing.recordingId}:$index"),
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
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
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
                }
            }
            Spacer(Modifier.height(MissySpacing.x8))
            SecondaryPillButton("看草稿", onClick = onOpen, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun HomeSheets(ui: T1Ui, actions: T1Actions, onRequestMicrophone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    when (ui.sheet?.kind) {
        SheetKind.Storage -> MissyBottomSheet(
            title = "手機空間不太夠",
            onDismissRequest = { actions.dismissSheet() },
            actions = {
                SecondaryPillButton("先清出空間", onClick = {
                    actions.dismissSheet()
                    runCatching {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
                    }
                })
                PrimaryPillButton("仍要開始", onClick = {
                    val requestId = ui.sheet?.pendingRequestId
                    if (requestId != null) actions.startRecordingAnyway(requestId) else actions.startRecordingAnyway()
                })
            },
        ) {
            Body("手機剩下的空間不多，這場可能錄不完。")
            Meta("空間用完會自動停止，已錄的部分會保存。")
        }
        else -> Unit
    }
}


