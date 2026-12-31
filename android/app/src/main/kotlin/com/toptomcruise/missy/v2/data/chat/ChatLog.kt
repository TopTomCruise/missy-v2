package com.toptomcruise.missy.v2.data.chat

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import org.json.JSONObject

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
 * 改名的 CARD（票 #380，內容在 [ChatRename]）：RENAME_PICK（對到多家，等他點）、RENAME_SAME（同名，等他決定）、
 * RENAMING、RENAMED（名稱沒再變時可復原）、RENAME_FAILED、RENAME_CONFLICT、RENAME_UNDONE。
 * 聯絡人（票 #375）：CONTACT_CREATED（人沒改過時可復原）、CONTACT_EXISTING（本來就有）、CONTACT_SAME（同名，等他決定）、
 * CONTACT_PICK（品牌同名，等他點要加到哪一家）、CONTACT_FAILED（沒送出，可再試）、CONTACT_UNDONE、CONTACT_KEPT（人改過，不收回）、
 * CONTACT_SENDING（整則訊息送出中的記號，不顯示）、CONTACT_UNCONFIRMED（送過、沒確認成功；再試用同一個編號、不再比對本機重複）。
 * 商機（DEAL_*）：同聯絡人那一組，多一個 DEAL_USED（雲端說已經用過，不收回）；
 * DEAL_RENAMED_UNNAMED（改了順手開的「未命名商機」的名字，內容在 [ChatRename]，brandId 放商機 id）與 DEAL_RENAME_UNDONE。
 * 待辦（TODO_*）：TODO_CREATED、TODO_DEAL_PICK（等他點掛哪一案）、TODO_PICK（品牌同名）、TODO_FAILED、TODO_UNDONE、
 * TODO_KEPT、TODO_SENDING（不顯示）、TODO_UNCONFIRMED。
 * 改期限（票 #521）：TODO_DUE_CHANGED（可復原）、TODO_DUE_UNDONE、TODO_DUE_FAILED（可再試）、TODO_DUE_CONFLICT（別台先改了／已完成）、TODO_DUE_KEPT（後面改過，不復原）。
 * 自我介紹（票 #495，卡片種類 PROFILE）：PROFILE_SHOWN（只是拿出來看）、PROFILE_SENDING、PROFILE_SAVED（可復原）、
 * PROFILE_UNDONE、PROFILE_FAILED（可再試）、PROFILE_CONFLICT（別處改過）、PROFILE_KEPT（後面改過，不復原）、
 * PROFILE_LISTENING（錄音送出中）、PROFILE_AUDIO_FAILED（沒聽成，錄音留著可再送）。
 * 查詢拿出的卡片（票 #419）：FOUND；[ChatEntry.actions] 放雲端給的定位（ChatCardRef），沒有「復原」。
 * MISSY：ASKED＝一個選擇題（票 #436），[ChatEntry.actions] 放它的選項。
 * RENAME_PICK、TODO_DEAL_PICK、*_PICK 是改成 ASKED 之前的舊紀錄。
 * 把還沒歸的那一場歸到品牌（票 #577，DRAFT_*）：DRAFT_SENDING（不顯示）、DRAFT_ASSIGNED（品牌卡，可復原）、
 * DRAFT_FAILED（可再試）、DRAFT_CONFLICT（別處改過）、DRAFT_UNDONE、DRAFT_KEPT（後面改過，不復原）。
 */
