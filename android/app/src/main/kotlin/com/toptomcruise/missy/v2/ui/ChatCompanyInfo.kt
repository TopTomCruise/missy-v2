package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatCompanyInfoUpdate
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoCitation
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchItem
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.UpdateCompanyInfoRequest
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import org.json.JSONArray
import org.json.JSONObject

const val MAX_COMPANY_INFO_CATEGORY_CHARS = 12
const val MAX_COMPANY_INFO_CONTENT_CHARS = 600

data class ChatCompanyInfoRowView(
    val infoId: String,
    val category: String,
    val content: String,
    val edited: Boolean = false,
    val clickable: Boolean = false,
)

/** 對話裡「已記成公司資料」那張卡（對齊核定示意稿 `design/company-info-526/412-100-Chat_entry.png`）。 */
data class ChatCompanyInfoCardView(
    val title: String,
    val badge: String?,
    val sourceLabel: String?,
    val rows: List<ChatCompanyInfoRowView>,
    val hint: String? = null,
    val note: String? = null,
    val canUndo: Boolean = false,
)

data class CompanyInfoEditorView(
    val token: Int,
    val entryId: String,
    val infoId: String,
    val baseRevision: Long,
    val category: String,
    val content: String,
    val busy: Boolean = false,
    val online: Boolean = true,
    val error: String? = null,
)

data class CompanyInfoCitationView(
    val id: String,
    val infoId: String,
    val category: String,
    val content: String,
    val sourceLabel: String,
    val sourceDate: String,
    val label: String,
)

/** 卡片紀錄的持久化狀態：支援重開 App 後顯示所有列、修改、復原與重送冪等。 */
private data class StoredCompanyInfoBatch(
    val mode: String, // "save" | "update"
    val items: List<CompanyInfoItem>,
    val draftJson: String, // 失敗重送用（ChatTurnResponse proto JSON）
    val skippedDuplicate: Int = 0,
    val skippedEdited: Int = 0,
    val previousCategory: String = "",
    val previousContent: String = "",
    /** 寫入當下的版本號：點列修改後不跟著改，整批復原時雲端才知道已被人改過而回 409。 */
    val originalRevisions: Map<String, Long> = emptyMap(),
)

/**
 * 票 #463：對話裡的公司資料卡片、修改面板、出處預覽與復原。
 * 所有寫入皆線上送出，使用確定性 clientMutationId（重送只生效一次）。
 */
