package com.toptomcruise.missy.v2.ui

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.prep.MeetingDealOption
import com.toptomcruise.missy.v2.data.prep.MeetingPrepActions
import com.toptomcruise.missy.v2.data.prep.MeetingPrepHistoryRowUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepLastTalkedUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepProgressUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepQuestionUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSuggestedDealUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepTodoUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepView
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.noOrphan

/**
 * 票 #435：會前準備畫面。
 * 直接搬自 V0 `MissyScreens.kt` 的 `MeetingBriefContent`、`BrandBriefSection`、`BriefHistorySection`、`BrandBriefProgress`，
 * 改接 V2 的商機、小蛇卡（`DealMeddicSection`）、推進清單與往來資料；不搬 V0 的「範圍待確認」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MeetingPrepScreen(
    view: MeetingPrepView,
    recording: Boolean,
    armed: Boolean,
    actions: MeetingPrepActions,
) {
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "會前準備",
                recording = recording,
                onBack = actions::closeMeetingPrep,
                sub = true,
                armed = armed,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .testTag("meeting-prep-scroll"),
            ) {
                MeetingPrepHeader(view)
                if (view.offline || view.error != null) {
                    Spacer(Modifier.height(MissySpacing.x12))
                    OfflineBanner(view.error, actions::retryMeetingPrep)
                }
                MeetingBriefContent(view, actions)
                Spacer(Modifier.height(MissySpacing.x28))
            }
            Column(Modifier.fillMaxWidth().background(MissyColors.canvas)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x12),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RecordPillButton(
                        "開始錄音",
                        onClick = actions::startRecordingFromPrep,
                        modifier = Modifier.weight(1f).testTag("meeting-prep-record"),
                    )
                }
            }
        }
        if (view.dealPickerOpen) {
            MeetingDealPickerSheet(view, actions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeetingPrepHeader(view: MeetingPrepView) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            T1Text("下一場", MissyType.label, MissyColors.nowText)
            if (view.countdownLabel.isNotBlank()) {
                T1Text(view.countdownLabel, MissyType.label, MissyColors.nowText)
            }
        }
        T1Text(view.title.ifBlank { "這場會議" }, MissyType.titleEntity, modifier = Modifier.testTag("meeting-prep-title"))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (view.timeLabel.isNotBlank()) T1Text(view.timeLabel, MissyType.titleSection)
            if (view.calendarName.isNotBlank()) {
                Chip(view.calendarName, MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.DateRange)
            }
        }
    }
}

@Composable
private fun OfflineBanner(error: String?, onRetry: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.sunken)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8)
            .testTag("meeting-prep-offline"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(
            error ?: "目前離線，顯示手機上已有的資料",
            MissyType.meta,
            MissyColors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        SmallPillButton("再試一次", onClick = onRetry, modifier = Modifier.testTag("meeting-prep-retry"))
    }
}

/** 對照 V0 `MeetingBriefContent`：先顯示本機行程基本資訊，再顯示建議或已確認商機簡報。 */
@Composable
private fun MeetingBriefContent(view: MeetingPrepView, actions: MeetingPrepActions) {
    Spacer(Modifier.height(MissySpacing.x8))
    view.location?.let {
        T1Text(it, MissyType.body, modifier = Modifier.testTag("meeting-prep-location"))
    }
    if (view.attendees.isNotEmpty()) {
        Meta(
            view.attendees.joinToString("、"),
            modifier = Modifier.padding(top = MissySpacing.x4).testTag("meeting-prep-attendees"),
        )
    }
    view.description?.let { description ->
        var expanded by rememberSaveable(view.occurrenceKey) { mutableStateOf(false) }
        var hasOverflow by rememberSaveable(view.occurrenceKey) { mutableStateOf(false) }
        Spacer(Modifier.height(MissySpacing.x4))
        androidx.compose.material3.Text(
            text = noOrphan(description),
            style = MissyType.body,
            color = MissyColors.textPrimary,
            maxLines = if (expanded) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> if (!expanded && result.hasVisualOverflow) hasOverflow = true },
            modifier = Modifier.testTag("meeting-prep-description"),
        )
        if (expanded || hasOverflow) {
            SmallPillButton(
                if (expanded) "收起" else "展開",
                onClick = { expanded = !expanded },
                modifier = Modifier.padding(top = MissySpacing.x4),
            )
        }
    }

    val confirmed = view.confirmed
    if (confirmed == null) {
        Spacer(Modifier.height(MissySpacing.x16))
        SuggestedDealSection(view, actions)
        return
    }

    Spacer(Modifier.height(MissySpacing.x16))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
            .clickable(role = Role.Button, onClick = actions::openMeetingPrepDeal)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8)
            .testTag("meeting-prep-confirmed-deal"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        BrandMonogram(confirmed.brandName.take(1).ifBlank { "案" }, 28)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T1Text(confirmed.brandName, MissyType.label, MissyColors.textSecondary)
            T1Text(confirmed.dealName.ifBlank { "未命名商機" }, MissyType.titleRow)
        }
        SmallPillButton("改選", onClick = actions::openMeetingDealPicker, modifier = Modifier.testTag("meeting-prep-change-deal"))
    }

    Spacer(Modifier.height(MissySpacing.x16))
    if (!view.hasHistory) {
        // V0 第一次見面：顯示「還沒有紀錄」與要問什麼；若有手動先加的待辦（答應過的事）也照樣顯示，空就不放。
        T1Text("還沒有紀錄", MissyType.body, modifier = Modifier.testTag("meeting-prep-no-history"))
        if (view.questions.isNotEmpty()) {
            PrepSectionHeader("這次要問")
            PrepQuestionsList(view.questions, actions::openMeetingPrepDraft)
        }
        if (view.openTodos.isNotEmpty()) {
            PrepSectionHeader("答應過還沒做的")
            view.openTodos.forEach { todo -> PrepTodoRow(todo, actions::openMeetingPrepTodo) }
        }
    } else {
        BrandBriefSection(view, actions)
    }
}

