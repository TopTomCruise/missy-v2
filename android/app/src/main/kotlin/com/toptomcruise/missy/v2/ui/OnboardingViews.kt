package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.onboarding.DemoContent
import com.toptomcruise.missy.v2.data.onboarding.DemoPage
import com.toptomcruise.missy.v2.data.onboarding.DemoStatus

/** 票 #498：問卷上的三題；[key] 同時是送給雲端聽錄音時的欄位名。 */
internal enum class OnboardingField(val key: String, val label: String, val placeholder: String, val recordHint: String) {
    COMPANY("company", "公司", "你在哪家公司", "可以說：你在哪家公司。"),
    SELLS("sells", "賣什麼", "賣什麼、提供什麼服務", "可以說：你在賣什麼。"),
    TARGET("target", "哪種客戶最適合你們", "誰最有機會買單，隨便打字或錄音", "可以說：哪種客戶最適合你們。"),
}

/** 網址或檔案讀得怎麼樣了。 */
internal enum class ReadingStatus { READING, SLOW, FAILED, DONE }

internal data class OnboardingForm(
    val company: String,
    val sells: String,
    val target: String,
    val url: String,
    val online: Boolean,
    /** 一次講完只聽懂一部分。 */
    val partly: String? = null,
    val recorder: ProfileRecorderView? = null,
    val recorderHint: String = "",
    /** 錄音沒聽成：檔案還在，可以再送或刪掉。 */
    val audioError: String? = null,
    val urlStatus: ReadingStatus? = null,
    val urlHost: String = "",
    val fileStatus: ReadingStatus? = null,
    val fileName: String = "",
    /** 選到讀不了的檔案（太大、有密碼、壞掉）。 */
    val fileRejected: String? = null,
    val picking: Boolean = false,
    val micAsk: Boolean = false,
    val micDenied: Boolean = false,
    val notice: String? = null,
    /** 收起了「正在聽懂」的畫面，結果還沒回來。 */
    val listening: Boolean = false,
)

internal sealed interface OnboardingView {
    /** 正在問雲端這個帳號有沒有資料。 */
    data object Startup : OnboardingView

    data object StartupFailed : OnboardingView

    data class Questionnaire(val form: OnboardingForm) : OnboardingView

    data class Demo(
        /** null＝還在生成或生成失敗。 */
        val content: DemoContent?,
        val status: DemoStatus,
        val slow: Boolean,
        val step: Int,
        val page: DemoPage,
        val todoAdded: Boolean,
        /** App 重開後回到示範：先問要不要繼續。 */
        val resume: Boolean,
    ) : OnboardingView

    /** 示範完，記第一個真客戶。 */
    data class Capture(val online: Boolean) : OnboardingView
}

/** 第一個真客戶的「剛剛記的」。 */
internal data class RecentCustomer(
    val brandId: String,
    val name: String,
    val nextStep: String?,
    val dealId: String?,
    val reminder: String?,
)

/** 走過問卷之後，真的首頁上多出來的幾塊。 */
internal data class OnboardingHome(
    val summary: String,
    /** 填的內容還沒寫回雲端。 */
    val unsaved: Boolean,
    val recent: RecentCustomer?,
    val features: List<String>,
    /** 剛按收掉、還能復原。 */
    val featuresUndo: Boolean,
    /** 還沒有任何客戶：提示點中間的 Missy。 */
    val emptyHint: Boolean,
    val editor: ProfileEditorView?,
    val notificationSheet: Boolean = false,
)

/** 第一次打開那幾頁按得到的事；畫面只認這個，`T1AllActionsTest` 才能逐顆按。 */
internal interface OnboardingActions {
    fun retryStartup()
    fun edit(field: OnboardingField, value: String)
    fun editUrl(value: String)
    fun finishQuestionnaire()
    fun record(field: OnboardingField?)
    fun micAnswered(granted: Boolean)
    fun closeMicSheet()
    fun cancelRecording()
    fun finishRecording()
    fun resendRecording()
    fun discardRecording()
    fun hideListening()
    fun interruptRecording()
    fun demoLeft()
    fun openNotificationSheet()
    fun closeNotificationSheet()
    fun allowNotifications(openSettings: () -> Unit)
    fun readUrl()
    fun dismissUrlStatus()
    fun openPicker()
    fun closePicker()
    fun retryDemo()
    fun useGenericDemo()
    fun resumeDemo()
    fun endDemo()
    fun addDemoTodo()
    fun demoHome()
    fun demoBrands()
    fun demoDeal()
    fun demoMissy()
    fun closeCapture()
    fun send(text: String): Boolean
    fun speak()
    fun feature(phrase: String)
    fun dismissFeatures()
    fun undoDismissFeatures()
    fun openEditor()
    fun closeEditor()
    fun saveEditor(values: List<String>)
}
