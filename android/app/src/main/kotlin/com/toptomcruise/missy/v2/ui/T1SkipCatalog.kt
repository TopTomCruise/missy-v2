package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.SkippedAudio
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 票 #339 的示意稿狀態；代號對應 design/call-skip-mock。人物全是虛構。 */
internal const val SKIP_CATALOG_GROUP = "略過"

private fun call(
    id: String,
    source: String,
    name: String,
    time: String,
    minutes: Int,
    expires: String = "12月27日（日）",
    audio: SkippedAudio = SkippedAudio.KEPT,
) = SkippedCallView(
    recordingId = id,
    sourceLabel = source,
    name = name,
    timeLabel = "$time・${numberWithUnit(minutes, "分鐘")}",
    retentionLabel = when (audio) {
        SkippedAudio.KEPT -> "錄音保留到 $expires"
        SkippedAudio.TODAY -> "錄音保留到今天（$expires）"
        SkippedAudio.EXPIRED -> "錄音已到期（$expires）"
    },
    audio = audio,
)

private val c1 = call("c1", "電話", "陳怡君", "今天 15:42", 12)
private val c2 = call("c2", "電話", "未知來電", "今天 14:18", 1)
private val c3 = call("c3", "LINE 通話", "王淑芬", "今天 13:05", 4)
private val c4 = call("c4", "公司電話 M+", "周明德", "今天 11:30", 8)
private val c5 = call("c5", "Google Meet", "黃雅婷", "今天 10:12", 25)
private val c6 = call("c6", "電話", "陳柏宇", "12月19日（六） 22:10", 7, "12月26日（六）")
private val c7 = call("c7", "LINE 通話", "吳佩珊", "12月18日（五） 20:04", 15, "12月25日（五）")
private val c8 = call("c8", "公司電話 M+", "劉建宏", "12月13日（日） 09:20", 3, "12月20日（日）", SkippedAudio.TODAY)
private val c9 = call("c9", "Google Meet", "曾雅雯", "12月12日（六） 18:30", 6, "12月19日（六）", SkippedAudio.EXPIRED)
private val lin = call("clin", "LINE 通話", "林美玲", "今天 16:05", 6)

private val hsu = SkipRuleView("r1", "LINE 通話", "許雅婷")
private val cheng = SkipRuleView("r2", "電話", "鄭志明")
private val linRule = SkipRuleView("rlin", "LINE 通話", "林美玲")
private val unnamedA = SkipRuleView("ra", "電話", "0912345678")
private val unnamedB = SkipRuleView("rb", "電話", "0987654321")

private fun list(
    calls: List<SkippedCallView>,
    rules: List<SkipRuleView> = listOf(hsu, cheng),
    online: Boolean = true,
    notice: NoticeView? = null,
) = T1Ui(screen = T1Screen.Skipped, skipped = SkippedView(calls, rules, online), notice = notice)

private val linPrompt = PrivatePromptView(
    draftId = "draft_1",
    name = "林美玲",
    sourceLabel = "LINE 通話",
    detail = "LINE 通話・今天 16:05・${numberWithUnit(6, "分鐘")}",
)

private val savedPrompt = PrivatePromptView(
    draftId = "draft_1",
    name = "林玉芬",
    sourceLabel = "電話",
    detail = "電話・今天 14:06・${numberWithUnit(18, "分鐘")}",
    savedContact = true,
)

private fun home(count: Int, notice: NoticeView? = null): T1Ui {
    val base = catalogUi(T1StateId.D1)
    return base.copy(home = base.home.copy(skippedCount = count), notice = notice)
}

private fun judging(): T1Ui {
    val base = catalogUi(T1StateId.C8)
    val processing = base.home.processings.first().copy(
        phase = ProcessingPhases.Judging,
        headline = "正在判斷",
        segmentsTotal = 2,
        segmentsDone = 0,
        segmentStates = listOf("LOCAL", "LOCAL"),
        failedSegments = emptyList(),
        skippedSegments = emptyList(),
        meetingTitle = null,
        callLabel = CallLabelView("來電", "和陳怡君的通話"),
        startedLabel = "今天 15:42",
    )
    return base.copy(home = base.home.copy(processings = listOf(processing), drafts = emptyList()))
}

private fun promptOn(prompt: PrivatePromptView): T1Ui {
    val base = catalogUi(T1StateId.D2)
    return base.copy(
        draft = base.draft?.copy(callDraft = true, savedContactCall = prompt.savedContact),
        privatePrompt = prompt,
    )
}

private fun marked(message: String) = NoticeView(message, UndoView("private-call:catalog", message))

internal fun skipCatalogUi(id: T1StateId): T1Ui = when (id) {
    T1StateId.SKIP_A2 -> home(1)
    T1StateId.SKIP_A3 -> home(3)
    T1StateId.SKIP_A4 -> home(9)
    T1StateId.SKIP_A5 -> judging()
    T1StateId.SKIP_B1 -> list(listOf(c1))
    T1StateId.SKIP_B2 -> list(listOf(c1, c2, c3))
    T1StateId.SKIP_B3 -> list(listOf(c1, c2, c3, c4, c5, c6, c7, c8, c9))
    T1StateId.SKIP_B4 -> list(listOf(c2))
    T1StateId.SKIP_B5 -> list(listOf(c1, c3, c4, c5))
    T1StateId.SKIP_B6 -> list(listOf(c8))
    T1StateId.SKIP_B7 -> list(listOf(c9))
    T1StateId.SKIP_B8 -> list(listOf(c1.copy(rescuing = true), c2))
    T1StateId.SKIP_B9 -> list(listOf(c1.copy(rescuing = true), c2), online = false)
    T1StateId.SKIP_B10 -> list(listOf(c1), rules = emptyList())
    T1StateId.SKIP_B11 -> list(listOf(c1, c3), rules = listOf(cheng), notice = NoticeView("已取消以後略過 許雅婷"))
    T1StateId.SKIP_B12 -> list(listOf(lin, c1), rules = listOf(linRule, hsu, cheng))
    T1StateId.SKIP_D2 -> promptOn(linPrompt)
    T1StateId.SKIP_D3 -> promptOn(linPrompt.copy(alwaysSkip = true))
    T1StateId.SKIP_D4 -> home(2, marked("已標成私人通話"))
    T1StateId.SKIP_D5 -> home(2, marked("已標成私人，以後都略過林美玲"))
    T1StateId.SKIP_D8 -> promptOn(savedPrompt)
    T1StateId.SKIP_R1 -> list(listOf(c2), rules = listOf(unnamedA, unnamedB, hsu))
    T1StateId.SKIP_R2 -> catalogUi(T1StateId.H8).copy(skipped = SkippedView(rules = listOf(unnamedA, unnamedB, hsu)))
    else -> error("不是略過通話的狀態：$id")
}