@Composable
private fun SuggestedDealSection(view: MeetingPrepView, actions: MeetingPrepActions) {
    Column(
        Modifier.fillMaxWidth().testTag("meeting-prep-unmapped"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        if (view.suggestedDeals.isNotEmpty()) {
            PrepSectionHeader("Missy 建議的商機")
            Meta("確認後，同系列會議下次會直接帶入。")
            view.suggestedDeals.forEach { deal ->
                SuggestedDealCard(deal) {
                    actions.confirmSuggestedDeal(deal.dealId, deal.brandId, deal.brandName, deal.dealName)
                }
            }
        } else if (view.loading) {
            Meta("正在比對商機…")
        } else {
            T1Text(noOrphan("這場會議還沒對應商機。選一家後，開錄會直接帶入。"), MissyType.body)
        }
        SecondaryPillButton(
            "選擇商機",
            onClick = actions::openMeetingDealPicker,
            modifier = Modifier.testTag("meeting-prep-pick-deal"),
        )
    }
}

@Composable
private fun SuggestedDealCard(deal: MeetingPrepSuggestedDealUi, onConfirm: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12)
            .testTag("meeting-prep-suggestion:${deal.dealId}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            BrandMonogram(deal.brandName.take(1).ifBlank { "案" }, 28)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T1Text("Missy 建議", MissyType.micro, MissyColors.textSecondary)
                T1Text(metaLine(listOf(deal.brandName, deal.dealName)), MissyType.titleRow)
                if (deal.reason.isNotBlank()) Meta(deal.reason)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PrimaryPillButton("確認", onClick = onConfirm, modifier = Modifier.testTag("meeting-prep-confirm:${deal.dealId}"))
        }
    }
}

