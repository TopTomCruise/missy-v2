package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealSnapshot

/**
 * 沒有草稿的待辦（更新狀況、對話建的）換機、重裝後只有商機快照帶得回來：寫進同一張待辦表，
 * 首頁、單件頁與提醒才看得到。本機版號一樣或較新的不蓋；私人刪除掉的識別由 [Vault.saveTodo] 擋下。
 */
internal fun Vault.mirrorDraftlessTodos(snapshot: DealSnapshot) {
    for (todo in snapshot.todosList) {
        if (todo.draftId.isBlank() && todo.revision > (todo(todo.todoId)?.revision ?: 0L)) saveTodo(todo)
    }
}
