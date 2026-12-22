package com.toptomcruise.missy.v2.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState

/**
 * Debug 示範入口：用 [catalogUi] 點亮某一個畫面狀態，畫面和測試看到的是同一份元件。
 * 只存在 debug APK，正式版沒有這個 Activity，也不影響資料層與正式流程。
 *
 * adb shell am start -n com.toptomcruise.missy.v2/.ui.CatalogHostActivity --es state D1P
 */
class CatalogHostActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val start = intent.getStringExtra(EXTRA_STATE)
            ?.let { name -> runCatching { T1StateId.valueOf(name) }.getOrNull() }
            ?: T1StateId.D1P
        setContent {
            var ui by remember { mutableStateOf(catalogUi(start)) }
            val driver = remember { CatalogDriver({ ui }) { ui = it } }
            T1CatalogScreen(ui, actions = driver, testTag = "catalog")
        }
    }

    companion object {
        const val EXTRA_STATE = "state"
    }
}

/** 示範入口自己的動作：只改畫面狀態，不寫資料層。 */
private class CatalogDriver(
    private val read: () -> T1Ui,
    private val write: (T1Ui) -> Unit,
) : T1Actions {
    override fun nextPager() {
        val ui = read()
        write(ui.copy(pagerIndex = ((ui.pagerIndex ?: 0) + 1).coerceAtMost(pagerCount(ui))))
    }

    override fun prevPager() {
        val ui = read()
        write(ui.copy(pagerIndex = ((ui.pagerIndex ?: 0) - 1).coerceAtLeast(0)))
    }

    override fun openPagerAt(index: Int) {
        write(read().copy(pagerIndex = index.coerceAtLeast(0)))
    }

    override fun closePager() = write(read().copy(screen = T1Screen.Home, pagerIndex = null))
    override fun backHome() = write(read().copy(screen = T1Screen.Home, pagerIndex = null, sheet = null))
    override fun openPager() = write(read().copy(screen = T1Screen.Pager, pagerIndex = 0))
    override fun openPagerById(draftId: String) = openPager()
    override fun openDraft(tab: DraftTab) = write(read().copy(screen = T1Screen.Draft, tab = tab))
    override fun openDraftById(draftId: String, tab: DraftTab) = openDraft(tab)
    override fun openDraftTab(tab: DraftTab) = write(read().copy(tab = tab))
    override fun setDraftTab(tab: DraftTab) = write(read().copy(tab = tab))

    override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
        val ui = read()
        val draft = ui.draft ?: return null
        val status = when (kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
            else -> PendingStatus.PENDING_STATUS_ANSWERED
        }
        val pending = draft.pending.map {
            if (it.id == pendingId) it.copy(status = status, localAnswer = text) else it
        }
        write(ui.copy(draft = draft.copy(pending = pending)))
        return "demo-$pendingId"
    }

    override fun confirmPending(pendingId: String): String? =
        answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "")

    override fun todo(
        todoId: String,
        kind: TodoActionKind,
        snoozeUntilMs: Long?,
        replyText: String,
        removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
    ): String? {
        val ui = read()
        val draft = ui.draft ?: return null
        val state = when (kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> TodoState.TODO_STATE_ADDED
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> TodoState.TODO_STATE_SNOOZED
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> TodoState.TODO_STATE_DISMISSED
            else -> TodoState.TODO_STATE_ADDED
        }
        write(ui.copy(draft = draft.copy(todos = draft.todos.map { if (it.id == todoId) it.copy(state = state) else it })))
        return "demo-$todoId"
    }

    override fun editTodoText(todoId: String, text: String, baseRevision: Long): String? {
        val ui = read()
        val draft = ui.draft ?: return null
        write(ui.copy(draft = draft.copy(todos = draft.todos.map { if (it.id == todoId) it.copy(text = text) else it })))
        return "demo-$todoId"
    }

    private fun pagerCount(ui: T1Ui): Int {
        val draft = ui.draft ?: return 0
        val pending = draft.pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN }
        val todos = draft.openTodoIds().size
        val letters = draft.letters.count { com.toptomcruise.missy.v2.data.domain.HomeDraftRules.isEmail(it.channel) }
        return pending + todos + letters
    }
}
