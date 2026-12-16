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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.designsystem.LocalMissyImeVisible
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyItemPager
import com.toptomcruise.missy.v2.designsystem.MissyPagerControls
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 逐項處理的一件：待查一題、一張待辦或一封 email 信稿。 */
internal data class PagerItem(val kind: PagerKind, val id: String) {
    /** 穩定 key：同一件不論清單怎麼變，第幾件都不跳。 */
    val key: String get() = "${kind.name}:$id"
}

internal enum class PagerKind { Pending, Todo, Mail }

/**
 * 進來那一刻有哪些事要做：之後處理掉的不從清單消失，第幾件才不會亂跳（V0 `OriginItemPager` 的做法）。
 * 順序固定：先待查、再待辦、最後信稿；新的項目不會插進正在看的清單裡。
 */
internal fun pagerItems(draft: DraftView?): List<PagerItem> {
    if (draft == null) return emptyList()
    val pending = draft.pending
        .filter { it.status == PendingStatus.PENDING_STATUS_OPEN }
        .map { PagerItem(PagerKind.Pending, it.id) }
    // 與首頁、待辦分頁標題共用同一組件數：停住的全算，其他只算還沒決定的。
    val openTodos = draft.openTodoIds()
    val todos = draft.todos.filter { it.id in openTodos }.map { PagerItem(PagerKind.Todo, it.id) }
    val letters = draft.letters
        .filter { HomeDraftRules.isEmail(it.channel) }
        .map { PagerItem(PagerKind.Mail, it.id) }
    return pending + todos + letters
}

/** 每一件現在算不算處理好了：翻回去看得到剛才的結果。 */
internal fun pagerItemDone(draft: DraftView?, item: PagerItem): Boolean = when (item.kind) {
    PagerKind.Pending -> draft?.pending?.firstOrNull { it.id == item.id }?.status != PendingStatus.PENDING_STATUS_OPEN
    PagerKind.Todo -> draft?.todos?.firstOrNull { it.id == item.id }?.state
        ?.let {
            it == TodoState.TODO_STATE_ADDED || it == TodoState.TODO_STATE_DISMISSED ||
                it == TodoState.TODO_STATE_SNOOZED || it == TodoState.TODO_STATE_DONE
        } == true
    PagerKind.Mail -> false
}

@Composable
fun PagerScreen(ui: T1Ui, actions: T1Actions) {
    val draft = ui.draft
    // 一進來就拍下清單；只認這一份快照，處理過的留在原位、結果照最新資料顯示。
    val items = remember(draft?.draftId) { pagerItems(draft) }
    val index = (ui.pagerIndex ?: 0).coerceAtLeast(0)
    val session = remember(ui.stateId, draft?.draftId) { DraftSession(ui) }
    val keyboardOpen = LocalMissyImeVisible.current
    var reviewOpen by remember { mutableStateOf(false) }
    var moreOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            PagerTopBar(
                showMore = index < items.size,
                onMore = { moreOpen = true },
                onClose = actions::closePager,
            )
            PagerProgress(
                count = items.size,
                index = index,
                done = { i -> pagerItemDone(draft, items[i]) },
                onJump = actions::openPagerAt,
            )
            if (index >= items.size) {
                DonePager(actions)
                return@Column
            }
            MissyItemPager(
                index = index,
                count = items.size,
                enabled = !keyboardOpen,
                onRequest = { target -> actions.openPagerAt(target) },
                modifier = Modifier.weight(1f).padding(top = MissySpacing.x8),
            ) { target, controls ->
                PagerCard(
                    ui = ui,
                    draft = draft,
                    item = items[target],
                    session = session,
                    actions = actions,
                    controls = controls,
                    onReview = { reviewOpen = true },
                )
            }
        }
        if (reviewOpen) {
            val letter = draft?.letters?.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
            if (letter != null) {
                ReviewSheet(
                    letter = letter,
                    stage = SendStage.Review,
                    onDismiss = { reviewOpen = false },
                    onConfirm = {
                        reviewOpen = false
                        actions.confirmSend()
                    },
                )
            }
        }
        if (moreOpen && draft != null && index < items.size) {
            val wakeLabel = ui.home.nextSnoozeLabel.ifBlank { "今天 17:00" }
            MissyBottomSheet(title = "更多動作", onDismissRequest = { moreOpen = false }) {
                MoreRow("稍後（$wakeLabel）") {
                    moreOpen = false
                    actions.snoozeDraftWithUndo(draft.draftId)
                    actions.closePager()
                }
                MoreRow("回草稿卡") {
                    moreOpen = false
                    actions.expandHomeDraftCard(draft.draftId)
                    actions.closePager()
                }
                MoreRow("關閉逐項處理") {
                    moreOpen = false
                    actions.closePager()
                }
            }
        }
    }
}