/** 對照 V0 `BrandBriefSection`（移除 V2 沒有的「範圍待確認」）。 */
@Composable
private fun BrandBriefSection(view: MeetingPrepView, actions: MeetingPrepActions) {
    view.lastTalked?.let { lt ->
        LastTalkedCard(lt, actions::openMeetingPrepDraft, actions::openMeetingPrepDeal)
        Spacer(Modifier.height(MissySpacing.x12))
    }

    if (view.meddicCells.isNotEmpty()) {
        DealMeddicSection(view.meddicCells, onOpenDraft = actions::openMeetingPrepDraft)
    }

    if (view.questions.isNotEmpty()) {
        PrepSectionHeader("這次要問")
        PrepQuestionsList(view.questions, actions::openMeetingPrepDraft)
    }

    if (view.openTodos.isNotEmpty()) {
        PrepSectionHeader("答應過還沒做的")
        view.openTodos.forEach { todo -> PrepTodoRow(todo, actions::openMeetingPrepTodo) }
    }

    BrandBriefProgress(view.progress)
    BriefHistorySection(view.history, actions)
}

@Composable
private fun LastTalkedCard(lt: MeetingPrepLastTalkedUi, onOpenDraft: (String) -> Unit, onOpenDeal: () -> Unit) {
    val onClick: () -> Unit = {
        val draftId = lt.draftId
        if (draftId != null) onOpenDraft(draftId) else onOpenDeal()
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.hero))
            .background(if (lt.estimated) MissyColors.sunken else MissyColors.textPrimary)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(MissySpacing.x20)
            .testTag("meeting-prep-last-talked"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        val textColor = if (lt.estimated) MissyColors.textPrimary else MissyColors.textInverse
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text("上次談到哪", MissyType.label, textColor, modifier = Modifier.weight(1f))
            if (lt.estimated) {
                Chip("Missy 估", MissyColors.raised, MissyColors.textPrimary)
            } else if (lt.dateLabel.isNotBlank()) {
                T1Text(lt.dateLabel, MissyType.label, textColor)
            }
        }
        T1Text(noOrphan(lt.text), MissyType.body, textColor)
    }
}

@Composable
private fun PrepQuestionsList(questions: List<MeetingPrepQuestionUi>, onOpenDraft: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        questions.forEach { question ->
            val badge = question.category.take(1).ifBlank { "問" }
            val clickable = question.draftId != null
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MissyColors.sunken)
                    .then(
                        if (clickable) {
                            Modifier.clickable(role = Role.Button) { question.draftId?.let(onOpenDraft) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(MissySpacing.x12)
                    .testTag("meeting-prep-question:${question.id}"),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .border(1.5.dp, MissyColors.borderUi, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    T1Text(badge, MissyType.titleRow)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T1Text(noOrphan(question.text), MissyType.titleRow)
                    val meta = metaLine(listOf(question.sourceLabel, question.reason))
                    if (meta.isNotBlank()) Meta(meta)
                }
            }
        }
    }
}

@Composable
private fun PrepTodoRow(todo: MeetingPrepTodoUi, onOpenTodo: (String) -> Unit) {
    DueListRow(
        title = todo.text,
        onClick = { onOpenTodo(todo.todoId) },
        modifier = Modifier.testTag("meeting-prep-todo:${todo.todoId}"),
        monogram = "待",
        dateLabel = todo.dueLabel,
        notSent = todo.overdue,
    )
    Spacer(Modifier.height(MissySpacing.x8))
}

