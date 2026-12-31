package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.onboarding.DemoContent
import com.toptomcruise.missy.v2.data.onboarding.DemoPage
import com.toptomcruise.missy.v2.data.onboarding.DemoStatus

/** 票 #498 的每個畫面狀態；逐顆按按鈕和截圖共用。view＝null 是真首頁上多出來的幾塊。 */
internal val onboardingStates: List<Pair<String, Pair<OnboardingView?, OnboardingHome?>>> = run {
    val form = OnboardingForm("霽雲算力", "", "", "https://example.com", online = true)
    val demo = DemoContent(
        "青嵐智造", "陳經理", "約下週看測試機需求", "寄規格表給陳經理",
        DealStage.DEAL_STAGE_PROPOSAL, "聊到算力不夠", "短期要多一批", listOf("交期多久"),
    )
    val home = OnboardingHome(
        summary = "Missy 記住：你在霽雲算力。",
        unsaved = false,
        recent = null,
        features = emptyList(),
        featuresUndo = false,
        emptyHint = false,
        editor = null,
    )
    fun asked(name: String, form: OnboardingForm) = name to (OnboardingView.Questionnaire(form) to null)
    fun shownDemo(name: String, page: DemoPage, content: DemoContent? = demo, change: OnboardingView.Demo.() -> OnboardingView.Demo = { this }) =
        name to (OnboardingView.Demo(content, DemoStatus.READY, false, 1, page, false, false).change() to home)
    listOf(
        "正在打開" to (OnboardingView.Startup to null),
        "打不開" to (OnboardingView.StartupFailed to null),
        asked("問卷", form),
        asked(
            "問卷-聽到一部分與讀不到",
            form.copy(partly = "聽到公司。", audioError = "現在聽不了。", urlStatus = ReadingStatus.FAILED, urlHost = "example.com"),
        ),
        asked("問卷-讀不到網址", form.copy(urlStatus = ReadingStatus.FAILED, urlHost = "example.com")),
        asked("問卷-讀網址中", form.copy(urlStatus = ReadingStatus.READING, urlHost = "example.com")),
        asked("問卷-讀網址很慢", form.copy(urlStatus = ReadingStatus.SLOW, urlHost = "example.com")),
        asked("問卷-讀檔案中", form.copy(fileStatus = ReadingStatus.READING, fileName = "型錄.pdf")),
        asked("問卷-讀不了檔案", form.copy(fileStatus = ReadingStatus.FAILED, fileName = "型錄.pdf")),
        asked("問卷-讀好了", form.copy(urlStatus = ReadingStatus.DONE, urlHost = "example.com", fileStatus = ReadingStatus.DONE, fileName = "型錄.pdf")),
        asked("問卷-錄音中", form.copy(recorder = ProfileRecorderView(), recorderHint = "可以說：公司。")),
        asked("問卷-聽錄音中", form.copy(recorder = ProfileRecorderView(processing = true))),
    asked("問卷-收起後還在聽", form.copy(listening = true)),
        asked("問卷-選檔案", form.copy(picking = true)),
        asked("問卷-檔案太大", form.copy(fileRejected = "這個檔案超過 50 MB")),
        asked("問卷-要麥克風", form.copy(micAsk = true)),
        asked("問卷-麥克風沒開", form.copy(micDenied = true)),
        shownDemo("示範首頁", DemoPage.HOME),
        shownDemo("示範首頁-回來", DemoPage.HOME) { copy(resume = true, todoAdded = true, step = 2) },
        shownDemo("示範品牌", DemoPage.BRANDS),
        shownDemo("示範商機", DemoPage.DEAL),
        shownDemo("示範生成很慢", DemoPage.HOME, null) { copy(status = DemoStatus.PENDING, slow = true) },
        shownDemo("示範生成失敗", DemoPage.HOME, null) { copy(status = DemoStatus.FAILED) },
        "記第一個客戶" to (OnboardingView.Capture(online = true) to null),
        "首頁多出來的幾塊" to (
            null to home.copy(
                recent = RecentCustomer("b1", "青杉智能", "寄規格表", "d1", "明天提醒"),
                features = listOf("幫我寫給青杉智能的信稿", "提醒我下週追蹤"),
                featuresUndo = true,
            )
            ),
        "首頁開通知" to (null to home.copy(notificationSheet = true)),
        "首頁改記住的" to (null to home.copy(editor = ProfileEditorView(1, listOf("霽雲算力", "", "", "")))),
    )
}

/** 只出圖、量版面時用：按了什麼都不做。 */
internal val noOnboardingActions: OnboardingActions = object : OnboardingActions {
    override fun retryStartup() = Unit
    override fun edit(field: OnboardingField, value: String) = Unit
    override fun editUrl(value: String) = Unit
    override fun finishQuestionnaire() = Unit
    override fun record(field: OnboardingField?) = Unit
    override fun micAnswered(granted: Boolean) = Unit
    override fun closeMicSheet() = Unit
    override fun cancelRecording() = Unit
    override fun finishRecording() = Unit
    override fun resendRecording() = Unit
    override fun discardRecording() = Unit
    override fun hideListening() = Unit
    override fun interruptRecording() = Unit
    override fun demoLeft() = Unit
    override fun openNotificationSheet() = Unit
    override fun closeNotificationSheet() = Unit
    override fun allowNotifications(openSettings: () -> Unit) = Unit
    override fun readUrl() = Unit
    override fun dismissUrlStatus() = Unit
    override fun openPicker() = Unit
    override fun closePicker() = Unit
    override fun retryDemo() = Unit
    override fun useGenericDemo() = Unit
    override fun resumeDemo() = Unit
    override fun endDemo() = Unit
    override fun addDemoTodo() = Unit
    override fun demoHome() = Unit
    override fun demoBrands() = Unit
    override fun demoDeal() = Unit
    override fun demoMissy() = Unit
    override fun closeCapture() = Unit
    override fun send(text: String) = true
    override fun speak() = Unit
    override fun feature(phrase: String) = Unit
    override fun dismissFeatures() = Unit
    override fun undoDismissFeatures() = Unit
    override fun openEditor() = Unit
    override fun closeEditor() = Unit
    override fun saveEditor(values: List<String>) = Unit
}
