package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatDraftAsk
import com.toptomcruise.missy.v2.ChatDraftAssignBrand
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.deal.ChatBrandMove
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.util.UUID
import org.json.JSONObject

/** 這一次歸屬：哪一場、歸哪一家（[step]＝用這一則第幾個動作新建的那一家）、復原要回到哪裡、要顯示的答案。 */
private data class DraftMoveRecord(
    val draftId: String,
    val base: Long,
    val brandId: String,
    val step: Int?,
    val answer: String,
    val previousBrandId: String = "",
    val revision: Long = 0,
) {
    fun write(): String = JSONObject().put("draftId", draftId).put("base", base).put("brandId", brandId)
        .putOpt("step", step).put("answer", answer).put("previous", previousBrandId).put("revision", revision).toString()

    companion object {
        fun parse(json: String?): DraftMoveRecord? = runCatching {
            val saved = JSONObject(checkNotNull(json))
            DraftMoveRecord(
                saved.getString("draftId"), saved.getLong("base"), saved.getString("brandId"),
                if (saved.has("step")) saved.getInt("step") else null, saved.getString("answer"),
                saved.getString("previous"), saved.getLong("revision"),
            )
        }.getOrNull()
    }
}

/** 歸品牌的寫入動作，由 [T1Presenter] 交進來；對話這邊只看結果。 */
internal typealias DraftBrandMove = suspend MissyRepository.(
    draftId: String,
    brandId: String,
    baseRevision: Long,
    mutationId: String,
    unassigned: Boolean,
) -> ChatBrandMove

/**
 * 票 #577 第 4 點：還沒歸品牌的那一場，雲端問一句、他答了就歸好。歸好了才顯示那份答案；
 * 復原＝歸回原本的備用品牌，那一場回到未歸。問過哪一場只記在這支手機的對話紀錄裡，下一句送回雲端。
 */
