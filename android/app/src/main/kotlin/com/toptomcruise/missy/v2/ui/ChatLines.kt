package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatRename
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 票 #436：按選項時卡片讀不到，「再試一次」用這個字頭，不會被當成按了選項。 */
internal const val READ = "read:"

private val OLD_PICKS = setOf(ChatState.TODO_DEAL_PICK, ChatState.TODO_PICK, ChatState.CONTACT_PICK, ChatState.DEAL_PICK)

/** 票 #374：對話紀錄 → 畫面上的每一則。只讀不寫；[working]＝控制器正在做的那幾則。 */
internal class ChatLines(
    private val brandNames: BrandNameController,
    private val contacts: ChatContacts,
    private val deals: ChatDeals,
    private val todos: ChatTodos,
    private val found: ChatFound,
    private val sources: ChatSources,
    private val watches: WatchController,
    private val profile: ChatProfile,
    private val companyInfo: ChatCompanyInfo,
    private val draftBrand: ChatDraftBrand,
    private val working: Set<String>,
    private val files: ChatFileController,
) {
    /** 要畫的那幾筆紀錄和它們的畫面。 */
    fun build(data: MissyRepository, brands: BrandListView): Pair<List<ChatEntry>, List<ChatItemView>> {
        val rows = brands.rows.associateBy { it.brandId }
        val all = data.chat.log.entries()
        val hidden = sources.hidden(data)
        // 送出中的記號、收掉之後沒字沒卡沒重點的那幾筆不畫。
        val entries = all.filterNot {
            val bare = it.card == null && it.text.isEmpty() && sources.visible(it, hidden).isEmpty() && companyInfo.citations(it).isEmpty()
            it.state in MARKS || it.kind == ChatKind.MISSY && bare && (it.state == ChatState.DONE || it.state in OLD_PICKS)
        }
        val shownFiles = mutableSetOf<String>()
        val items = entries.flatMap { entry ->
            files.lines(data, entry, shownFiles) ?: listOf(item(data, entry, all, rows, hidden, brands.ready))
        }
        return entries to items
    }

    private fun item(
        data: MissyRepository,
        entry: ChatEntry,
        all: List<ChatEntry>,
        rows: Map<String, BrandRowView>,
        hidden: Set<String>,
        ready: Boolean,
    ): ChatItemView {
            if (entry.state == ChatState.ASKED) return asked(data, entry, all, rows, ready)
            // 票 #543：提問卡只記位置，內容由 TodoAskController 照待辦填。
            entry.card?.takeIf { it.kind == ChatCard.TODO_ASK }?.let {
                return ChatItemView(entry.id, mine = false, text = "", askTodoId = it.id, askReceipt = entry.state == ChatState.TODO_ASK_ANSWERED, askPressed = entry.actions.orEmpty())
            }
            return when (entry.kind) {
                ChatKind.USER -> {
                    // 還在送的只有 working 裡那一則；其他沒做完的（切走、被關掉）都能再送一次。
                    val stuck = entry.state != ChatState.DONE && entry.id !in working
                    ChatItemView(
                        entry.id,
                        mine = true,
                        text = entry.text,
                        failure = "沒送成功".takeIf { stuck },
                        retryLabel = "再送一次".takeIf { stuck },
                    )
                }
                ChatKind.MISSY -> ChatItemView(
                    entry.id,
                    mine = false,
                    text = draftBrand.shown(all, entry),
                    retryLabel = ("再試一次".takeIf { entry.state == ChatState.CREATE_FAILED } ?: childLabel(entry))
                        ?.takeIf { entry.id !in working },
                    points = sources.views(entry, hidden),
                    companyCitations = companyInfo.citations(entry),
                )
                ChatKind.CARD -> cardItem(data, entry, rows, ready)
            }
    }

    /** 某一筆現在的名字；讀不到就是 null。 */
    fun nameOf(data: MissyRepository, entry: ChatEntry, brands: BrandListView): String? =
        nameOn(cardItem(data, entry, brands.rows.associateBy { it.brandId }, brands.ready))

    /** 票 #436：問句和它的選項。 */
    private fun asked(
        data: MissyRepository,
        entry: ChatEntry,
        all: List<ChatEntry>,
        rows: Map<String, BrandRowView>,
        ready: Boolean,
    ): ChatItemView {
        val chosen = ChatChoices.chosen(all, entry.id)
        val open = ChatChoices.open(all, entry.id)
        val choices = ChatChoices.parse(entry.actions).mapIndexed { index, choice ->
            val id = ChatChoices.optionId(entry.id, index)
            val card = choiceCard(id, choice)?.let { cardItem(data, it, rows, ready) }
            ChatChoiceView(id, choice.label, card?.let(::nameOn), card, open, chosen == index)
        }
        return ChatItemView(entry.id, mine = false, text = draftBrand.shown(all, entry), choices = choices)
    }

    /** 選項是某一筆時，照查到的卡那樣畫；讀不到時那顆「再試一次」用另一個編號，不會被當成按了選項。 */
    fun choiceCard(optionId: String, choice: ChatChoice): ChatEntry? {
        val ref = choice.ref ?: return null
        val kind = FOUND_CARDS[ref.kind]?.first ?: return null
        return ChatEntry("$READ$optionId", ChatKind.CARD, "", ChatState.FOUND, ChatCard(kind, ref.id), choice.card, 0)
    }

    private fun nameOn(item: ChatItemView): String? = item.card?.row?.name
        ?: item.deal?.deal?.shortName
        ?: item.contact?.card?.values?.get(ContactField.NAME)
        ?: item.todo?.row?.text

    /** 查到的卡（FOUND）照手機上那一份畫；其他是這段對話自己做的事。 */
    private fun cardItem(data: MissyRepository, entry: ChatEntry, rows: Map<String, BrandRowView>, ready: Boolean): ChatItemView {
        val looked = entry.state == ChatState.FOUND
        val brand = if (looked) found.brand(data, entry, rows) else card(data, entry, rows, ready)
        val contact = if (looked) found.contact(data, entry) else contacts.card(entry)
        val deal = if (looked) found.deal(data, entry) else deals.card(entry)
        val todo = if (looked) found.todo(data, entry) else todos.card(data, entry)
        val watchId = entry.card?.takeIf { it.kind == ChatCard.WATCH }?.id
        val watch = watchId?.let { id -> watches.find(id) }
        val watchNote = when {
            entry.state == ChatState.WATCH_UNDONE -> "不盯了"
            watchId != null && watch == null -> "找不到這筆追蹤"
            else -> null
        }
        val watchCanUndo = !looked && entry.state == ChatState.WATCH_CREATED && watch?.state == WatchState.WATCH_STATE_ACTIVE
        val companyCard = companyInfo.card(entry)
        return ChatItemView(
            entry.id,
            mine = false,
            text = if (companyCard != null) "" else entry.text,
            // 「改到一半」要沒有任何事在做，才是真的卡住。
            retryLabel = (renameLabel(entry) ?: found.label(entry) ?: childLabel(entry) ?: profile.retryLabel(entry) ?: companyInfo.retryLabel(entry))?.takeIf {
                entry.id !in working && (entry.state != ChatState.RENAMING || working.isEmpty())
            },
            card = brand,
            contact = contact,
            deal = deal,
            todo = todo,
            watch = watch,
            watchNote = watchNote,
            watchCanUndo = watchCanUndo,
            profile = profile.card(data, entry),
            companyInfo = companyCard,
            fileNote = FILE_SAVE_NOTE.takeIf { companyCard != null && data.chat.log.fileNoteAt == entry.id },
        )
    }

    private fun childLabel(entry: ChatEntry): String? =
        contacts.label(entry) ?: deals.label(entry) ?: todos.label(entry) ?: draftBrand.retryLabel(entry)

    /** 改名卡下面那顆鈕；null＝沒有要他做的事。 */
    fun renameLabel(entry: ChatEntry): String? = when (entry.state) {
        ChatState.RENAME_SAME -> "還是用這個名稱"
        ChatState.RENAMING, ChatState.RENAME_FAILED -> "再試一次"
        ChatState.RENAME_CONFLICT -> ChatRename.parse(entry.actions)?.let { "改成「${it.to}」" }
        else -> null
    }

    private fun card(
        data: MissyRepository,
        entry: ChatEntry,
        rows: Map<String, BrandRowView>,
        ready: Boolean,
    ): ChatBrandCardView? {
        val id = entry.card?.takeIf { it.kind == ChatCard.BRAND }?.id ?: return null
        if (entry.state == ChatState.UNDONE) return ChatBrandCardView(id, row = null, note = "已復原")
        val row = rows[id]
        return ChatBrandCardView(
            brandId = id,
            row = row,
            note = when {
                row == null -> if (ready) "已刪除" else "正在讀取品牌…"
                entry.state == ChatState.RENAME_UNDONE -> "已復原"
                entry.state == ChatState.USED -> BrandUndoResult.IN_USE
                else -> null
            },
            canUndo = row != null && when (entry.state) {
                // 雲端守版本：那一場之後改過就不復原。
                ChatState.DRAFT_ASSIGNED -> true
                ChatState.CREATED -> data.chat.brandUnused(id)
                // 名稱還是這次改成的那個、之後也沒再改過（改回同名也算改過）。
                ChatState.RENAMED -> ChatRename.parse(entry.actions)?.let { brandNames.seen(id) == BrandSeen(it.to, it.base + 1) } == true
                else -> false
            },
        )
    }

    private companion object {
        val MARKS = setOf(ChatState.CONTACT_SENDING, ChatState.DEAL_SENDING, ChatState.TODO_SENDING, ChatState.DRAFT_SENDING)
    }
}