internal class ChatCompanyInfo(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    private var editor: CompanyInfoEditorView? = null
    private var editorToken = 0
    private var citationSheet: CompanyInfoCitationView? = null

    fun reset() {
        editor = null
        citationSheet = null
    }

    fun editorView(): CompanyInfoEditorView? = editor?.copy(online = online())
    fun citationView(): CompanyInfoCitationView? = citationSheet

    // ---------------------------------------------------------------- 對話帶來的寫入

    suspend fun applySave(data: MissyRepository, slot: String, wanted: ChatCompanyInfoSave) {
        val known = data.chat.log.entry(slot)
        if (known != null && known.state != ChatState.COMPANY_INFO_SENDING) return
        val draftJson = ProtoJson.write(
            ChatTurnResponse.newBuilder().addActions(ChatAction.newBuilder().setAction("companyInfo.save").setCompanyInfoSave(wanted)),
        )
        put(
            data,
            slot,
            ChatState.COMPANY_INFO_SENDING,
            "",
            encode(StoredCompanyInfoBatch(mode = "save", items = emptyList(), draftJson = draftJson)),
        )
        runSave(data, slot, wanted, draftJson)
    }

    suspend fun applyUpdate(data: MissyRepository, slot: String, wanted: ChatCompanyInfoUpdate) {
        val known = data.chat.log.entry(slot)
        if (known != null && known.state != ChatState.COMPANY_INFO_SENDING) return
        val draftJson = ProtoJson.write(
            ChatTurnResponse.newBuilder().addActions(ChatAction.newBuilder().setAction("companyInfo.update").setCompanyInfoUpdate(wanted)),
        )
        put(
            data,
            slot,
            ChatState.COMPANY_INFO_SENDING,
            "",
            encode(
                StoredCompanyInfoBatch(
                    mode = "update",
                    items = emptyList(),
                    draftJson = draftJson,
                    previousCategory = wanted.previousCategory,
                    previousContent = wanted.previousContent,
                ),
            ),
        )
        runUpdate(data, slot, wanted, draftJson)
    }

    private suspend fun runSave(data: MissyRepository, slot: String, wanted: ChatCompanyInfoSave, draftJson: String) {
        val api = data.cloudApi ?: run {
            put(data, slot, ChatState.COMPANY_INFO_FAILED, "這個版本還不能連上雲端記公司資料。", encode(StoredCompanyInfoBatch("save", emptyList(), draftJson)))
            return
        }
        val req = SaveCompanyInfoBatchRequest.newBuilder()
            .setClientMutationId(mutationId(slot))
            .addAllItems(wanted.itemsList)
            .build()
        try {
            val result: SaveCompanyInfoBatchResult = api.saveCompanyInfoBatch(req)
            if (repository() !== data) return
            val stored = StoredCompanyInfoBatch(
                mode = "save",
                items = result.savedList,
                draftJson = draftJson,
                skippedDuplicate = result.skippedDuplicate,
                skippedEdited = result.skippedEdited,
                originalRevisions = result.savedList.associate { it.infoId to it.revision },
            )
            val note = buildString {
                if (result.savedCount == 0 && (result.skippedDuplicate > 0 || result.skippedEdited > 0)) {
                    append("都已經記過了，沒有重複新增。")
                }
                if (result.skippedEdited > 0) {
                    if (isNotEmpty()) append(" ")
                    append("略過 ${result.skippedEdited} 則你改過或停用的資料。")
                }
                if (result.skippedDuplicate > 0 && result.savedCount > 0) {
                    if (isNotEmpty()) append(" ")
                    append("略過 ${result.skippedDuplicate} 則重複內容。")
                }
            }
            put(data, slot, ChatState.COMPANY_INFO_SAVED, note, encode(stored))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (repository() !== data) return
            val msg = (error as? ApiException)?.message?.takeIf(String::isNotBlank) ?: "沒有記成，請稍後再試。"
            put(data, slot, ChatState.COMPANY_INFO_FAILED, "沒記成：$msg", encode(StoredCompanyInfoBatch("save", emptyList(), draftJson)))
        }
    }

    private suspend fun runUpdate(data: MissyRepository, slot: String, wanted: ChatCompanyInfoUpdate, draftJson: String) {
        val api = data.cloudApi ?: run {
            put(data, slot, ChatState.COMPANY_INFO_FAILED, "這個版本還不能連上雲端改公司資料。", encode(StoredCompanyInfoBatch("update", emptyList(), draftJson)))
            return
        }
        val req = UpdateCompanyInfoRequest.newBuilder()
            .setClientMutationId(mutationId(slot))
            .setInfoId(wanted.infoId)
            .setBaseRevision(wanted.baseRevision)
            .setCategory(wanted.category)
            .setContent(wanted.content)
            .build()
        try {
            val result = api.updateCompanyInfo(req)
            if (repository() !== data) return
            val stored = StoredCompanyInfoBatch(
                mode = "update",
                items = listOf(result.item),
                draftJson = draftJson,
                previousCategory = result.previousCategory,
                previousContent = result.previousContent,
                originalRevisions = mapOf(result.item.infoId to result.item.revision),
            )
            put(data, slot, ChatState.COMPANY_INFO_SAVED, "", encode(stored))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (repository() !== data) return
            val state = if (error.status == 409) ChatState.COMPANY_INFO_CONFLICT else ChatState.COMPANY_INFO_FAILED
            val text = if (error.status == 409) "這則公司資料剛在別處改過，沒有改。" else "沒改好：${error.message}"
            put(
                data,
                slot,
                state,
                text,
                encode(
                    StoredCompanyInfoBatch(
                        "update",
                        emptyList(),
                        draftJson,
                        previousCategory = wanted.previousCategory,
                        previousContent = wanted.previousContent,
                    ),
                ),
            )
        } catch (error: Exception) {
            if (repository() !== data) return
            put(data, slot, ChatState.COMPANY_INFO_FAILED, "沒改好，請稍後再試。", encode(StoredCompanyInfoBatch("update", emptyList(), draftJson)))
        }
    }

    // ---------------------------------------------------------------- 重試與復原

    fun retryLabel(entry: ChatEntry): String? = when (entry.state) {
        ChatState.COMPANY_INFO_SENDING, ChatState.COMPANY_INFO_FAILED -> "再試一次"
        else -> null
    }

    suspend fun retry(data: MissyRepository, entry: ChatEntry) {
        val stored = decode(entry.actions) ?: return
        val action = runCatching {
            ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(stored.draftJson, it) }.build().actionsList.firstOrNull()
        }.getOrNull() ?: return
        when {
            action.hasCompanyInfoSave() -> runSave(data, entry.id, action.companyInfoSave, stored.draftJson)
            action.hasCompanyInfoUpdate() -> runUpdate(data, entry.id, action.companyInfoUpdate, stored.draftJson)
        }
    }

    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        if (entry.state != ChatState.COMPANY_INFO_SAVED) return null
        val stored = decode(entry.actions) ?: return null
        val api = data.cloudApi ?: return "沒有復原：連不上雲端。"
        if (stored.items.isEmpty()) return null
        return try {
            if (stored.mode == "update") {
                val current = stored.items.first()
                val req = UpdateCompanyInfoRequest.newBuilder()
                    .setClientMutationId(mutationId(entry.id) + "_undo")
                    .setInfoId(current.infoId)
                    .setBaseRevision(stored.originalRevisions[current.infoId] ?: current.revision)
                    .setCategory(stored.previousCategory)
                    .setContent(stored.previousContent)
                    .build()
                val restored = api.updateCompanyInfo(req)
                if (repository() !== data) return null
                data.chat.log.update(
                    entry.copy(
                        state = ChatState.COMPANY_INFO_UNDONE,
                        text = "",
                        actions = encode(stored.copy(items = listOf(restored.item))),
                    ),
                )
            } else {
                val req = UndoCompanyInfoBatchRequest.newBuilder()
                    .setClientMutationId(mutationId(entry.id) + "_undo")
                    .addAllItems(
                        stored.items.map {
                            UndoCompanyInfoBatchItem.newBuilder()
                                .setInfoId(it.infoId)
                                .setBaseRevision(stored.originalRevisions[it.infoId] ?: it.revision)
                                .build()
                        },
                    )
                    .build()
                api.undoCompanyInfoBatch(req)
                if (repository() !== data) return null
                data.chat.log.update(entry.copy(state = ChatState.COMPANY_INFO_UNDONE, text = ""))
            }
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (repository() !== data) return null
            if (error.status == 409) {
                data.chat.log.update(entry.copy(state = ChatState.COMPANY_INFO_KEPT, text = "沒有復原：這則資料後面已經改過。"))
                null
            } else {
                "沒有復原：${error.message}"
            }
        } catch (_: Exception) {
            "沒有復原，請稍後再試。"
        }
    }

    // ---------------------------------------------------------------- 點列修改面板

    fun openEditor(entryId: String, infoId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        if (entry.state != ChatState.COMPANY_INFO_SAVED) return
        val stored = decode(entry.actions) ?: return
        val item = stored.items.firstOrNull { it.infoId == infoId } ?: return
        editor = CompanyInfoEditorView(
            token = ++editorToken,
            entryId = entryId,
            infoId = item.infoId,
            baseRevision = item.revision,
            category = item.category,
            content = item.content,
            online = online(),
        )
        rebuild()
    }

    fun closeEditor() {
        editor = null
        rebuild()
    }

    fun saveEditor(category: String, content: String) {
        val current = editor ?: return
        val data = repository() ?: return
        if (current.busy || !online()) return
        val trimmedCategory = category.trim().ifBlank { "其他" }.take(MAX_COMPANY_INFO_CATEGORY_CHARS)
        val trimmedContent = content.trim().take(MAX_COMPANY_INFO_CONTENT_CHARS)
        if (trimmedContent.isEmpty()) return
        editor = current.copy(busy = true, error = null)
        rebuild()
        val req = UpdateCompanyInfoRequest.newBuilder()
            .setClientMutationId("ci_edit_${current.infoId}_r${current.baseRevision}_${current.token}")
            .setInfoId(current.infoId)
            .setBaseRevision(current.baseRevision)
            .setCategory(trimmedCategory)
            .setContent(trimmedContent)
            .build()
        launchBound {
            try {
                val api = data.cloudApi ?: throw ApiException("unsupported_action", 400, "連不上雲端。")
                val result = api.updateCompanyInfo(req)
                if (repository() !== data) return@launchBound
                val entry = data.chat.log.entry(current.entryId)
                val stored = entry?.let { decode(it.actions) }
                if (entry != null && stored != null) {
                    val nextItems = stored.items.map { if (it.infoId == result.item.infoId) result.item else it }
                    data.chat.log.update(entry.copy(actions = encode(stored.copy(items = nextItems))))
                }
                editor = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                if (repository() !== data) return@launchBound
                editor = current.copy(
                    busy = false,
                    online = online(),
                    error = if (error.status == 409) "這則資料剛在別處改過，請關閉後重新整理。" else error.message,
                )
            } catch (_: Exception) {
                if (repository() !== data) return@launchBound
                editor = current.copy(busy = false, online = online(), error = "沒有存成，請稍後再試。")
            }
            rebuild()
        }
    }

    // ---------------------------------------------------------------- 出處預覽

    fun replyMeta(plan: ChatTurnResponse): String? =
        if (plan.pointsList.isEmpty() && plan.companyCitationsList.isEmpty()) null
        else ProtoJson.write(ChatTurnResponse.newBuilder().addAllPoints(plan.pointsList).addAllCompanyCitations(plan.companyCitationsList))

    fun citations(entry: ChatEntry): List<CompanyInfoCitationView> {
        if (entry.kind != ChatKind.MISSY) return emptyList()
        val json = entry.actions ?: return emptyList()
        val saved = runCatching { ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build() }.getOrNull() ?: return emptyList()
        return saved.companyCitationsList.mapIndexed { index, citation -> toCitationView("${entry.id}:cc:$index", citation) }
    }

    fun openCitation(citationId: String) {
        val data = repository() ?: return
        val entryId = citationId.substringBefore(":cc:")
        val entry = data.chat.log.entry(entryId) ?: return
        val found = citations(entry).firstOrNull { it.id == citationId } ?: return
        citationSheet = found
        rebuild()
    }

    fun closeCitation() {
        citationSheet = null
        rebuild()
    }

    // ---------------------------------------------------------------- 卡片投影

    fun card(entry: ChatEntry): ChatCompanyInfoCardView? {
        if (entry.card?.kind != ChatCard.COMPANY_INFO) return null
        val stored = decode(entry.actions) ?: return null
        val savedRows = stored.items.map { item ->
            ChatCompanyInfoRowView(
                infoId = item.infoId,
                category = item.category,
                content = item.content,
                edited = item.edited,
                clickable = entry.state == ChatState.COMPANY_INFO_SAVED && item.infoId.isNotBlank(),
            )
        }
        val sourceLabel = stored.items.firstOrNull()?.source?.label?.takeIf(String::isNotBlank)
        val title = if (stored.mode == "update") "已更新公司資料" else "已記成公司資料"
        val badge = if (entry.state == ChatState.COMPANY_INFO_SAVED && savedRows.isNotEmpty()) "${savedRows.size} 則" else null
        val note = when (entry.state) {
            ChatState.COMPANY_INFO_SENDING -> "正在記成公司資料…"
            ChatState.COMPANY_INFO_UNDONE -> "已復原"
            ChatState.COMPANY_INFO_KEPT -> entry.text.ifBlank { "沒有復原：這則資料後面已經改過。" }
            ChatState.COMPANY_INFO_CONFLICT -> entry.text.ifBlank { "這則公司資料剛在別處改過，沒有改。" }
            ChatState.COMPANY_INFO_FAILED -> null
            ChatState.COMPANY_INFO_SAVED -> entry.text.takeIf(String::isNotBlank)
            else -> null
        }
        return ChatCompanyInfoCardView(
            title = if (entry.state == ChatState.COMPANY_INFO_UNDONE) "已復原公司資料" else title,
            badge = badge,
            sourceLabel = sourceLabel,
            rows = if (entry.state == ChatState.COMPANY_INFO_UNDONE) emptyList() else savedRows,
            hint = "點任一列可查看或修改".takeIf { entry.state == ChatState.COMPANY_INFO_SAVED && savedRows.isNotEmpty() },
            note = note,
            canUndo = entry.state == ChatState.COMPANY_INFO_SAVED && savedRows.isNotEmpty(),
        )
    }

    private fun toCitationView(id: String, citation: CompanyInfoCitation): CompanyInfoCitationView {
        val sourceLabel = citation.source.label.ifBlank { "公司資料" }
        val date = citation.source.date
        val label = listOf(citation.category.ifBlank { "資料" }, sourceLabel).joinToString("・")
        return CompanyInfoCitationView(
            id = id,
            infoId = citation.infoId,
            category = citation.category,
            content = citation.content,
            sourceLabel = sourceLabel,
            sourceDate = date,
            label = label,
        )
    }

    private fun put(data: MissyRepository, slot: String, state: ChatState, text: String, actions: String) {
        val card = ChatCard(ChatCard.COMPANY_INFO, slot)
        val known = data.chat.log.entry(slot)
        if (known == null) {
            data.chat.log.add(ChatEntry(slot, ChatKind.CARD, text, state, card, actions, clock()))
        } else {
            data.chat.log.update(known.copy(text = text, state = state, card = card, actions = actions))
        }
    }

    private fun mutationId(slot: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(slot.toByteArray(Charsets.UTF_8))
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        return "ci_$hex"
    }

    private fun encode(batch: StoredCompanyInfoBatch): String {
        val itemsArray = JSONArray()
        batch.items.forEach { itemsArray.put(ProtoJson.write(it)) }
        val origRevObj = JSONObject()
        batch.originalRevisions.forEach { (id, rev) -> origRevObj.put(id, rev) }
        return JSONObject()
            .put("mode", batch.mode)
            .put("items", itemsArray)
            .put("draft", batch.draftJson)
            .put("skippedDuplicate", batch.skippedDuplicate)
            .put("skippedEdited", batch.skippedEdited)
            .put("previousCategory", batch.previousCategory)
            .put("previousContent", batch.previousContent)
            .put("originalRevisions", origRevObj)
            .toString()
    }

    private fun decode(raw: String?): StoredCompanyInfoBatch? = runCatching {
        val obj = JSONObject(checkNotNull(raw))
        val arr = obj.optJSONArray("items") ?: JSONArray()
        val items = buildList {
            for (i in 0 until arr.length()) {
                val builder = CompanyInfoItem.newBuilder()
                ProtoJson.parseInto(arr.getString(i), builder)
                add(builder.build())
            }
        }
        val origRevObj = obj.optJSONObject("originalRevisions")
        val originalRevisions = buildMap {
            if (origRevObj != null) {
                origRevObj.keys().forEach { key -> put(key, origRevObj.optLong(key, 1L)) }
            }
        }
        StoredCompanyInfoBatch(
            mode = obj.optString("mode", "save"),
            items = items,
            draftJson = obj.optString("draft", ""),
            skippedDuplicate = obj.optInt("skippedDuplicate", 0),
            skippedEdited = obj.optInt("skippedEdited", 0),
            previousCategory = obj.optString("previousCategory", ""),
            previousContent = obj.optString("previousContent", ""),
            originalRevisions = originalRevisions,
        )
    }.getOrNull()
}