/** 逐項處理頂欄：標題＋看得見的 48dp ⋯ 更多動作與 ✕ 關閉（不再有長按或返回箭頭）。 */
@Composable
private fun PagerTopBar(showMore: Boolean, onMore: () -> Unit, onClose: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .padding(start = MissySpacing.x16, end = MissySpacing.x4, top = MissySpacing.x4, bottom = MissySpacing.x4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(
            "逐項處理",
            MissyType.titleSection,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (showMore) T1MoreIcon(onClick = onMore)
        T1IconButton("關閉", onClose) {
            Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
        }
    }
}

/**
 * 分段進度條：每段 48dp 高可按直接跳件；已過與目前段墨色、未到段 border.strong；
 * 右側寫「第 N／M 件」（全部處理完寫「完成」）。
 */
@Composable
private fun PagerProgress(count: Int, index: Int, done: (Int) -> Boolean, onJump: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = MissySpacing.pageGutter),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val shape = RoundedCornerShape(percent = 50)
            repeat(count) { i ->
                val current = i == index
                val finished = done(i)
                val lit = finished || i <= index || index >= count
                Box(
                    Modifier
                        .weight(1f)
                        .height(MissySizes.minTouch)
                        .testTag("pager-seg:$i")
                        .clickable(role = Role.Tab) { onJump(i) }
                        .semantics {
                            selected = current
                            contentDescription = buildString {
                                append("第 ${i + 1}${NO_BREAK_SPACE}件")
                                if (current) append("，現在這件")
                                append(
                                    when {
                                        finished -> "，處理好了"
                                        current -> "，還沒處理"
                                        lit -> "，已過"
                                        else -> "，還沒處理"
                                    },
                                )
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(shape)
                            .background(if (lit) MissyColors.textPrimary else MissyColors.borderStrong),
                    )
                }
            }
        }
        T1Text(
            if (index >= count) "完成" else "第 ${index + 1}／$count${NO_BREAK_SPACE}件",
            MissyType.label,
            MissyColors.textPrimary,
            modifier = Modifier.testTag("pager-progress-label"),
        )
    }
}

@Composable
private fun PagerCard(
    ui: T1Ui,
    draft: DraftView?,
    item: PagerItem,
    session: DraftSession,
    actions: T1Actions,
    controls: MissyPagerControls,
    onReview: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .missyImeRoom()
            .verticalScroll(rememberScrollState())
            .padding(bottom = MissySpacing.x24),
    ) {
        PagerCardShell(
            prevEnabled = controls.canPrev,
            onPrev = controls::prev,
            primary = { PagerPrimary(item, draft, actions, controls, onReview) },
        ) {
            when (item.kind) {
                PagerKind.Pending -> PendingPagerCard(ui, item.id, session, actions)
                PagerKind.Todo -> TodoPagerCard(draft, item.id, ui.sync.online, actions)
                PagerKind.Mail -> MailPagerCard(draft, ui.sync.online, actions)
            }
        }
    }
}

@Composable
private fun PagerCardShell(
    prevEnabled: Boolean,
    onPrev: () -> Unit,
    primary: @Composable () -> Unit,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(MissyRadii.hero)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MissyColors.raised)
            .padding(MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        content()
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            // 第 2 件起左下角「上一件」膠囊；主要動作留在右下。
            if (prevEnabled) {
                SmallPillButton("上一件", onClick = onPrev, modifier = Modifier.testTag("pager-prev-text"))
            }
            Spacer(Modifier.weight(1f))
            primary()
        }
    }
}

