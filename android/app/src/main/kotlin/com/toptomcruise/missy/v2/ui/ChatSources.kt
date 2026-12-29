package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatPoint
import com.toptomcruise.missy.v2.ChatSource
import com.toptomcruise.missy.v2.ChatSourceBasis
import com.toptomcruise.missy.v2.ChatSourceKind
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.chatHiddenRecordings
import com.toptomcruise.missy.v2.data.state.chatSourceThere
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Job

/** 一句重點和它的出處。 */
data class ChatPointView(val text: String, val sources: List<ChatSourceView>)

/** 一顆出處晶片。[id]＝紀錄編號:第幾句:第幾個；[note]＝按過之後那一行（正在讀取、已刪除…）；[key]＝同一筆的去重鍵。 */
data class ChatSourceView(val id: String, val label: String, val note: String? = null, val gone: Boolean = false, val key: String = id)

/** 一則回答裡所有看得到的出處，同一筆只留一次（票 #540）。 */
internal fun uniqueChatSources(points: List<ChatPointView>): List<ChatSourceView> =
    points.flatMap { it.sources }.distinctBy { it.key }

private val KIND_WORDS = mapOf(
    ChatSourceKind.CHAT_SOURCE_KIND_MEETING to "會議",
    ChatSourceKind.CHAT_SOURCE_KIND_NOTE to "往來紀錄",
    ChatSourceKind.CHAT_SOURCE_KIND_UPDATE to "更新狀況",
    ChatSourceKind.CHAT_SOURCE_KIND_FACT to "案情",
    ChatSourceKind.CHAT_SOURCE_KIND_PENDING to "待查",
    ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC to "MEDDIC",
    ChatSourceKind.CHAT_SOURCE_KIND_TODO to "待辦",
    ChatSourceKind.CHAT_SOURCE_KIND_DEAL to "商機",
)

private val BASIS_WORDS = mapOf(
    ChatSourceBasis.CHAT_SOURCE_BASIS_USER_CONFIRMED to "你確認過",
    ChatSourceBasis.CHAT_SOURCE_BASIS_MISSY_ESTIMATE to "Missy 估",
    ChatSourceBasis.CHAT_SOURCE_BASIS_UNCONFIRMED to "待確認",
    ChatSourceBasis.CHAT_SOURCE_BASIS_CUSTOMER_HOPE to "客戶希望",
)

/** 票 #421：出處 → 原本那一筆的畫面（和點卡片同一組動作）。 */
internal fun openChatOrigin(source: ChatSource, screens: T1Actions, openNote: (dealId: String, noteId: String) -> Unit) {
    screens.closeMissy()
    val dealPage = { screens.openDealOf(source.brandId, source.dealId) }
    when (source.kind) {
        ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC -> screens.openDraftById(source.draftId, DraftTab.Summary)
        ChatSourceKind.CHAT_SOURCE_KIND_TODO -> screens.openTodoById(source.id)
        ChatSourceKind.CHAT_SOURCE_KIND_NOTE -> {
            dealPage()
            openNote(source.dealId, source.id)
        }
        ChatSourceKind.CHAT_SOURCE_KIND_UPDATE -> {
            dealPage()
            screens.openUpdateRecord(source.id)
        }
        ChatSourceKind.CHAT_SOURCE_KIND_FACT, ChatSourceKind.CHAT_SOURCE_KIND_DEAL ->
            if (source.dealId.isEmpty()) screens.openDraftById(source.draftId, DraftTab.Summary) else dealPage()
        else -> screens.openDraftById(source.draftId, DraftTab.Summary)
    }
}

/**
 * 票 #421：查往來紀錄的重點。跟那句回話存在同一筆對話紀錄裡；按出處先確認那一筆還在，才打開原本的畫面。
 */