enum class ChatState {
    /** 票 #527：供應商這陣子讀不了那份檔案；檔案留著，晚點可以再試。 */
    FILE_LATER,
    SENDING, FAILED, DONE, CREATE_FAILED, CREATED, EXISTING, UNDONE, USED,
    RENAME_PICK, RENAME_SAME, RENAMING, RENAMED, RENAME_FAILED, RENAME_CONFLICT, RENAME_UNDONE,
    CONTACT_CREATED, CONTACT_EXISTING, CONTACT_SAME, CONTACT_PICK, CONTACT_FAILED, CONTACT_UNDONE, CONTACT_KEPT,
    CONTACT_SENDING, CONTACT_UNCONFIRMED,
    DEAL_CREATED, DEAL_EXISTING, DEAL_SAME, DEAL_PICK, DEAL_FAILED, DEAL_UNDONE, DEAL_KEPT, DEAL_USED,
    DEAL_SENDING, DEAL_UNCONFIRMED, DEAL_RENAMED_UNNAMED, DEAL_RENAME_UNDONE,
    TODO_CREATED, TODO_DEAL_PICK, TODO_PICK, TODO_FAILED, TODO_UNDONE, TODO_KEPT, TODO_SENDING, TODO_UNCONFIRMED,
    TODO_DUE_CHANGED, TODO_DUE_UNDONE, TODO_DUE_FAILED, TODO_DUE_CONFLICT, TODO_DUE_KEPT,
    /** 票 #543：提問卡出現在對話裡的位置；打字回答後那張結果卡的位置。 */
    TODO_ASK_SHOWN, TODO_ASK_ANSWERED,
    WATCH_CREATED, WATCH_FAILED, WATCH_UNDONE,
    PROFILE_SHOWN, PROFILE_SENDING, PROFILE_SAVED, PROFILE_UNDONE, PROFILE_FAILED, PROFILE_CONFLICT, PROFILE_KEPT,
    PROFILE_LISTENING, PROFILE_AUDIO_FAILED,
    COMPANY_INFO_SENDING, COMPANY_INFO_SAVED, COMPANY_INFO_UNDONE, COMPANY_INFO_FAILED, COMPANY_INFO_CONFLICT, COMPANY_INFO_KEPT,
    FOUND,
    ASKED,
    DRAFT_SENDING, DRAFT_ASSIGNED, DRAFT_FAILED, DRAFT_CONFLICT, DRAFT_UNDONE, DRAFT_KEPT,
}

/** 對話裡一次改名：改哪一家、原名（復原用）、新名稱、改之前的版本。 */
data class ChatRename(val brandId: String, val from: String, val to: String, val base: Long) {
    fun write(): String = JSONObject().put("brandId", brandId).put("from", from).put("to", to).put("base", base).toString()

    companion object {
        fun parse(json: String?): ChatRename? = runCatching {
            val saved = JSONObject(checkNotNull(json))
            ChatRename(saved.getString("brandId"), saved.getString("from"), saved.getString("to"), saved.getLong("base"))
        }.getOrNull()
    }
}

/** 卡片只記種類與 id；名稱畫的時候查。 */
data class ChatCard(val kind: String, val id: String) {
    companion object {
        const val BRAND = "brand"
        const val CONTACT = "contact"
        const val DEAL = "deal"
        const val TODO = "todo"
        /** Missy 拿出來問的那件待辦（票 #543）。 */
        const val TODO_ASK = "todo_ask"
        const val WATCH = "watch"
        /** 自我介紹（票 #495）；[id] 是 "me"，錄音那一筆是錄音的編號。 */
        const val PROFILE = "profile"
        /** 公司與產品資料（票 #463）。 */
        const val COMPANY_INFO = "company_info"
        /** 票 #527：他那一句夾著檔案（[id] 是檔案編號）；按了快捷鈕的記在種類裡，重送不用猜。 */
        const val FILE = "file"
        const val FILE_ANSWER = "file_answer"
        const val FILE_SAVE = "file_save"
        /** 選到的檔案收不下（[id] 是原因），沒有存任何檔案。 */
        const val FILE_REJECTED = "file_rejected"
        /** Missy 看過檔案講的那一則：重點、看不清楚的值、或問他要怎麼用。只留一天。 */
        const val FILE_REPLY = "file_reply"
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
    fun add(entry: ChatEntry, keepMs: Long = Retention.TRANSCRIPT_MS) = vault.insertChatEntry(workspaceId, entry, entry.createdAtMs + keepMs)

    /** 票 #527：從檔案讀出來的那幾則只留一天；打開對話時順手清掉到期的。 */
    fun prune(nowMs: Long) = vault.deleteExpiredChatEntries(nowMs)

    fun update(entry: ChatEntry) = vault.updateChatEntry(entry)

    /** 票 #527：雲端說要看檔案才答得了，這句話從此掛著那一份。 */
    fun link(id: String, card: ChatCard) = vault.linkChatEntryCard(id, card)

    /** 票 #527：「一天後清掉」那一行只在第一次用到時掛在哪一則下面。 */
    var fileNoteAt: String?
        get() = vault.setting("chat_file_note:$workspaceId")
        set(value) { value?.let { vault.putSetting("chat_file_note:$workspaceId", it) } }

    fun remove(id: String) = vault.deleteChatEntry(id)
}
