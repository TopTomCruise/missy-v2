package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.net.ProtoJson
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * 票 #436：一個選項。[card]＝某一筆（ChatCardRef 的 JSON），畫原本的卡片；
 * [pending]＝按下去由手機直接做的那一件，沒有就是替他說這句話。
 * [picks]＝文字鈕指著的那一筆（票 #577「是」）：照樣說那句話，另外告訴雲端指的是它。
 */
internal data class ChatChoice(val label: String, val card: String? = null, val pending: String? = null, val picks: String? = null) {
    val ref: ChatCardRef? get() = parseRef(card)
    val pickedRef: ChatCardRef? get() = parseRef(picks)

    private fun parseRef(json: String?): ChatCardRef? = json?.let {
        runCatching { ChatCardRef.newBuilder().also { builder -> ProtoJson.parseInto(it, builder) }.build() }.getOrNull()
    }

    companion object {
        fun of(label: String, ref: ChatCardRef, pending: String? = null) = ChatChoice(label, ProtoJson.write(ref), pending)

        fun of(label: String, kind: ChatCardKind, id: String, pending: String) =
            of(label, ChatCardRef.newBuilder().setKind(kind).setId(id).build(), pending)
    }
}

/** 選項卡片下面那顆鈕的字。 */
private val PICK_WORDS = mapOf(
    ChatCardKind.CHAT_CARD_KIND_TODO to "就這件",
    ChatCardKind.CHAT_CARD_KIND_BRAND to "就這家",
    ChatCardKind.CHAT_CARD_KIND_DEAL to "就這個",
    ChatCardKind.CHAT_CARD_KIND_CONTACT to "就這位",
)

/** 雲端回覆裡的選項；不認得的種類（更新的雲端）就不給按。 */
internal fun choicesIn(plan: ChatTurnResponse): List<ChatChoice> = plan.optionsList.mapNotNull { option ->
    if (!option.hasCard()) {
        val picks = if (option.hasPicks()) ProtoJson.write(option.picks) else null
        return@mapNotNull option.label.takeIf(String::isNotBlank)?.let { ChatChoice(it, picks = picks) }
    }
    PICK_WORDS[option.card.kind]?.let { ChatChoice.of(it, option.card) }
}

/**
 * 一題的選項存在那一則紀錄裡，只寫一次。按了哪一個、還能不能按，看後面的對話：
 * 按下去記成一則他說的話（編號由題目和第幾個決定），重開、重送都算得出同一個結果。
 */
internal object ChatChoices {
    /** 一題最多幾個（雲端 MAX_CHAT_OPTIONS）。 */
    const val MAX = 4
    private const val PREFIX = "pick_"

    /** [all]＝選品牌那一題，全部留著。 */
    fun write(choices: List<ChatChoice>, all: Boolean = false): String {
        val list = JSONArray()
        choices.take(if (all) choices.size else MAX).forEach { choice ->
            list.put(
                JSONObject().put("label", choice.label).putOpt("card", choice.card).putOpt("pending", choice.pending)
                    .putOpt("picks", choice.picks),
            )
        }
        return list.toString()
    }

    fun parse(json: String?): List<ChatChoice> = runCatching {
        val list = JSONArray(checkNotNull(json))
        List(list.length()) { index ->
            val item = list.getJSONObject(index)
            ChatChoice(
                item.getString("label"),
                item.optString("card").ifEmpty { null },
                item.optString("pending").ifEmpty { null },
                item.optString("picks").ifEmpty { null },
            )
        }
    }.getOrDefault(emptyList())

    fun optionId(questionId: String, index: Int) = "$questionId#$index"

    fun pickId(questionId: String, index: Int) = "${picksOf(questionId)}$index"

    fun isPick(entryId: String) = entryId.startsWith(PREFIX)

    /** 按了第幾個；還沒按是 null。 */
    fun chosen(entries: List<ChatEntry>, questionId: String): Int? {
        val prefix = picksOf(questionId)
        return entries.firstOrNull { it.id.startsWith(prefix) && ':' !in it.id }?.id?.removePrefix(prefix)?.toIntOrNull()
    }

    /** 還能按：沒按過、後面也沒有講別的事。同一則訊息的另一題按掉不算講別的事。 */
    fun open(entries: List<ChatEntry>, questionId: String): Boolean {
        if (chosen(entries, questionId) != null) return false
        val sameTurn = turnOf(questionId)
        return entries.asSequence().dropWhile { it.id != questionId }.drop(1)
            .none { it.kind == ChatKind.USER && !it.id.startsWith(sameTurn) }
    }

    /** 按下去那則話是哪一題的第幾個。 */
    fun picked(entries: List<ChatEntry>, pickId: String): Pair<ChatEntry, Int>? {
        val index = pickId.substringAfterLast('_').toIntOrNull() ?: return null
        val question = entries.firstOrNull { it.state == ChatState.ASKED && pickId(it.id, index) == pickId } ?: return null
        return question to index
    }

    /** 按的是指著某一筆的文字鈕：指的是哪一筆。 */
    fun pickedRef(entries: List<ChatEntry>, pickId: String): ChatCardRef? =
        picked(entries, pickId)?.let { (question, index) -> parse(question.actions).getOrNull(index)?.pickedRef }

    private fun turnOf(questionId: String) = "$PREFIX${key(questionId.substringBefore(':'))}_"

    private fun picksOf(questionId: String) = "${turnOf(questionId)}${key(questionId)}_"

    /** 固定長度：雲端的 request_id 有長度和字元限制，一題接一題也不會越長。 */
    private fun key(text: String) = UUID.nameUUIDFromBytes(text.toByteArray()).toString().replace("-", "")
}