/** 票 #419：雲端查到的卡片種類 → 對話紀錄裡的種類與量詞。 */
internal val FOUND_CARDS = mapOf(
    ChatCardKind.CHAT_CARD_KIND_TODO to (ChatCard.TODO to "件"),
    ChatCardKind.CHAT_CARD_KIND_BRAND to (ChatCard.BRAND to "家"),
    ChatCardKind.CHAT_CARD_KIND_DEAL to (ChatCard.DEAL to "個"),
    ChatCardKind.CHAT_CARD_KIND_CONTACT to (ChatCard.CONTACT to "位"),
    ChatCardKind.CHAT_CARD_KIND_WATCH to (ChatCard.WATCH to "筆"),
)

/** 票 #374：對話畫面。[draftSeq] 變了＝控制器要輸入框換成 [draft]。 */
data class ChatView(
    val items: List<ChatItemView> = emptyList(),
    val draft: String = "",
    val draftSeq: Int = 0,
    val online: Boolean = true,
    val waiting: Boolean = false,
    /** 等回覆時雲端說它正在查什麼。 */
    val progress: String? = null,
    /** 有一件事正在做（送、再試、復原）；這時其他鈕按了不會有反應，所以反灰。 */
    val busy: Boolean = false,
    val notice: String? = null,
    /** 卡片上點名稱打開的改名面板。 */
    val renaming: BrandNamePanelView? = null,
    val renamingDeal: DealNamePanelView? = null,
    /** 票 #543：對話框裡待回答或已回答的推進提問（照時間排列）。 */
    val todoAsks: List<TodoAskView> = emptyList(),
    val profileEditor: ProfileEditorView? = null,
    val profileRecorder: ProfileRecorderView? = null,
    val companyInfoCitation: CompanyInfoCitationView? = null,
    /** 票 #527：輸入列上的檔案、選檔面板、收音與改值面板。 */
    val file: ChatComposerFileView = ChatComposerFileView(),
)

