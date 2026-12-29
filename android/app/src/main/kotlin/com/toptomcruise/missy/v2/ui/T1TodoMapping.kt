package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal fun toTodoView(todo: TodoCard, actions: TodoActionAvailability): TodoView {
    val due = todo.due
    val dueLabel = when {
        due.dueDate.isNotEmpty() -> formatDueDate(due.dueDate)
        due.hasDueAt() && due.dueAt.seconds > 0 -> T1Format.date(due.dueAt.seconds * 1000)
        else -> "期限待確認"
    }
    return TodoView(
        id = todo.todoId,
        text = todo.text,
        dueLabel = dueLabel,
        dueState = due.state,
        dueSource = due.source,
        timecode = todo.sourceRef.takeIf { it.startMs > 0 }?.let { T1Format.timecode(it.startMs) },
        quote = todo.sourceRef.excerpt,
        state = todo.state,
        autoState = todo.autoState,
        dealLabel = todo.dealShortName,
        snoozedUntil = if (todo.hasSnoozedUntil()) todo.snoozedUntil.seconds * 1000 else null,
        acceptsInput = todo.acceptsInput,
        quickReplies = todo.quickRepliesList,
        sourceRef = todo.sourceRef.takeIf { it.startMs > 0 },
        revision = todo.revision,
        actions = actions,
    )
}

internal fun formatDueDate(date: String): String = runCatching {
    T1Format.date(LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE))
}.getOrDefault(date)
