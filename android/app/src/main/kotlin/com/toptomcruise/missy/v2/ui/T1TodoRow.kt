package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import kotlinx.coroutines.delay

/**
 * 案子頁與草稿頁「已加入」共用的待辦列（票 #244）：
 * - 直接用 [SwipeCard]：右滑完成、左滑稍後，底下露出 done.tint 勾／sunken 時鐘與文字；未過門檻放手彈回。
 * - 同義動作照案情卡（PR #207）的位置與樣式：卡片下方靠右的「稍後」「完成」小膠囊，
 *   加上左側方框本身可點＝完成；手勢的 TalkBack 自訂動作沿用 [SwipeCard]。
 * - 動作一律呼叫既有的 [T1Actions.todo]；能不能按只問資料層給的 [TodoActionAvailability]。
 */
@Composable
internal fun TodoSwipeRow(
    todoId: String,
    text: String,
    revision: Long,
    dueLabel: String,
    state: TodoState,
    availability: TodoActionAvailability,
    sync: MutationSyncView?,
    online: Boolean,
    actions: T1Actions,
    modifier: Modifier = Modifier,
    /** 草稿頁的期限沿用原本的 TodoDue（回覆等待、已依回覆改期限）；案子頁只寫日期。 */
    dueContent: @Composable () -> Unit = { Meta(dueLabel) },
    /** 草稿頁「已加入」的列：沿用 done.tint 底與「已加入待辦」chip；案子頁照 S27 用白底方框。 */
    addedStyle: Boolean = false,
    initialHalf: Boolean = false,
    initialHalfRight: Boolean = false,
) {
    val hasSync = sync != null && sync.state != MutationSyncStateUi.SYNCED
    val textBusy = sync?.textEdit == true && sync.state != MutationSyncStateUi.SYNCED
    val locked = sync?.onlineAction == true || sync?.stopped == true || textBusy
    val textEdit = rememberTodoTextEditor(todoId, text, revision, actions)
    val canOpenEdit = state != TodoState.TODO_STATE_DONE &&
        state != TodoState.TODO_STATE_DISMISSED &&
        sync?.stopped != true &&
        !textBusy
    val canSwipe = !locked && !textEdit.active
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            delay(700)
            offlineFlash = false
        }
    }

    SwipeCard(
        rightLabel = if (canSwipe) "完成" else null,
        leftLabel = if (canSwipe) "稍後" else null,
        onRight = if (canSwipe) {
            { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE) }
        } else {
            null
        },
        onLeft = if (canSwipe) {
            { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, nextMondayAtNine()) }
        } else {
            null
        },
        rightBlocked = canSwipe && !availability.complete,
        leftBlocked = canSwipe && !availability.snooze,
        onGestureBlocked = { offlineFlash = true },
        rightIcon = Icons.Rounded.Check,
        leftIcon = TodoClockIcon,
        tag = "todo-action-swipe:$todoId",
        corner = MissyRadii.row,
        swipeEnabled = canSwipe,
        settleHalfOnRelease = false,
        initialHalf = initialHalf,
        initialHalfRight = initialHalfRight,
        description = "待辦，可右滑完成、左滑稍後；也可用下方按鈕",
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxWidth().testTag("todo-row:$todoId")) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .then(
                        if (addedStyle) {
                            Modifier.background(MissyColors.doneTint)
                        } else {
                            Modifier
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                        },
                    )
                    .padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    // 左側方框本身就是「完成」，外層保留 48dp 觸控區。
                    Box(
                        modifier = Modifier
                            .size(MissySizes.minTouch)
                            .clickable(
                                enabled = canSwipe && availability.complete,
                                role = Role.Button,
                                onClick = { actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
                            )
                            .semantics { contentDescription = "完成" }
                            .testTag("todo-action:COMPLETE:$todoId:check"),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        Box(
                            Modifier
                                .padding(top = 4.dp)
                                .size(20.dp)
                                .border(MissyBorders.emphasis, MissyColors.borderUi, RoundedCornerShape(6.dp)),
                        )
                    }
                    Column(
                        Modifier.weight(1f).padding(top = MissySpacing.x4),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        if (textEdit.active) {
                            TodoTextEditor(
                                todoId = todoId,
                                value = textEdit.value,
                                onValueChange = textEdit::onValueChange,
                                onDone = { textEdit.commit(availability.editText) },
                                doneEnabled = textEdit.doneEnabled(availability.editText),
                                tooLong = textEdit.tooLong,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MissySizes.minTouch)
                                    .then(
                                        if (canOpenEdit) {
                                            Modifier.clickable(role = Role.Button, onClick = textEdit::start)
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .testTag("todo-open:$todoId"),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                T1Text(text, MissyType.titleRow)
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        ) {
                            if (addedStyle && !hasSync) {
                                Chip("已加入待辦", MissyColors.raised, MissyColors.done)
                            }
                            dueContent()
                        }
                    }
                }
                if (!locked && !textEdit.active) {
                    Row(
                        Modifier.fillMaxWidth().testTag("todo-actions:$todoId"),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 完成只留左側方框（點了＝完成）與手勢／TalkBack 自訂動作；畫面不放重複的「完成」膠囊。
                        SmallPillButton(
                            "稍後",
                            onClick = {
                                actions.todo(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, nextMondayAtNine())
                            },
                            enabled = availability.snooze,
                            modifier = Modifier.testTag("todo-action:SNOOZE:$todoId"),
                        )
                    }
                }
                sync?.takeIf { it.state != MutationSyncStateUi.SYNCED }?.let { currentSync ->
                    if (currentSync.onlineAction) {
                        OnlineTodoSyncRow(currentSync, actions, Modifier.testTag("todo-sync:$todoId"))
                    } else {
                        MutationSyncBlock(
                            currentSync,
                            actions,
                            online = online,
                            activity = stoppedTodoActivity(state, currentSync),
                            discardWarning = TODO_DISCARD_WARNING,
                        )
                    }
                }
            }
            AnimatedVisibility(
                visible = offlineFlash,
                modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                OfflineFlashIcon()
            }
        }
    }
}