/** 卡片右下角的主要動作：這一頁能做的事用按鈕，不靠滑動改資料。 */
@Composable
private fun PagerPrimary(
    item: PagerItem,
    draft: DraftView?,
    actions: T1Actions,
    controls: MissyPagerControls,
    onReview: () -> Unit,
) {
    // 走共用翻頁容器，才有飛出 260ms／升起 380ms；最後一件才直接進完成頁。
    val next: () -> Unit = { if (controls.canNext) controls.next() else actions.nextPager() }
    val mailLetter = draft?.letters?.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
    when (item.kind) {
        PagerKind.Pending -> {
            val pending = draft?.pending?.firstOrNull { it.id == item.id }
            val done = pending?.status != PendingStatus.PENDING_STATUS_OPEN
            if (done) {
                PrimaryPillButton("下一件", onClick = next, modifier = Modifier.testTag("pager-next-filled"))
            } else {
                SecondaryPillButton("下一件", onClick = next, modifier = Modifier.testTag("pager-next-outline"))
            }
        }
        PagerKind.Todo -> {
            val todo = draft?.todos?.firstOrNull { it.id == item.id }
            val stopped = draft?.todoSync?.get(item.id)?.stopped == true
            val done = todo?.state != TodoState.TODO_STATE_SUGGESTED
            if (done || stopped) {
                PrimaryPillButton("下一件", onClick = next)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    SecondaryPillButton("跳過這件", onClick = next)
                    PrimaryPillButton(
                        "加入待辦",
                        onClick = {
                            if (actions.todo(item.id, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_ADD) != null) {
                                next()
                            }
                        },
                        // 票 #108：加入也是連網送出；沒網路變灰，按了不會排一筆離線的。
                        enabled = todo?.actions?.add == true,
                        modifier = Modifier.testTag("todo-action:ADD:pager"),
                    )
                }
            }
        }
        PagerKind.Mail -> {
            if (mailLetter == null) {
                PrimaryPillButton("下一件", onClick = next)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    SecondaryPillButton("跳過這件", onClick = next)
                    PrimaryPillButton("核對寄出", onClick = onReview)
                }
            }
        }
    }
}

@Composable
private fun PendingPagerCard(ui: T1Ui, pendingId: String, session: DraftSession, actions: T1Actions) {
    val pending = ui.draft?.pending?.firstOrNull { it.id == pendingId }
    if (pending == null) {
        T1Text("這一件已經不在了", MissyType.titleRow)
        return
    }
    T1Text(pending.label ?: "待查", MissyType.micro)
    T1Text(pending.sentence, MissyType.titleCard)
    PendingBlock(pending, pending.sentence, ui, session, actions, autoOpen = true, showClose = false, sourceEnabled = false)
}

@Composable
private fun TodoPagerCard(draft: DraftView?, todoId: String, online: Boolean, actions: T1Actions) {
    val current = draft ?: return
    val todo = current.todos.firstOrNull { it.id == todoId } ?: return
    val sync = current.todoSync[todo.id] ?: MutationSyncView.Synced
    T1Text("待辦", MissyType.micro)
    T1Text(todo.text, MissyType.titleCard)
    Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        TodoDue(todo, sync)
    }
    if (todo.quote.isNotBlank() || todo.timecode != null) {
        Column(
            Modifier
                .fillMaxWidth()
                .testTag("todo-quote")
                .clip(RoundedCornerShape(concentricRadius(MissyRadii.hero, MissySpacing.x20)))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        ) {
            todo.timecode?.let { TimecodeChip(it) }
            if (todo.quote.isNotBlank()) T1Text("「${todo.quote.trim('「', '」')}」", MissyType.body, MissyColors.pen)
        }
    }
    MutationSyncBlock(
        sync,
        actions,
        online = online,
        invalidInputText = "看不出是哪一天，換個說法再送。",
        activity = stoppedTodoActivity(todo, sync),
        discardWarning = TODO_DISCARD_WARNING,
    )
    when (todo.state) {
        TodoState.TODO_STATE_ADDED -> Chip("已加入待辦", MissyColors.doneTint, MissyColors.done)
        TodoState.TODO_STATE_SNOOZED -> Chip("已移到稍後", MissyColors.sunken, MissyColors.textPrimary)
        TodoState.TODO_STATE_DISMISSED -> Chip("已移除", MissyColors.sunken, MissyColors.textPrimary)
        else -> Unit
    }
}

@Composable
private fun MailPagerCard(draft: DraftView?, online: Boolean, actions: T1Actions) {
    val current = draft ?: return
    val letter = current.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL } ?: return
    T1Text("信稿", MissyType.micro)
    T1Text(letter.subject, MissyType.titleRow)
    Body(letter.paragraphs.getOrNull(1)?.text ?: letter.paragraphs.firstOrNull()?.text.orEmpty())
    letter.attachments.forEach { AttachmentChip(it, removable = false, onRemove = {}) }
    MutationSyncBlock(current.letterSync[letter.id] ?: MutationSyncView.Synced, actions, online = online)
}

@Composable
private fun DonePager(actions: T1Actions) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x32),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
    ) {
        MissyMark(64.dp, MissyMood.Done)
        T1Text("這場都處理好了", MissyType.titleSection)
        PrimaryPillButton("回首頁", onClick = actions::closePager)
    }
}


