package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatDealCreate
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.MissyRepository

/**
 * 票 #375：對話裡開商機。做事交給品牌頁「新增商機」用的同一個資料動作；改名走商機頁同一個
 * [DealNameController]；流程跟聯絡人共用 [ChatBrandChild]。
 */
internal class ChatDeals(
    repository: () -> MissyRepository?,
    brandNames: BrandNameController,
    private val names: DealNameController,
    private val clock: () -> Long,
) : ChatBrandChild<ChatDealCreate>(repository, brandNames, clock) {
    override val states = ChatChildStates(
        card = ChatCard.DEAL,
        sending = ChatState.DEAL_SENDING,
        unconfirmed = ChatState.DEAL_UNCONFIRMED,
        same = ChatState.DEAL_SAME,
        pick = ChatState.DEAL_PICK,
        failed = ChatState.DEAL_FAILED,
    )
    override val sameLabel = "另外開一個"
    override val pickVerb = "開在"

    override fun name(wanted: ChatDealCreate): String = wanted.shortName
    override fun brandId(wanted: ChatDealCreate): String = wanted.brandId
    override fun brandStep(wanted: ChatDealCreate): Int? = wanted.brandActionIndex.takeIf { wanted.hasBrandActionIndex() }
    override fun withBrand(wanted: ChatDealCreate, brandId: String): ChatDealCreate = wanted.toBuilder().setBrandId(brandId).build()
    override fun action(wanted: ChatDealCreate): ChatAction =
        ChatAction.newBuilder().setAction("deal.create").setDealCreate(wanted).build()

    override fun wanted(action: ChatAction): ChatDealCreate? = action.takeIf(ChatAction::hasDealCreate)?.dealCreate

    override suspend fun make(data: MissyRepository, at: ChatChildAttempt, wanted: ChatDealCreate) {
        val name = wanted.shortName
        val checked = wanted.toBuilder().setAllowDuplicate(true).build()
        if (!at.sent && !wanted.allowDuplicate) {
            val same = names.sameName(at.brandId, name)
            if (repository() !== data) return
            if (same.isNotEmpty()) {
                val where = brandName(at.brandId)?.let { "「$it」" } ?: "這個品牌"
                askSame(data, at, "${where}已經有「$name」了。要另外開一個嗎？", same, checked, ChatState.DEAL_EXISTING)
                return
            }
        }
        markSending(data, at, name, checked)
        val result = names.createFromChat(at.brandId, name, "cm_deal_${at.userId}_${at.index}")
        if (repository() !== data) return
        if (result is DealWriteResult.Saved) {
            put(data, at.slot, ChatKind.CARD, createdText(data, at), ChatState.DEAL_CREATED, result.deal.dealId)
            settle(data, at, name)
        } else {
            notMade(data, at, name, (result as? DealWriteResult.Failed)?.message ?: DealWriteResult.CREATE_FAILED, checked)
        }
    }

    fun card(entry: ChatEntry): ChatDealCardView? {
        val id = entry.card?.takeIf { it.kind == ChatCard.DEAL }?.id ?: return null
        if (entry.state == ChatState.DEAL_UNDONE) return ChatDealCardView(id, brandId = "", deal = null, note = "已復原")
        val seen = names.seen(id, clock()) ?: return ChatDealCardView(id, brandId = "", deal = null, note = "已刪除")
        return ChatDealCardView(
            dealId = id,
            brandId = seen.brandId,
            deal = seen.row,
            note = when (entry.state) {
                ChatState.DEAL_KEPT -> "你改過「${seen.shortName}」了，留著沒收回。"
                ChatState.DEAL_USED -> "「${seen.shortName}」已經用過了，留著沒收回。"
                else -> null
            },
            canUndo = entry.state == ChatState.DEAL_CREATED,
        )
    }

    /** 「復原」：建立之後沒人改過、底下沒東西才收回。回傳要跟使用者說的話。 */
    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        val id = entry.card?.id ?: return null
        val seen = names.seen(id, clock())
        // 改名、改階段都會讓版本往上。
        val kept = when {
            seen == null -> null
            seen.revision != 1L -> ChatState.DEAL_KEPT
            seen.filled -> ChatState.DEAL_USED
            else -> null
        }
        if (kept != null) {
            data.chat.log.update(entry.copy(state = kept))
            return null
        }
        val result = if (seen == null) BrandUndoResult.Undone else names.undoFromChat(id)
        if (repository() !== data) return null
        when (result) {
            BrandUndoResult.Undone -> data.chat.log.update(entry.copy(state = ChatState.DEAL_UNDONE))
            BrandUndoResult.InUse -> data.chat.log.update(entry.copy(state = ChatState.DEAL_USED))
            is BrandUndoResult.Failed -> return result.message
        }
        return null
    }

    /** 點名稱＝改名（商機頁同一個面板）。 */
    fun renaming(): DealNamePanelView? = names.chatPanelView()
}

/** [deal] 是 null＝那一列不能點，只寫 [note]。 */
data class ChatDealCardView(
    val dealId: String,
    val brandId: String,
    val deal: DealSummaryView?,
    val note: String? = null,
    val canUndo: Boolean = false,
)
