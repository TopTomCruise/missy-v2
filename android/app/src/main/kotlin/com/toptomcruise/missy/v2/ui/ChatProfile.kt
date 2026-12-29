package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatProfileShow
import com.toptomcruise.missy.v2.ChatProfileUpdate
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

/** 對話裡「Missy 記得你什麼」那張卡（票 #495）。 */
data class ChatProfileCardView(
    /** 有內容的欄位：名稱到內容。 */
    val rows: List<Pair<String, String>>,
    val note: String? = null,
    /** 還沒寫成的改動。 */
    val pending: List<String> = emptyList(),
    val canUndo: Boolean = false,
    val canDiscard: Boolean = false,
    /** 「改內容」「用說的」只放在最新那張：同一個畫面不重複同一個入口。 */
    val entries: Boolean = true,
)

/**
 * 票 #495：對話裡的自我介紹卡。這裡只寫對話紀錄；寫資料和收音走畫面按鈕用的同一個 [ProfileController]。
 * 編號由紀錄的位置推出來，重送只生效一次。對話的忙碌狀態由 [ChatController] 管。
 */
internal class ChatProfile(
    private val repository: () -> MissyRepository?,
    online: () -> Boolean,
    launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    val form = ProfileController(repository, online, launchBound, rebuild, ::edited)

    /** 面板存成了：記一張可復原的卡。 */
    private fun edited(data: MissyRepository, slot: String, changes: List<UserProfileChange>, before: UserProfile) {
        val wanted = ChatProfileUpdate.newBuilder().addAllChanges(changes).setProfile(before).build()
        put(data, slot, ChatState.PROFILE_SAVED, "", ME, plan(wanted))
    }

    // ---------------------------------------------------------------- 對話帶來的動作

    fun show(data: MissyRepository, slot: String, wanted: ChatProfileShow) {
        form.remember(data, wanted.profile)
        if (data.chat.log.entry(slot) == null) put(data, slot, ChatState.PROFILE_SHOWN, "", ME, null)
    }

    suspend fun apply(data: MissyRepository, slot: String, wanted: ChatProfileUpdate) {
        val known = data.chat.log.entry(slot)
        if (known != null && known.state != ChatState.PROFILE_SENDING) return
        if (known == null) form.remember(data, wanted.profile)
        save(data, slot, ME, wanted)
    }

    private suspend fun save(data: MissyRepository, slot: String, cardId: String, wanted: ChatProfileUpdate, said: String = ""): ChatState? {
        put(data, slot, ChatState.PROFILE_SENDING, said, cardId, plan(wanted))
        val result = form.write(data, wanted.changesList, form.mutationId(slot))
        if (repository() !== data) return null
        val (state, text) = when (result) {
            ProfileSaveResult.Saved -> ChatState.PROFILE_SAVED to said
            ProfileSaveResult.Conflict -> ChatState.PROFILE_CONFLICT to "這份資料剛在別處改過，沒有改。"
            is ProfileSaveResult.Failed -> ChatState.PROFILE_FAILED to "沒記成：${result.message}"
        }
        put(data, slot, state, text, cardId, plan(wanted))
        return state
    }

    // ---------------------------------------------------------------- 卡片上的鈕

    fun retryLabel(entry: ChatEntry): String? = when (entry.state) {
        ChatState.PROFILE_SENDING, ChatState.PROFILE_FAILED -> "再試一次"
        ChatState.PROFILE_LISTENING, ChatState.PROFILE_AUDIO_FAILED -> "再送一次"
        else -> null
    }

    suspend fun retry(data: MissyRepository, entry: ChatEntry) {
        val cardId = entry.card?.id ?: return
        val wanted = parse(entry)
        if (wanted == null) {
            listen(data, entry)
        } else if (save(data, entry.id, cardId, wanted) == ChatState.PROFILE_SAVED) {
            form.deleteRecording(data, cardId)
        }
    }

    /** 「復原」：把這次改的欄位改回原來的；後面又改過就不蓋掉。 */
    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        if (entry.state != ChatState.PROFILE_SAVED) return null
        val wanted = parse(entry) ?: return null
        val back = wanted.changesList.map {
            UserProfileChange.newBuilder().setField(it.field).setPrevious(it.value).setValue(it.previous).build()
        }
        val result = form.write(data, back, form.mutationId(entry.id) + "_undo")
        if (repository() !== data) return null
        when (result) {
            ProfileSaveResult.Saved -> data.chat.log.update(entry.copy(state = ChatState.PROFILE_UNDONE, text = ""))
            ProfileSaveResult.Conflict -> data.chat.log.update(
                entry.copy(state = ChatState.PROFILE_KEPT, text = "沒有復原：這份資料後面已經改過。"),
            )
            is ProfileSaveResult.Failed -> return "沒有復原：${result.message}"
        }
        return null
    }

    fun discard(entryId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        entry.card?.let { form.deleteRecording(data, it.id) }
        data.chat.log.remove(entry.id)
        rebuild()
    }

    fun card(data: MissyRepository, entry: ChatEntry): ChatProfileCardView? {
        if (entry.card?.kind != ChatCard.PROFILE) return null
        val profile = form.cached(data)
        val rows = PROFILE_FIELDS.mapNotNull { (field, label) -> profile.value(field).takeIf(String::isNotBlank)?.let { label to it } }
        val changes = parse(entry)?.changesList.orEmpty()
        val note = when (entry.state) {
            ChatState.PROFILE_SAVED -> "記住了：" + changes.joinToString("、") { label(it.field) }
            ChatState.PROFILE_UNDONE -> "已復原"
            ChatState.PROFILE_SENDING -> "正在記下來…"
            ChatState.PROFILE_LISTENING -> "正在聽懂剛剛那段錄音…"
            else -> null
        }
        val waiting = entry.state in setOf(ChatState.PROFILE_SENDING, ChatState.PROFILE_FAILED, ChatState.PROFILE_CONFLICT)
        val pending = if (!waiting) emptyList() else changes.map { "想改${label(it.field)}：${it.value.ifBlank { "（清空）" }}" }
        return ChatProfileCardView(
            rows = rows,
            note = note,
            pending = pending,
            canUndo = entry.state == ChatState.PROFILE_SAVED,
            canDiscard = entry.state == ChatState.PROFILE_AUDIO_FAILED || entry.state == ChatState.PROFILE_LISTENING,
            entries = data.chat.log.entries().lastOrNull { it.card?.kind == ChatCard.PROFILE }?.id == entry.id,
        )
    }

    // ---------------------------------------------------------------- 用說的

    /** 「說完了」：回要送去聽的那一筆紀錄。 */
    fun finishRecording(): ChatEntry? {
        val data = repository() ?: return null
        val cardId = form.stopRecording() ?: return null
        val slot = "$cardId:0"
        put(data, slot, ChatState.PROFILE_LISTENING, "", cardId, null)
        return data.chat.log.entry(slot)
    }

    /** 收音到一半離開 App 或關掉對話：停下來、錄音留著，送不送由他決定。 */
    fun interrupt() {
        val data = repository() ?: return
        val entry = finishRecording() ?: return
        form.closeProcessing()
        val cardId = entry.card?.id ?: return
        put(data, entry.id, ChatState.PROFILE_AUDIO_FAILED, "錄音中斷了，還沒有送出。", cardId, null)
        rebuild()
    }

    /** 把錄音交給雲端聽；聽到的先寫進紀錄再改資料，斷在中間重送只改資料、不重聽。 */
    suspend fun listen(data: MissyRepository, entry: ChatEntry) {
        val cardId = entry.card?.id ?: return
        try {
            if (!form.hasRecording(data, cardId)) {
                put(data, entry.id, ChatState.PROFILE_SHOWN, "這段錄音已經清掉了，請重錄一次。", ME, null)
                return
            }
            put(data, entry.id, ChatState.PROFILE_LISTENING, "", cardId, null)
            rebuild()
            val heard = try {
                form.listen(data, cardId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val why = (error as? ApiException)?.message?.takeIf(String::isNotBlank) ?: "沒有送出去，錄音還在這支手機上。"
                if (repository() === data) put(data, entry.id, ChatState.PROFILE_AUDIO_FAILED, why, cardId, null)
                return
            }
            if (repository() !== data) return
            when {
                !heard.heard -> put(data, entry.id, ChatState.PROFILE_AUDIO_FAILED, "沒聽到說話，沒有記任何事。", cardId, null)
                heard.changesCount == 0 -> {
                    put(data, entry.id, ChatState.PROFILE_SHOWN, heard.question.ifBlank { "沒聽到可以記的新內容。" }, ME, null)
                    form.deleteRecording(data, cardId)
                }
                else -> {
                    val wanted = ChatProfileUpdate.newBuilder().addAllChanges(heard.changesList).setProfile(form.cached(data)).build()
                    if (save(data, entry.id, cardId, wanted, heard.question) == ChatState.PROFILE_SAVED) form.deleteRecording(data, cardId)
                }
            }
        } finally {
            form.closeProcessing()
        }
    }

    private fun label(field: UserProfileField): String = PROFILE_FIELDS.firstOrNull { it.first == field }?.second.orEmpty()

    private fun put(data: MissyRepository, slot: String, state: ChatState, text: String, cardId: String, actions: String?) {
        val card = ChatCard(ChatCard.PROFILE, cardId)
        val known = data.chat.log.entry(slot)
        if (known == null) {
            data.chat.log.add(ChatEntry(slot, ChatKind.CARD, text, state, card, actions, clock()))
        } else {
            data.chat.log.update(known.copy(text = text, state = state, card = card, actions = actions))
        }
    }

    private fun plan(wanted: ChatProfileUpdate): String =
        ProtoJson.write(ChatTurnResponse.newBuilder().addActions(ChatAction.newBuilder().setAction("profile.update").setProfileUpdate(wanted)))

    private fun parse(entry: ChatEntry): ChatProfileUpdate? = runCatching {
        ChatTurnResponse.newBuilder().also { ProtoJson.parseInto(checkNotNull(entry.actions), it) }.build()
            .actionsList.firstOrNull()?.takeIf { it.hasProfileUpdate() }?.profileUpdate
    }.getOrNull()

    private companion object {
        /** 卡片畫的是目前記得的那一份，不分哪一筆。 */
        const val ME = "me"
    }
}
