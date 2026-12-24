package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 這一種東西在對話紀錄裡用哪幾個記號。 */
internal data class ChatChildStates(
    val card: String,
    val sending: ChatState,
    val unconfirmed: ChatState,
    val same: ChatState,
    val failed: ChatState,
)

/**
 * 這一次在做哪一件：第幾則的第幾個動作、寫在紀錄的哪一格、掛在哪一家。
 * [sent]＝這個編號送出過、還不知道結果；[fromCard]＝按卡片上的鈕（不是整則訊息再送）。
 */
internal data class ChatChildAttempt(
    val userId: String,
    val index: Int,
    val slot: String,
    val brandId: String,
    val sent: Boolean,
    val fromCard: Boolean,
) {
    val step: String get() = "$userId:$index"
}

/**
 * 票 #375：掛在品牌底下的一件（聯絡人、商機）共用的流程：同一件只做一次、送到一半被關掉用同一個編號再送、
 * 品牌要先建好、品牌撞同名就等他點、做成後把同一件的其他鈕收掉。
 */
internal abstract class ChatBrandChild<W : Any>(
    protected val repository: () -> MissyRepository?,
    protected val brandNames: BrandNameController,
    private val clock: () -> Long,
) {
    protected abstract val states: ChatChildStates
    protected abstract val sameLabel: String
    protected abstract val pickVerb: String

    protected abstract fun name(wanted: W): String
    protected abstract fun brandId(wanted: W): String
    /** 要用「這一則的第幾個動作」建的品牌；null＝已經知道是哪一家。 */
    protected abstract fun brandStep(wanted: W): Int?
    protected abstract fun withBrand(wanted: W, brandId: String): W
    protected abstract fun action(wanted: W): ChatAction
    protected abstract fun wanted(action: ChatAction): W?
    /** 品牌有了之後真的去做。 */
    protected abstract suspend fun make(data: MissyRepository, at: ChatChildAttempt, wanted: W)

    /** 聽懂之後做第 [index] 個動作。同一則同一個位置只做一次。 */
    suspend fun create(data: MissyRepository, userId: String, index: Int, wanted: W) {
        val id = "$userId:$index"
        val known = data.chat.log.entry(id)
        // 送出中被關掉：同一個編號直接再送，雲端回同一張回執，不把自己剛建的當成別人。
        val sent = known?.state == states.sending
        if (!sent && (known != null || data.chat.log.entry("$id:ok") != null)) return
        attempt(data, userId, index, wanted, slot = id, sent = sent, fromCard = false)
    }

    /** 這一格還沒做完（送到一半、沒成功）。 */
    fun unfinished(entry: ChatEntry) = entry.state == states.sending || entry.state == states.unconfirmed || entry.state == states.failed

    /** 按卡片上的鈕：照那張卡記的那一件再做一次。 */
    suspend fun retry(data: MissyRepository, entry: ChatEntry) {
        val wanted = pending(entry) ?: return
        val userId = entry.id.substringBefore(':')
        val index = entry.id.split(':').getOrNull(1)?.toIntOrNull() ?: return
        val sent = entry.state == states.unconfirmed || entry.state == states.sending
        attempt(data, userId, index, wanted, slot = entry.id, sent = sent, fromCard = true)
    }

    /** 還沒做成的那一件要先建品牌、而那一步失敗了：回傳那一步的紀錄，讓它先重試。 */
    fun failedBrandStep(data: MissyRepository, entry: ChatEntry): ChatEntry? {
        val index = pending(entry)?.let(::brandStep) ?: return null
        val step = data.chat.log.entry("${entry.id.substringBefore(':')}:$index")
        return step?.takeIf { it.state == ChatState.CREATE_FAILED }
    }

    /** 這張卡下面那顆鈕；null＝不是這一種，或沒有要他做的事。 */
    open fun label(entry: ChatEntry): String? = when (entry.state) {
        states.failed, states.unconfirmed -> "再試一次"
        states.same -> sameLabel
        else -> null
    }

    protected fun brandName(brandId: String): String? = brandNames.list().rows.firstOrNull { it.brandId == brandId }?.name

    private suspend fun attempt(
        data: MissyRepository,
        userId: String,
        index: Int,
        wanted: W,
        slot: String,
        sent: Boolean,
        fromCard: Boolean,
    ) {
        val step = brandStep(wanted)
        val brandId = if (step != null) madeBrand(data, userId, step) else brandId(wanted)
        if (brandId == null) {
            waitForBrand(data, userId, checkNotNull(step), wanted, slot)
            return
        }
        // 留在卡片上的那一件要記真的品牌，之後才認得出是同一件、把舊鈕收掉。
        make(data, ChatChildAttempt(userId, index, slot, brandId, sent, fromCard), withBrand(wanted, brandId))
    }

    /** 這一則要建的那一家建好了沒；建好才往下做。 */
    private fun madeBrand(data: MissyRepository, userId: String, index: Int): String? =
        listOf("$userId:$index", "$userId:$index:ok")
            .mapNotNull(data.chat.log::entry)
            .firstOrNull { it.state == ChatState.CREATED && it.card?.kind == ChatCard.BRAND }
            ?.card?.id

    private fun waitForBrand(data: MissyRepository, userId: String, index: Int, wanted: W, slot: String) {
        val step = "$userId:$index"
        val same = data.chat.log.entries()
            .filter { (it.id == step || it.id.startsWith("$step:")) && it.state == ChatState.EXISTING }
            .mapNotNull { it.card?.id }
        if (same.isEmpty()) {
            put(data, slot, ChatKind.MISSY, "「${name(wanted)}」還沒加：品牌還沒建好。", states.failed, null, plan(wanted))
            return
        }
        // 品牌撞到同名、他還沒決定：列出那幾家讓他點。
        val choices = same.map { brandId ->
            val label = "$pickVerb「${brandName(brandId) ?: "原本那一家"}」"
            ChatChoice.of(label, ChatCardKind.CHAT_CARD_KIND_BRAND, brandId, plan(withBrand(wanted, brandId)))
        }
        ask(data, "$slot:ask-brand", slot, "「${name(wanted)}」要${pickVerb}原本那一家嗎？", choices)
    }

    /** 票 #436：列出選項讓他點；做出來的結果寫回 [slot]。 */
    protected fun ask(data: MissyRepository, id: String, slot: String, question: String, choices: List<ChatChoice>) {
        data.chat.log.remove(slot)
        add(data, id, ChatKind.MISSY, question, ChatState.ASKED, null, ChatChoices.write(choices))
    }

    /** 同名：列出現有的那幾筆；第一張帶「照樣新增」的鈕。 */
    protected fun askSame(data: MissyRepository, at: ChatChildAttempt, question: String, ids: List<String>, again: W, existing: ChatState) {
        ids.forEachIndexed { position, id ->
            if (position == 0) {
                put(data, at.slot, ChatKind.CARD, question, states.same, id, plan(again))
            } else {
                add(data, "${at.step}:same$position", ChatKind.CARD, "", existing, id)
            }
        }
    }

    /** 送之前先記下「送過了」。按卡片鈕的那張要一直看得到；整則訊息在送的那張先不顯示。 */
    protected fun markSending(data: MissyRepository, at: ChatChildAttempt, name: String, checked: W) {
        if (at.fromCard) {
            put(data, at.slot, ChatKind.MISSY, "「$name」還沒加好。", states.unconfirmed, null, plan(checked))
        } else {
            put(data, at.slot, ChatKind.MISSY, "", states.sending, null, plan(checked))
        }
    }

    protected fun notMade(data: MissyRepository, at: ChatChildAttempt, name: String, message: String, checked: W) =
        put(data, at.slot, ChatKind.MISSY, "「$name」還沒加：$message", states.unconfirmed, null, plan(checked))

    /** 「加好了。」整則只寫一次。 */
    protected fun createdText(data: MissyRepository, at: ChatChildAttempt): String =
        if (data.chat.log.entries().any { it.id.startsWith("${at.userId}:") && it.text.startsWith(CREATED_TEXT) }) "" else CREATED_TEXT

    /**
     * 做成了：這一件的其他鈕、以及之前的訊息為同一家同名留著的鈕一起收掉（別家的同名不動）。
     * 同一則裡的其他動作是另一件事（兩個商機各加「回電」），不收。
     */
    protected fun settle(data: MissyRepository, at: ChatChildAttempt, name: String) {
        val waiting = setOf(states.same, states.failed, states.unconfirmed)
        data.chat.log.entries()
            .filter { it.id != at.slot && it.state in waiting }
            .filter { entry ->
                entry.id == at.step || entry.id.startsWith("${at.step}:") || !entry.id.startsWith("${at.userId}:") &&
                    pending(entry).let { it != null && name(it) == name && brandId(it) == at.brandId }
            }
            .forEach { data.chat.log.update(it.copy(state = ChatState.DONE)) }
    }

    /** 那張卡記的是哪一件。 */
    protected fun pending(entry: ChatEntry): W? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(checkNotNull(entry.actions), it) }
            .build().actionsList.first().let(::wanted)
    }.getOrNull()

    protected fun plan(wanted: W): String = ProtoJson.write(ChatTurnResponse.newBuilder().addActions(action(wanted)))

    /** 寫在這個位置：原本有一張（沒成功、在等他點）就換掉。 */
    protected fun put(data: MissyRepository, slot: String, kind: ChatKind, text: String, state: ChatState, cardId: String?, actions: String? = null) {
        data.chat.log.remove(slot)
        add(data, slot, kind, text, state, cardId, actions)
    }

    protected fun add(data: MissyRepository, id: String, kind: ChatKind, text: String, state: ChatState, cardId: String?, actions: String? = null) =
        data.chat.log.add(ChatEntry(id, kind, text, state, cardId?.let { ChatCard(states.card, it) }, actions, clock()))
}
