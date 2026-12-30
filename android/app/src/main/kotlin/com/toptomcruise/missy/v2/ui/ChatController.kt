package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatTodoAskAnswer
import com.toptomcruise.missy.v2.ChatTodoAskAnswerKind
import com.toptomcruise.missy.v2.ChatCardKind
import com.toptomcruise.missy.v2.ChatCardRef
import com.toptomcruise.missy.v2.ChatMessage
import com.toptomcruise.missy.v2.ChatRole
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.brand.BrandRenameResult
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatLimits
import com.toptomcruise.missy.v2.data.chat.ChatRename
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.chat.PhoneMask
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/**
 * 票 #374：按 Missy 打開的對話。雲端只回「要做哪些動作」，做事一律交給畫面按鈕用的同一個動作
 * （[BrandNameController]、[startRecording]、[updateStatus]）；這裡只寫對話紀錄。
 */
internal class ChatController(
    private val repository: () -> MissyRepository?,
    private val brandNames: BrandNameController,
    private val contacts: ChatContacts,
    private val deals: ChatDeals,
    private val todos: ChatTodos,
    private val found: ChatFound,
    private val sources: ChatSources,
    private val watches: WatchController,
    private val profile: ChatProfile,
    private val companyInfo: ChatCompanyInfo,
    /** 打開對話時所在的品牌；不在品牌或商機頁就是 null。 */
    private val currentBrandId: () -> String?,
    /** 回 false＝權限或空間不足，這次沒有開始。 */
    private val startRecording: () -> Boolean,
    /** 參數是他指的商機（可能空）；回 false＝還沒有任何商機可以更新。 */
    private val updateStatus: (dealId: String) -> Boolean,
    /** 票 #543：打字回答 Missy 拿出來的待辦，走卡片三顆鈕的同一條路；回 null＝做了。 */
    private val answerTodoAsk: suspend (turn: String, todoId: String, answer: TodoAskAnswer, dueDate: String) -> String?,
    /** 使用者還在看對話；不在就不替他換畫面或開麥克風。 */
    private val attended: () -> Boolean,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    private var draft = ""
    private var draftSeq = 0
    private var notice: String? = null
    /** 正在送或正在做的那一則；同時只做一件。 */
    private val working = mutableSetOf<String>()
    private val lines = ChatLines(brandNames, contacts, deals, todos, found, sources, watches, profile, companyInfo, working)
    /** 雲端正在查什麼；[asking] 是在等回覆的那一則。 */
    private var progress: String? = null
    private var asking: String? = null

    /** 換帳號整組清掉。 */
    fun reset() {
        draft = ""
        draftSeq++
        notice = null
        working.clear()
        asking = null
        progress = null
        found.reset()
        sources.reset()
        profile.form.reset()
        companyInfo.reset()
    }

    /** 票 #421：按了一顆出處。 */
    fun openSource(sourceId: String) = sources.open(sourceId)

    fun view(): ChatView {
        val data = repository() ?: return ChatView(online = online())
        val (entries, items) = lines.build(data, brandNames.list())
        return ChatView(
            items = items,
            draft = draft,
            draftSeq = draftSeq,
            online = online(),
            waiting = entries.any { it.kind == ChatKind.USER && it.id in working },
            progress = progress,
            busy = working.isNotEmpty(),
            notice = notice,
            renaming = brandNames.chatPanelView(),
            renamingDeal = deals.renaming(),
            profileEditor = profile.form.editorView(),
            profileRecorder = profile.form.recorderView(),
            companyInfoEditor = companyInfo.editorView(),
            companyInfoCitation = companyInfo.citationView(),
        )
    }

    /** 打到一半的字留著（關掉對話、離線都還在）；不用重畫。 */
    fun setDraft(text: String) {
        draft = text.take(ChatLimits.MAX_MESSAGE_CHARS)
        if (notice != null) {
            notice = null
            rebuild()
        }
    }

    fun send(text: String) {
        val data = repository() ?: return
        val said = text.trim().take(ChatLimits.MAX_MESSAGE_CHARS)
        if (said.isEmpty() || working.isNotEmpty() || !online()) return
        val entry = ChatEntry(
            id = "chat_" + UUID.randomUUID().toString().replace("-", ""),
            kind = ChatKind.USER,
            text = said,
            state = ChatState.SENDING,
            createdAtMs = clock(),
        )
        data.chat.log.add(entry)
        draft = ""
        draftSeq++
        notice = null
        work(data, entry.id) { turn(data, entry) }
    }

    fun retry(entryId: String) {
        val data = repository() ?: return
        if (working.isNotEmpty() || !online()) return
        if ('#' in entryId) {
            choose(data, entryId)
            return
        }
        val entry = data.chat.log.entry(entryId) ?: return
        notice = null
        if (entry.state == ChatState.FOUND) {
            found.retry(entry)
        } else if (entry.kind == ChatKind.USER && entry.state != ChatState.DONE) {
            val again = entry.copy(state = ChatState.SENDING)
            data.chat.log.update(again)
            work(data, entry.id) { speak(data, again) }
        } else if (profile.retryLabel(entry) != null) {
            work(data, entry.id) { profile.retry(data, entry) }
        } else if (companyInfo.retryLabel(entry) != null) {
            work(data, entry.id) { companyInfo.retry(data, entry) }
        } else if (entry.kind == ChatKind.MISSY && entry.state == ChatState.CREATE_FAILED) {
            work(data, entry.id) { createAgain(data, entry) }
        } else if (lines.renameLabel(entry) != null) {
            work(data, entry.id) { applyRename(data, entry) }
        } else if (contacts.label(entry) != null) {
            work(data, entry.id) { again(data, entry, contacts) }
        } else if (deals.label(entry) != null) {
            work(data, entry.id) { again(data, entry, deals) }
        } else if (todos.dueRetryLabel(entry) != null) {
            work(data, entry.id) { todos.retryDue(data, entry) }
        } else if (todos.label(entry) != null) {
            work(data, entry.id) {
                // 掛在同一句要開的商機上、而那一步沒做成：先開好商機。
                todos.failedDealStep(data, entry)?.let { again(data, it, deals) }
                if (repository() === data) again(data, entry, todos)
            }
        }
    }

    /** 票 #436：按選項＝他說了那句話。[optionId]＝題目編號#第幾個。 */
    private fun choose(data: MissyRepository, optionId: String) {
        if (optionId.startsWith(READ)) {
            val (questionId, index) = optionId.removePrefix(READ).split('#').let { it[0] to it[1].toInt() }
            val choice = ChatChoices.parse(data.chat.log.entry(questionId)?.actions).getOrNull(index) ?: return
            lines.choiceCard(optionId.removePrefix(READ), choice)?.let(found::retry)
            return
        }
        val questionId = optionId.substringBeforeLast('#')
        val index = optionId.substringAfterLast('#').toIntOrNull() ?: return
        val all = data.chat.log.entries()
        val question = all.firstOrNull { it.id == questionId && it.state == ChatState.ASKED } ?: return
        val choice = ChatChoices.parse(question.actions).getOrNull(index) ?: return
        if (!ChatChoices.open(all, questionId)) return
        notice = null
        val card = lines.choiceCard(optionId, choice)
        // 某一筆：他說的是那一筆現在的名字。
        val name = card?.takeIf { choice.pending == null }?.let { lines.nameOf(data, it, brandNames.list()) }
        val entry = ChatEntry(
            id = ChatChoices.pickId(questionId, index),
            kind = ChatKind.USER,
            text = name ?: choice.label,
            state = ChatState.SENDING,
            card = card?.card,
            createdAtMs = clock(),
        )
        data.chat.log.add(entry)
        work(data, entry.id) { speak(data, entry) }
    }

    /** 他的一句話：打字或按選項。手機自己做得到的那種選項直接做，其他問雲端。 */
    private suspend fun speak(data: MissyRepository, entry: ChatEntry) {
        val picked = if (ChatChoices.isPick(entry.id)) ChatChoices.picked(data.chat.log.entries(), entry.id) else null
        val choice = picked?.let { (question, index) -> ChatChoices.parse(question.actions).getOrNull(index) }
        val pending = choice?.pending
        if (picked == null || pending == null) {
            turn(data, entry)
            return
        }
        act(data, picked.first.id.substringBeforeLast(':'), pending)
        if (repository() === data) data.chat.log.update(entry.copy(state = ChatState.DONE))
    }

    /** 做選好的那一件，結果寫在 [slot]；做到一半被關掉再送一次，只做還沒做完的。 */
    private suspend fun act(data: MissyRepository, slot: String, pending: String) {
        val known = data.chat.log.entry(slot)
        val rename = ChatRename.parse(pending)
        if (rename != null) {
            val entry = known ?: ChatEntry(
                slot, ChatKind.CARD, "", ChatState.RENAME_PICK, ChatCard(ChatCard.BRAND, rename.brandId), pending, clock(),
            ).also(data.chat.log::add)
            if (entry.state == ChatState.RENAME_PICK || entry.state == ChatState.RENAMING) applyRename(data, entry)
            return
        }
        ChatWatches.parsePick(pending)?.let { ChatWatches.pickContact(data, watches, slot, it, clock()); return }
        val child = when (parse(pending)?.actionsList?.firstOrNull()?.fieldsCase) {
            ChatAction.FieldsCase.TODO_ADD -> todos
            ChatAction.FieldsCase.CONTACT_CREATE -> contacts
            ChatAction.FieldsCase.DEAL_CREATE -> deals
            else -> return
        }
        val entry = when {
            known == null -> ChatEntry(slot, ChatKind.MISSY, "", ChatState.DONE, actions = pending, createdAtMs = clock())
            child.unfinished(known) -> known
            else -> return
        }
        if (child === todos) todos.failedDealStep(data, entry)?.let { again(data, it, deals) }
        if (repository() === data) again(data, entry, child)
    }

    /** 要先建的品牌沒建成就先重試那一步，再做這一件。 */
    private suspend fun again(data: MissyRepository, entry: ChatEntry, child: ChatBrandChild<*>) {
        child.failedBrandStep(data, entry)?.let { createAgain(data, it) }
        if (repository() === data) child.retry(data, entry)
    }

    fun undo(entryId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        val card = entry.card ?: return
        val brandId = card.id
        if (working.isNotEmpty()) return
        notice = null
        if (card.kind == ChatCard.CONTACT) {
            if (entry.state == ChatState.CONTACT_CREATED) work(data, entry.id) { notice = contacts.undo(data, entry) }
            return
        }
        if (card.kind == ChatCard.DEAL) {
            if (deals.canUndo(entry)) work(data, entry.id) { notice = deals.undo(data, entry) }
            return
        }
        if (card.kind == ChatCard.TODO) {
            if (entry.state == ChatState.TODO_CREATED) work(data, entry.id) { notice = todos.undo(data, entry) }
            else if (entry.state == ChatState.TODO_DUE_CHANGED && todos.isDueEntry(entry)) {
                work(data, entry.id) { notice = todos.undoDue(data, entry) }
            }
            return
        }
        if (card.kind == ChatCard.PROFILE) {
            if (entry.state == ChatState.PROFILE_SAVED) work(data, entry.id) { notice = profile.undo(data, entry) }
            return
        }
        if (card.kind == ChatCard.COMPANY_INFO) {
            if (entry.state == ChatState.COMPANY_INFO_SAVED) work(data, entry.id) { notice = companyInfo.undo(data, entry) }
            return
        }
        if (card.kind == ChatCard.WATCH) {
            if (entry.state == ChatState.WATCH_CREATED) work(data, entry.id) { notice = ChatWatches.undo(data, watches, entry, card.id) }
            return
        }
        if (entry.state == ChatState.RENAMED) {
            work(data, entry.id) { undoRename(data, entry) }
            return
        }
        if (entry.state != ChatState.CREATED) return
        work(data, entry.id) {
            val result = brandNames.undoFromChat(brandId)
            if (repository() !== data) return@work
            when (result) {
                BrandUndoResult.Undone -> data.chat.log.update(entry.copy(state = ChatState.UNDONE))
                BrandUndoResult.InUse -> data.chat.log.update(entry.copy(state = ChatState.USED))
                is BrandUndoResult.Failed -> notice = result.message
            }
        }
    }

    /** 票 #495：「用說的」。麥克風權限已經有了才呼叫。 */
    fun startProfileRecording() {
        notice = profile.form.startRecording()
        rebuild()
    }

    fun profileMicDenied() {
        notice = "沒有麥克風權限，無法錄音"
        rebuild()
    }

    fun finishProfileRecording() {
        val data = repository() ?: return
        val entry = profile.finishRecording() ?: return
        notice = null
        work(data, entry.id) { profile.listen(data, entry) }
    }

    private fun work(data: MissyRepository, id: String, block: suspend () -> Unit) {
        working += id
        rebuild()
        launchBound {
            try {
                block()
            } finally {
                working -= id
                if (repository() === data) rebuild()
            }
        }
    }

    private suspend fun turn(data: MissyRepository, entry: ChatEntry) {
        // 上次已經聽懂、只是沒做完：照那一份做，不再問一次。
        val plan = entry.actions?.let(::parse) ?: run {
            val mask = PhoneMask()
            val request = request(data, entry, mask)
            asking = entry.id
            val response = try {
                // 進度從網路執行緒來：回主執行緒再畫，回覆到了之後才到的不理。
                data.chat.turn(request) { label ->
                    launchBound {
                        if (asking == entry.id) {
                            progress = label
                            rebuild()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                if (repository() === data) failed(data, entry, error)
                return
            } catch (_: Exception) {
                if (repository() === data) data.chat.log.update(entry.copy(state = ChatState.FAILED))
                return
            } finally {
                asking = null
                progress = null
            }
            if (repository() !== data) return
            unmaskPlan(response, mask, entry.text).also { data.chat.log.update(entry.copy(actions = ProtoJson.write(it))) }
        }
        execute(data, entry, plan)
    }

    /** 重送也不會成功的（額度用完、被擋下）：字放回輸入框並說原因；其他留著那句話可再送。 */
    private fun failed(data: MissyRepository, entry: ChatEntry, error: ApiException) {
        val final = error.isQuota || !error.retryable
        if (final) notice = error.message
        if (final && draft.isBlank()) {
            data.chat.log.remove(entry.id)
            draft = entry.text
            draftSeq++
        } else {
            data.chat.log.update(entry.copy(state = ChatState.FAILED))
        }
    }

    private fun request(data: MissyRepository, entry: ChatEntry, mask: PhoneMask): ChatTurnRequest {
        val before = data.chat.log.entries()
            .takeWhile { it.id != entry.id }
            .filter { it.kind != ChatKind.USER || it.state == ChatState.DONE }
        // 歷史每次送出前都重新遮蔽，同一份對照表。重點跟著那句一起送（票 #421，接著問才聽得懂）。
        val hidden = sources.hidden(data)
        val spoken = (before + entry).mapNotNull {
            val lines = listOf(it.text) + sources.visible(it, hidden).map { point -> point.text }
            lines.filter(String::isNotBlank).joinToString("\n").takeIf(String::isNotEmpty)?.let { said -> it.kind to said }
        }
        val messages = spoken.takeLast(ChatLimits.MAX_MESSAGES).map { (kind, said) ->
            ChatMessage.newBuilder()
                .setRole(if (kind == ChatKind.USER) ChatRole.CHAT_ROLE_USER else ChatRole.CHAT_ROLE_MISSY)
                .setText(mask.mask(said).take(ChatLimits.MAX_MESSAGE_CHARS))
                .build()
        }
        return ChatTurnRequest.newBuilder()
            .setRequestId(entry.id)
            .addAllMessages(messages)
            .setCurrentBrandId(currentBrandId().orEmpty())
            .addAllRecentCards(recentCards(data, entry))
            .setAcceptsPoints(true)
            .setAcceptsProfile(true)
            .setAcceptsCompanyInfo(true)
            .setAcceptsTodoAnswers(true)
            .apply { if (ChatChoices.isPick(entry.id)) entry.card?.let { cardRef(it, 0) }?.let(::setPicked) }
            .build()
    }

    /** 票 #420：最近幾則訊息拿出的卡片，照畫面順序；「第二個」「剛剛那家」指的是這些。 */
    private fun recentCards(data: MissyRepository, entry: ChatEntry): List<ChatCardRef> = data.chat.log.entries()
        .takeWhile { it.id != entry.id }
        .flatMap { seen -> cardsOn(seen).map { seen.id.substringBefore(':') to it } }
        .groupBy({ it.first }, { it.second })
        .values.reversed()
        .take(RECENT_CARD_MESSAGES)
        .flatMapIndexed { ago, group -> group.distinct().mapNotNull { cardRef(it, ago + 1) } }

    /** 這一筆紀錄畫面上拿出的卡片；選項卡片也算（票 #436）。 */
    private fun cardsOn(entry: ChatEntry): List<ChatCard> = when {
        entry.state == ChatState.ASKED -> ChatChoices.parse(entry.actions).mapNotNull { lines.choiceCard("", it)?.card }
        entry.kind == ChatKind.CARD -> listOfNotNull(entry.card)
        else -> emptyList()
    }

    private fun cardRef(card: ChatCard, turnsAgo: Int): ChatCardRef? {
        val kind = FOUND_CARDS.entries.firstOrNull { it.value.first == card.kind }?.key ?: return null
        val id = if (card.kind == ChatCard.CONTACT) contacts.cloudId(card.id) else card.id
        return ChatCardRef.newBuilder().setKind(kind).setId(id).setTurnsAgo(turnsAgo).build()
    }

    private fun parse(json: String): ChatTurnResponse? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }.getOrNull()

    private suspend fun execute(data: MissyRepository, entry: ChatEntry, plan: ChatTurnResponse) {
        // 票 #420：有寫入就先佔位，寫成了沒有要做完才知道，之前不顯示模型那句。
        val writes = plan.actionsList.indices.filter { plan.actionsList[it].fieldsCase in WRITES }
        // 票 #436：問選擇題時選項跟著問句；有動作的回答沒有選項。
        val choices = if (writes.isEmpty()) choicesIn(plan) else emptyList()
        if (writes.isNotEmpty() || plan.reply.isNotBlank()) {
            val text = if (writes.isEmpty()) plan.reply else ""
            if (choices.size >= 2) {
                say(data, "${entry.id}:reply", text, ChatState.ASKED, ChatChoices.write(choices))
            } else {
                say(data, "${entry.id}:reply", text, ChatState.DONE, companyInfo.replyMeta(plan))
            }
        }
        showFound(data, entry.id, plan, choices.mapNotNull { it.ref }.map { it.kind to it.id }.toSet())
        val saved = plan.toBuilder()
        val leaving = mutableListOf<ChatAction>()
        plan.actionsList.forEachIndexed { index, action ->
            when (action.fieldsCase) {
                ChatAction.FieldsCase.BRAND_CREATE -> {
                    create(data, entry.id, index, action) { checked ->
                        saved.setActions(index, checked)
                        data.chat.log.update(entry.copy(actions = ProtoJson.write(saved)))
                    }
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.BRAND_RENAME -> {
                    rename(data, entry.id, index, action)
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.CONTACT_CREATE -> {
                    contacts.create(data, entry.id, index, action.contactCreate)
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.DEAL_CREATE -> {
                    deals.create(data, entry.id, index, action.dealCreate)
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.TODO_ADD -> {
                    todos.create(data, entry.id, index, action.todoAdd)
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.TODO_CHANGE_DUE -> {
                    todos.changeDue(data, entry.id, index, action.todoChangeDue)
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.TODO_ASK_ANSWER -> {
                    answer(data, entry.id, index, action.todoAskAnswer)
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.PROFILE_SHOW -> profile.show(data, "${entry.id}:$index", action.profileShow)
                ChatAction.FieldsCase.PROFILE_UPDATE -> {
                    profile.apply(data, "${entry.id}:$index", action.profileUpdate)
                    if (repository() !== data) return
                }
            ChatAction.FieldsCase.COMPANY_INFO_SAVE -> { companyInfo.applySave(data, "${entry.id}:$index", action.companyInfoSave); if (repository() !== data) return }
            ChatAction.FieldsCase.COMPANY_INFO_UPDATE -> { companyInfo.applyUpdate(data, "${entry.id}:$index", action.companyInfoUpdate); if (repository() !== data) return }
                ChatAction.FieldsCase.WATCH_CREATE -> {
                    ChatWatches.create(data, watches, entry.id, index, action.watchCreate, clock())
                    if (repository() !== data) return
                }
                ChatAction.FieldsCase.RECORDING_START, ChatAction.FieldsCase.DEAL_UPDATE_SUBMIT -> leaving += action
                else -> Unit
            }
        }
        if (leaving.isNotEmpty() && !attended()) {
            conclude(data, entry.id, plan, writes, leftDone = false)
            // 使用者已經離開：留著讓他回來按「再送一次」，不替他換畫面或開麥克風。
            val rest = ChatTurnResponse.newBuilder().addAllActions(leaving)
            data.chat.log.update(entry.copy(state = ChatState.FAILED, actions = ProtoJson.write(rest)))
            return
        }
        data.chat.log.update(entry.copy(state = ChatState.DONE, actions = null))
        // 兩件都會離開對話時只做錄音（錯過補不回來），另一件留話請他錄完再說。
        if (leaving.any { it.hasRecordingStart() }) {
            val started = startRecording()
            conclude(data, entry.id, plan, writes, leftDone = started && leaving.none { it.hasDealUpdateSubmit() })
            if (leaving.any { it.hasDealUpdateSubmit() }) {
                say(data, "${entry.id}:later", if (started) RECORDING_FIRST else NOT_RECORDING, ChatState.DONE)
            }
            return
        }
        var opened = true
        leaving.forEachIndexed { index, action ->
            if (!updateStatus(action.dealUpdateSubmit.dealId)) {
                opened = false
                say(data, "${entry.id}:status$index", "還沒有商機可以更新。", ChatState.DONE)
            }
        }
        conclude(data, entry.id, plan, writes, leftDone = opened)
    }

    /** 票 #543：同一格只做一次（重送照舊紀錄）；做成了卡片自己顯示結果，沒做成照實說。 */
    private suspend fun answer(data: MissyRepository, userId: String, index: Int, wanted: ChatTodoAskAnswer) {
        val slot = "$userId:$index"
        if (data.chat.log.entry(slot) != null) return
        val kind = when (wanted.kind) {
            ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_DONE -> TodoAskAnswer.DONE
            ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_NOT_YET -> TodoAskAnswer.NOT_YET
            ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_SKIP -> TodoAskAnswer.SKIP
            else -> return
        }
        val failure = answerTodoAsk(userId, wanted.todoId, kind, wanted.dueDate)
        if (repository() !== data) return
        say(data, slot, failure.orEmpty(), if (failure == null) ChatState.TODO_ASK_ANSWERED else ChatState.DONE)
    }

    /**
     * 票 #420：每一筆都寫成了才用模型講做完的那句；有一筆沒成只寫程式那句，各筆結果手機自己已經寫了。
     * [leftDone]＝會離開對話的那幾件（錄音、更新狀況）也做了。
     */
    private fun conclude(data: MissyRepository, userId: String, plan: ChatTurnResponse, writes: List<Int>, leftDone: Boolean) {
        if (writes.isEmpty()) return
        val spot = data.chat.log.entry("$userId:reply") ?: return
        val made = leftDone && writes.all { index -> written(data, "$userId:$index") }
        val told = made && plan.doneReply.isNotBlank()
        data.chat.log.update(spot.copy(text = if (told) plan.doneReply else if (made) plan.reply else plan.notes))
        // 模型那句已經講了做了什麼：手機的「加好了。」「改好了。」不再重複。
        if (!told) return
        data.chat.log.entries().filter { it.id.startsWith("$userId:") && it.kind == ChatKind.CARD }.forEach {
            val kept = if (it.text == RENAMED_TEXT) "" else it.text.removePrefix(CREATED_TEXT)
            if (kept != it.text) data.chat.log.update(it.copy(text = kept))
        }
    }

    /** 那一個動作的紀錄（含重試、挑過之後的那一張）是做成了的狀態。 */
    private fun written(data: MissyRepository, step: String): Boolean =
        listOf(step, "$step:ok", "$step:go").any { data.chat.log.entry(it)?.state in WRITTEN }

    /** 不認得的種類（更新的雲端）就不給按。 */
    private fun choicesIn(plan: ChatTurnResponse): List<ChatChoice> = plan.optionsList.mapNotNull { option ->
        if (!option.hasCard()) return@mapNotNull option.label.takeIf(String::isNotBlank)?.let { ChatChoice(it) }
        PICK_WORDS[option.card.kind]?.let { ChatChoice.of(it, option.card) }
    }

    /** 票 #419：查詢拿出的卡片，一張一筆，只記是哪一筆。[asked]＝已經畫在選項上的那幾筆。 */
    private fun showFound(data: MissyRepository, userId: String, plan: ChatTurnResponse, asked: Set<Pair<ChatCardKind, String>>) {
        // 不認得的種類（更新的雲端）就不畫。
        val refs = plan.cardsList.mapNotNull { ref -> FOUND_CARDS[ref.kind]?.let { it to ref } }
        refs.forEachIndexed { index, (found, ref) ->
            if (ref.kind to ref.id in asked) return@forEachIndexed
            val card = ChatCard(found.first, ref.id)
            data.chat.log.add(
                ChatEntry("$userId:card$index", ChatKind.CARD, "", ChatState.FOUND, card, ProtoJson.write(ref), clock()),
            )
        }
        if (refs.isNotEmpty() && plan.total > refs.size) {
            val unit = refs.map { it.first.second }.distinct().singleOrNull() ?: "筆"
            say(data, "$userId:total", "一共 ${numberWithUnit(plan.total, unit)}，這裡列 ${numberWithUnit(refs.size, unit)}。", ChatState.DONE)
        }
    }

    /** [onChecked] 在同名檢查過了之後、送出之前存檔：建到一半被關掉，重送不會把自己剛建的當成「已經有」。 */
    private suspend fun create(
        data: MissyRepository,
        userId: String,
        index: Int,
        action: ChatAction,
        onChecked: (ChatAction) -> Unit,
    ) {
        val id = "$userId:$index"
        if (data.chat.log.entry(id) != null) return
        val wanted = action.brandCreate
        val name = wanted.displayName.trim()
        val checked = action.toBuilder().setBrandCreate(wanted.toBuilder().setCreateDuplicate(true)).build()
        if (!wanted.createDuplicate) {
            val same = brandNames.sameNameAs(name)
            if (repository() !== data) return
            if (same.isNotEmpty()) {
                same.forEachIndexed { at, row ->
                    show(
                        data,
                        id = if (at == 0) id else "$id:$at",
                        text = if (at == 0) "已經有「$name」了。要另外建一個嗎？" else "",
                        state = ChatState.EXISTING,
                        brandId = row.brandId,
                    )
                }
                val choices = listOf(ChatChoice("另外建一個"), ChatChoice("不用了"))
                say(data, "$id:ask-new", "", ChatState.ASKED, ChatChoices.write(choices))
                return
            }
            onChecked(checked)
        }
        val result = brandNames.createFromChat(requestId(userId, index), name)
        if (repository() !== data) return
        when (result) {
            is BrandCreateResult.Created -> show(data, id, CREATED_TEXT, ChatState.CREATED, result.brand.brandId)
            is BrandCreateResult.Failed -> say(
                data,
                id,
                failedText(name, result),
                ChatState.CREATE_FAILED,
                actions = ProtoJson.write(ChatTurnResponse.newBuilder().addActions(checked)),
            )
        }
    }

    /** 「再試一次」：同一個編號再建一次。 */
    private suspend fun createAgain(data: MissyRepository, failed: ChatEntry) {
        val userId = failed.id.substringBefore(':')
        val index = failed.id.substringAfter(':').toIntOrNull() ?: return
        val name = failed.actions?.let(::parse)?.actionsList?.firstOrNull()?.brandCreate?.displayName?.trim() ?: return
        val result = brandNames.createFromChat(requestId(userId, index), name)
        if (repository() !== data) return
        when (result) {
            is BrandCreateResult.Created -> {
                show(data, "${failed.id}:ok", CREATED_TEXT, ChatState.CREATED, result.brand.brandId)
                data.chat.log.remove(failed.id)
            }
            is BrandCreateResult.Failed -> data.chat.log.update(failed.copy(text = failedText(name, result)))
        }
    }

    /** 票 #380：直接改；對到多家或撞到同名才先列卡片等他點。 */
    private suspend fun rename(data: MissyRepository, userId: String, index: Int, action: ChatAction) {
        val id = "$userId:$index"
        data.chat.log.entry(id)?.let {
            if (it.state == ChatState.RENAMING) applyRename(data, it)
            return
        }
        val wanted = action.brandRename
        val name = wanted.displayName
        // 版本認他說話時手機上看到的：之後別處改過就會撞版本，不會蓋掉。
        val before = wanted.brandIdsList.associateWith(brandNames::seen)
        val same = brandNames.sameNameAs(name)
        if (repository() !== data) return
        val targets = wanted.brandIdsList.mapNotNull { brandId ->
            (before[brandId] ?: brandNames.seen(brandId))?.let { ChatRename(brandId, it.name, name, it.revision) }
        }
        if (targets.isEmpty()) {
            say(data, id, "找不到要改的品牌。", ChatState.DONE)
            return
        }
        if (targets.size > 1) {
            val choices = targets.map { ChatChoice.of("改這一個", ChatCardKind.CHAT_CARD_KIND_BRAND, it.brandId, it.write()) }
            say(data, "$id:ask-name", "要改哪一個？", ChatState.ASKED, ChatChoices.write(choices))
            return
        }
        val target = targets.single()
        if (target.from == name) {
            show(data, id, "本來就叫「$name」。", ChatState.EXISTING, target.brandId)
            return
        }
        val others = same.filter { it.brandId != target.brandId }
        if (others.isNotEmpty() && !wanted.allowDuplicate) {
            askSameName(data, id, target, others)
            return
        }
        show(data, id, "", ChatState.RENAMING, target.brandId, target.write())
        data.chat.log.entry(id)?.let { applyRename(data, it) }
    }

    /** 列出同名的那幾家；第一張帶「還是用這個名稱」。 */
    private fun askSameName(data: MissyRepository, id: String, record: ChatRename, others: List<BrandRowView>) {
        others.forEachIndexed { at, row ->
            if (at == 0) {
                val asked = "已經有「${record.to}」了。還是要用這個名稱嗎？"
                show(data, id, asked, ChatState.RENAME_SAME, row.brandId, record.write())
            } else {
                show(data, "$id:$at", "", ChatState.EXISTING, row.brandId)
            }
        }
    }

    private suspend fun applyRename(data: MissyRepository, picked: ChatEntry) {
        val record = ChatRename.parse(picked.actions) ?: return
        settleChoices(data, picked, record.brandId)
        // 剛從幾家裡挑出這一家：新名稱撞到別家一樣先問。
        if (picked.state == ChatState.RENAME_PICK) {
            val others = brandNames.sameNameAs(record.to).filter { it.brandId != record.brandId }
            if (repository() !== data) return
            if (others.isNotEmpty()) {
                data.chat.log.update(picked.copy(state = ChatState.DONE))
                askSameName(data, "${picked.id}:same", record, others)
                return
            }
        }
        // 同名那張卡顯示的是別家；改的那一家另外出一張。
        val entry = if (picked.card?.id == record.brandId) {
            picked.copy(state = ChatState.RENAMING).also(data.chat.log::update)
        } else {
            data.chat.log.update(picked.copy(state = ChatState.DONE))
            show(data, "${picked.id}:go", "", ChatState.RENAMING, record.brandId, record.write())
            data.chat.log.entry("${picked.id}:go") ?: return
        }
        val result = brandNames.renameFromChat(record.brandId, record.to, record.base, mutationId(entry, record))
        if (repository() !== data) return
        data.chat.log.update(
            when (result) {
                BrandRenameResult.Renamed -> entry.copy(state = ChatState.RENAMED, text = RENAMED_TEXT)
                is BrandRenameResult.Conflict -> entry.copy(
                    state = ChatState.RENAME_CONFLICT,
                    text = "這個品牌剛在別處改成「${result.latest.displayName}」。",
                    actions = record.copy(from = result.latest.displayName, base = result.latest.revision).write(),
                )
                is BrandRenameResult.Failed -> entry.copy(
                    state = ChatState.RENAME_FAILED,
                    text = "沒改成「${record.to}」：${result.message}",
                )
            },
        )
    }

    /**
     * 已經決定要改哪一家：同一組候選、同一家還在等的鈕一起收掉。
     * 用打字回答時是另一則訊息，所以那一家所在的整組都收（另一張的「改這一個」也不再等）。
     */
    private fun settleChoices(data: MissyRepository, picked: ChatEntry, brandId: String) {
        val waiting = setOf(ChatState.RENAME_PICK, ChatState.RENAME_SAME, ChatState.RENAME_CONFLICT)
        fun group(entry: ChatEntry) = entry.id.split(':').take(2)
        val open = data.chat.log.entries().filter { it.id != picked.id && it.state in waiting }
        val answered = open.filter { ChatRename.parse(it.actions)?.brandId == brandId }.map(::group).toSet() + setOf(group(picked))
        open.filter { group(it) in answered }.forEach { data.chat.log.update(it.copy(state = ChatState.DONE)) }
    }

    /** 同一張卡、同一個版本重送拿同一張回執。 */
    private fun mutationId(entry: ChatEntry, record: ChatRename) = "rename_${entry.id.replace(':', '_')}_${record.base}"

    /** 「復原」＝同一個改名動作改回原名。 */
    private suspend fun undoRename(data: MissyRepository, entry: ChatEntry) {
        val record = ChatRename.parse(entry.actions) ?: return
        val result = brandNames.renameFromChat(
            record.brandId,
            record.from,
            record.base + 1,
            mutationId(entry, record) + "_undo",
        )
        if (repository() !== data) return
        when (result) {
            BrandRenameResult.Renamed -> data.chat.log.update(entry.copy(state = ChatState.RENAME_UNDONE))
            is BrandRenameResult.Conflict -> notice = "這個品牌剛在別處改成「${result.latest.displayName}」。"
            is BrandRenameResult.Failed -> notice = result.message
        }
    }

    private fun requestId(userId: String, index: Int) = "${userId}_a$index"

    private fun failedText(name: String, result: BrandCreateResult.Failed) = "沒建成「$name」：${result.message}"

    private fun say(data: MissyRepository, id: String, text: String, state: ChatState, actions: String? = null) =
        data.chat.log.add(ChatEntry(id, ChatKind.MISSY, text, state, actions = actions, createdAtMs = clock()))

    private fun show(data: MissyRepository, id: String, text: String, state: ChatState, brandId: String, actions: String? = null) =
        data.chat.log.add(ChatEntry(id, ChatKind.CARD, text, state, ChatCard(ChatCard.BRAND, brandId), actions, clock()))

    private companion object {
        /** 「剛剛那家」往回看幾則有卡片的訊息。 */
        const val RECENT_CARD_MESSAGES = 3
        const val RENAMED_TEXT = "改好了。"
        val WRITES = setOf(
            ChatAction.FieldsCase.BRAND_CREATE,
            ChatAction.FieldsCase.BRAND_RENAME,
            ChatAction.FieldsCase.CONTACT_CREATE,
            ChatAction.FieldsCase.DEAL_CREATE,
            ChatAction.FieldsCase.TODO_ADD,
            ChatAction.FieldsCase.TODO_CHANGE_DUE,
            ChatAction.FieldsCase.TODO_ASK_ANSWER,
            ChatAction.FieldsCase.WATCH_CREATE,
            ChatAction.FieldsCase.PROFILE_UPDATE,
            ChatAction.FieldsCase.COMPANY_INFO_SAVE,
            ChatAction.FieldsCase.COMPANY_INFO_UPDATE,
        )
        val WRITTEN = setOf(
            ChatState.CREATED,
            ChatState.RENAMED,
            ChatState.CONTACT_CREATED,
            ChatState.DEAL_CREATED,
            ChatState.DEAL_RENAMED_UNNAMED,
            ChatState.TODO_CREATED,
            ChatState.TODO_DUE_CHANGED,
            ChatState.TODO_ASK_ANSWERED,
            ChatState.PROFILE_SAVED,
            ChatState.COMPANY_INFO_SAVED,
        )
        const val RECORDING_FIRST = "先開始錄音了。更新狀況等錄完再跟我說。"
        const val NOT_RECORDING = "錄音還沒開始。更新狀況晚點再跟我說。"
    }
}

/** 選項卡片下面那顆鈕的字。 */
private val PICK_WORDS = mapOf(
    ChatCardKind.CHAT_CARD_KIND_TODO to "就這件",
    ChatCardKind.CHAT_CARD_KIND_BRAND to "就這家",
    ChatCardKind.CHAT_CARD_KIND_DEAL to "就這個",
    ChatCardKind.CHAT_CARD_KIND_CONTACT to "就這位",
)
