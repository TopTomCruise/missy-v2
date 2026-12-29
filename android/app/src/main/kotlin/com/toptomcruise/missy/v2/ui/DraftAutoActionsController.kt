package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.data.state.DraftAutoUndoOutcome
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.assignDraftTodoDeal
import com.toptomcruise.missy.v2.data.state.draftAutoRevision
import com.toptomcruise.missy.v2.data.state.undoDraftAutoAction
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.util.UUID
import kotlinx.coroutines.Job

/** 票 #508：草稿上的歸案與自動待辦復原（由 T1Presenter 接線）；連網送出，等雲端回覆才改畫面。 */
internal class DraftAutoActionsController(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    var busy = false
        private set

    /** 同一個復原動作在成功前沿用同一個編號；回應遺失重送拿回同一份結果。 */
    private val mutationIds = mutableMapOf<String, String>()

    fun reset() {
        busy = false
        mutationIds.clear()
    }

    fun undoAssignment(draftId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT,
        "",
        "已復原歸屬",
        "沒有復原：後面已經改過",
    )

    fun undoTodo(draftId: String, todoId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_TODO,
        todoId,
        "已復原這件待辦",
        "沒有復原：這件待辦你改過",
    )

    fun undoAll(draftId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL,
        "",
        "已全部復原",
        "沒有復原：後面已經改過",
    )

    fun answerTodo(draftId: String, todoId: String, dealId: String) {
        val data = repository() ?: return
        if (busy) return
        if (!online()) {
            notify("沒有網路，連上後才能加入")
            return
        }
        val base = data.draftAutoRevision(draftId) ?: run {
            notify("這份草稿暫時打不開")
            return
        }
        val key = "$draftId|answer|$todoId|$dealId|$base"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        rebuild()
        launchBound launch@{
            val result = data.assignDraftTodoDeal(draftId, todoId, dealId, mutationId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is DraftAutoUndoOutcome.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is DraftAutoUndoOutcome.Applied -> {
                    val label = result.draft.todosList.firstOrNull { it.todoId == todoId }?.dealShortName.orEmpty()
                    notify(if (label.isBlank()) "已歸到並加入待辦" else "已歸到〈$label〉並加入待辦")
                }
                is DraftAutoUndoOutcome.Conflict -> notify("沒有加入：這件待辦剛在別處改過")
                is DraftAutoUndoOutcome.Failed -> notify(result.message)
            }
        }
    }

    private fun run(
        draftId: String,
        scope: DraftAutoUndoScope,
        todoId: String,
        doneMessage: String,
        conflictMessage: String,
    ) {
        val data = repository() ?: return
        if (busy) return
        if (!online()) {
            notify("沒有網路，連上後才能復原")
            return
        }
        val base = data.draftAutoRevision(draftId) ?: run {
            notify("這份草稿暫時打不開")
            return
        }
        val key = "$draftId|${scope.name}|$todoId|$base"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        rebuild()
        launchBound launch@{
            val result = data.undoDraftAutoAction(draftId, scope, todoId, mutationId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is DraftAutoUndoOutcome.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is DraftAutoUndoOutcome.Applied -> notify(
                    when {
                        result.keptTodoCount <= 0 -> doneMessage
                        scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT ->
                            "已復原歸屬，留下 ${numberWithUnit(result.keptTodoCount, "件")}你改過的待辦"
                        else -> "已全部復原，留下 ${numberWithUnit(result.keptTodoCount, "件")}你改過的待辦"
                    },
                )
                is DraftAutoUndoOutcome.Conflict -> notify(conflictMessage)
                is DraftAutoUndoOutcome.Failed -> notify(result.message)
            }
        }
    }
}
