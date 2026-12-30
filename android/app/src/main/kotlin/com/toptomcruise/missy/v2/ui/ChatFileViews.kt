package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.chat.ChatUnclearValue

/** 票 #527：輸入列與對話裡跟檔案、「用說的」有關的畫面資料。 */

/** 一份檔案的名字和「圖片・2.1 MB」。 */
data class ChatFileChip(val name: String, val sub: String)

data class ChatVoiceView(val elapsedMs: Long = 0, val levels: List<Float> = emptyList(), val processing: Boolean = false)

/** 正在改哪一個看不清楚的值。 */
data class ChatUnclearSheetView(val entryId: String, val index: Int, val label: String, val value: String, val hint: String)

data class ChatComposerFileView(
    val attached: ChatFileChip? = null,
    val picking: Boolean = false,
    val voice: ChatVoiceView? = null,
    val unclear: ChatUnclearSheetView? = null,
)

/** 對話裡 Missy 那一側、跟檔案有關的一塊。 */
sealed interface ChatFileBlock {
    data class Reading(val entryId: String, val name: String) : ChatFileBlock
    data class Queued(val entryId: String, val name: String) : ChatFileBlock
    /** 重點；[canSave]＝下面那顆「記成公司資料」還能按。 */
    data class Points(val entryId: String, val points: List<String>, val canSave: Boolean) : ChatFileBlock
    data class Unclear(val entryId: String, val name: String, val rows: List<ChatUnclearValue>) : ChatFileBlock
    data class Ask(val entryId: String) : ChatFileBlock
    /** 檔案沒送到模型。 */
    data class Unsent(val entryId: String) : ChatFileBlock
    /** 選到的檔案收不下；[retake]＝可以改用拍照。 */
    data class Rejected(val entryId: String, val retake: Boolean) : ChatFileBlock
}

/** 票 #527：檔案相關的每一顆鈕。 */
interface ChatFileActions {
    fun openPicker() = Unit
    fun closePicker() = Unit
    fun takePhoto() = Unit
    fun pickPhoto() = Unit
    /** 拿掉輸入列上那一份。 */
    fun removeAttached() = Unit
    /** 快捷句「整理重點」「記成公司資料」。 */
    fun quick(save: Boolean) = Unit
    /** 回答下面的「記成公司資料」「只看這次」。 */
    fun choose(entryId: String, save: Boolean) = Unit
    fun discard(entryId: String) = Unit
    fun cancelQueued(entryId: String) = Unit
    fun openUnclear(entryId: String, index: Int) = Unit
    fun closeUnclear() = Unit
    fun confirmUnclear(value: String) = Unit
    fun startVoice() = Unit
    fun finishVoice() = Unit
    fun cancelVoice() = Unit

    object None : ChatFileActions
}
