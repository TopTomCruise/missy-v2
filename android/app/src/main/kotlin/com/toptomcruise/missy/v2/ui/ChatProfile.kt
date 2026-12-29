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
import com.toptomcruise.missy.v2.data.profile.MAX_PROFILE_CHARS
import com.toptomcruise.missy.v2.data.profile.ProfileRecorder
import com.toptomcruise.missy.v2.data.profile.ProfileWrite
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

/** 四欄和畫面上的名稱；順序就是畫面順序。 */
internal val PROFILE_FIELDS = listOf(
    UserProfileField.USER_PROFILE_FIELD_COMPANY to "公司",
    UserProfileField.USER_PROFILE_FIELD_SELLS to "賣什麼",
    UserProfileField.USER_PROFILE_FIELD_TARGET to "最適合的客戶",
    UserProfileField.USER_PROFILE_FIELD_OTHER to "其他",
)

internal fun UserProfile.value(field: UserProfileField): String = when (field) {
    UserProfileField.USER_PROFILE_FIELD_COMPANY -> company
    UserProfileField.USER_PROFILE_FIELD_SELLS -> sells
    UserProfileField.USER_PROFILE_FIELD_TARGET -> target
    UserProfileField.USER_PROFILE_FIELD_OTHER -> other
    else -> ""
}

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

/** 「改內容」面板。[token] 換了＝欄位換成這裡的值。 */
data class ProfileEditorView(
    val token: Int,
    val values: List<String>,
    val busy: Boolean = false,
    val error: String? = null,
    val online: Boolean = true,
)

/** 收音畫面；[processing]＝說完了、正在聽懂。 */
data class ProfileRecorderView(
    val elapsedMs: Long = 0,
    val levels: List<Float> = emptyList(),
    val processing: Boolean = false,
)

/**
 * 票 #495：用說的、打的、錄的讓 Missy 記住使用者是誰。寫入只走 [MissyRepository.profile]（`POST /v1/profile`），
 * 編號由紀錄的位置推出來，重送只生效一次。對話的忙碌狀態由 [ChatController] 管。
 */
