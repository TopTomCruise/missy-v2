package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.CreateDeal
import com.toptomcruise.missy.v2.CreateDealNote
import com.toptomcruise.missy.v2.CreateTodoRequest
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.DealNote
import com.toptomcruise.missy.v2.DealNoteMutationResult
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.EditDealNote
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoMutationResult
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.UndoCreateDealNoteResult
import com.toptomcruise.missy.v2.UndoCreateTodoResult
import com.toptomcruise.missy.v2.WorkspaceDeals
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson

/**
 * 票 #443：品牌、聯絡人走 [base]，商機、往來、待辦照雲端的規則留著——
 * 同一個編號重送拿回同一筆；只收得回沒人動過的；收掉的不算商機用過。
 */
class DealFakeCloud(val base: FakeCloudApi = FakeCloudApi()) : CloudApi by base {
    val deals = LinkedHashMap<String, Deal>()
    val notes = LinkedHashMap<String, DealNote>()
    val todos = LinkedHashMap<String, TodoCard>()
    private val made = mutableMapOf<String, String>()

    /** 下一次寫往來／待辦：雲端記下了，回應在路上掉了。 */
    var loseReplyOnce = false
    /** 雲端不收待辦。 */
    var refuseTodos = false

    private fun lose() {
        if (!loseReplyOnce) return
        loseReplyOnce = false
        throw ApiException.network(java.io.IOException("回應在網路途中遺失"))
    }

    private fun applied() = Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)

    fun seedDeal(dealId: String, brandId: String, name: String, stage: DealStage = DealStage.DEAL_STAGE_PROSPECT): Deal =
        Deal.newBuilder().setWorkspaceId("ws_test").setDealId(dealId).setBrandId(brandId).setShortName(name)
            .setStage(stage).setRevision(1).build().also { deals[dealId] = it }

    fun notesOf(dealId: String) = notes.values.filter { it.dealId == dealId }

    fun liveTodos(dealId: String) = todos.values.filter { it.dealId == dealId && it.state != TodoState.TODO_STATE_DISMISSED }

    override suspend fun createDeal(brandId: String, bodyJson: String): DealMutationResult {
        val request = CreateDeal.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val id = made.getOrPut(request.mutation.clientMutationId) {
            val stage = request.stage.takeIf { it != DealStage.DEAL_STAGE_UNSPECIFIED } ?: DealStage.DEAL_STAGE_PROSPECT
            seedDeal("deal_${deals.size + 1}_made", brandId, request.shortName, stage).dealId
        }
        return DealMutationResult.newBuilder().setReceipt(applied()).setDeal(deals.getValue(id)).build()
    }

    override suspend fun workspaceDeals(): WorkspaceDeals =
        WorkspaceDeals.newBuilder().setWorkspaceId("ws_test").addAllDeals(deals.values).build()

    override suspend fun dealSnapshot(dealId: String): DealSnapshot {
        val deal = deals[dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
        return DealSnapshot.newBuilder().setWorkspaceId("ws_test").setDeal(deal)
            .addAllNotes(notesOf(dealId)).addAllTodos(todos.values.filter { it.dealId == dealId }).build()
    }

    private fun bumpNotes(dealId: String): Deal {
        val deal = deals.getValue(dealId)
        val next = deal.toBuilder().setNotesRevision(deal.notesRevision + 1)
            .setLastNoteOn(notesOf(dealId).maxOfOrNull { it.occurredOn }.orEmpty()).build()
        deals[dealId] = next
        return next
    }

    private fun noteResult(dealId: String, noteId: String) = DealNoteMutationResult.newBuilder()
        .setReceipt(applied()).setDeal(deals.getValue(dealId)).addAllNotes(notesOf(dealId)).setCreatedNoteId(noteId).build()

    override suspend fun createDealNote(dealId: String, bodyJson: String): DealNoteMutationResult {
        val request = CreateDealNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val id = made.getOrPut(request.mutation.clientMutationId) {
            val noteId = "note_${if (request.imported) "imp_" else ""}${notes.size + 1}"
            notes[noteId] = DealNote.newBuilder().setNoteId(noteId).setDealId(dealId).setText(request.text)
                .setOccurredOn(request.occurredOn).setImported(request.imported).setRevision(1).build()
            bumpNotes(dealId)
            noteId
        }
        lose()
        return noteResult(dealId, id)
    }

    override suspend fun editDealNote(noteId: String, bodyJson: String): DealNoteMutationResult {
        val request = EditDealNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val note = notes.getValue(noteId)
        notes[noteId] = note.toBuilder().setText(request.text).setOccurredOn(request.occurredOn).setRevision(note.revision + 1).build()
        bumpNotes(note.dealId)
        return noteResult(note.dealId, "")
    }

    override suspend fun undoCreateDealNote(noteId: String): UndoCreateDealNoteResult {
        val note = notes[noteId] ?: throw ApiException("not_found", 404, "找不到這筆紀錄")
        if (!note.imported || note.revision != 1L) throw ApiException("conflict", 409, "這筆紀錄已經改過，不能復原")
        notes.remove(noteId)
        val deal = bumpNotes(note.dealId)
        return UndoCreateDealNoteResult.newBuilder().setNoteId(noteId).setDeal(deal).addAllNotes(notesOf(note.dealId)).build()
    }

    override suspend fun createTodo(dealId: String, bodyJson: String): TodoMutationResult {
        if (refuseTodos) throw ApiException("upstream_unavailable", 502, "雲端沒有收下這件待辦")
        val request = CreateTodoRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val id = made.getOrPut(request.mutation.clientMutationId) {
            val todoId = "todo_${todos.size + 1}"
            val due = TodoDue.newBuilder().setState(TodoDueState.TODO_DUE_STATE_FIXED).setDueDate(request.dueDate)
            todos[todoId] = TodoCard.newBuilder().setWorkspaceId("ws_test").setTodoId(todoId).setDealId(dealId)
                .setText(request.text).setState(TodoState.TODO_STATE_ADDED).setRevision(1).setDue(due).build()
            todoId
        }
        lose()
        return TodoMutationResult.newBuilder().setReceipt(applied()).setTodo(todos.getValue(id)).build()
    }

    override suspend fun undoCreateTodo(todoId: String, bodyJson: String): UndoCreateTodoResult {
        val todo = todos[todoId] ?: throw ApiException("not_found", 404, "找不到這張待辦")
        if (todo.revision != 1L || todo.state != TodoState.TODO_STATE_ADDED) throw ApiException("conflict", 409, "這件待辦已經動過，不能復原")
        val gone = todo.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).setRevision(2).build()
        todos[todoId] = gone
        return UndoCreateTodoResult.newBuilder().setTodo(gone).build()
    }

    /** 雲端的 brandInUse：底下還有商機就不能收。 */
    override suspend fun undoCreateBrand(brandId: String) {
        if (deals.values.any { it.brandId == brandId }) throw ApiException("conflict", 409, "這個品牌已經用過，不能復原")
        base.undoCreateBrand(brandId)
    }

    override suspend fun undoCreateDeal(dealId: String) {
        val deal = deals[dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
        if (deal.revision != 1L || notesOf(dealId).isNotEmpty() || liveTodos(dealId).isNotEmpty()) {
            throw ApiException("conflict", 409, "這個商機已經用過，不能復原")
        }
        deals.remove(dealId)
    }
}
