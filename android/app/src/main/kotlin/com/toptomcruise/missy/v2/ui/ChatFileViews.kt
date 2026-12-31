package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatUnclearValue
import com.toptomcruise.missy.v2.data.chat.PhoneMask
import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 票 #527：輸入列與對話裡跟檔案、「用說的」有關的畫面資料。 */

/** 一份檔案的名字和「圖片・2.1 MB」「12 頁・3.4 MB」。 */
data class ChatFileChip(val name: String, val sub: String, val pdf: Boolean = false)

/** 點開看的那一頁；[image] 還沒畫好是 null。 */
data class ChatPageSourceView(val page: Int, val image: android.graphics.Bitmap?, val failed: Boolean = false)

data class ChatVoiceView(val elapsedMs: Long = 0, val levels: List<Float> = emptyList(), val processing: Boolean = false)

/** 正在改哪一個看不清楚的值。 */
data class ChatUnclearSheetView(val entryId: String, val index: Int, val label: String, val value: String, val hint: String)

data class ChatComposerFileView(
    val attached: ChatFileChip? = null,
    val picking: Boolean = false,
    val voice: ChatVoiceView? = null,
    val unclear: ChatUnclearSheetView? = null,
    val source: ChatPageSourceView? = null,
)

/** 對話裡 Missy 那一側、跟檔案有關的一塊。 */
sealed interface ChatFileBlock {
    /** [page]、[total]：PDF 讀到第幾頁、共幾頁；圖片是 0。 */
    data class Reading(val entryId: String, val name: String, val page: Int = 0, val total: Int = 0) : ChatFileBlock
    data class Queued(val entryId: String, val name: String) : ChatFileBlock
    /** 重點；[canSave]＝下面那顆「記成公司資料」還能按。 */
    data class Points(val entryId: String, val points: List<String>, val canSave: Boolean, val pages: List<Int> = emptyList()) : ChatFileBlock
    /** PDF 還有沒讀到的頁。 */
    data class Partial(
        val entryId: String,
        val name: String,
        val title: String,
        val fraction: Float,
        val points: List<String>,
        val pages: List<Int>,
        val canStop: Boolean,
    ) : ChatFileBlock
    data class Unclear(val entryId: String, val name: String, val rows: List<ChatUnclearValue>) : ChatFileBlock
    data class Ask(val entryId: String) : ChatFileBlock
    /** 這一份還沒讀成；[again]＝重來那顆鈕的字。 */
    data class Unsent(val entryId: String, val again: String = "再送一次") : ChatFileBlock
    /** 選到的檔案收不下；[retake]＝可以改用拍照。 */
    data class Rejected(val entryId: String, val retake: Boolean) : ChatFileBlock
}

/** 票 #527：檔案相關的每一顆鈕。 */
interface ChatFileActions {
    fun openPicker() = Unit
    fun closePicker() = Unit
    fun takePhoto() = Unit
    fun pickPhoto() = Unit
    fun pickDocument() = Unit
    /** PDF「繼續讀剩下的」「先不讀了」。 */
    fun resumeReading(recordId: String) = Unit
    fun stopReading(recordId: String) = Unit
    fun openPage(recordId: String, page: Int) = Unit
    fun closePage() = Unit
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

/** 讀檔那一輪要借用的對話本身：組請求、做雲端交代的事、打字欄。 */
internal interface ChatFileHost {
    fun fileRequest(data: MissyRepository, entry: ChatEntry, mask: PhoneMask): ChatTurnRequest
    suspend fun fileActions(data: MissyRepository, entry: ChatEntry, plan: ChatTurnResponse)
    fun composerNote(message: String?)
    fun restoreDraft(text: String)
    /** 打字欄是空的：讀檔不擋對話，他可能正在打下一句。 */
    val draftBlank: Boolean
    /** 用說的轉成字之後，跟打字走同一條路。 */
    fun sendSpoken(text: String)
}

/** PDF 的看不清楚處先講在第幾頁（0＝圖片或說不準，不寫）。 */
internal fun located(page: Int, hint: String): String =
    listOfNotNull(if (page > 0) "第 ${numberWithUnit(page, "頁")}" else null, hint.takeIf(String::isNotBlank)).joinToString("・")
