package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatMessage
import com.toptomcruise.missy.v2.ChatRole
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatLimits
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.chat.PhoneMask
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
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
    private val startRecording: () -> Unit,
    /** 回 false＝還沒有任何商機可以更新。 */
    private val updateStatus: () -> Boolean,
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

    /** 換帳號整組清掉。 */
    fun reset() {
        draft = ""
        draftSeq++
        notice = null
        working.clear()
    }

    fun view(): ChatView {
        val data = repository() ?: return ChatView(online = online())
        val brands = brandNames.list()
        val rows = brands.rows.associateBy { it.brandId }
        val entries = data.chat.log.entries()
        val items = entries.map { entry ->
            when (entry.kind) {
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
                    text = entry.text,
                    retryLabel = "再試一次".takeIf { entry.state == ChatState.CREATE_FAILED && entry.id !in working },
                )
                ChatKind.CARD -> ChatItemView(entry.id, mine = false, text = entry.text, card = card(data, entry, rows, brands.ready))
            }
        }
        return ChatView(
            items = items,
            draft = draft,
            draftSeq = draftSeq,
            online = online(),
            waiting = entries.any { it.kind == ChatKind.USER && it.id in working },
            busy = working.isNotEmpty(),
            notice = notice,
        )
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
                entry.state == ChatState.USED -> BrandUndoResult.IN_USE
                else -> null
            },
            canUndo = entry.state == ChatState.CREATED && row != null && data.chat.brandUnused(id),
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
        val entry = data.chat.log.entry(entryId) ?: return
        if (working.isNotEmpty() || !online()) return
        notice = null
        if (entry.kind == ChatKind.USER && entry.state != ChatState.DONE) {
            val again = entry.copy(state = ChatState.SENDING)
            data.chat.log.update(again)
            work(data, entry.id) { turn(data, again) }
        } else if (entry.kind == ChatKind.MISSY && entry.state == ChatState.CREATE_FAILED) {
            work(data, entry.id) { createAgain(data, entry) }
        }
    }

    fun undo(entryId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        val brandId = entry.card?.id ?: return
        if (working.isNotEmpty() || entry.state != ChatState.CREATED) return
        notice = null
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
            val response = try {
                data.chat.turn(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                if (repository() === data) failed(data, entry, error)
                return
            } catch (_: Exception) {
                if (repository() === data) data.chat.log.update(entry.copy(state = ChatState.FAILED))
                return
            }
            if (repository() !== data) return
            unmask(response, mask).also { data.chat.log.update(entry.copy(actions = ProtoJson.write(it))) }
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
            .filter { it.text.isNotBlank() && (it.kind != ChatKind.USER || it.state == ChatState.DONE) }
        // 歷史每次送出前都重新遮蔽，同一份對照表。
        val messages = (before + entry).takeLast(ChatLimits.MAX_MESSAGES).map {
            ChatMessage.newBuilder()
                .setRole(if (it.kind == ChatKind.USER) ChatRole.CHAT_ROLE_USER else ChatRole.CHAT_ROLE_MISSY)
                .setText(mask.mask(it.text).take(ChatLimits.MAX_MESSAGE_CHARS))
                .build()
        }
        return ChatTurnRequest.newBuilder().setRequestId(entry.id).addAllMessages(messages).build()
    }

    private fun unmask(response: ChatTurnResponse, mask: PhoneMask): ChatTurnResponse {
        val plan = response.toBuilder().setReply(mask.unmask(response.reply))
        response.actionsList.forEachIndexed { index, action ->
            if (action.hasBrandCreate()) {
                val name = mask.unmask(action.brandCreate.displayName)
                plan.setActions(index, action.toBuilder().setBrandCreate(action.brandCreate.toBuilder().setDisplayName(name)))
            }
        }
        return plan.build()
    }

    private fun parse(json: String): ChatTurnResponse? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }.getOrNull()

    private suspend fun execute(data: MissyRepository, entry: ChatEntry, plan: ChatTurnResponse) {
        if (plan.reply.isNotBlank()) say(data, "${entry.id}:reply", plan.reply, ChatState.DONE)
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
                ChatAction.FieldsCase.RECORDING_START, ChatAction.FieldsCase.DEAL_UPDATE_SUBMIT -> leaving += action
                else -> Unit
            }
        }
        if (leaving.isNotEmpty() && !attended()) {
            // 使用者已經離開：留著讓他回來按「再送一次」，不替他換畫面或開麥克風。
            val rest = ChatTurnResponse.newBuilder().addAllActions(leaving)
            data.chat.log.update(entry.copy(state = ChatState.FAILED, actions = ProtoJson.write(rest)))
            return
        }
        data.chat.log.update(entry.copy(state = ChatState.DONE, actions = null))
        // 兩件都會離開對話時只做錄音（錯過補不回來），另一件留話請他錄完再說。
        if (leaving.any { it.hasRecordingStart() }) {
            if (leaving.any { it.hasDealUpdateSubmit() }) say(data, "${entry.id}:later", RECORDING_FIRST, ChatState.DONE)
            startRecording()
            return
        }
        leaving.indices.forEach { index ->
            if (!updateStatus()) say(data, "${entry.id}:status$index", "還沒有商機可以更新。", ChatState.DONE)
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

    private fun requestId(userId: String, index: Int) = "${userId}_a$index"

    private fun failedText(name: String, result: BrandCreateResult.Failed) = "沒建成「$name」：${result.message}"

    private fun say(data: MissyRepository, id: String, text: String, state: ChatState, actions: String? = null) =
        data.chat.log.add(ChatEntry(id, ChatKind.MISSY, text, state, actions = actions, createdAtMs = clock()))

    private fun show(data: MissyRepository, id: String, text: String, state: ChatState, brandId: String) =
        data.chat.log.add(ChatEntry(id, ChatKind.CARD, text, state, ChatCard(ChatCard.BRAND, brandId), createdAtMs = clock()))

    private companion object {
        const val RECORDING_FIRST = "先開始錄音了。更新狀況等錄完再跟我說。"
        /** 只有動作真的成功才寫這句。 */
        const val CREATED_TEXT = "加好了。"
    }
}

/** 票 #374：對話畫面。[draftSeq] 變了＝控制器要輸入框換成 [draft]。 */
data class ChatView(
    val items: List<ChatItemView> = emptyList(),
    val draft: String = "",
    val draftSeq: Int = 0,
    val online: Boolean = true,
    val waiting: Boolean = false,
    /** 有一件事正在做（送、再試、復原）；這時其他鈕按了不會有反應，所以反灰。 */
    val busy: Boolean = false,
    val notice: String? = null,
)

data class ChatItemView(
    val id: String,
    val mine: Boolean,
    val text: String,
    val failure: String? = null,
    val retryLabel: String? = null,
    val card: ChatBrandCardView? = null,
)

/** [row] 是 null＝那一列不能點，只寫 [note]。 */
data class ChatBrandCardView(
    val brandId: String,
    val row: BrandRowView?,
    val note: String? = null,
    val canUndo: Boolean = false,
)
