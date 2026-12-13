package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.toptomcruise.missy.v2.data.domain.HomeRecordingRules
import com.toptomcruise.missy.v2.data.domain.HomeRecordingSlot
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissyShadowSite
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySnackbarHost
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.missyShadow
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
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
    var expanded by remember { mutableStateOf(if (ui.homeExpanded) drafts.map { it.draftId }.toSet() else emptySet<String>()) }
    var earlierOpen by remember { mutableStateOf(false) }
    var snoozedOpen by remember { mutableStateOf(false) }
    var moreFor by remember { mutableStateOf<String?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun snooze(draft: DraftCardView) {
        // 先寫本機設定、畫面 0ms 反應；4 秒內可按復原拿回來。
        actions.snoozeDraft(draft.draftId)
        scope.launch {
            val result = snackbar.showMissySnackbar(
                "已稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${home.nextSnoozeLabel} 再出現",
                undoLabel = "復原",
            )
            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                actions.restoreDraft(draft.draftId)
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Sky()
        GhostWord(if (drafts.isNotEmpty()) drafts.size.toString() else if (receiptsToday.isNotEmpty() || receiptsEarlier.isNotEmpty()) "✓" else "1")
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "下一步",
                recording = home.recording != null,
                onSettings = onOpenSettings,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
            ) {
                OneLiner(homeLine(home))
                // 錄音入口固定在最上面：草稿、處理中、斷網都不會把它擠掉。
                RecordingSlot(ui, actions, onRequestMicrophone, onOpenSettings)
                if (home.processings.isNotEmpty()) {
                    HomeSection(title = "正在處理", meta = "不用等")
                    home.processings.forEach { processing ->
                        key(processing.recordingId) {
                            ProcessingHomeCard(processing, home.online, actions)
                        }
                    }
                }
                val draftsTitle = when {
                    drafts.isEmpty() -> "今天的草稿"
                    drafts.all { it.startedToday } -> "今天的草稿（${drafts.size}）"
                    else -> "待處理的草稿（${drafts.size}）"
                }
                HomeSection(title = draftsTitle, meta = if (drafts.isNotEmpty()) "處理完就收掉" else null)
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
                        Meta(if (snoozed.isEmpty()) "今天還沒有草稿。散會後會出現在這裡。" else "草稿都先收起來了。")
                    }
                }
            }
        }
        Box(Modifier.align(Alignment.BottomCenter)) { BottomNav() }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = MissySpacing.x12, vertical = 92.dp),
        ) { MissySnackbarHost(snackbar) }
        moreFor?.let { id ->
            val draft = (drafts + snoozed + receiptsToday + receiptsEarlier).firstOrNull { it.draftId == id }
            if (draft != null) {
                MissyBottomSheet(title = "更多動作", onDismissRequest = { moreFor = null }) {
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
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SecondaryPillButton("取消", onClick = { moreFor = null })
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

private fun homeLine(home: HomeView): String = when {
    !home.loaded -> "正在讀取首頁…"
    !home.signedIn -> "先登入才能開始錄音"
    home.microphoneDenied -> "要先開麥克風才能錄"
    home.recording != null -> "正在錄音"
    home.interrupted != null -> "上一場錄音中斷了"
    home.processings.any { it.detail == ProcessingPhases.EmptyTranscript } -> "這場錄音沒有聽到說話"
    home.processings.isNotEmpty() -> "我在整理這場會議"
    home.drafts.isNotEmpty() -> "今天有 ${numberWithUnit(home.drafts.size, "場")}草稿要處理"
    home.handledToday.isNotEmpty() || home.handledEarlier.isNotEmpty() -> "今天的草稿都處理好了"
    home.meetingTitle != null -> "會議要開始了"
    else -> "目前沒有要錄的會議"
}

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
            if (home.meetingTitle != null) NextMeetingCard(ui, home, actions, onRequestMicrophone) else LoginCard(ui, actions)
        HomeRecordingSlot.MicrophoneDenied -> MicFixCard(home, actions, onOpenSettings)
        HomeRecordingSlot.Recording -> RecordingHomeCard(home, actions)
        HomeRecordingSlot.Interrupted -> InterruptedCard(home.interrupted!!, actions)
        HomeRecordingSlot.Start -> NextMeetingCard(ui, home, actions, onRequestMicrophone)
    }
}

@Composable
private fun LoadingHomeCard() {
    HomeRaisedCard {
        RowText("正在讀取首頁…")
        Meta("先確認有沒有上一場還沒結束的錄音。")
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

/** 每場草稿一張卡：點卡身展開、左滑或「稍後」收起、卡片按鈕都對到這張的 draft_id。 */
@Composable
private fun HomeDraftCard(
    draft: DraftCardView,
    expanded: Boolean,
    onToggle: () -> Unit,
    onSnooze: () -> Unit,
    onMore: () -> Unit,
    actions: T1Actions,
) {
    val items = draft.pendingOpen + draft.todoOpen + draft.letterCount
    SwipeCard(
        leftLabel = "稍後",
        onLeft = onSnooze,
        onLongPress = onMore,
        corner = MissyRadii.hero,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.hero))
                .background(MissyColors.raised)
                .animateContentSize(animationSpec = tween(200))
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
                        .semantics { contentDescription = if (expanded) "收起明細" else "展開明細" },
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        BrandMonogram(draft.brandMonogram, 28)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Meta(draft.startedLabel.ifBlank { "這場會議" }, color = MissyColors.textPrimary)
                            T1Text("會後草稿好了", MissyType.titleCard)
                        }
                    }
                    Body(draft.conclusion)
                    DraftCounts(draft)
                }
                T1MoreIcon(onClick = onMore, description = "草稿卡更多動作")
            }
            if (expanded) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.sunken),
                ) {
                    BundleRow("看全文", "打開這場的摘要") {
                        actions.openDraftById(draft.draftId, DraftTab.Summary)
                    }
                    if (draft.pendingOpen > 0) {
                        BundleRow("待查 ${numberWithUnit(draft.pendingOpen, "處")}", "看還缺哪些資料") {
                            actions.openDraftById(draft.draftId, DraftTab.Summary)
                        }
                    }
                    if (draft.todoOpen > 0) {
                        BundleRow("待辦 ${numberWithUnit(draft.todoOpen, "張")}", "逐張決定加入或稍後") {
                            actions.openDraftById(draft.draftId, DraftTab.Todo)
                        }
                    }
                    if (draft.letterCount > 0) {
                        BundleRow("信稿 ${numberWithUnit(draft.letterCount, "封")}", "核對後寄出") {
                            actions.openDraftById(draft.draftId, DraftTab.Mail)
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SecondaryPillButton("稍後", onClick = onSnooze)
                SecondaryPillButton("逐項處理（${numberWithUnit(items, "項")}）", onClick = {
                    actions.openPagerById(draft.draftId)
                })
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
            T1Text(if (home.meetingTitle != null) "下一場" else "現在沒有排定的會議", MissyType.label, MissyColors.nowText)
            if (home.meetingTitle != null) T1Text(home.meetingStartLabel.orEmpty(), MissyType.label)
        }
        T1Text(home.meetingTitle ?: "隨時可以開始錄音", MissyType.titleCard)
        if (home.meetingTitle == null) {
            Meta("不在行事曆上的會議也可以直接錄。")
        }
        Row(Modifier.fillMaxWidth()) {
            if (!home.signedIn) {
                LoginAction(ui, actions)
            } else {
                RecordPillButton(
                    "開始錄音",
                    onClick = {
                        if (home.microphoneDenied) onRequestMicrophone() else actions.startRecording()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (home.meetingTitle != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .clickable(role = Role.Button) {
                        if (home.microphoneDenied) onRequestMicrophone() else actions.startRecording()
                    }
                    .padding(horizontal = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                RowText("不在行事曆上？現在錄一場")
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
                Meta("其他草稿不會受影響，停止後才會開始轉逐字稿。")
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("停止", onClick = actions::openStopConfirm)
            RecordPillButton("回到錄音", onClick = actions::openRecording)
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
            Meta(processing.startedLabel.ifBlank { "這場會議" })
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
            )
        }
        val showProgress = processing.segmentsTotal > 0 &&
            !empty &&
            processing.phase != ProcessingPhases.Drafting &&
            processing.phase != ProcessingPhases.Ready
        if (showProgress) ProcessingProgressBar(processing)
        if (!failure && !empty && online && processing.phase != ProcessingPhases.Quota) {
            Meta("可以先離開，好了會出現在這裡。")
        }
    }
}

/** 真實段數的進度條：每格照該段狀態畫，不從完成總數推算。 */
@Composable
private fun ProcessingProgressBar(processing: ProcessingView) {
    val total = processing.segmentsTotal.coerceAtLeast(0)
    val done = processing.segmentsDone.coerceIn(0, total)
    val failed = processing.failedSegments.toSet()
    val states = processing.segmentStates
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(total) { index ->
            val state = states.getOrNull(index)
            val isFailed = state == ProcessingCoordinator.PHASE_FAILED || (states.isEmpty() && index in failed)
            val draft = RoundedCornerShape(percent = 50)
            val background = when (state) {
                ProcessingCoordinator.PHASE_TRANSCRIBED -> MissyColors.textPrimary
                ProcessingCoordinator.PHASE_FAILED -> MissyColors.highlighter
                ProcessingCoordinator.PHASE_UPLOADING -> MissyColors.missy
                null -> when {
                    // 只拿到總數的舊資料：用整體比例呈現。
                    isFailed -> MissyColors.highlighter
                    index < done -> MissyColors.textPrimary
                    index == done -> MissyColors.missy
                    else -> MissyColors.borderStrong
                }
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
