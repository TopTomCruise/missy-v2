package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.yield

/**
 * 票 #419：查詢拿出的卡片。紀錄只記是哪一種、哪一筆，畫的時候讀手機上那一份（就是原畫面那一列）；
 * 手機還沒有就用現有的讀取方法補。查詢沒有建立任何東西，所以沒有「復原」。
 */
internal class ChatFound(
    private val repository: () -> MissyRepository?,
    private val todos: DealTodoController,
    private val brands: BrandNameController,
    private val deals: DealNameController,
    private val contacts: ContactCardController,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    private val reading = mutableSetOf<String>()
    /** 跟雲端讀過了：手機上還是沒有就是刪掉了。 */
    private val read = mutableSetOf<String>()
    /** 讀了但下不了結論的；值是卡片上那一行，可以再讀一次。 */
    private val unread = mutableMapOf<String, String>()

    fun reset() {
        reading.clear()
        read.clear()
        unread.clear()
    }

    fun todo(data: MissyRepository, entry: ChatEntry): ChatTodoCardView? {
        val id = entry.idOf(ChatCard.TODO) ?: return null
        val seen = todos.seen(id, clock()) ?: return ChatTodoCardView(id, note = missing(data, entry))
        here(entry)
        return ChatTodoCardView(id, seen.brandId, seen.dealName, seen.row, note = seen.goneNote())
    }

    fun brand(data: MissyRepository, entry: ChatEntry, rows: Map<String, BrandRowView>): ChatBrandCardView? {
        val id = entry.idOf(ChatCard.BRAND) ?: return null
        val row = rows[id] ?: return ChatBrandCardView(id, row = null, note = missing(data, entry))
        here(entry)
        return ChatBrandCardView(id, row)
    }

    fun deal(data: MissyRepository, entry: ChatEntry): ChatDealCardView? {
        val id = entry.idOf(ChatCard.DEAL) ?: return null
        val seen = deals.seen(id, clock())
            ?: return ChatDealCardView(id, brandId = "", deal = null, note = missing(data, entry))
        here(entry)
        return ChatDealCardView(id, seen.brandId, seen.row)
    }

    fun contact(data: MissyRepository, entry: ChatEntry): ChatContactCardView? {
        val id = entry.idOf(ChatCard.CONTACT) ?: return null
        val state = contacts.cloudState(id) ?: return ChatContactCardView(id, card = null, note = missing(data, entry))
        here(entry)
        return ChatContactCardView(id, state)
    }

    /** 要在卡片畫完之後問：畫得出來的那一筆就沒有要重讀的。 */
    fun label(entry: ChatEntry): String? =
        "再試一次".takeIf { entry.state == ChatState.FOUND && entry.key() in unread }

    /** 重畫時那張卡會再讀一次。 */
    fun retry(entry: ChatEntry) {
        unread.remove(entry.key() ?: return) ?: return
        rebuild()
    }

    private fun ChatEntry.idOf(kind: String): String? = card?.takeIf { it.kind == kind }?.id

    private fun ChatEntry.key(): String? = card?.let { "${it.kind}:${it.id}" }

    private fun here(entry: ChatEntry) {
        unread -= entry.key() ?: return
    }

    /** 手機上沒有這一筆時卡片上那一行；第一次順便去讀。 */
    private fun missing(data: MissyRepository, entry: ChatEntry): String {
        val key = entry.key().orEmpty()
        if (key in read) return "已刪除"
        unread[key]?.let { return it }
        load(data, entry, key)
        return "正在讀取"
    }

    private fun load(data: MissyRepository, entry: ChatEntry, key: String) {
        val kind = entry.card?.kind ?: return
        val ref = runCatching {
            ChatCardRef.newBuilder().also { ProtoJson.parseInto(checkNotNull(entry.actions), it) }.build()
        }.getOrNull() ?: return
        if (!reading.add(key)) return
        launchBound {
            // 現在正在組畫面：讓這一輪畫完再讀、再重畫。
            yield()
            val result = when (kind) {
                ChatCard.BRAND -> brands.fetch(data)
                ChatCard.DEAL -> deals.fetch(data, ref.id)
                ChatCard.CONTACT -> contacts.fetch(data)
                else -> todos.fetch(data, ref.dealId, ref.draftId)
            }
            reading -= key
            if (repository() !== data) return@launchBound
            when (result) {
                CloudRead.DONE -> read += key
                CloudRead.FAILED -> unread[key] = "現在讀不到"
                CloudRead.SENDING -> unread[key] = "還在送出"
            }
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