/** 對照 V0 `BrandBriefProgress`。 */
@Composable
private fun BrandBriefProgress(progress: MeetingPrepProgressUi?) {
    if (progress == null) return
    val header = if (progress.stageLabel.isBlank() || progress.stageLabel == "未成交") {
        "推進"
    } else {
        "推進：${progress.stageLabel}"
    }
    PrepSectionHeader(header)
    if (progress.incomplete.isEmpty() && progress.terms.isEmpty()) {
        Meta("目前階段的項目都完成了。")
        return
    }
    Column(Modifier.testTag("meeting-prep-progress"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        progress.incomplete.forEach { item ->
            T1Text(item, MissyType.body)
        }
        progress.terms.forEach { (label, value) ->
            T1Text("$label　$value", MissyType.body)
        }
    }
}

/** 對照 V0 `BriefHistorySection`。人工紀錄打開編輯面板、來信展開全文面板、對話打開草稿。 */
@Composable
private fun BriefHistorySection(history: List<MeetingPrepHistoryRowUi>, actions: MeetingPrepActions) {
    if (history.isEmpty()) return
    var openedMail by androidx.compose.runtime.remember { mutableStateOf<MeetingPrepHistoryRowUi?>(null) }
    PrepSectionHeader("往來紀錄")
    Column(Modifier.testTag("meeting-prep-history"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        history.forEach { entry ->
            val onClick: (() -> Unit)? = when {
                entry.draftId != null -> ({ actions.openMeetingPrepDraft(entry.draftId) })
                entry.noteId != null -> ({ actions.openMeetingPrepNote(entry.noteId) })
                entry.mailId != null -> ({ openedMail = entry })
                else -> null
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .then(
                        if (onClick != null) {
                            Modifier.clickable(role = Role.Button, onClick = onClick)
                        } else {
                            Modifier
                        },
                    )
                    .padding(vertical = MissySpacing.x4)
                    .testTag("meeting-prep-history:${entry.key}"),
            ) {
                T1Text(entry.title, MissyType.titleRow, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Meta(entry.meta)
            }
        }
    }
    openedMail?.let { mail ->
        MissyBottomSheet(
            title = mail.mailSender.ifBlank { "來信內容" },
            onDismissRequest = { openedMail = null },
        ) {
            if (mail.mailDate.isNotBlank()) {
                Meta(mail.mailDate)
                Spacer(Modifier.height(MissySpacing.x8))
            }
            T1Text(noOrphan(mail.title), MissyType.body)
            Spacer(Modifier.height(MissySpacing.x16))
            SecondaryPillButton(
                "開啟商機",
                onClick = {
                    openedMail = null
                    actions.openMeetingPrepDeal()
                },
                fill = true,
            )
        }
    }
}

@Composable
private fun PrepSectionHeader(title: String) {
    T1Text(
        title,
        MissyType.titleSection,
        modifier = Modifier.padding(top = MissySpacing.x20, bottom = MissySpacing.x8),
    )
}

@Composable
private fun MeetingDealPickerSheet(view: MeetingPrepView, actions: MeetingPrepActions) {
    MissyBottomSheet(
        title = "選擇這場會議的商機",
        onDismissRequest = actions::closeMeetingDealPicker,
    ) {
        if (view.availableDeals.isEmpty()) {
            Meta("目前還沒有商機。")
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                view.availableDeals.forEach { option: MeetingDealOption ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clip(RoundedCornerShape(MissyRadii.row))
                            .background(MissyColors.sunken)
                            .clickable(role = Role.Button) {
                                actions.pickMeetingDeal(option.dealId, option.brandId, option.brandName, option.dealName)
                            }
                            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8)
                            .testTag("meeting-prep-deal-option:${option.dealId}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        BrandMonogram(option.brandName.take(1).ifBlank { "案" }, 28)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T1Text(option.brandName, MissyType.label, MissyColors.textSecondary)
                            T1Text(metaLine(listOf(option.dealName, option.stageLabel)), MissyType.titleRow)
                        }
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                    }
                }
            }
        }
        if (view.confirmed != null) {
            Spacer(Modifier.height(MissySpacing.x12))
            SecondaryPillButton("清除這場對應", onClick = actions::clearMeetingDeal, fill = true)
        }
    }
}