internal class ChatDraftBrand(
    private val repository: () -> MissyRepository?,
    private val move: DraftBrandMove,
    private val clock: () -> Long,
) {
    /** 問過、拒絕過的那幾場；只有上一句剛問的那一題算「在等回答」。 */
    fun asks(data: MissyRepository, before: List<ChatEntry>): List<ChatDraftAsk> {
        val last = before.lastOrNull { it.kind == ChatKind.USER && it.state == ChatState.DONE }?.id
        return before.filter { it.id.endsWith(MARK) }
            .flatMap { mark ->
                val said = parse(mark.actions) ?: return@flatMap emptyList()
                listOfNotNull(
                    said.draftAsk.takeIf { said.hasDraftAsk() }?.toBuilder()?.setWaiting(mark.id == "$last$MARK")?.build(),
                    said.skippedDraftId.takeIf(String::isNotEmpty)?.let { ChatDraftAsk.newBuilder().setDraftId(it).setSkipped(true).build() },
                )
            }
            .groupBy { it.draftId to it.brandId }
            .map { (_, same) ->
                same.first().toBuilder().setWaiting(same.any { it.waiting }).setSkipped(same.any { it.skipped }).clearPreview().build()
            }
    }

    /**
     * 問哪一場的那一則，畫面上多一行讓他認得出是哪一場。還沒確認是哪一家，這一行只給畫面看：
     * 對話歷史照紀錄裡的字送，不含它。
     */
    fun shown(all: List<ChatEntry>, entry: ChatEntry): String {
        if (!entry.id.endsWith(REPLY)) return entry.text
        val mark = all.firstOrNull { it.id == entry.id.removeSuffix(REPLY) + MARK } ?: return entry.text
        val preview = parse(mark.actions)?.draftAsk?.preview.orEmpty()
        return if (preview.isEmpty()) entry.text else "${entry.text}\n那一場的重點：$preview"
    }

    /** 這一則回覆問了哪一場、或他說先不歸哪一場：記一筆看不見的紀錄。 */
    fun mark(data: MissyRepository, userId: String, plan: ChatTurnResponse) {
        if (!plan.hasDraftAsk() && plan.skippedDraftId.isEmpty()) return
        val said = ChatTurnResponse.newBuilder().setSkippedDraftId(plan.skippedDraftId)
        if (plan.hasDraftAsk()) said.setDraftAsk(plan.draftAsk)
        data.chat.log.add(ChatEntry("$userId$MARK", ChatKind.MISSY, "", ChatState.DONE, actions = ProtoJson.write(said), createdAtMs = clock()))
    }

    /** 同一則同一個位置只做一次；送到一半被關掉用同一個編號再送。 */
    suspend fun assign(data: MissyRepository, userId: String, index: Int, wanted: ChatDraftAssignBrand, plan: ChatTurnResponse) {
        val slot = "$userId:$index"
        val known = data.chat.log.entry(slot)
        if (known != null && known.state != ChatState.DRAFT_SENDING) return
        val answer = ChatTurnResponse.newBuilder().setReply(plan.reply)
            .addAllPoints(plan.pointsList).addAllCompanyCitations(plan.companyCitationsList)
        val record = DraftMoveRecord(
            draftId = wanted.draftId,
            base = wanted.baseRevision,
            brandId = wanted.brandId,
            step = wanted.brandActionIndex.takeIf { wanted.hasBrandActionIndex() },
            answer = ProtoJson.write(answer),
        )
        if (known == null) put(data, slot, ChatState.DRAFT_SENDING, "", record)
        send(data, userId, slot, record)
    }

    fun retryLabel(entry: ChatEntry): String? = "再試一次".takeIf { entry.state == ChatState.DRAFT_FAILED }

    /** 要先建的那一家沒建成：回傳那一步的紀錄，讓它先重試。 */
    fun failedBrandStep(data: MissyRepository, entry: ChatEntry): ChatEntry? {
        val index = DraftMoveRecord.parse(entry.actions)?.step ?: return null
        return data.chat.log.entry("${entry.id.substringBefore(':')}:$index")?.takeIf { it.state == ChatState.CREATE_FAILED }
    }

    suspend fun retry(data: MissyRepository, entry: ChatEntry) {
        val record = DraftMoveRecord.parse(entry.actions) ?: return
        if (entry.state != ChatState.DRAFT_FAILED) return
        send(data, entry.id.substringBefore(':'), entry.id, record)
    }

    /** 回傳要跟他說的話；null＝畫面上的紀錄已經寫清楚了。 */
    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        val record = DraftMoveRecord.parse(entry.actions) ?: return null
        if (entry.state != ChatState.DRAFT_ASSIGNED) return null
        val result = data.move(record.draftId, record.previousBrandId, record.revision, mutationId(entry.id) + "_undo", true)
        if (repository() !== data) return null
        return when (result) {
            is ChatBrandMove.Moved -> {
                put(data, entry.id, ChatState.DRAFT_UNDONE, UNDONE_TEXT, record)
                // 那份答案是照「歸到這一家」講的，一起收掉。
                reply(data, entry.id.substringBefore(':'))?.let { data.chat.log.update(it.copy(text = "", actions = null)) }
                null
            }
            ChatBrandMove.Conflict -> {
                data.chat.log.update(entry.copy(state = ChatState.DRAFT_KEPT, text = "沒有復原：那一場後面又改過。"))
                null
            }
            is ChatBrandMove.Failed -> if (result.offline) "沒有復原，請連上網路後再按一次。" else "沒有復原：${result.message}"
        }
    }

    private suspend fun send(data: MissyRepository, userId: String, slot: String, record: DraftMoveRecord) {
        val brandId = record.brandId.ifEmpty { record.step?.let { madeBrand(data, userId, it) }.orEmpty() }
        if (brandId.isEmpty()) {
            put(data, slot, ChatState.DRAFT_FAILED, "那一場還沒歸好：品牌還沒建好。", record)
            return
        }
        val result = data.move(record.draftId, brandId, record.base, mutationId(slot), false)
        if (repository() !== data) return
        when (result) {
            is ChatBrandMove.Moved -> {
                val done = record.copy(brandId = brandId, previousBrandId = result.previousBrandId, revision = result.revision)
                put(data, slot, ChatState.DRAFT_ASSIGNED, ASSIGNED_TEXT, done, ChatCard(ChatCard.BRAND, brandId))
                val answer = parse(record.answer) ?: return
                val meta = ChatTurnResponse.newBuilder().addAllPoints(answer.pointsList).addAllCompanyCitations(answer.companyCitationsList)
                reply(data, userId)?.let {
                    data.chat.log.update(it.copy(text = answer.reply, actions = ProtoJson.write(meta)))
                }
            }
            ChatBrandMove.Conflict -> put(data, slot, ChatState.DRAFT_CONFLICT, "那一場剛在別處改過，這次沒有歸。", record)
            is ChatBrandMove.Failed -> put(data, slot, ChatState.DRAFT_FAILED, "那一場還沒歸好：${result.message}", record)
        }
    }

    private fun madeBrand(data: MissyRepository, userId: String, index: Int): String? =
        listOf("$userId:$index", "$userId:$index:ok")
            .mapNotNull(data.chat.log::entry)
            .firstOrNull { it.state == ChatState.CREATED && it.card?.kind == ChatCard.BRAND }
            ?.card?.id

    private fun reply(data: MissyRepository, userId: String): ChatEntry? = data.chat.log.entry("$userId:reply")

    private fun parse(json: String?): ChatTurnResponse? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(checkNotNull(json), it) }.build()
    }.getOrNull()

    /** 寫在這個位置，順序照第一次出現的那一刻；歸好了才是一張品牌卡。 */
    private fun put(data: MissyRepository, slot: String, state: ChatState, text: String, record: DraftMoveRecord, card: ChatCard? = null) {
        val at = data.chat.log.entry(slot)?.createdAtMs ?: clock()
        data.chat.log.remove(slot)
        val kind = if (card == null) ChatKind.MISSY else ChatKind.CARD
        data.chat.log.add(ChatEntry(slot, kind, text, state, card, record.write(), at))
    }

    /** 固定長度；同一格重送、重開都是同一個編號。 */
    private fun mutationId(slot: String) = "cm_chat_draft_" + UUID.nameUUIDFromBytes(slot.toByteArray()).toString().replace("-", "")

    private companion object {
        const val MARK = ":draft"
        const val REPLY = ":reply"
        const val ASSIGNED_TEXT = "那一場歸到這一家了。"
        const val UNDONE_TEXT = "復原了，那一場還沒歸品牌。"
    }
}
