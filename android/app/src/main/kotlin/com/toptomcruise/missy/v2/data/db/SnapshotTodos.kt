package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.TodoCard

/**
 * 沒有草稿的待辦（更新狀況、對話建的）換機、重裝後只有商機快照帶得回來：寫進同一張待辦表，
 * 首頁、單件頁與提醒才看得到。本機版號一樣或較新的不蓋；私人刪除掉的識別由 [Vault.saveTodo] 擋下。
 */
/**
 * 票 #543：雲端列出的提問待辦。版號不比本機舊才寫（送出後本機已是新版號、但結果文字要等這一份）；
 * 草稿已經不在這支手機的不寫回來。
 */
internal fun Vault.saveListedTodos(todos: List<TodoCard>) = transaction {
    for (todo in todos) {
        if (todo.draftId.isNotBlank() && draftRow(todo.draftId) == null) continue
        if (todo.revision >= (todo(todo.todoId)?.revision ?: 0L)) saveTodo(todo)
        saveSnapshotTodo(todo)
    }
}

internal fun Vault.mirrorDraftlessTodos(snapshot: DealSnapshot) {
    for (todo in snapshot.todosList) {
        if (todo.draftId.isBlank() && todo.revision > (todo(todo.todoId)?.revision ?: 0L)) saveTodo(todo)
    }
}
