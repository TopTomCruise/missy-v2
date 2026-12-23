package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatContactCreate
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository

/**
 * 票 #375：對話裡加聯絡人。做事交給聯絡人卡和聯絡人頁用的同一個 [ContactCardController]；
 * 這裡只寫對話紀錄：成功的出卡片，沒成功的寫哪一件、可以單獨再試。
 */
internal class ChatContacts(
    private val repository: () -> MissyRepository?,
    private val cards: ContactCardController,
    private val brandNames: BrandNameController,
    private val clock: () -> Long,
) {
    /** 聽懂之後做第 [index] 個動作。同一則同一個位置只做一次。 */
    suspend fun create(data: MissyRepository, userId: String, index: Int, wanted: ChatContactCreate) {
        val id = "$userId:$index"
        val known = data.chat.log.entry(id)
        // 送出中被關掉：同一個編號直接再送，雲端回同一張回執，不把自己剛建的當成別人。
        val sent = known?.state == ChatState.CONTACT_SENDING
        if (!sent && (known != null || data.chat.log.entry("$id:ok") != null)) return
        attempt(data, userId, index, wanted, slot = id, sent = sent)
    }

    /** 按「再試一次」「另外加一位」「加到『X』」：照那張卡記的那一件再做一次。 */
    suspend fun retry(data: MissyRepository, entry: ChatEntry) {
        val wanted = pending(entry) ?: return
        val userId = entry.id.substringBefore(':')
        val index = entry.id.split(':').getOrNull(1)?.toIntOrNull() ?: return
        attempt(data, userId, index, wanted, slot = entry.id, sent = entry.state == ChatState.CONTACT_UNCONFIRMED, fromCard = true)
    }

    /** 還沒做成的那一件要先建品牌、而那一步失敗了：回傳那一步的紀錄，讓它先重試。 */
    fun failedBrandStep(data: MissyRepository, entry: ChatEntry): ChatEntry? {
        val wanted = pending(entry)?.takeIf { it.hasBrandActionIndex() } ?: return null
        val step = data.chat.log.entry("${entry.id.substringBefore(':')}:${wanted.brandActionIndex}")
        return step?.takeIf { it.state == ChatState.CREATE_FAILED }
    }

    fun label(entry: ChatEntry): String? = when (entry.state) {
        ChatState.CONTACT_FAILED, ChatState.CONTACT_UNCONFIRMED -> "再試一次"
        ChatState.CONTACT_SAME -> "另外加一位"
        ChatState.CONTACT_PICK -> brandNames.list().rows.firstOrNull { it.brandId == pending(entry)?.brandId }?.let { "加到「${it.name}」" }
        else -> null
    }

    fun card(entry: ChatEntry): ChatContactCardView? {
        val id = entry.card?.takeIf { it.kind == ChatCard.CONTACT }?.id ?: return null
        if (entry.state == ChatState.CONTACT_UNDONE) return ChatContactCardView(id, card = null, note = "已復原")
        val state = cards.state(id)
        val contact = cards.contact(id)
        return ChatContactCardView(
            contactId = id,
            card = state,
            note = when {
                state == null -> "已刪除"
                entry.state == ChatState.CONTACT_KEPT -> "你改過「${contact?.name.orEmpty()}」了，留著沒收回。"
                else -> null
            },
            canUndo = state != null && entry.state == ChatState.CONTACT_CREATED,
        )
    }

    /** 「復原」：建立之後沒人改過才收回。回傳要跟使用者說的話。 */
    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        val id = entry.card?.id ?: return null
        val contact = cards.contact(id)
        // 打了還沒存的字也是「人改過」。
        if (contact != null && (cards.hasUnsaved(id) || contact.fingerprint() != entry.actions)) {
            data.chat.log.update(entry.copy(state = ChatState.CONTACT_KEPT))
            return null
        }
        val removed = contact == null || cards.remove(id)
        if (repository() !== data) return null
        if (!removed) return "沒有復原，請連上網路後再按一次。"
        cards.discard(id)
        data.chat.log.update(entry.copy(state = ChatState.CONTACT_UNDONE))
        return null
    }

    /** [sent]＝這個編號送出過、還不知道結果；[fromCard]＝按卡片上的鈕（不是整則訊息再送）。 */
    private suspend fun attempt(
        data: MissyRepository,
        userId: String,
        index: Int,
        wanted: ChatContactCreate,
        slot: String,
        sent: Boolean,
        fromCard: Boolean = false,
    ) {
        val name = wanted.name
        val brandId = if (wanted.hasBrandActionIndex()) madeBrand(data, userId, wanted.brandActionIndex) else wanted.brandId
        if (brandId == null) {
            waitForBrand(data, userId, wanted, slot)
            return
        }
        val action = wanted.toBuilder().setBrandId(brandId)
        if (!sent && !wanted.allowDuplicate) {
            val same = cards.sameName(brandId, name)
            if (same.isNotEmpty()) {
                val again = action.setAllowDuplicate(true).build()
                same.forEachIndexed { at, contact ->
                    if (at == 0) {
                        put(data, slot, ChatKind.CARD, "已經有「$name」了。要另外加一位嗎？", ChatState.CONTACT_SAME, contact.id, plan(again))
                    } else {
                        add(data, "$userId:$index:same$at", ChatKind.CARD, "", ChatState.CONTACT_EXISTING, contact.id)
                    }
                }
                return
            }
        }
        val phones = splitPhones(wanted.phonesList)
        cards.duplicate(phones.mobile, wanted.email.ifBlank { null })?.takeUnless { sent }?.let { (contact, reason) ->
            put(data, slot, ChatKind.CARD, "這個${reason}已經有聯絡人了。", ChatState.CONTACT_EXISTING, contact.id)
            return
        }
        val email = wanted.email.takeIf { ContactRules.emailValid(it) }
        val draft = ContactDraft(
            name = name,
            brandIds = listOf(brandId),
            phone = phones.mobile,
            companyPhone = phones.office,
            phoneExtension = phones.extension,
            lineName = wanted.lineName.ifBlank { null },
            email = email,
            company = wanted.company.ifBlank { null },
            title = wanted.title.ifBlank { null },
            origin = ContactOrigin.CHAT,
        )
        // 同名檢查過了才送：送到一半被關掉，重送不會把自己剛建的當成「已經有」。
        val checked = action.setAllowDuplicate(true).build()
        // 送之前先記下「送過了」。按卡片鈕的那張要一直看得到；整則訊息在送的那張先不顯示。
        if (fromCard) {
            put(data, slot, ChatKind.MISSY, "「$name」還沒加好。", ChatState.CONTACT_UNCONFIRMED, null, plan(checked))
        } else {
            put(data, slot, ChatKind.MISSY, "", ChatState.CONTACT_SENDING, null, plan(checked))
        }
        val outcome = cards.create(draft, "cm_contact_${userId}_$index")
        if (repository() !== data) return
        when (outcome) {
            is ContactCreateOutcome.Saved -> {
                val text = when {
                    wanted.email.isNotBlank() && email == null -> "加好了。信箱格式不對，先沒填。"
                    data.chat.log.entries().any { it.id.startsWith("$userId:") && it.text.startsWith(CREATED_TEXT) } -> ""
                    else -> CREATED_TEXT
                }
                put(data, slot, ChatKind.CARD, text, ChatState.CONTACT_CREATED, outcome.contact.id, outcome.contact.fingerprint())
                settle(data, "$userId:$index", slot, name, brandId)
            }
            is ContactCreateOutcome.Existing ->
                put(data, slot, ChatKind.CARD, "已經有這位聯絡人了。", ChatState.CONTACT_EXISTING, outcome.contact.id)
            is ContactCreateOutcome.Failed ->
                put(data, slot, ChatKind.MISSY, "「$name」還沒加：${outcome.message}", ChatState.CONTACT_UNCONFIRMED, null, plan(checked))
            ContactCreateOutcome.Abandoned -> Unit
        }
    }

    /** 這一則要建的那一家建好了沒；建好才往下做。 */
    private fun madeBrand(data: MissyRepository, userId: String, index: Int): String? =
        listOf("$userId:$index", "$userId:$index:ok")
            .mapNotNull(data.chat.log::entry)
            .firstOrNull { it.state == ChatState.CREATED && it.card?.kind == ChatCard.BRAND }
            ?.card?.id

    private fun waitForBrand(data: MissyRepository, userId: String, wanted: ChatContactCreate, slot: String) {
        val step = "$userId:${wanted.brandActionIndex}"
        val same = data.chat.log.entries()
            .filter { (it.id == step || it.id.startsWith("$step:")) && it.state == ChatState.EXISTING }
            .mapNotNull { it.card?.id }
        if (same.isEmpty()) {
            put(data, slot, ChatKind.MISSY, "「${wanted.name}」還沒加：品牌還沒建好。", ChatState.CONTACT_FAILED, null, plan(wanted))
            return
        }
        // 品牌撞到同名、他還沒決定：列出那幾家讓他點。
        same.forEachIndexed { at, brandId ->
            val there = plan(wanted.toBuilder().setBrandId(brandId).build())
            val text = if (at == 0) "「${wanted.name}」要加到原本那一家嗎？" else ""
            if (at == 0) {
                put(data, slot, ChatKind.MISSY, text, ChatState.CONTACT_PICK, null, there)
            } else {
                add(data, "$slot:pick$at", ChatKind.MISSY, text, ChatState.CONTACT_PICK, null, there)
            }
        }
    }

    /** 這一位加好了：同一件事的其他鈕、以及之前為同一家同名留著的鈕一起收掉（別家的同名不動）。 */
    private fun settle(data: MissyRepository, step: String, done: String, name: String, brandId: String) {
        val waiting = setOf(ChatState.CONTACT_SAME, ChatState.CONTACT_PICK, ChatState.CONTACT_FAILED, ChatState.CONTACT_UNCONFIRMED)
        data.chat.log.entries()
            .filter { it.id != done && it.state in waiting }
            .filter { entry ->
                entry.id == step || entry.id.startsWith("$step:") ||
                    pending(entry).let { it != null && it.name == name && it.brandId == brandId }
            }
            .forEach { data.chat.log.update(it.copy(state = ChatState.DONE)) }
    }

    private fun pending(entry: ChatEntry): ChatContactCreate? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(checkNotNull(entry.actions), it) }
            .build().actionsList.first().takeIf(ChatAction::hasContactCreate)?.contactCreate
    }.getOrNull()

    private fun plan(wanted: ChatContactCreate): String = ProtoJson.write(
        ChatTurnResponse.newBuilder().addActions(ChatAction.newBuilder().setAction("contact.create").setContactCreate(wanted)),
    )

    /** 寫在這個位置：原本有一張（沒成功、在等他點）就換掉。 */
    private fun put(data: MissyRepository, slot: String, kind: ChatKind, text: String, state: ChatState, contactId: String?, actions: String? = null) {
        data.chat.log.remove(slot)
        add(data, slot, kind, text, state, contactId, actions)
    }

    private fun add(data: MissyRepository, id: String, kind: ChatKind, text: String, state: ChatState, contactId: String?, actions: String? = null) =
        data.chat.log.add(ChatEntry(id, kind, text, state, contactId?.let { ChatCard(ChatCard.CONTACT, it) }, actions, clock()))
}

/** 打字給的號碼分成手機與公司電話（含分機）。 */
internal data class ChatPhones(val mobile: String?, val office: String?, val extension: String?)

internal fun splitPhones(phones: List<String>): ChatPhones {
    var mobile: String? = null
    var office: String? = null
    var extension: String? = null
    phones.forEach { raw ->
        val ext = EXTENSION.find(raw)
        val number = (if (ext == null) raw else raw.removeRange(ext.range)).trim()
        val digits = number.filter(Char::isDigit)
        if (digits.startsWith("09") || digits.startsWith("8869")) {
            if (mobile == null) mobile = number
        } else if (office == null) {
            office = number
            extension = ext?.groupValues?.get(1)
        }
    }
    return ChatPhones(mobile, office, extension)
}

private val EXTENSION = Regex("[ ]*(?:分機|轉接|轉|[Ee][Xx][Tt]\\.?|#)[ ]*(\\d{1,6})$")

/** 只有動作真的成功才寫這句。 */
internal const val CREATED_TEXT = "加好了。"

/** [card] 是 null＝只寫 [note]。 */
data class ChatContactCardView(
    val contactId: String,
    val card: ContactCardState?,
    val note: String? = null,
    val canUndo: Boolean = false,
)