internal class ChatProfile(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val clock: () -> Long,
) {
    private var editor: ProfileEditorView? = null
    private var editorBase = UserProfile.getDefaultInstance()
    /** 同樣的改動按第二次沿用同一個編號。 */
    private var editorAttempt: Pair<List<UserProfileChange>, String>? = null
    private var recorder: ProfileRecorder? = null
    private var recordingView: ProfileRecorderView? = null
    private var token = 0

    fun editorView(): ProfileEditorView? = editor?.copy(online = online())

    fun recorderView(): ProfileRecorderView? = recordingView

    /** 換帳號：收音停掉（檔案留在原帳號的資料夾）、面板收掉。 */
    fun reset() {
        recorder?.stop()
        recorder = null
        recordingView = null
        editor = null
        editorAttempt = null
    }

    // ---------------------------------------------------------------- 對話帶來的動作

    fun show(data: MissyRepository, slot: String, wanted: ChatProfileShow) {
        data.profile.remember(wanted.profile)
        if (data.chat.log.entry(slot) == null) put(data, slot, ChatState.PROFILE_SHOWN, "", ME, null)
    }

    suspend fun apply(data: MissyRepository, slot: String, wanted: ChatProfileUpdate) {
        val known = data.chat.log.entry(slot)
        if (known != null && known.state != ChatState.PROFILE_SENDING) return
        if (known == null) data.profile.remember(wanted.profile)
        save(data, slot, ME, wanted)
    }

    private suspend fun save(data: MissyRepository, slot: String, cardId: String, wanted: ChatProfileUpdate, said: String = ""): ChatState? {
        put(data, slot, ChatState.PROFILE_SENDING, said, cardId, plan(wanted))
        val result = data.profile.write(wanted.changesList, mutationId(slot))
        if (repository() !== data) return null
        val (state, text) = when (result) {
            is ProfileWrite.Saved -> ChatState.PROFILE_SAVED to said
            ProfileWrite.Conflict -> ChatState.PROFILE_CONFLICT to "這份資料剛在別處改過，沒有改。"
            is ProfileWrite.Failed -> ChatState.PROFILE_FAILED to "沒記成：${result.message}"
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
            data.profile.recording(cardId).delete()
        }
    }

    /** 「復原」：把這次改的欄位改回原來的；後面又改過就不蓋掉。 */
    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        if (entry.state != ChatState.PROFILE_SAVED) return null
        val wanted = parse(entry) ?: return null
        val back = wanted.changesList.map {
            UserProfileChange.newBuilder().setField(it.field).setPrevious(it.value).setValue(it.previous).build()
        }
        val result = data.profile.write(back, mutationId(entry.id) + "_undo")
        if (repository() !== data) return null
        when (result) {
            is ProfileWrite.Saved -> data.chat.log.update(entry.copy(state = ChatState.PROFILE_UNDONE, text = ""))
            ProfileWrite.Conflict -> data.chat.log.update(
                entry.copy(state = ChatState.PROFILE_KEPT, text = "沒有復原：這份資料後面已經改過。"),
            )
            is ProfileWrite.Failed -> return "沒有復原：${result.message}"
        }
        return null
    }

    fun discard(entryId: String) {
        val data = repository() ?: return
        val entry = data.chat.log.entry(entryId) ?: return
        entry.card?.let { data.profile.recording(it.id).delete() }
        data.chat.log.remove(entry.id)
        rebuild()
    }

    fun card(data: MissyRepository, entry: ChatEntry): ChatProfileCardView? {
        if (entry.card?.kind != ChatCard.PROFILE) return null
        val profile = data.profile.cached()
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

    // ---------------------------------------------------------------- 改內容

    fun openEditor() {
        val data = repository() ?: return
        editorBase = data.profile.cached()
        editorAttempt = null
        editor = ProfileEditorView(++token, PROFILE_FIELDS.map { editorBase.value(it.first) })
        rebuild()
    }

    fun closeEditor() {
        editor = null
        rebuild()
    }

    fun saveEditor(values: List<String>) {
        val data = repository() ?: return
        val open = editor ?: return
        if (open.busy || !online()) return
        val changes = PROFILE_FIELDS.mapIndexedNotNull { index, (field, _) ->
            val value = values.getOrElse(index) { "" }.trim()
            val before = editorBase.value(field)
            if (value == before) null else UserProfileChange.newBuilder().setField(field).setPrevious(before).setValue(value).build()
        }
        if (changes.isEmpty()) return closeEditor()
        if (values.sumOf { it.trim().codePointCount(0, it.trim().length) } > MAX_PROFILE_CHARS) return
        val slot = editorAttempt?.takeIf { it.first == changes }?.second ?: ("pfedit_" + newId() + ":0")
        editorAttempt = changes to slot
        editor = open.copy(busy = true, error = null)
        rebuild()
        launchBound {
            val result = data.profile.write(changes, mutationId(slot))
            if (repository() !== data || editor == null) return@launchBound
            when (result) {
                is ProfileWrite.Saved -> {
                    val wanted = ChatProfileUpdate.newBuilder().addAllChanges(changes).setProfile(editorBase).build()
                    put(data, slot, ChatState.PROFILE_SAVED, "", ME, plan(wanted))
                    editor = null
                }
                // 保留他打的字，只把比對基準換成現在的內容：看過再按一次才蓋過去。
                ProfileWrite.Conflict -> {
                    editorBase = data.profile.cached()
                    editor = open.copy(error = "這份資料剛在別處改過。再按一次儲存會改成你現在填的。")
                }
                is ProfileWrite.Failed -> editor = open.copy(error = "沒存成：${result.message}")
            }
            rebuild()
        }
    }

    // ---------------------------------------------------------------- 用說的

    /** 麥克風權限已經有了才呼叫。回要跟他說的話；開始了回 null。 */
    fun startRecording(): String? {
        val data = repository() ?: return null
        if (recorder != null) return null
        if (!online()) return "沒有網路，連上後再錄"
        if (RecorderState.capturing) return "正在錄音，先停止那一場再說"
        val id = "profile_" + newId()
        val started = ProfileRecorder.start(data.profile.recording(id)) ?: return "麥克風打不開"
        recorder = started
        recordingView = ProfileRecorderView()
        rebuild()
        launchBound {
            while (recorder === started && !started.done) {
                recordingView = ProfileRecorderView(started.elapsedMs, started.levels)
                rebuild()
                delay(TICK_MS)
            }
        }
        return null
    }

    fun recordingIsFull(): Boolean = recorder?.done == true

    fun cancelRecording() {
        recorder?.let {
            it.stop()
            it.file.delete()
        }
        recorder = null
        recordingView = null
        rebuild()
    }

    /** 「說完了」：回要送去聽的那一筆紀錄。 */
    fun finishRecording(): ChatEntry? {
        val data = repository() ?: return null
        val active = recorder ?: return null
        val elapsed = active.stop()
        recorder = null
        if (elapsed <= 0) {
            active.file.delete()
            recordingView = null
            rebuild()
            return null
        }
        recordingView = ProfileRecorderView(elapsed, processing = true)
        val cardId = active.file.nameWithoutExtension
        val slot = "$cardId:0"
        put(data, slot, ChatState.PROFILE_LISTENING, "", cardId, null)
        return data.chat.log.entry(slot)
    }

    /** 收音到一半離開 App 或關掉對話：停下來、錄音留著，送不送由他決定。 */
    fun interrupt() {
        val data = repository() ?: return
        if (recorder == null) return
        val entry = finishRecording() ?: return
        recordingView = null
        val cardId = entry.card?.id ?: return
        put(data, entry.id, ChatState.PROFILE_AUDIO_FAILED, "錄音中斷了，還沒有送出。", cardId, null)
        rebuild()
    }

    /** 把錄音交給雲端聽；聽到的先寫進紀錄再改資料，斷在中間重送只改資料、不重聽。 */
    suspend fun listen(data: MissyRepository, entry: ChatEntry) {
        val cardId = entry.card?.id ?: return
        val file = data.profile.recording(cardId)
        try {
            if (!file.exists()) {
                put(data, entry.id, ChatState.PROFILE_SHOWN, "這段錄音已經清掉了，請重錄一次。", ME, null)
                return
            }
            put(data, entry.id, ChatState.PROFILE_LISTENING, "", cardId, null)
            rebuild()
            val heard = try {
                data.profile.listen(cardId)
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
                    file.delete()
                }
                else -> {
                    val wanted = ChatProfileUpdate.newBuilder().addAllChanges(heard.changesList).setProfile(data.profile.cached()).build()
                    if (save(data, entry.id, cardId, wanted, heard.question) == ChatState.PROFILE_SAVED) file.delete()
                }
            }
        } finally {
            if (recordingView?.processing == true) recordingView = null
        }
    }

    private fun label(field: UserProfileField): String = PROFILE_FIELDS.firstOrNull { it.first == field }?.second.orEmpty()

    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    private fun mutationId(slot: String) = "cm_profile_" + slot.replace(':', '_')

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
        const val TICK_MS = 200L
    }
}
