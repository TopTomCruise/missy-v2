package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.SkipReason
import com.toptomcruise.missy.v2.data.state.SkippedAudio
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 票 #339／#477 的示意稿狀態；人物與號碼全是虛構。 */
internal const val SKIP_CATALOG_GROUP = "略過"

private fun call(
    id: String,
    source: String,
    name: String,
    time: String,
    sec: Int,
    reason: SkipReason,
    expires: String = "12月27日（日）",
    audio: SkippedAudio = SkippedAudio.KEPT,
    kind: SkipIdentityKind = SkipIdentityKind.NAME,
    savedContact: Boolean = false,
    canBeRule: Boolean = true,
) = SkippedCallView(
    recordingId = id,
    sourceLabel = source,
    name = name,
    timeLabel = metaLine(listOf(time, "通話 ${callDurationLabel(sec * 1000L)}")),
    retentionLabel = when (audio) {
        SkippedAudio.KEPT -> "錄音保留到 $expires"
        SkippedAudio.TODAY -> "錄音保留到今天（$expires）"
        SkippedAudio.EXPIRED -> "錄音已到期（$expires）"
    },
    audio = audio,
    reason = reason,
    kind = kind,
    savedContact = savedContact,
    canBeRule = canBeRule,
)

private val c1 = call("c1", "電話", "陳怡君", "今天 15:42", 222, SkipReason.MODEL_PRIVATE)
private val c2 = call("c2", "電話", "王淑芬", "今天 13:05", 52, SkipReason.SHORT)
private val c3 = call("c3", "電話", "王淑芬", "12月19日（六）20:04", 252, SkipReason.MODEL_PRIVATE, "12月26日（六）")
private val c4 = call("c4", "電話", "0912345678", "今天 14:18", 65, SkipReason.SHORT, kind = SkipIdentityKind.PHONE)
private val c5 = call("c5", "電話", "0987654321", "今天 11:02", 41, SkipReason.SHORT, kind = SkipIdentityKind.PHONE)
private val c6 = call("c6", "電話", "林玉芬", "今天 14:06", 52, SkipReason.SHORT, savedContact = true, canBeRule = true)
private val c7 = call("c7", "Google Meet", "未知來電", "今天 10:12", 388, SkipReason.MODEL_PRIVATE, canBeRule = false)
private val c8 = call("c8", "公司電話 M+", "劉建宏", "12月13日（日）09:20", 185, SkipReason.MODEL_PRIVATE, "12月20日（日）", SkippedAudio.TODAY)
private val c9 = call("c9", "電話", "曾雅雯", "12月12日（六）18:30", 360, SkipReason.MODEL_PRIVATE, "12月19日（六）", SkippedAudio.EXPIRED)
private val c10 = call("c10", "LINE 通話", "黃雅婷", "今天 10:12", 1500, SkipReason.MODEL_PRIVATE)
private val c11 = call("c11", "電話", "陳柏宇", "今天 09:10", 201, SkipReason.UNKNOWN)
private val c12 = call("c12", "LINE 通話", "陳怡君", "今天 12:40", 310, SkipReason.MODEL_PRIVATE)
private val lin = call("clin", "LINE 通話", "林美玲", "今天 16:05", 360, SkipReason.MODEL_PRIVATE)

private val hsu = SkipRuleView("r1", "許雅婷", SkipIdentityKind.NAME, baseName = "許雅婷")
private val cheng = SkipRuleView("r2", "鄭志明", SkipIdentityKind.NAME, baseName = "鄭志明")
private val linRule = SkipRuleView("rlin", "林美玲", SkipIdentityKind.NAME, baseName = "林美玲")
private val unnamedA = SkipRuleView("ra", "0912345678", SkipIdentityKind.PHONE)
private val unnamedB = SkipRuleView("rb", "0987654321", SkipIdentityKind.PHONE)
private val chenVendor = SkipRuleView("rchen_vendor", "陳怡君（廠商）", SkipIdentityKind.NAME, baseName = "陳怡君", alias = "廠商")
private val chenWork = SkipRuleView("rchen_work", "陳怡君（工作）", SkipIdentityKind.NAME, baseName = "陳怡君", alias = "工作")
private val unknownRule = SkipRuleView("runknown", "未知來電", SkipIdentityKind.UNKNOWN)

