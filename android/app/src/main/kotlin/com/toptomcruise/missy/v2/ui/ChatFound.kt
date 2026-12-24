package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.readChatTodo
import kotlinx.coroutines.Job
import kotlinx.coroutines.yield

/**
 * 票 #419：查詢拿出的卡片。紀錄只記是哪一筆，畫的時候讀手機上那一份（就是商機頁那一列）；
 * 手機還沒有就用現有的讀取方法補。查詢沒有建立任何東西，所以沒有「復原」。
 */
internal class ChatFound(
    private val repository: () -> MissyRepository?,
    private val todos: DealTodoController,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    private val reading = mutableSetOf<String>()
    /** 跟雲端讀過了：手機上還是沒有就是刪掉了。 */
    private val read = mutableSetOf<String>()
    private val unread = mutableSetOf<String>()

    fun reset() {
        reading.clear()
        read.clear()
        unread.clear()
    }

    fun card(data: MissyRepository, entry: ChatEntry): ChatTodoCardView? {
        val id = entry.card?.id ?: return null
        val seen = todos.seen(id, clock())
        if (seen != null) {
            return ChatTodoCardView(id, seen.brandId, seen.dealName, seen.row, note = seen.goneNote())
        }
        val note = when (id) {
            in read -> "已刪除"
            in unread -> "現在讀不到"
            else -> "正在讀取".also { load(data, entry, id) }
        }
        return ChatTodoCardView(id, note = note)
    }

    fun label(entry: ChatEntry): String? {
        if (entry.state != ChatState.FOUND) return null
        val id = entry.card?.id ?: return null
        return "再試一次".takeIf { id in unread && todos.seen(id, clock()) == null }
    }

    /** 重畫時 [card] 會再讀一次。 */
    fun retry(entry: ChatEntry) {
        unread -= entry.card?.id ?: return
        rebuild()
    }

    private fun load(data: MissyRepository, entry: ChatEntry, id: String) {
        val ref = runCatching {
            ChatCardRef.newBuilder().also { ProtoJson.parseInto(checkNotNull(entry.actions), it) }.build()
        }.getOrNull() ?: return
        if (!reading.add(id)) return
        launchBound {
            // 現在正在組畫面：讓這一輪畫完再讀、再重畫。
            yield()
            val done = data.readChatTodo(ref.dealId, ref.draftId)
            reading -= id
            if (repository() !== data) return@launchBound
            if (done) read += id else unread += id
            rebuild()
        }
    }
}

/** 那一列不能點的原因；還能點的回 null。 */
internal fun SeenTodo.goneNote(): String? = when {
    done -> "「$text」已完成。"
    dismissed -> "「$text」已移除。"
    row == null -> "「$text」稍後再看。"
    else -> null
}