/** 雲端 applyTodoTextUpdate 接受 1–120 字（模型截短加省略號最多 121 個字元）；手機先照同一個上限擋。 */
internal const val TODO_TEXT_MAX_CHARS = 121

/**
 * 待辦文字編輯的共用狀態（三個畫面共用，票 #295／#306 退修）：
 * 打開時記住看到的原文與版號；送出用當時的版號，雲端在編輯期間換版會回衝突讓使用者決定。
 * 打的字、原文與版號一起留在本機草稿，離開或重開還在。
 */
internal class TodoTextEditorState(
    private val todoId: String,
    private val actions: T1Actions,
    private val currentText: () -> String,
    private val currentRevision: () -> Long,
) {
    var active by mutableStateOf(false)
        private set
    var originalText by mutableStateOf("")
        private set
    var baseRevision by mutableStateOf(0L)
        private set
    var value by mutableStateOf("")
        private set
    private var submittedText: String? = null
    private var submittedBase: Long? = null

    val trimmed: String get() = value.trim()
    val tooLong: Boolean
        get() = trimmed.codePointCount(0, trimmed.length) > TODO_TEXT_MAX_CHARS
    val unchangedOrBlank: Boolean
        get() = trimmed.isEmpty() || trimmed == originalText

    fun doneEnabled(canSend: Boolean): Boolean = unchangedOrBlank || (canSend && !tooLong)

    fun start() {
        val draft = actions.todoDraft(todoId)
        originalText = draft?.originalText ?: currentText()
        baseRevision = draft?.baseRevision ?: currentRevision()
        value = draft?.text ?: currentText()
        active = true
    }

    fun onValueChange(next: String) {
        value = next
        actions.setTodoDraft(todoId, TodoEditDraft(next, baseRevision, originalText))
    }

    fun commit(canSend: Boolean): Boolean {
        val next = trimmed
        if (next.isNotEmpty() && next != originalText) {
            if (!canSend || tooLong) return false
            if (actions.editTodoText(todoId, next, baseRevision) == null) {
                // 已經跟現在確認的內容相同（例如自己的第一筆剛送達）：收起編輯，不能停在原地。
                if (next == currentText()) {
                    actions.setTodoDraft(todoId, null)
                    active = false
                    return true
                }
                return false
            }
            submittedText = next
            submittedBase = baseRevision
        } else {
            actions.setTodoDraft(todoId, null)
        }
        active = false
        return true
    }

    /** 自己送出的那一筆成功（畫面文字與版號正好前進到送出的字、底版 +1）時，把開著的編輯框原文與版號一起換新。 */
    fun onLatest(text: String, revision: Long) {
        val sent = submittedText ?: return
        val base = submittedBase ?: return
        if (text != sent || revision != base + 1) return
        submittedText = null
        submittedBase = null
        if (active && baseRevision == base) {
            originalText = text
            baseRevision = revision
            actions.setTodoDraft(todoId, TodoEditDraft(value, baseRevision, originalText))
        }
    }
}

@Composable
internal fun rememberTodoTextEditor(
    todoId: String,
    text: String,
    revision: Long,
    actions: T1Actions,
): TodoTextEditorState {
    val latestText by rememberUpdatedState(text)
    val latestRevision by rememberUpdatedState(revision)
    val state = remember(todoId) {
        TodoTextEditorState(todoId, actions, { latestText }, { latestRevision })
    }
    LaunchedEffect(text, revision) { state.onLatest(text, revision) }
    return state
}

/**
 * 待辦文字原地編輯：沿用信稿欄位的 T1Input 與「完成」鈕（票 #295）。
 * 按完成才送出；清空或沒改由呼叫端直接收起、不送。
 */
@Composable
internal fun TodoTextEditor(
    todoId: String,
    value: String,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    doneEnabled: Boolean,
    modifier: Modifier = Modifier,
    tooLong: Boolean = false,
) {
    Column(
        modifier.fillMaxWidth().testTag("todo-edit:$todoId"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Input(
            value = value,
            onValueChange = onValueChange,
            placeholder = "待辦內容",
            autoFocus = true,
            maxLines = 5,
            error = tooLong,
            modifier = Modifier.fillMaxWidth(),
        )
        if (tooLong) {
            Meta(
                "待辦內容最多 120 字，請縮短再送。",
                modifier = Modifier.testTag("todo-edit-hint:$todoId"),
                color = MissyColors.highlighterText,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PrimaryPillButton(
                "完成",
                onClick = onDone,
                enabled = doneEnabled,
                modifier = Modifier.testTag("todo-edit-done:$todoId"),
            )
        }
    }
}
