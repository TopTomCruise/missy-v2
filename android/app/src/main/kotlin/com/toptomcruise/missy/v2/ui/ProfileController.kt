package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileAudioResult
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.profile.MAX_PROFILE_CHARS
import com.toptomcruise.missy.v2.data.profile.ProfileRecorder
import com.toptomcruise.missy.v2.data.profile.ProfileWrite
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.util.UUID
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

/** 寫一次自我介紹的結果。 */
internal sealed interface ProfileSaveResult {
    data object Saved : ProfileSaveResult

    /** 別處改過了：整批沒寫，手機上那一份已經換成最新的。 */
    data object Conflict : ProfileSaveResult

    data class Failed(val message: String) : ProfileSaveResult
}

/**
 * 票 #495：自我介紹的唯一寫入入口（`POST /v1/profile`），改內容面板和對話都走這裡；收音也在這裡。
 * [edited]＝面板存成了，讓對話記一張可復原的卡。
 */
internal class ProfileController(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val edited: (MissyRepository, String, List<UserProfileChange>, UserProfile) -> Unit,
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

    // ---------------------------------------------------------------- 讀寫

    fun cached(data: MissyRepository): UserProfile = data.profile.cached()

    fun remember(data: MissyRepository, profile: UserProfile) = data.profile.remember(profile)

    /** 同一個 [mutationId] 重送只生效一次。 */
    suspend fun write(data: MissyRepository, changes: List<UserProfileChange>, mutationId: String): ProfileSaveResult =
        when (val result = data.profile.write(changes, mutationId)) {
            is ProfileWrite.Saved -> ProfileSaveResult.Saved
            ProfileWrite.Conflict -> ProfileSaveResult.Conflict
            is ProfileWrite.Failed -> ProfileSaveResult.Failed(result.message)
        }

    fun mutationId(slot: String) = "cm_profile_" + slot.replace(':', '_')

    // ---------------------------------------------------------------- 改內容

    fun openEditor() {
        val data = repository() ?: return
        editorBase = cached(data)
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
            val result = write(data, changes, mutationId(slot))
            if (repository() !== data || editor == null) return@launchBound
            when (result) {
                ProfileSaveResult.Saved -> {
                    edited(data, slot, changes, editorBase)
                    editor = null
                }
                // 保留他打的字，只把比對基準換成現在的內容：看過再按一次才蓋過去。
                ProfileSaveResult.Conflict -> {
                    editorBase = cached(data)
                    editor = open.copy(error = "這份資料剛在別處改過。再按一次儲存會改成你現在填的。")
                }
                is ProfileSaveResult.Failed -> editor = open.copy(error = "沒存成：${result.message}")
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
        val started = ProfileRecorder.start(data.profile.recording("profile_" + newId())) ?: return "麥克風打不開"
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

    fun cancelRecording() {
        recorder?.let {
            it.stop()
            it.file.delete()
        }
        recorder = null
        recordingView = null
        rebuild()
    }

    /** 停止收音；回這段錄音的編號，沒在錄或什麼都沒錄到回 null。 */
    fun stopRecording(): String? {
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
        return active.file.nameWithoutExtension
    }

    /** 「正在聽懂」那個畫面收掉。 */
    fun closeProcessing() {
        if (recordingView?.processing == true) recordingView = null
    }

    fun hasRecording(data: MissyRepository, recordingId: String): Boolean = data.profile.recording(recordingId).exists()

    fun deleteRecording(data: MissyRepository, recordingId: String) {
        data.profile.recording(recordingId).delete()
    }

    /** 失敗丟例外，錄音原封不動。 */
    suspend fun listen(data: MissyRepository, recordingId: String): UserProfileAudioResult = data.profile.listen(recordingId)

    private fun newId() = UUID.randomUUID().toString().replace("-", "")

    private companion object {
        const val TICK_MS = 200L
    }
}