internal class ChatSources(
    private val repository: () -> MissyRepository?,
    /** 使用者還在看對話；不在就不替他換畫面。 */
    private val attended: () -> Boolean,
    private val open: (ChatSource) -> Unit,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    private val notes = mutableMapOf<String, String>()
    /** 最後按的那一顆；晚到的前一顆不換畫面。 */
    private var opening: String? = null

    fun reset() {
        notes.clear()
        opening = null
    }

    fun write(points: List<ChatPoint>): String? = points.takeIf { it.isNotEmpty() }
        ?.let { ProtoJson.write(ChatTurnResponse.newBuilder().addAllPoints(it)) }

    /** 這一筆裡看得到的重點。手機上標成私人（或略過）的那一場，整句不顯示、也不再送出去。 */
    fun visible(entry: ChatEntry, hidden: Set<String>): List<ChatPoint> {
        if (entry.kind != ChatKind.MISSY) return emptyList()
        val json = entry.actions ?: return emptyList()
        val saved = runCatching { ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build() }.getOrNull()
        return saved?.pointsList.orEmpty().filter { point -> point.sourcesList.none { it.recordingId in hidden } }
    }

    fun hidden(data: MissyRepository): Set<String> = data.chatHiddenRecordings()

    fun views(entry: ChatEntry, hidden: Set<String>): List<ChatPointView> {
        val data = repository()
        val drafts = mutableMapOf<String, Draft?>()
        val snapshots = mutableMapOf<String, DealSnapshot?>()
        return visible(entry, hidden).mapIndexed { at, point ->
            ChatPointView(
                point.text,
                point.sourcesList.mapIndexedNotNull { index, source ->
                    // 更新的雲端才有的種類：畫不出來就不放。
                    val baseKind = KIND_WORDS[source.kind] ?: return@mapIndexedNotNull null
                    val kind = if (source.kind == ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC) {
                        meddicKindLabel(source, data, drafts, snapshots)
                    } else {
                        baseKind
                    }
                    val key = source.key()
                    val note = notes[key]
                    ChatSourceView("${entry.id}:$at:$index", label(source, kind), note, note == GONE, key = key)
                },
            )
        }
    }

    private fun meddicKindLabel(
        source: ChatSource,
        data: MissyRepository?,
        drafts: MutableMap<String, Draft?>,
        snapshots: MutableMap<String, DealSnapshot?>,
    ): String {
        val draft = if (source.draftId.isNotEmpty()) {
            drafts.getOrPut(source.draftId) { runCatching { data?.vault?.draft(source.draftId) }.getOrNull() }
        } else {
            null
        }
        val fromDraft = draft?.evidenceList?.firstOrNull { it.evidenceId == source.id }?.facetKey
        val facetKey = fromDraft ?: if (source.dealId.isNotEmpty()) {
            snapshots.getOrPut(source.dealId) { runCatching { data?.vault?.dealSnapshot(source.dealId) }.getOrNull() }
                ?.meddicList?.firstOrNull { it.evidence.evidenceId == source.id }?.evidence?.facetKey
        } else {
            null
        }
        if (facetKey.isNullOrBlank()) return "MEDDIC"
        return meddicFacetName(facetKey)
            ?: draft?.framework?.facetsList?.firstOrNull { it.key == facetKey }?.label?.takeIf { it.isNotBlank() }
            ?: "MEDDIC"
    }

    fun open(id: String) {
        val data = repository() ?: return
        val parts = id.split(':')
        if (parts.size < 3) return
        val entry = data.chat.log.entry(parts.dropLast(2).joinToString(":")) ?: return
        val point = visible(entry, hidden(data)).getOrNull(parts[parts.size - 2].toIntOrNull() ?: return) ?: return
        val source = point.sourcesList.getOrNull(parts.last().toIntOrNull() ?: return) ?: return
        val key = source.key()
        if (notes[key] == GONE || notes[key] == READING) return
        opening = key
        notes[key] = READING
        rebuild()
        launchBound {
            val there = data.chatSourceThere(source)
            if (repository() !== data) return@launchBound
            when (there) {
                true -> notes.remove(key)
                false -> notes[key] = GONE
                null -> notes[key] = "現在讀不到"
            }
            rebuild()
            if (there == true && opening == key && attended()) open(source)
        }
    }

    private fun ChatSource.key(): String = "${kind.number}:$id"

    private fun label(source: ChatSource, kind: String): String {
        val date = runCatching { LocalDate.parse(source.date) }.getOrNull()
        val today = Instant.ofEpochMilli(clock()).atZone(ZoneId.systemDefault()).toLocalDate()
        val day = when (date) {
            null -> ""
            today -> "今天 "
            today.plusDays(1) -> "明天 "
            else -> "${T1Format.date(date)} "
        }
        val basis = BASIS_WORDS[source.basis]?.let { "（$it）" }.orEmpty()
        return "$day$kind$basis"
    }

    private companion object {
        const val READING = "正在讀取"
        const val GONE = "已刪除"
    }
}