private fun list(
    calls: List<SkippedCallView>,
    rules: List<SkipRuleView> = listOf(hsu, cheng),
    online: Boolean = true,
    notice: NoticeView? = null,
) = T1Ui(screen = T1Screen.Skipped, skipped = SkippedView(calls, rules, online), notice = notice)

internal val catalogCallDeletePrompt = DraftDeletePromptView(
    draftId = "draft_1",
    name = "林美玲",
    sourceLabel = "LINE 通話",
    detail = "LINE 通話・今天 16:05・${numberWithUnit(6, "分鐘")}",
)

internal val catalogManualDeletePrompt = DraftDeletePromptView(
    draftId = "draft_1",
    name = "會後草稿",
    sourceLabel = "",
    detail = "",
    isCall = false,
    canAlwaysSkip = false,
)

private val savedPrompt = DraftDeletePromptView(
    draftId = "draft_1",
    name = "林玉芬",
    sourceLabel = "電話",
    detail = "電話・今天 14:06・${numberWithUnit(18, "分鐘")}",
    savedContact = true,
    canAlwaysSkip = false,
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

private fun promptOn(prompt: DraftDeletePromptView): T1Ui {
    val base = catalogUi(T1StateId.D2)
    return base.copy(
        draft = base.draft?.copy(callDraft = true, savedContactCall = prompt.savedContact),
        deletePrompt = prompt,
    )
}

private fun marked(message: String) = NoticeView(message, UndoView("draft-delete:catalog", message))

internal fun skipCatalogUi(id: T1StateId): T1Ui = when (id) {
    T1StateId.SKIP_A2 -> home(1)
    T1StateId.SKIP_A3 -> home(3)
    T1StateId.SKIP_A4 -> home(9)
    T1StateId.SKIP_A5 -> judging()
    T1StateId.SKIP_B1 -> list(listOf(c1))
    T1StateId.SKIP_B2 -> list(listOf(c2, c1, c4))
    T1StateId.SKIP_B3 -> list(listOf(c2, c3, c1, c4, c5, c11, c10, c8, c9, c6, c7))
    T1StateId.SKIP_B4 -> list(listOf(c11))
    T1StateId.SKIP_B5 -> list(listOf(c1, c2, c4, c8, c10, c7))
    T1StateId.SKIP_B6 -> list(listOf(c8))
    T1StateId.SKIP_B7 -> list(listOf(c9))
    T1StateId.SKIP_B8 -> list(listOf(c1.copy(rescuing = true), c4))
    T1StateId.SKIP_B9 -> list(listOf(c1.copy(rescuing = true), c4), online = false)
    T1StateId.SKIP_B10 -> list(emptyList(), rules = emptyList())
    T1StateId.SKIP_B11 -> list(listOf(c1, c3), rules = listOf(cheng), notice = NoticeView("已取消以後都略過 許雅婷"))
    T1StateId.SKIP_B12 -> list(listOf(c12, c2), rules = listOf(chenVendor, hsu))
    T1StateId.SKIP_D2 -> promptOn(catalogCallDeletePrompt)
    T1StateId.SKIP_D3 -> promptOn(catalogCallDeletePrompt.copy(alwaysSkip = true))
    T1StateId.SKIP_D4 -> home(2, marked("已刪除草稿"))
    T1StateId.SKIP_D5 -> home(2, marked("已刪除草稿，以後都略過林美玲"))
    T1StateId.SKIP_D8 -> promptOn(savedPrompt)
    T1StateId.SKIP_R1 -> list(listOf(c2), rules = listOf(unnamedA, unnamedB, hsu))
    T1StateId.SKIP_R2 -> catalogUi(T1StateId.H8).copy(
        skipped = SkippedView(rules = listOf(unnamedA, unnamedB, hsu, chenVendor, chenWork, unknownRule)),
    )
    else -> error("不是略過通話的狀態：$id")
}
