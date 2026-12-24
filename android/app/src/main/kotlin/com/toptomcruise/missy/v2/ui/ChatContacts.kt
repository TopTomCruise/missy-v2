package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatContactCreate
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.state.MissyRepository

/**
 * 票 #375：對話裡加聯絡人。做事交給聯絡人卡和聯絡人頁用的同一個 [ContactCardController]；
 * 流程（重送、重試、等品牌）跟商機共用 [ChatBrandChild]。
 */
internal class ChatContacts(
    repository: () -> MissyRepository?,
    private val cards: ContactCardController,
    brandNames: BrandNameController,
    clock: () -> Long,
) : ChatBrandChild<ChatContactCreate>(repository, brandNames, clock) {
    override val states = ChatChildStates(
        card = ChatCard.CONTACT,
        sending = ChatState.CONTACT_SENDING,
        unconfirmed = ChatState.CONTACT_UNCONFIRMED,
        same = ChatState.CONTACT_SAME,
        pick = ChatState.CONTACT_PICK,
        failed = ChatState.CONTACT_FAILED,
    )
    override val sameLabel = "另外加一位"
    override val pickVerb = "加到"

    override fun name(wanted: ChatContactCreate): String = wanted.name
    override fun brandId(wanted: ChatContactCreate): String = wanted.brandId
    override fun brandStep(wanted: ChatContactCreate): Int? = wanted.brandActionIndex.takeIf { wanted.hasBrandActionIndex() }
    override fun withBrand(wanted: ChatContactCreate, brandId: String): ChatContactCreate = wanted.toBuilder().setBrandId(brandId).build()
    override fun action(wanted: ChatContactCreate): ChatAction =
        ChatAction.newBuilder().setAction("contact.create").setContactCreate(wanted).build()

    override fun wanted(action: ChatAction): ChatContactCreate? = action.takeIf(ChatAction::hasContactCreate)?.contactCreate

    /** 雲端認得的編號；查到的卡片本來就是雲端編號。 */
    fun cloudId(contactId: String): String = cards.cloudId(contactId) ?: contactId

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

    override suspend fun make(data: MissyRepository, at: ChatChildAttempt, wanted: ChatContactCreate) {
        val name = wanted.name
        val brandId = at.brandId
        val action = wanted.toBuilder()
        if (!at.sent && !wanted.allowDuplicate) {
            val same = cards.sameName(brandId, name)
            if (same.isNotEmpty()) {
                askSame(data, at, "已經有「$name」了。要另外加一位嗎？", same.map { it.id }, action.setAllowDuplicate(true).build(), ChatState.CONTACT_EXISTING)
                return
            }
        }
        val phones = splitPhones(wanted.phonesList)
        cards.duplicate(phones.mobile, wanted.email.ifBlank { null })?.takeUnless { at.sent }?.let { (contact, reason) ->
            put(data, at.slot, ChatKind.CARD, "這個${reason}已經有聯絡人了。", ChatState.CONTACT_EXISTING, contact.id)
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
        markSending(data, at, name, checked)
        val outcome = cards.create(draft, "cm_contact_${at.userId}_${at.index}")
        if (repository() !== data) return
        when (outcome) {
            is ContactCreateOutcome.Saved -> {
                val text = if (wanted.email.isNotBlank() && email == null) "加好了。信箱格式不對，先沒填。" else createdText(data, at)
                put(data, at.slot, ChatKind.CARD, text, ChatState.CONTACT_CREATED, outcome.contact.id, outcome.contact.fingerprint())
                settle(data, at, name)
            }
            is ContactCreateOutcome.Existing ->
                put(data, at.slot, ChatKind.CARD, "已經有這位聯絡人了。", ChatState.CONTACT_EXISTING, outcome.contact.id)
            is ContactCreateOutcome.Failed -> notMade(data, at, name, outcome.message, checked)
            ContactCreateOutcome.Abandoned -> Unit
        }
    }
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
