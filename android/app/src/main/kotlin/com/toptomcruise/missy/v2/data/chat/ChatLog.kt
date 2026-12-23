package com.toptomcruise.missy.v2.data.chat

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention

/** 與雲端同一組上限（cloud/src/chatProtocol.ts）：超過丟最舊的。 */
object ChatLimits {
    const val MAX_MESSAGES = 12
    const val MAX_MESSAGE_CHARS = 2000
}

enum class ChatKind { USER, MISSY, CARD }

/**
 * USER：SENDING（聽懂中或還在做）、FAILED（沒送成功）、DONE。
 * MISSY：DONE、CREATE_FAILED（沒建成，可再試）。
 * CARD：CREATED（沒被用過時可復原）、EXISTING（本來就有）、UNDONE、USED（雲端說已經用過）。
 */
enum class ChatState { SENDING, FAILED, DONE, CREATE_FAILED, CREATED, EXISTING, UNDONE, USED }

/** 卡片只記種類與 id；名稱畫的時候查。 */
data class ChatCard(val kind: String, val id: String) {
    companion object {
        const val BRAND = "brand"
    }
}

data class ChatEntry(
    val id: String,
    val kind: ChatKind,
    val text: String,
    val state: ChatState,
    val card: ChatCard? = null,
    /** 雲端聽懂、還沒做完的動作（proto JSON）；重送時照這份做，不再問一次。 */
    val actions: String? = null,
    val createdAtMs: Long,
)

/** 一個帳號的對話紀錄：只寫這一張表。 */
class ChatLog(private val vault: Vault, private val workspaceId: String) {
    fun entries(): List<ChatEntry> = vault.chatEntries(workspaceId)

    fun entry(id: String): ChatEntry? = vault.chatEntry(id)

    /** 同一個 id 只會有一筆：同一份回應收到兩次不會多一張卡。 */
    fun add(entry: ChatEntry) = vault.insertChatEntry(workspaceId, entry, entry.createdAtMs + Retention.TRANSCRIPT_MS)

    fun update(entry: ChatEntry) = vault.updateChatEntry(entry)

    fun remove(id: String) = vault.deleteChatEntry(id)
}