data class ChatItemView(
    val id: String,
    val mine: Boolean,
    val text: String,
    val failure: String? = null,
    val retryLabel: String? = null,
    val card: ChatBrandCardView? = null,
    val contact: ChatContactCardView? = null,
    val deal: ChatDealCardView? = null,
    val todo: ChatTodoCardView? = null,
    val watch: WatchRule? = null,
    val watchNote: String? = null,
    val watchCanUndo: Boolean = false,
    /** 票 #436：這一句是選擇題時的選項。 */
    val choices: List<ChatChoiceView> = emptyList(),
    /** 票 #421：查往來紀錄的重點。 */
    val points: List<ChatPointView> = emptyList(),
    /** 票 #495：Missy 記得你什麼。 */
    val profile: ChatProfileCardView? = null,
    /** 票 #463：已記成公司資料卡片與產品問答出處。 */
    val companyInfo: ChatCompanyInfoCardView? = null,
    val companyCitations: List<CompanyInfoCitationView> = emptyList(),
    /** 票 #527：他那一句夾的檔案、Missy 那側的檔案卡、只說一次的清除說明。 */
    val fileChip: ChatFileChip? = null,
    val fileBlock: ChatFileBlock? = null,
    val fileNote: String? = null,
    /** 票 #543：這一則是提問待辦的位置；[askReceipt]＝打字回答後接的結果卡。 */
    val askTodoId: String? = null,
    val askReceipt: Boolean = false,
    val askPressed: String = "",
    val ask: TodoAskView? = null,
)

/** 一個選項。[name]＝卡片上那一筆的名字（按鈕念出來用）；[open]＝這一題還能按。 */
data class ChatChoiceView(
    val id: String,
    val label: String,
    val name: String?,
    val card: ChatItemView?,
    val open: Boolean,
    val chosen: Boolean,
)

/** [row] 是 null＝那一列不能點，只寫 [note]。 */
data class ChatBrandCardView(
    val brandId: String,
    val row: BrandRowView?,
    val note: String? = null,
    val canUndo: Boolean = false,
)
