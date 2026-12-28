package com.toptomcruise.missy.v2.ui
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.armed.ArmedPageUi
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import com.toptomcruise.missy.v2.data.deal.NewBrandStart
import com.toptomcruise.missy.v2.data.deal.FactActionAvailability
import com.toptomcruise.missy.v2.data.contact.ContactProblem
import com.toptomcruise.missy.v2.data.draft.PendingAnswerAvailability
import com.toptomcruise.missy.v2.data.draft.RewriteChoice
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.handoff.RecorderSourceKind
import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 示意稿右側狀態清單；順序與 HTML 相同，測試會逐一走過。 */
enum class T1StateId(val group: String, val label: String) {
    A0("A", "未登入"),
    A0E("A", "登入失敗"),
    A1("A", "首頁・下一場可以錄"),
    A3("A", "沒有麥克風權限"),
    A4("A", "手機空間不夠"),
    A5("A", "首頁・行事曆下一場（C1）"),
    A6("A", "首頁・今天沒有下一場（C2）"),
    A7("A", "首頁・沒有行事曆權限（C3）"),
    A8("A", "首頁・行程改時間已更新（C4）"),
    B1("B", "錄音中"),
    B2("B", "收不到聲音"),
    B3("B", "停止確認"),
    B4("B", "錄音被中斷後回來"),
    C1("C", "逐段轉逐字稿中"),
    C2("C", "沒有網路，等網路"),
    C3("C", "某段轉不出來"),
    C4("C", "正式逐字稿好了，雲端整理中"),
    C5("C", "比平常久"),
    C6("C", "整理失敗"),
    C7("C", "今天的整理額度用完"),
    C8("C", "離開處理頁後的首頁"),
    C9("C", "整場沒人說話"),
    C9T("C", "整場沒人說話・逐字稿"),
    C10("C", "停錄時已離線"),
    D0("D", "手機通知：草稿好了"),
    D1("D", "首頁草稿卡（合併卡）"),
    D1B("D", "首頁通話草稿・可能是私人"),
    D1P("D", "逐項處理（全螢幕逐件翻）"),
    D2("D", "會後草稿・摘要"), D2D("D", "會後草稿刪除確認面板"),
    D2B("D", "通話草稿・可能是私人"),
    D2M("D", "通話草稿刪除確認面板"),
    D2W("D", "待查・已記在手機"),
    D3("D", "待查原地長成輸入框"),
    D3S("D", "已補（你補的）"),
    D3E("D", "已補・改這筆"),
    D4("D", "部分內容"),
    D13("D", "會後草稿・MEDDIC"),
    D13F("D", "MEDDIC 點進度條 → 面向輸入框"),
    D13N("D", "MEDDIC・沒有可確認的句子"),
    D5("T", "待辦卡"),
    D5H("T", "待辦卡滑一半"),
    D5L("T", "左滑稍後"),
    D5O("T", "卡上「其他」原地長成輸入框"),
    D5Q("T", "快捷回覆送出後"),
    D5R("T", "待辦回覆被拒絕"),
    D5A("T", "加入待辦被拒絕"),
    D5X("T", "雲端收卡：「已收掉」章"),
    D6("T", "移除後 4\u00A0秒內可復原"),
    D12("T", "都處理好了"),
    D12A("T", "待辦・已加入清單"),
    D7("W", "信稿・Email"),
    D7G("W", "信稿・空段落已清"),
    D7E("W", "點主旨直接原地編輯"),
    D7A("W", "上傳附件"),
    D7L("W", "信稿・LINE 訊息"),
    D8("W", "離線改稿"),
    D9("W", "改好了、還沒同步"),
    D10("W", "改稿時雲端有新建議"),
    D7R("W", "Missy 改寫的差異審查"),
    D11("R", "正式逐字稿（含講者）"),
    D11T("R", "點一句直接改"),
    D11G("R", "改完：別的句子也有一樣的詞"),
    D11W("R", "點錯字就地改"),
    D11A("R", "已改好（可復原）"),
    D11V("R", "修正用詞與記住的詞"),
    D11F("R", "修正用詞・列出所有位置"),
    D11E("R", "修改記住的詞"),
    D11S("R", "這段是誰說的"),
    D11N("R", "講者改名（全場）"),
    D11P("R", "已改講者"),
    D11Q("R", "已改名（全場套用）"),
    D11D("R", "拆開兩個人（可復原）"),
    E1("E", "來源面板（原音還在）"),
    E1P("E", "來源面板・播放中"),
    E1F("E", "來源面板・播放失敗"),
    E2("E", "原音已過 7\u00A0天"),
    E3("E", "逐字稿也已過 30\u00A0天"),
    E4("E", "換手機後"),
    F1("F", "甲・只有錄音入口"),
    F2("F", "甲・一張草稿＋下一場 10\u00A0分鐘後"),
    F3("F", "甲・兩張草稿，沒有排定會議"),
    F4("F", "甲・一場轉逐字稿＋一張草稿"),
    F5("F", "甲・錄音中＋兩張草稿"),
    F6("F", "甲・處理完一場，卡片收掉"),
    F7("F", "甲・上一場中斷＋一張草稿"),
    FP("F", "甲・逐項處理一張草稿"),

    S1("S", "會後歸入商機・系統先猜"),
    S2("S", "改選後・原商機無殘影"),
    S3("S", "猜不出來・第一次見的品牌"),
    S5("S", "會後歸入商機・Missy 直接歸到"),
    S3Q("S", "選品牌・搜尋中"),
    S3A("S", "選品牌・新增列"),
    S3N("S", "選品牌・已有同名"),
    S3I("S", "選品牌・名稱不合格"),
    S3O("S", "選品牌・沒網路"),
    S4("S", "同品牌兩個商機・短名稱分開"),
    S9("S", "確認與希望"),
    S9C("S", "改成已確認後"),
    S9L("S", "稍後中"),
    S9F("S", "送出失敗・等重試"),
    S27("S", "商機頁・待辦"),
    S27H("S", "商機頁・待辦滑動中"),
    S27U("S", "商機頁・待辦復原提示"),
    S28("S", "更新狀況・空白輸入"),
    S29("S", "更新狀況・貼上長文"),
    S30("S", "更新狀況・整理中"),
    S31("S", "更新狀況・看不出要更新什麼"),
    S32("S", "更新狀況・斷網・可重試"),
    S33("S", "更新狀況・離開時有未送出的內容"),
    S8("S", "狀況更新・逐項處理"),
    S23("S", "有更新建議・關閉後還在"),
    S24("S", "完成後・4\u00A0秒可復原"),
    S25("S", "完成復原・回到原樣"),

    G1("G", "客戶來信・Gmail 未連接"),
    G2("G", "Gmail 已連接・設定"),
    G3("G", "客戶來信・Gmail 授權過期"),
    G4("G", "Gmail 重試送出中"),
    G5("G", "Gmail 有重試鈕・斷網"),

    CAL10("行事曆", "設定・讀取的行事曆（未允許）"),
    CAL11("行事曆", "讀取的行事曆・未允許"),
    CAL12("行事曆", "讀取的行事曆・已允許"),
    CAL13("行事曆", "讀取的行事曆・讀取失敗"),

    N3("N", "待辦・單件"),
    N10("N", "待辦・已完成＋還有下一件"),
    N12("N", "待辦・已移除"),

    H1("H", "設定・通話自動錄音（正在確認）"),
    H2("H", "設定・通話自動錄音（可用）"),
    H3("H", "通話自動錄音・正在確認"),
    H4("H", "通話自動錄音・未安裝"),
    H4D("H", "通話自動錄音・下載助手說明面板"),
    H5("H", "通話自動錄音・需配對"),
    H6("H", "通話自動錄音・要更新"),
    H6D("H", "通話自動錄音・更新助手說明面板"),
    H7("H", "通話自動錄音・不可用"),
    H8("H", "通話自動錄音・可用"),
    H9("H", "通話自動錄音・來源無法確認"),
    H10("H", "通話自動錄音・讀不到狀態"),

    K1("K", "商機頁・還沒有聯絡人"),
    K2("K", "商機頁・已有聯絡人"),
    K3("K", "品牌頁・聯絡人"),
    K4("K", "新增聯絡人・空白表單"),
    K5("K", "新增聯絡人・更多欄位"),
    K6("K", "新增聯絡人・手機或 Email 已存在"),
    K7("K", "新增聯絡人・未存離開"),
    K8("K", "新增聯絡人・儲存失敗"),
    K9("K", "新增聯絡人・儲存中"),
    K10("K", "編輯聯絡人"),
    K11("K", "品牌頁・晴禾生活（一人多品牌）"),
    K12("K", "信稿・收件人沒有 Email"),
    K13("K", "信稿・選收件人"),
    K14("K", "信稿・收件人已選"),
    K15("K", "信稿・存回失敗可重試"),
    K16("K", "信稿・收件人有變動"),
    K17("K", "聯絡人・選了新品牌"),
    K18("K", "聯絡人・新品牌存失敗保留內容"),
    K19("K", "品牌頁・還沒有品牌"),
    K20("K", "聯絡人・掃描名片選來源"),
    K21("K", "聯絡人・辨識名片中"),
    K22("K", "聯絡人・核對名片預填"),
    K23("K", "聯絡人・辨識失敗"),
    K24("K", "聯絡人・名片照片讀不到"),
    K25("K", "聯絡人・沒有相機權限"),
    K26("K", "聯絡人・沒認出欄位"),
    K27("K", "聯絡人・離開核對確認"),
    K28("K", "聯絡人・其他裝置改過"),
    K29("K", "聯絡人・其他裝置已刪除"),
    K30("K", "品牌頁・刪除沒有送出"),
    K31("K", "聯絡人・沒網路不能刪除"),
    K32("K", "信稿・存回時其他裝置改過"),
    K33("K", "品牌清單・階段長條與分區"),
    K34("K", "匯入名單・先看過"),
    K35("K", "匯入名單・加入後"),
    S34("S", "商機・階段紀錄"),
    S35("S", "商機・預期成交日"),
    S36("S", "商機・成交日建議"),
    S37("S", "商機・推進"),
    CALL_C4("通話", "通話草稿・未存號碼先選品牌"),
    CALL_C5("通話", "通話草稿・記住這支電話？"),
    CALL_C6("通話", "通話草稿・已記住電話（姓名待補）"),
    CALL_C7("通話", "通話草稿・補姓名沒有網路"),
    CALL_C7X("通話", "通話草稿・補姓名時其他裝置改過"),
    CALL_C9("通話", "LINE 通話・未存名稱先選品牌"),
    CALL_C10("通話", "LINE 通話・記住這個 LINE 名稱？"),
    ARM_A1("待錄", "首頁・待錄未啟用"), ARM_A2("待錄", "首頁・待錄已啟用"),
    ARM_B1("待錄", "待錄頁・今天未啟用"), ARM_B2("待錄", "待錄頁・模型判斷中"), ARM_B4("待錄", "待錄頁・已啟用"), ARM_B5("待錄", "待錄頁・勾選後又取消"),
    ARM_B6("待錄", "待錄頁・缺麥克風權限"), ARM_B7("待錄", "待錄頁・缺通知權限"), ARM_B8("待錄", "待錄頁・缺行事曆權限"),
    ARM_B9("待錄", "待錄頁・行事曆未勾選"), ARM_B11("待錄", "待錄頁・讀取行事曆"), ARM_B12("待錄", "待錄頁・模型連不上"), ARM_B13("待錄", "待錄頁・全部都不是"),
    // 票 #339：代號對應 design/call-skip-mock。
    SKIP_A2("略過", "首頁・略過 1\u00A0通"),
    SKIP_A3("略過", "首頁・略過 3\u00A0通"),
    SKIP_A4("略過", "首頁・略過 9\u00A0通"),
    SKIP_A5("略過", "首頁・通話正在判斷"),
    SKIP_B1("略過", "清單・一通"),
    SKIP_B2("略過", "清單・多通"),
    SKIP_B3("略過", "清單・超過一屏"),
    SKIP_B4("略過", "清單・對方沒有名稱"),
    SKIP_B5("略過", "清單・四種來源"),
    SKIP_B6("略過", "清單・錄音今天到期"),
    SKIP_B7("略過", "清單・錄音已到期"),
    SKIP_B8("略過", "清單・救回送出中"),
    SKIP_B9("略過", "清單・救回時沒有網路"),
    SKIP_B10("略過", "清單・沒有以後都略過"),
    SKIP_B11("略過", "清單・取消以後都略過"),
    SKIP_B12("略過", "清單・加入以後都略過"),
    SKIP_D2("略過", "刪除草稿？通話草稿"),
    SKIP_D3("略過", "刪除草稿？已勾以後都略過"),
    SKIP_D4("略過", "已刪除草稿・可復原"),
    SKIP_D5("略過", "已刪除草稿＋以後都略過"),
    SKIP_D8("略過", "刪除草稿？已存聯絡人不顯示勾選"),
    // 票 #350
    SKIP_R1("略過", "清單・沒名稱的號碼"),
    SKIP_R2("略過", "通話自動錄音・以後都略過"),
}
enum class T1Screen { Home, Recording, Processing, Draft, Pager, Transcript, Due, Settings, Armed, BrandList, Brand, Deal, CallRecording, Skipped, MeetingPrep }
enum class DraftTab(val title: String) {
    Summary("摘要"),
    Meddic("MEDDIC"),
    Todo("待辦"),
    Mail("信稿"),
    Transcript("逐字稿"),
}
enum class MailMode { Email, Line }
enum class SendStage { Review, Sending }
enum class SheetKind { Storage, StopConfirm, Partial, More, Vocab, Speaker, SpeakerRename, Source }
data class SheetState(
    val kind: SheetKind,
    val moreKind: String? = null,
    val speakerLine: Int? = null,
    val source: SourceView? = null,
    /** 空間不足面板屬於哪一筆待開始的錄音請求；回呼只認這一筆。 */
    val pendingRequestId: String? = null,
)

/** 首頁「下一場」畫面三態（票 #186）：沒資料／今天沒有／有下一場。 */
sealed interface HomeNextEvent {
    data object Absent : HomeNextEvent
    data object None : HomeNextEvent
    data object Loading : HomeNextEvent
    data class Present(
        val occurrenceKey: String,
        val title: String,
        val timeLabel: String,
        val countdownLabel: String,
        val startClock: String,
        val calendarName: String,
        val updated: Boolean = false, val dealLabel: String? = null,
    ) : HomeNextEvent
}
data class HomeView(
    val nextEvent: HomeNextEvent = HomeNextEvent.Absent,
    val brief: List<BriefCardView> = emptyList(), val mailBrief: MailBriefView = MailBriefView(), val opportunities: List<com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi> = emptyList(),
    val armedPrompt: Boolean = false,
    val online: Boolean = true,
    val signedIn: Boolean = true,
    /** 雲端說這個登入過期了：首頁多一句說明與登入按鈕，錄音入口照樣可以按。 */
    val expired: Boolean = false,
    /** 首次首頁快照還沒到：錄音槽只顯示載入中，不提供開始。 */
    val loaded: Boolean = true,
    val recording: RecordingView? = null,
    val interrupted: InterruptedView? = null,
    /** 首頁每場沒做完的處理各自一張。 */
    val processings: List<ProcessingView> = emptyList(),
    /** 待處理草稿，新的在前；畫面只讀這一份分組結果。 */
    val drafts: List<DraftCardView> = emptyList(),
    val snoozedDrafts: List<DraftCardView> = emptyList(),
    val handledToday: List<DraftCardView> = emptyList(),
    val handledEarlier: List<DraftCardView> = emptyList(),
    /** 今天或更早到期、已加入的待辦；今天的在前，過期的由近到遠。 */
    val dueTodos: List<HomeDueView> = emptyList(),
    /** 手機沒有通知權限；清單裡有東西時，清單上面才提示。 */
    val notificationDenied: Boolean = false,
    /** 現在按「稍後」會回來的時間（例：今天 17:00）。 */
    val nextSnoozeLabel: String = "",
    val microphoneDenied: Boolean = false,
    /** 票 #339：略過中、還救得回來的通話數。 */
    val skippedCount: Int = 0,
)

/**
 * 首頁「今天到期」一列：日期字面已照當地日期算好，畫面不自己換時區。
 * [today] 決定區名與最上面那一句；[notSent] 是完成被拒絕、還停在沒送出。
 */
data class HomeDueView(
    val todoId: String,
    val text: String,
    val dateLabel: String,
    val today: Boolean,
    val notSent: Boolean = false,
)
data class InterruptedView(
    val recordingId: String,
    val savedDurationLabel: String,
    val segmentsSaved: Int,
    val interruptedLabel: String,
)

data class DraftCardView(
    val draftId: String,
    val recordingId: String,
    val brand: String?,
    val brandMonogram: String,
    /** 開會時間＝錄音開始；不是今天就加日期。 */
    val startedLabel: String = "",
    /** 開會日是不是今天；首頁標題與「今天」判斷用，不從顯示字串猜。 */
    val startedToday: Boolean = true,
    val conclusion: String,
    val pendingOpen: Int,
    val pendingAnswered: Int,
    val todoOpen: Int,
    val letterCount: Int,
    val handled: Boolean,
    /** 稍後喚回時間；有值才顯示在「稍後」那一列。 */
    val snoozedUntilMs: Long? = null,
    val snoozedUntilLabel: String? = null,
    val callLabel: CallLabelView? = null,
    val meetingTitle: String? = null,
    /** 票 #233：判成私人時草稿卡顯示小標記「可能是私人」；其他結果不顯示。 */
    val personalCall: Boolean = false,
    /** 票 #233：助手交來的通話草稿（票 #484 起所有草稿都有看得見的刪除入口）。 */
    val callDraft: Boolean = false,
)

data class RecordingView(
    val recordingId: String,
    val elapsedLabel: String,
    val startedLabel: String,
    val autoStopLabel: String,
    val segmentsSaved: Int,
    val levels: List<Float>,
    val silencedLabel: String? = null,
    val error: String? = null,
)

/** 本機通話標籤（票 #182）；文字只由 [com.toptomcruise.missy.v2.data.domain.CallLabels] 產生。 */
data class CallLabelView(val directionLabel: String?, val title: String)

data class ProcessingView(
    val recordingId: String,
    val phase: String,
    /** 開會時間；首頁多場時用來分辨是哪一場。 */
    val startedLabel: String = "",
    val headline: String,
    val subline: String,
    val segmentsTotal: Int,
    val segmentsDone: Int,
    val segmentsSaved: Int,
    /** 每段自己的狀態；空清單代表只拿到總數，畫面退回整體比例。 */
    val segmentStates: List<String> = emptyList(),
    val failedSegments: List<Int>,
    val skippedSegments: List<Int>,
    val missingRanges: List<RangeView>,
    val draftId: String?,
    val quotaLabel: String?,
    val detail: String,
    val durationLabel: String?,
    val transcriptUntilLabel: String?,
    val callLabel: CallLabelView? = null,
    val callDurationLabel: String? = null,
    val meetingTitle: String? = null,
)

data class RangeView(val startMs: Long, val endMs: Long)

enum class DealAssignmentStateUi { UNASSIGNED, SUGGESTED, CONFIRMED, UNSPECIFIED }

data class DealTodoView(
    val todoId: String,
    val text: String,
    val dueLabel: String,
    val done: Boolean = false,
    /** 因更新狀況被收掉：留成 done.tint 收據，不再能滑動。 */
    val closedByUpdate: Boolean = false,
    /** 這一次套用第一次出現：先蓋 800ms 「已收掉」章再收成收據。 */
    val justClosedByUpdate: Boolean = false,
    /** 這件待辦現在的已確認版號；點開編輯時記住，送出才不會拿沒看過的新版號蓋掉雲端。 */
    val revision: Long = 0,
    /** 這件待辦現在能做哪些動作：跟首頁、草稿頁同一個答案。 */
    val actions: TodoActionAvailability = TodoActionAvailability.None,
    /** 連網送出中／被拒（等重試）；null＝沒有要畫的同步列。 */
    val sync: MutationSyncView? = null,
    /** 按過稍後、喚回時間還在。 */
    val hasWakeTime: Boolean = false,
    /** 原始期限（排「下一步」用）；沒有期限是 null。 */
    val dueDate: String? = null,
)

/** 案情事實的確認層級（票 #58）：已確認＝白底墨色勾；客戶希望＝黃底旗標。 */
enum class DealFactStateUi { CONFIRMED, CUSTOMER_HOPE }

/** 客戶希望卡的來源：客戶原句＋來源 chip（會議時間）或業務補充（中性墨色）。 */
data class DealFactSourceView(
    val quote: String,
    val chip: String,
    val isBusinessSupplement: Boolean = false,
    val timeLabel: String = "",
)

/** 案情卡上的一筆事實；[asksNow] 為 false 時照樣列出，只是不問「要不要改成已確認」。 */
data class DealFactView(
    val factId: String,
    val text: String,
    val state: DealFactStateUi,
    val source: DealFactSourceView? = null,
    val asksNow: Boolean = state == DealFactStateUi.CUSTOMER_HOPE,
    val laterUntilMs: Long? = null,
    /** 這張卡現在能不能按；跟資料層 `MissyRepository.factActions` 同一個答案。 */
    val actions: FactActionAvailability = FactActionAvailability.None,
    /** 連網送出中或被拒（等重試）；null＝沒有要畫的同步列。 */
    val sync: MutationSyncView? = null,
)

enum class StatusUpdateAlertUi { NONE, UNCLEAR, OFFLINE, FAILED, EXPIRED, TOO_LONG }

/** 全螢幕「更新狀況」輸入畫面；text 是使用者當下打的原文，斷網／逾時／看不出都不清掉。 */
data class StatusUpdateComposeView(
    val dealId: String,
    val text: String = "",
    val alert: StatusUpdateAlertUi = StatusUpdateAlertUi.NONE,
    val leaveConfirm: Boolean = false,
)

/** 案子頁上的「狀況更新／整理中…」卡片（S30）；不改案情與待辦。 */
data class StatusUpdateProcessingView(
    val dealId: String,
    val text: String,
    val timeLabel: String,
)

enum class DealUpdateItemKindUi { ADD_FACT, REPLACE_FACT, CLOSE_TODO, ADD_TODO, ANSWER_PENDING, UPDATE_TODO, REVISE_LETTER, RENAME_BRAND, SET_EXPECTED_CLOSE, SET_PROGRESS }

/** 預期成交日面板（票 #412）。[current] 是雲端目前的日期（YYYY-MM-DD，空字串＝未填）。 */
data class ExpectedClosePanelView(
    val token: Int,
    val dealId: String,
    val current: String,
    val basis: com.toptomcruise.missy.v2.ExpectedCloseBasis,
    /** 目前這一天是 Missy 估的：按「就用這天」就算你定的。 */
    val missy: Boolean,
    val today: java.time.LocalDate,
    val online: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
    val conflict: Boolean = false,
)

data class DealUpdateFieldChangeView(val label: String, val before: String, val after: String)

/** 一項建議：原句一律顯示文字，不當連結或指令。 */
data class DealUpdateItemView(
    val kind: DealUpdateItemKindUi,
    val title: String,
    val quote: String,
    /** 建議取代的舊內容；沒有就 null。 */
    val targetText: String? = null,
    val dueLabel: String? = null,
    /** 回答待查要顯示的待查問題文字；其他種類沒有。 */
    val pendingQuestion: String? = null,
    val newText: String? = null,
    val previousDueLabel: String? = null,
    val reason: String? = null,
    val changes: List<DealUpdateFieldChangeView> = emptyList(),
    /** 推進清單（票 #413）：雲端認的項目序號；填過不同的才需要選「用這次」。 */
    val index: Int = 0,
    val useNew: Boolean = false,
    /** 別台改過、這台還沒讀到目前的值（票 #413）：讀到前不送出。 */
    val stale: Boolean = false,
)

/** 案子頁上的 pending 建議卡（S23）：點逐項處理開限時動態逐項看。 */
data class DealUpdateCardView(
    val suggestionId: String,
    val dealId: String,
    val timeLabel: String,
    val quotes: List<String>,
    val items: List<DealUpdateItemView>,
    val previewTitle: String,
    val applySync: MutationSyncView? = null,
)

/** 這次套用沒套用的項目（#223 逐項結果），照實列在案子頁，不蓋章。 */
data class DealUpdateSkippedView(val text: String, val reason: String)

/** 限時動態逐項看（S8）：第 1 件原文、第 2 件更新建議；翻頁不改資料。 */
data class StatusUpdatePagerView(
    val dealId: String,
    val suggestionId: String,
    val index: Int,
    val brandName: String,
    val shortName: String,
    val brandMonogram: String,
    val timeLabel: String,
    val quotes: List<String>,
    val suggestedFacts: List<DealUpdateItemView>,
    val addedTodos: List<DealUpdateItemView> = emptyList(),
    val answeredPendings: List<DealUpdateItemView> = emptyList(),
    val updatedTodos: List<DealUpdateItemView> = emptyList(),
    val revisedLetters: List<DealUpdateItemView> = emptyList(),
    val renamedBrands: List<DealUpdateItemView> = emptyList(),
    val expectedCloses: List<DealUpdateItemView> = emptyList(),
    val progressItems: List<DealUpdateItemView> = emptyList(),
    val todos: List<DealTodoView>,
    val closeTodoIds: Set<String>,
)

data class DealSummaryView(
    val dealId: String,
    val shortName: String,
    val facts: List<DealFactView>,
    val todos: List<DealTodoView>,
    val data: com.toptomcruise.missy.v2.data.state.DealDataState = com.toptomcruise.missy.v2.data.state.DealDataState.READY,
    /** 票 #395：目前階段與紀錄（新到舊，畫面照這個順序）。 */
    val stage: com.toptomcruise.missy.v2.data.deal.DealPhase = com.toptomcruise.missy.v2.data.deal.DealPhase.PROSPECT,
    val stageHistory: List<DealStageChangeView> = emptyList(),
    /** 票 #412：預期成交日；null＝快照還沒讀到。 */
    val expectedClose: com.toptomcruise.missy.v2.ExpectedClose? = null,
    /** 票 #413：推進清單。 */
    val progress: com.toptomcruise.missy.v2.data.state.DealProgressUi? = null,
    /** 票 #396：往來脊與套用過的更新狀況。 */
    val timeline: List<com.toptomcruise.missy.v2.data.timeline.SpineEntry> = emptyList(),
    val appliedUpdates: List<com.toptomcruise.missy.v2.DealUpdateSuggestion> = emptyList(),
    /** 票 #411：小蛇卡的六格。 */
    val meddic: List<com.toptomcruise.missy.v2.data.domain.MeddicCell> =
        com.toptomcruise.missy.v2.data.domain.meddicCells(emptyList()),
)

data class DealChoiceView(
    val dealId: String,
    val brandId: String,
    val shortName: String,
    val factCount: Int,
    val todoCount: Int,
)

/** 選案清單上的一案（分組靠品牌，不顯示事實與待辦張數）。 */
data class DealOptionView(val dealId: String, val shortName: String)

/** 選案清單的一組：同一個品牌底下的案子；猜到的品牌排第一組。 */
data class BrandDealGroupView(
    val brandId: String,
    val brandDisplayName: String,
    val deals: List<DealOptionView>,
)

data class DraftDealView(
    val brandId: String,
    val brandDisplayName: String = "",
    val dealId: String,
    val shortName: String,
    val status: DealAssignmentStateUi,
    val autoAssigned: Boolean = false,
    val suggestedShortName: String,
    val choices: List<DealChoiceView>,
    val allChoices: List<DealChoiceView>,
    val snoozedLabel: String? = null,
    val previousDeal: DealSummaryView? = null,
    /** 選案清單依品牌分組：所有品牌的案子都列出來，猜到的品牌排第一組。 */
    val brandGroups: List<BrandDealGroupView> = emptyList(),
    /**
     * 跨品牌選案送出中或被拒（斷線、雲端不收）：和待辦的連網送出共用同一個三態與同一顆重試圖示。
     * 沒有這一筆＝還沒送出或已經收掉了。
     */
    val crossBrand: MutationSyncView? = null,
    /**
     * 確認、改選、開新案三種動作能不能按（含開新案輸入框裡這一刻的字）：
     * 跟資料層收不收同一個答案，畫面不自己拼一套。
     */
    val actions: DealAssignmentAvailability = DealAssignmentAvailability.None,
    /** 歸案送出中或被拒：跟跨品牌選案、待辦共用同一個三態與同一顆重試圖示。 */
    val assignment: MutationSyncView? = null,
    /** 開新案打到一半的名字（存在本機，斷網或重開都還在）。 */
    val newDealName: String = "",
    /** 新建品牌失敗時保留的名字（面板重開先填回去）。 */
    val newBrandName: String = "",
    /** 新建品牌失敗時照實說的原因。 */
    val newBrandError: String? = null,
    /** 新建品牌失敗時照實說的原因（卡片上與面板共用同一句）。 */
    val crossBrandError: String? = null,
) {
    val fullLabel: String
        get() = if (brandDisplayName.isBlank()) shortName else "$brandDisplayName・$shortName"
}

data class BrandPageView(
    val brandId: String,
    val brandDisplayName: String = "",
    val deals: List<DealSummaryView>,
    /** 票 #230：案子頁與品牌頁共用同一份聯絡人投影；電話已遮罩。 */
    val contacts: List<ContactCardView> = emptyList(),
    /** 票 #337：案子清單讀到了沒。 */
    val data: com.toptomcruise.missy.v2.data.state.DealDataState = com.toptomcruise.missy.v2.data.state.DealDataState.READY,
    /** 票 #396：品牌備註；null＝目錄還沒讀到，不給寫。 */
    val note: String? = null,
)

/** 票 #230：聯絡人卡片只放遮罩後的電話；全碼只在 [ContactEditorView] 的輸入欄。 */
data class ContactCardView(
    val id: String,
    val name: String,
    val title: String = "",
    val company: String = "",
    val brandNames: List<String> = emptyList(),
    val phoneMasked: String = "",
    val email: String = "",
    val companyPhoneMasked: String = "",
    val phoneExtension: String = "",
    val lineName: String = "",
    val taxId: String = "",
    val brandIds: List<String> = emptyList(),
    /** 票 #292：刪除沒有送到雲端，卡片留著讓使用者重試或放棄。 */
    val deleteFailed: Boolean = false,
)

/** 票 #292：別的手機先改過時，雲端現在的內容。 */
data class ContactCloudNoticeView(val name: String, val title: String, val email: String, val brandNames: List<String>)

/** 票 #292：通話「補姓名」要等雲端回覆；沒存好時面板與輸入都留著。 */
data class CallNameSaveView(
    val draftId: String,
    val name: String,
    val saving: Boolean = false,
    val error: String? = null,
    val done: Boolean = false,
    /** 別的手機先改過時，雲端現在的內容。 */
    val cloudNotice: ContactCloudNoticeView? = null,
)

data class KnownBrandView(val id: String, val name: String)

/** 票 #246：選了「＋ 新增『X』」只先記在畫面；requestId 是「儲存」時建立品牌的重放鍵，重試沿用同一個。 */
data class PendingNewBrandView(val name: String, val requestId: String)

enum class ContactField { NAME, PHONE, LINE_NAME, EMAIL, COMPANY, TITLE, COMPANY_PHONE, EXTENSION, TAX_ID }

/** 票 #192：名片掃描只在本機記憶體走這幾種狀態，候選值不寫入任何資料。 */
enum class CardScanPhase { SOURCE, RECOGNIZING, REVIEW, PERMISSION_DENIED, UNREADABLE, FAILED }
enum class CardScanSource { CAMERA, PICKER, MANUAL }
/** 只給目錄截圖用的示意圖；正式流程沒有照片時是中性佔位框，不畫假客戶資料。 */
enum class CardPreviewPlaceholder { NONE, SAMPLE_CARD, BLANK_PAPER }

data class CardScanView(
    val phase: CardScanPhase,
    val source: CardScanSource? = null,
    val progress: Float = 0f,
    val imagePath: String? = null,
    val noFieldsRecognized: Boolean = false,
    val placeholder: CardPreviewPlaceholder = CardPreviewPlaceholder.NONE,
)

/** 新增／編輯聯絡人表單；欄位是使用者當下打的原文（只有這裡能看電話全碼）。 */
data class ContactEditorView(
    val contactId: String? = null,
    val contextBrandId: String = "",
    val contextBrandName: String = "",
    val name: String = "",
    val phone: String = "",
    val lineName: String = "",
    val email: String = "",
    val company: String = "",
    val title: String = "",
    val companyPhone: String = "",
    val phoneExtension: String = "",
    val taxId: String = "",
    val origin: com.toptomcruise.missy.v2.data.contact.ContactOrigin = com.toptomcruise.missy.v2.data.contact.ContactOrigin.MANUAL,
    val selectedBrandIds: List<String> = emptyList(),
    val knownBrands: List<KnownBrandView> = emptyList(),
    /** 票 #246：還沒建立的品牌（只記在畫面，按「儲存」才依序建立）。 */
    val pendingNewBrands: List<PendingNewBrandView> = emptyList(),
    val moreExpanded: Boolean = false,
    val problems: List<ContactProblem> = emptyList(),
    val existing: ContactCardView? = null,
    val existingReason: String = "",
    val existingDetail: ContactCardView? = null,
    val saving: Boolean = false,
    val failed: Boolean = false,
    /** 票 #246：這次儲存失敗照實說的原因（沒網路、雲端回錯誤）；空白時沿用「沒有儲存，內容都還在。」。 */
    val saveError: String? = null,
    val dirty: Boolean = false,
    val leaveConfirm: Boolean = false,
    val scan: CardScanView? = null,
    /** 新增時固定的 client_mutation_id：重試沿用同一個，雲端才不會建第二筆。 */
    val cloudMutationId: String = "",
    /** 票 #292：打開表單時看到的雲端版本；修改與刪除用它當 base。 */
    val cloudBase: com.toptomcruise.missy.v2.data.contact.ContactCloudBase? = null,
    val cloudNotice: ContactCloudNoticeView? = null,
    val goneElsewhere: Boolean = false,
    val failedTitle: String? = null,
) {
    val isAdd: Boolean get() = contactId == null
}

/** 信稿收件人名單的每一列；有 Email、沒有 Email 的都照原順序列出。 */
data class MailRecipientRowView(
    val index: Int,
    val name: String,
    val email: String,
    val editingEmail: Boolean = false,
    val emailDraft: String = "",
    val emailError: String? = null,
    val updateFailed: String? = null,
    val pendingContactName: String? = null,
    /** 票 #292：聯絡人 Email 正在等雲端回覆。 */
    val saving: Boolean = false,
    /** 票 #292：別的手機先改過時，雲端現在的內容。 */
    val cloudNotice: ContactCloudNoticeView? = null,
) {
    val noEmail: Boolean get() = email.isBlank()
    val label: String get() = when {
        noEmail -> name.ifBlank { "未填寫" }
        name.isBlank() -> email
        else -> "$name <$email>"
    }
}

/** 信稿收件人選單與「存回」狀態；草稿未確認品牌時整份為 null（只留直接打字）。 */
data class MailContactsView(
    val letterId: String = "",
    val brandId: String = "",
    val brandName: String = "",
    val contacts: List<ContactCardView> = emptyList(),
    val recipients: List<MailRecipientRowView> = emptyList(),
    val pickerOpen: Boolean = false,
    /** 面板從哪一列缺 Email 的收件人進來；一般「加收件人」為 null。 */
    val pickerRowIndex: Int? = null,
    val recipientContactId: String? = null,
    val recipientNoEmail: Boolean = false,
    val emailDraft: String = "",
    val updateFailed: String? = null,
    /** 待補 Email 綁定的聯絡人姓名；輸入框只屬於那一列。 */
    val pendingRecipientName: String? = null,
    /** 待補 Email 格式不合格時的欄位下方提示。 */
    val emailError: String? = null,
    /** 目前已在收件人名單裡的品牌聯絡人（用於選單勾選）。 */
    val selectedContactIds: Set<String> = emptySet(),
    /** 名單在待補期間被外部改動時顯示的提示。 */
    val changedNotice: String? = null,
)

data class DraftView(
    val draftId: String,
    val recordingId: String,
    val title: String,
    val brand: String?,
    val brandMonogram: String,
    val dateLabel: String?,
    val durationLabel: String?,
    val audioUntilLabel: String?,
    val transcriptUntilLabel: String?,
    val handled: Boolean,
    val skipped: Boolean,
    val summary: SummaryView,
    val framework: FrameworkView,
    val pending: List<PendingView>,
    val todos: List<TodoView>,
    val letters: List<LetterView>,
    val suggestions: List<SuggestionView>,
    /** 路上的改寫請求：letterId → 按了哪一顆。 */
    val rewriting: Map<String, String> = emptyMap(),
    val transcript: TranscriptView?,
    val read: Boolean,
    /** pendingId → 資料層給的可確認陳述；查不到就代表這題沒有「確認無誤」。 */
    val confirmableStatements: Map<String, String> = emptyMap(),
    val pendingSync: Map<String, MutationSyncView> = emptyMap(),
    /** pendingId → 四種答案能不能按（含輸入框裡打的字）；跟資料層收不收同一個答案。 */
    val pendingActions: Map<String, PendingAnswerAvailability> = emptyMap(),
    /** suggestionId → 採用／保留原文能不能按；跟資料層收不收同一個答案。 */
    val suggestionActions: Map<String, SuggestionDecisionAvailability> = emptyMap(),
    val todoSync: Map<String, MutationSyncView> = emptyMap(),
    val letterSync: Map<String, MutationSyncView> = emptyMap(),
    /** letterId → 改字／附件可不可以做；資料層只有一份答案，畫面不自己算。 */
    val letterActions: Map<String, com.toptomcruise.missy.v2.data.draft.LetterActionAvailability> = emptyMap(),
    /** 這場歸哪個案子；舊版沒有歸案資料為 null（不顯示猜測）。 */
    val deal: DraftDealView? = null,
    /** 票 #508：Missy 直接做的歸案／待辦復原送出中。 */
    val autoBusy: Boolean = false,
    /** 這場建議勾的推進項目。 */
    val progress: List<com.toptomcruise.missy.v2.data.deal.DraftProgressRow> = emptyList(),
    val callLabel: CallLabelView? = null,
    val meetingTitle: String? = null,
    /** 同步草稿且本機沒有這一場的 recording_session：隱藏逐字稿、時間碼與原音入口。 */
    val remoteOnly: Boolean = false,
    val personalCall: Boolean = false,
    val callDraft: Boolean = false,
    val savedContactCall: Boolean = false,
    val callMatch: CallMatchView? = null,
    /** 模型建議的「記住的詞」；已在詞表的已濾掉，空的就不顯示卡片。 */
    val terminologySuggestions: List<TerminologySuggestionView> = emptyList(),
)

data class TerminologySuggestionView(
    val term: String,
    val heardAs: String,
    val line: Int,
)

data class CallBrandOptionView(val id: String, val name: String)

/** 票 #232：通話草稿頁的品牌配對狀態；電話號碼不上畫面。 */
data class CallMatchView(
    val source: com.toptomcruise.missy.v2.data.contact.CallSource,
    val lineName: String? = null,
    val contactName: String? = null,
    val contactTitle: String? = null,
    val remembered: Boolean = false,
    val awaitingRemember: Boolean = false,
    val showCandidates: Boolean = false,
    val matched: Boolean = false,
    val suggestedBrandName: String? = null,
    val candidateBrands: List<CallBrandOptionView> = emptyList(),
    val chosenBrandId: String? = null,
    val chosenBrandName: String? = null,
    val canChangeBrand: Boolean = false,
    val allBrands: List<CallBrandOptionView> = emptyList(),
    val brandSync: MutationSyncView? = null,
    val brandError: String? = null,
)

/** 停住的待辦 id：只要佇列還有被拒絕的修改，不論本機狀態都要留在清單裡。 */
internal fun DraftView.stoppedTodoIds(): Set<String> =
    todoSync.filterValues { it.state == MutationSyncStateUi.REJECTED }.keys

/** 首頁、逐項處理與分頁標題共用的待辦件數：停住的全算，其他只算還沒決定的。 */
internal fun DraftView.openTodoIds(): Set<String> =
    stoppedTodoIds() + todos
        .filter {
            it.state != TodoState.TODO_STATE_ADDED &&
                it.state != TodoState.TODO_STATE_DISMISSED &&
                it.state != TodoState.TODO_STATE_SNOOZED &&
                it.state != TodoState.TODO_STATE_DONE
        }
        .map { it.id }

/** 每一筆變更在畫面上的三態；SYNCED 不特別標示。 */
enum class MutationSyncStateUi { SYNCED, WAITING, REJECTED }

/** 被拒絕的原因類別；畫面只翻白話，不顯示錯誤碼。 */
enum class MutationRejectionUi { VERSION_CONFLICT, INVALID_INPUT, NOT_FOUND, FORBIDDEN, QUOTA, OTHER }

data class MutationSyncView(
    val state: MutationSyncStateUi = MutationSyncStateUi.SYNCED,
    val clientMutationId: String? = null,
    val rejection: MutationRejectionUi? = null,
    /** 待辦回覆還沒生效時，使用者送出的原文（Pi 的資料層會給）。 */
    val replyText: String? = null,
    /** 這次重試正在補拉／重排；同一張卡不能按第二次。 */
    val retrying: Boolean = false,
    /** 連網送出的完成／稍後／移除：卡上只畫送出中或重試圖示，不畫佇列那一大塊。 */
    val onlineAction: Boolean = false,
    /**
     * 現在按「再送一次」資料層會不會收下（票 #109 退修第 1 輪第 6 項）。
     * 由資料層一個函式回答（`MissyRepository.canRetryRejected`），畫面不自己猜：
     * 連網動作斷網時資料層直接回 Failed，按鈕就不能亮著。
     */
    val retryEnabled: Boolean = true,
    /** 整批附件還沒送成的檔名：被拒那一塊要點名，不能只說「沒有送出」。 */
    val pendingAttachmentNames: List<String> = emptyList(),
    /** 這筆是被拒／送出中的待辦改內容：走信稿欄位那種黃底說明與重試／放棄。 */
    val textEdit: Boolean = false,
) {
    /** 版本衝突才是停住；看不懂的期限（4xx）仍算一般修改。 */
    val stopped: Boolean
        get() = state == MutationSyncStateUi.REJECTED && rejection == MutationRejectionUi.VERSION_CONFLICT

    companion object {
        val Synced = MutationSyncView()
    }
}

/** 點期限提醒進來的那一件：頁面上只看得到這一張卡。 */
data class DueView(
    val todoId: String,
    val draftId: String,
    val text: String,
    /** 今天到期／昨天到期／直接寫日期；沒有期限就是期限待確認。 */
    val dueChip: String,
    /** 期限是今天／昨天時，chip 旁再寫一次日期。 */
    val dueDateLabel: String?,
    /** 頁面上方那一天＋相對日（12月14日（一）· 今天）。 */
    val todayLabel: String,
    /** 期限日與今天都用 ISO 當地日期：快捷日期照手機的今天算，不在畫面另寫一套。 */
    val dueDateIso: String? = null,
    val todayIso: String = "",
    /** 這個期限那天早上還會不會再響一次；只從提醒規則與已記錄的提醒算。 */
    val remindAgain: Boolean = false,
    val timecode: String?,
    val quote: String,
    val sourceRef: LocalSourceRef?,
    val state: TodoState,
    val done: Boolean,
    val removed: Boolean,
    /** 已按稍後收起來；等雲端回覆被拒絕時會回到 Open，不留在這一態。 */
    val snoozed: Boolean = false,
    /** 稍後喚回時間（毫秒），卡片上寫什麼時候再出現。 */
    val snoozedUntilMs: Long? = null,
    val sync: MutationSyncView,
    /** 已完成時「還有 N 件今天到期」；點了直接到這一件。 */
    val nextTodoId: String?,
    val othersCount: Int,
    /** 這件待辦現在的已確認版號；點開編輯時記住，送出才不會拿沒看過的新版號蓋掉雲端。 */
    val revision: Long = 0,
    /** 完成／稍後／移除可不可以做：跟草稿卡共用同一個答案。 */
    val actions: TodoActionAvailability = TodoActionAvailability.None,
)

/** 單件待辦頁的改期限區：編輯、等待雲端讀懂、被拒絕、沒網路、已改好。 */
enum class DueEditPhase { Editing, Waiting, Rejected, Offline, Done }

/**
 * 改期限區現在長什麼樣。等待與被拒絕的原文都存在佇列裡，重開這一頁也拿得到；
 * 「已改好」要顯示的日期與會不會再提醒，直接讀這一頁當下的期限（只從提醒規則算）。
 */
data class DueEditView(
    val text: String = "",
    val phase: DueEditPhase = DueEditPhase.Editing,
    /** 被拒絕的原因；畫面用現有的 rejectionMessage 翻成白話。 */
    val rejection: MutationRejectionUi? = null,
    /** 被拒絕的那一筆：送出鍵就是重試它，右上 × 就是放棄它。 */
    val rejectedMutationId: String? = null,
)

data class SummaryView(
    val conclusion: String,
    val points: List<SummaryPointView>,
    val suggestion: String?,
)

data class SummaryPointView(
    val text: String,
    val pendingId: String?,
    val timecode: String?,
    val sourceRef: LocalSourceRef? = null,
)

data class PendingView(
    val id: String,
    val label: String?,
    val sentence: String,
    val reason: String,
    val quote: String,
    val timecode: String?,
    val status: PendingStatus,
    val localAnswer: String,
    val sourceRef: LocalSourceRef? = null,
    /** 答好的那一題是確認還是打字（票 #412）。 */
    val answeredWith: PendingAnswerKind = PendingAnswerKind.PENDING_ANSWER_KIND_UNSPECIFIED,
)

data class FrameworkView(
    val name: String,
    val facets: List<FacetView>,
)

data class FacetView(
    val key: String,
    val label: String,
    val point: String,
    val timecodes: List<String>,
    val pendingId: String?,
    val status: FacetEvidenceStatus,
    val note: String = "",
    val sourceRefs: List<LocalSourceRef> = emptyList(),
)

data class TodoView(
    val id: String,
    val text: String,
    val dueLabel: String,
    val dueState: TodoDueState,
    val dueSource: TodoDueSource = TodoDueSource.TODO_DUE_SOURCE_UNSPECIFIED,
    val timecode: String?,
    val quote: String,
    val state: TodoState,
    val autoState: TodoAutoState = TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED,
    val dealLabel: String = "",
    val snoozedUntil: Long?,
    val acceptsInput: Boolean,
    val quickReplies: List<String>,
    val sourceRef: LocalSourceRef? = null,
    /** 這件待辦現在的已確認版號；點開編輯時記住，送出才不會拿沒看過的新版號蓋掉雲端。 */
    val revision: Long = 0,
    /** 完成／稍後／移除可不可以做：跟資料層、滑動與更多選單共用同一個答案。 */
    val actions: TodoActionAvailability = TodoActionAvailability.None,
)

data class LetterView(
    val id: String,
    val channel: LetterChannel,
    val to: List<Recipient>,
    val cc: List<Recipient>,
    val bcc: List<Recipient>,
    val subject: String,
    val paragraphs: List<ParagraphView>,
    val attachments: List<AttachmentView>,
    val revision: Long,
    val editedByHuman: Boolean,
    /** 改字與附件可不可以做；畫面與資料層共用同一個答案（票 #110）。 */
    val actions: com.toptomcruise.missy.v2.data.draft.LetterActionAvailability =
        com.toptomcruise.missy.v2.data.draft.LetterActionAvailability.None,
)

data class ParagraphView(
    val text: String,
    val pendingId: String?,
)

data class AttachmentView(val id: String, val name: String, val sizeLabel: String)

data class SuggestionView(
    val id: String,
    val letterId: String,
    val field: LetterField,
    val paragraphIndex: Int,
    val originalText: String,
    val proposedText: String,
    val ask: RewriteChoice?,
    val pending: Boolean,
)

data class TranscriptView(
    val recordingId: String,
    val lines: List<TranscriptLineView>,
    val missingRanges: List<RangeView>,
    val audioExpiresLabel: String?,
    val transcriptExpiresLabel: String?,
    val audioRemoved: Boolean,
    val terms: List<TermView>,
    val suspectTerms: Set<String> = emptySet(),
    val suggestions: Map<String, String> = emptyMap(),
    val speakerSuggestions: List<String> = emptyList(),
    val audioExpiresAtMs: Long = 0,
    val transcriptExpiresAtMs: Long = 0,
    val callLabel: CallLabelView? = null,
    val meetingTitle: String? = null,
)

data class TranscriptLineView(
    val ordinal: Int,
    val speakerLabel: String,
    val speakerName: String,
    val startMs: Long,
    val timecode: String,
    val text: String,
    val humanEdited: Boolean,
    val splitHint: String? = null,
    val sourceRef: LocalSourceRef? = null,
)

data class TermView(
    val original: String,
    val replacement: String,
    val rememberedLabel: String,
)

data class SourceView(
    val availability: SourceAvailability,
    val timecode: String,
    val text: String,
    val excerpt: String,
    val title: String,
    val dateLabel: String?,
    val audioUntilLabel: String?,
    val transcriptUntilLabel: String?,
    val audioPath: String? = null,
    val speakerName: String? = null,
    /** 檔內播放起訖（毫秒）：來源時間減這一段錄音的開始時間。 */
    val audioStartMs: Long = 0,
    val audioEndMs: Long = 0,
)

data class SyncView(val online: Boolean = true, val pendingMutations: Int = 0)

/** 來源面板的播放狀態；timecode 對應目前面板，避免別的來源沿用。 */
data class PlaybackView(
    val timecode: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val error: String? = null,
)

/** A0/A0E：登入入口只顯示結果與一句人話，不把 exception 或 HTTP 碼帶到畫面。 */
data class LoginView(
    val signingIn: Boolean = false,
    val message: String? = null,
    val canSignIn: Boolean = true,
)

/** 設定頁的登出所有裝置：確認面板、送出中與失敗可重試。 */
data class SettingsView(
    val logoutAllConfirmVisible: Boolean = false,
    val loggingOutAll: Boolean = false,
    val logoutAllError: String? = null,
)

/** 票 #185：「讀取的行事曆」設定子頁（C10 是設定總覽，這裡只有三個子頁）。 */
enum class CalendarPage { NONE, NOT_ALLOWED, SELECTION, READ_FAILED }

data class CalendarRowView(
    val id: String,
    val displayName: String,
    val accountName: String,
    val selected: Boolean,
)

/** 設定列與 C11–C13 的畫面狀態；摘要字與上次成功時間都在 presenter 由同一份 CalendarSettingsUi 推導。 */
data class CalendarView(
    val allowed: Boolean = false,
    val readFailed: Boolean = false,
    val calendars: List<CalendarRowView> = emptyList(),
    val selectedCount: Int = 0,
    val summaryLabel: String = "未允許",
    val lastSuccessLabel: String? = null,
    val catalogLoaded: Boolean = false,
)

/** 票 #183：通話自動錄音設定頁的狀態卡種類；錯誤狀態各有自己的句子與可採取動作。 */
enum class CallHelperKind {
    CHECKING,
    NOT_INSTALLED,
    SETUP_INCOMPLETE,
    UPDATE_REQUIRED,
    UNAVAILABLE_REPORTED,
    UNAVAILABLE_UNTRUSTED,
    UNAVAILABLE_READ_FAILURE,
    READY,
}

enum class CallHelperActionKind { RECHECK, DOWNLOAD_NOTICE, OPEN_PAIR, UPDATE_NOTICE, OPEN_REPAIR, OPEN_APP }

enum class CallHelperTone { NORMAL, WARN, DONE }

enum class CallHelperSheetKind { DOWNLOAD_NOTICE, UPDATE_NOTICE }

data class CallHelperSourceView(
    val kind: RecorderSourceKind,
    val name: String,
    val value: String,
    val enabled: Boolean,
)

/** 通話自動錄音頁與設定列共用的一份投影；文字與能否按都只從這裡來。 */
data class CallHelperView(
    val kind: CallHelperKind = CallHelperKind.CHECKING,
    val title: String = "正在確認",
    val body: String = "正在確認手機上的通話錄音助手，請稍等。",
    val actionKind: CallHelperActionKind = CallHelperActionKind.RECHECK,
    val actionLabel: String = "重新確認",
    val actionPrimary: Boolean = false,
    val tone: CallHelperTone = CallHelperTone.NORMAL,
    val topbarRecheck: Boolean = false,
    val pendingLabel: String = "正在確認",
    val pendingDetail: String? = null,
    val pendingWarn: Boolean = false,
    val lastLabel: String = "正在確認",
    val sources: List<CallHelperSourceView> = emptyList(),
    val summaryLabel: String = "正在確認",
    val summaryTone: CallHelperTone = CallHelperTone.NORMAL, val notificationAccessGranted: Boolean? = null,
)

/** 票 #60：設定頁與案子頁共用的 Gmail 連接畫面狀態（只有一個來源）。 */
data class GmailView(
    val state: com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi =
        com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi.NOT_CONNECTED,
    val email: String = "",
    /** 連接或重試送出中：按鈕停用。 */
    val busy: Boolean = false,
    /** 上一次連接失敗的一句白話；成功或重新開始就清掉。 */
    val message: String? = null,
    /** 同一個 client_mutation_id 與授權碼可以再送一次（不再向 Google 要授權碼）。 */
    val retryAvailable: Boolean = false,
    val disconnectConfirmVisible: Boolean = false,
    val disconnecting: Boolean = false,
    val disconnectError: String? = null,
)

data class SourceTargetView(val recordingId: String, val startMs: Long, val endMs: Long, val digest: String, val excerpt: String, val deviceId: String)

/** Data layer capability result; screens only render what these say. */
data class UndoView(val clientMutationId: String, val message: String, val reasons: Boolean = false)

data class NoticeView(val message: String, val undo: UndoView? = null, val reasons: List<String> = emptyList())

/** 刪卡原因膠囊的唯一文案與契約對照；不新增原因種類。 */
private val TODO_REMOVAL_REASON_LABELS_BY_REASON: Map<SuppressionReason, String> = linkedMapOf(
    SuppressionReason.SUPPRESSION_REASON_ALREADY_HANDLED to "已私下處理",
    SuppressionReason.SUPPRESSION_REASON_TOO_EARLY to "時機太早",
    SuppressionReason.SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND to "以後別推這類",
)

val TODO_REMOVAL_REASON_LABELS: List<String> = TODO_REMOVAL_REASON_LABELS_BY_REASON.values.toList()

fun removalReasonLabel(reason: SuppressionReason): String = TODO_REMOVAL_REASON_LABELS_BY_REASON[reason].orEmpty()

fun suppressionReasonOfLabel(label: String): SuppressionReason? =
    TODO_REMOVAL_REASON_LABELS_BY_REASON.entries.firstOrNull { it.value == label }?.key

/** 草稿卡稍後的快訊文案。 */
internal fun draftSnoozedMessage(wakeLabel: String): String =
    "已稍後\u00A0·\u00A0${wakeLabel.ifBlank { "今天 17:00" }} 再出現"

/** 建議待辦卡首次輕推的本機設定 key（不綁草稿或待辦 id）；每種卡各一個。 */
internal const val TODO_NUDGE_KEY = "first"

/** 待辦文字編輯的本機稿：一起記打開編輯時看到的原文與版號，送出才不會拿沒看過的新版號蓋掉雲端。 */
data class TodoEditDraft(val text: String, val baseRevision: Long, val originalText: String)

/** All calls the screens make; the real app routes them to MissyRepository. */
interface T1Actions {
    fun startRecording() = Unit
    /** 從下一場卡按開始錄音：把當下那一場的固定識別記在這次開始流程。 */
    fun startRecordingForOccurrence(occurrenceKey: String) = startRecording(); fun openMeetingPrep(occurrenceKey: String) = Unit
    fun startRecordingAnyway() = Unit
    /** 空間不足面板的「仍要開始」：只認按下時那一筆待開始請求。 */
    fun startRecordingAnyway(requestId: String) = startRecordingAnyway()
    fun signInWithGoogle() = Unit
    fun openStopConfirm() = Unit
    fun openSettings() = Unit
    fun closeSettings() = Unit
    fun askLogoutAll() = Unit
    fun cancelLogoutAll() = Unit
    fun confirmLogoutAll() = Unit
    fun stopRecording() = Unit
    fun extendRecording() = Unit
    fun resumeRecording(recordingId: String) = Unit
    fun finishInterrupted(recordingId: String) = Unit
    fun retrySegment(recordingId: String, index: Int) = Unit
    fun skipSegment(recordingId: String, index: Int) = Unit
    fun retryProcessing(recordingId: String) = Unit
    fun openDraft(tab: DraftTab) = Unit
    fun openDraftById(draftId: String, tab: DraftTab = DraftTab.Summary) = Unit
    /** 票 #411：小蛇卡的來源開那一場的 MEDDIC；本機沒有那份草稿就先向雲端拿。 */
    fun openMeddicSource(draftId: String) = Unit
    /** 通知帶 todo_id：只開那一件；讀不到就留在原畫面用現有提示。 */
    fun openTodoById(todoId: String) = Unit
    /** 在單件待辦頁原地長出改期限區；不跳頁。 */
    fun openDueEdit() = Unit
    /** 收起改期限區；被拒絕時等於放棄這次修改。 */
    fun closeDueEdit() = Unit
    fun setDueText(text: String) = Unit
    /** 送出目前打的字；快捷日期也是走這裡。被拒絕後送出鍵就是重試。 */
    fun submitDue() = Unit
    fun openTranscript(recordingId: String) = Unit
    fun openDraftTab(tab: DraftTab) = Unit
    fun openProcessing(recordingId: String) = Unit
    fun openRecording() = Unit
    /** 票 #342：按下底部的 Missy，以及面板上的兩個選擇。 */
    fun openMissy() = Unit
    fun closeMissy() = Unit
    fun openChatSource(sourceId: String) = Unit
    fun missyRecord() = Unit
    fun missyUpdateStatus() = Unit
    fun missyPickDeal(brandId: String, dealId: String) = Unit
    /** 票 #374：和 Missy 的對話。 */
    fun setChatDraft(text: String) = Unit
    fun sendChat(text: String) = Unit
    fun retryChat(entryId: String) = Unit
    fun undoChatCard(entryId: String) = Unit
    /** 票 #375：聯絡人卡點字就改；對話和聯絡人頁同一份。 */
    val contactCards: ContactCardActions get() = ContactCardActions.None
    fun startBrief(itemId: String, kind: com.toptomcruise.missy.v2.data.brief.BriefActionKind) = Unit; fun retryBrief(clientMutationId: String) = Unit; fun actOnPendingMail(mailId: String, kind: com.toptomcruise.missy.v2.PendingMailActionKind, brandId: String = "", brandName: String = "") = Unit; fun ackGmailExpiryNotice() = Unit; fun startImportOpportunity(opportunityId: String, kind: com.toptomcruise.missy.v2.data.brandimport.OpportunityActionKind) = Unit; fun retryImportOpportunity(clientMutationId: String) = Unit; fun updateWatch(watchId: String, request: com.toptomcruise.missy.v2.UpdateWatchRequest) = Unit; fun stopWatch(watchId: String) = Unit; fun resumeWatch(watchId: String) = Unit
    // 下面三個動作在票 #372 之後畫面沒有入口；名稱仍列在 contract/ai-capabilities.json，
    // 由能改契約的票一起刪。
    fun expandHomeDraftCard(draftId: String) = Unit
    fun consumeHomeDraftCardExpand() = Unit
    fun snoozeDraftWithUndo(draftId: String) = snoozeDraft(draftId)
    fun dismissNotification() = Unit
    fun openPager() = Unit
    /** 知道是哪一份草稿時，逐項處理只翻那一份。 */
    fun openPagerById(draftId: String) = Unit
    /** 整張草稿稍後：只存手機設定。 */
    fun snoozeDraft(draftId: String) = Unit
    /** 票 #484：先開統一刪除確認面板，按「刪除」才動資料。 */
    fun askDeleteDraft(draftId: String) = Unit
    fun dismissDeleteDraft() = Unit
    /** 刪除草稿：本機與雲端記號同步，4 秒內可復原；alwaysSkip 只對可核實非聯絡人通話生效。 */
    fun deleteDraft(draftId: String, alwaysSkip: Boolean = false) = Unit
    fun openSkippedCalls() = Unit
    fun closeSkippedCalls() = Unit
    /** 「這是業務通話」：開始整理，這一通不再判斷。 */
    fun rescueSkippedCall(recordingId: String) = Unit
    fun removeSkipRule(ruleId: String) = Unit
    fun addSkipRuleFromSkippedCall(recordingId: String, alias: String = "") = Unit
    fun restoreDraft(draftId: String) = Unit
    /** 全 App 首次輕推是否已播過（單一本機設定 key，跨重啟記住）。 */
    fun todoNudgeSeen(key: String): Boolean = false
    fun markTodoNudgeSeen(key: String) = Unit
    fun refreshHome() = Unit
    fun closePager() = Unit
    fun nextPager() = Unit
    /** 逐項處理往回翻一件；第一件時停在原地。 */
    fun prevPager() = Unit
    /** 卡片左右側點一下直接跳某一件（0 起算）。 */
    fun openPagerAt(index: Int) = Unit
    fun backHome() = Unit
    /** 票 #340：回剛才那一頁；頁面返回鍵和系統返回共用。 */
    fun goBack() = Unit
    fun dismissSheet() = Unit
    fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? = null
    fun confirmPending(pendingId: String): String? = null
    fun retryRejected(clientMutationId: String): String? = null
    /** 連網送出的待辦動作被拒或斷線：同一個 id 再送一次，回 false 代表已經不在。 */
    fun retryPendingTodo(clientMutationId: String): Boolean = false
    fun discardRejected(clientMutationId: String): Boolean = false
    fun todo(
        todoId: String,
        kind: TodoActionKind,
        snoozeUntilMs: Long? = null,
        replyText: String = "",
        removalReason: SuppressionReason? = null,
    ): String? = null
    /** 4 秒復原窗內點刪卡原因：附在同一筆還沒送出的刪除上；不是那筆或已送出回 false。 */
    fun recordTodoRemovalReason(clientMutationId: String, reason: SuppressionReason): Boolean = false
    /** 改待辦文字內容：按完成才送 UPDATE_TEXT；空字串或沒變由資料層擋掉。baseRevision 是打開編輯時看到的版號。 */
    fun editTodoText(todoId: String, text: String, baseRevision: Long = 0L): String? = null
    /** 待辦改到一半的字留在本機（斷網、App 被殺都還在）；畫面打開編輯時先問這一份。 */
    fun todoDraft(todoId: String): TodoEditDraft? = null
    fun setTodoDraft(todoId: String, draft: TodoEditDraft?) = Unit
    /** 編輯中的那一份：自己的動作讓版號前進後，底版與原文跟著走。 */
    fun todoDraft(todoId: String, editing: TodoEditDraft): TodoEditDraft = editing
    /** [whenFree]：這封信上一筆還沒送完就排在它後面，回非 null（沒有可復原的那一筆）。離開編輯時用。 */
    fun editLetter(
        letterId: String,
        field: LetterField,
        text: String = "",
        recipients: List<com.toptomcruise.missy.v2.Recipient> = emptyList(),
        paragraphIndex: Int = 0,
        whenFree: Boolean = false,
    ): String? = null
    fun addAttachment(letterId: String, attachmentId: String, fileName: String, sizeBytes: Long): String? = null
    fun removeAttachment(letterId: String, attachmentId: String): String? = null

    /** 改到一半的字留在本機（斷網、App 被殺都還在）；畫面打開編輯時先問這一份。 */
    fun letterDraft(letterId: String, field: LetterField): String? = null
    fun setLetterDraft(letterId: String, field: LetterField, text: String) = Unit
    fun discardLetterDraft(letterId: String, field: LetterField) = Unit
    /** 這一欄的本機稿按過復原。 */
    fun letterDraftUndone(letterId: String, field: LetterField): Boolean = false
    fun rewrite(letterId: String, field: LetterField, paragraphIndex: Int, ask: String): String? = null
    fun decideSuggestion(suggestionId: String, accept: Boolean): String? = null
    fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) = Unit
    fun renameSpeaker(recordingId: String, speakerLabel: String, displayName: String) = Unit
    /** 回傳「還原成按下前」的動作（原本的寫法回來，原本沒有就刪掉）；沒記住回 null。 */
    fun rememberTerm(original: String, replacement: String): (() -> Unit)? = { forgetTerm(original) }
    fun forgetTerm(original: String) = Unit
    fun source(ref: SourceTargetView): SourceView? = null
    fun undo(clientMutationId: String) = Unit
    fun refreshDraft(draftId: String) = Unit
    fun copyToClipboard(text: String) = Unit
    fun playAudio(path: String?, timecode: String = "", startMs: Long = 0, endMs: Long = 0) = Unit
    fun stopAudio() = Unit
    fun notice(message: String) = Unit
    fun unsupported(message: String) = Unit
    fun clearNotice() = Unit
    fun setDraftTab(tab: DraftTab) = Unit
    fun setMailMode(mode: MailMode) = Unit
    fun confirmDeal(draftId: String) = Unit
    fun assignDeal(draftId: String, dealId: String) = Unit
    /** 票 #508：復原 Missy 直接做的歸案、單件自動待辦或全部；連網送出。 */
    fun undoDraftAssignment(draftId: String) = Unit; fun undoDraftTodo(draftId: String, todoId: String) = Unit; fun undoDraftAutoAll(draftId: String) = Unit
    /** 開「選品牌或案子」：順便補拉這個帳號所有品牌的案子（清單要能挑別的品牌的案子）。 */
    fun loadAllDeals() = Unit
    /** 選了別的品牌的案子：品牌、案子、這一場的待辦與事實一起搬過去（連網送出）。 */
    fun assignDealToBrand(draftId: String, brandId: String, dealId: String) = Unit
    /** 票 #232：通話草稿選品牌（共用選品牌面板）、改品牌、記住與補姓名。 */
    fun pickCallBrand(draftId: String, brandId: String) = Unit
    fun changeCallBrand(draftId: String, brandId: String) = Unit
    fun confirmSuggestedCallBrand(draftId: String) = Unit
    fun rememberCallContact(draftId: String) = Unit
    fun declineRememberCall(draftId: String) = Unit
    fun saveCallContactName(draftId: String, name: String) = Unit
    /** 用打的字建立新品牌並歸到它：不合格、沒網路、重複點都在這裡回同一個結果。 */
    fun createBrandForDraft(draftId: String, rawName: String): NewBrandStart =
        NewBrandStart.Failed("這個版本還不能新增品牌")
    /** 跨品牌選案失敗（斷線或被拒）：同一個 client_mutation_id、同一個 base 再送一次。 */
    fun retryCrossBrand(clientMutationId: String): Boolean = false
    /** 放棄這一筆跨品牌歸案：不再送，畫面回到原本的歸案。 */
    fun discardCrossBrand(clientMutationId: String): Boolean = false
    fun createDealForDraft(draftId: String, shortName: String) = Unit
    /** 歸案被拒或斷線：同一個 client_mutation_id 再送一次（雲端有冪等）。 */
    fun retryDealAssignment(clientMutationId: String): Boolean = false
    /** 放棄這一筆歸案：不再送，畫面回到原本的案子。 */
    fun discardDealAssignment(clientMutationId: String): Boolean = false
    /** 開新案打到一半的字：存在本機，重開還在。 */
    fun rememberDealName(draftId: String, name: String) = Unit
    fun snoozeDeal(draftId: String) = Unit
    fun restoreDeal(draftId: String) = Unit
    fun openBrand(brandId: String) = Unit
    fun openNewBrand() = Unit
    val brandImport: BrandImportActions get() = BrandImportActions.None
    fun openRenameBrand(fromChat: String? = null) = Unit
    fun submitBrandName(name: String) = Unit
    fun dismissBrandName() = Unit
    fun openBrands() = Unit
    /** 票 #367：品牌頁新增商機、商機頁點名稱改名；[status] 是新增時順手寫的現況。 */
    fun openNewDeal() = Unit
    /** [fromChat]＝對話卡片上點名稱的那一案；null＝商機頁正在看的這一案。 */
    fun openRenameDeal(fromChat: String? = null) = Unit
    /** 從品牌頁以外直接打開某一家的某一案。 */
    fun openDealOf(brandId: String, dealId: String) = Unit
    /** 票 #395：商機頁點進度條開「階段紀錄」，在面板裡改階段。 */
    fun openExpectedClose() = Unit
    fun dismissExpectedClose() = Unit
    /** [date] 是 YYYY-MM-DD；空字串＝清除。 */
    fun saveExpectedClose(date: String) = Unit
    /** 會後草稿的建議日期：[adopt] 是「改用」，否則「略過」。 */
    fun decideExpectedClose(adopt: Boolean) = Unit
    /** 點依據那句話：打開那一場的草稿。 */
    fun openExpectedCloseSource(draftId: String) = Unit
    /** 票 #413：推進清單。[note] 只在勾著的時候有意義；[value] 是 null＝清掉。 */
    fun checkDealProgress(itemId: String, done: Boolean, note: String) = Unit
    fun saveDealTerm(itemId: String, value: com.toptomcruise.missy.v2.DealTermValue?) = Unit
    fun confirmStageSuggestion() = Unit
    fun dismissStageSuggestion() = Unit

    /** 草稿頁的推進建議：確認、不採用、留目前、復原。 */
    fun decideProgressCandidate(
        dealId: String,
        draftId: String,
        itemId: String,
        decision: com.toptomcruise.missy.v2.DealProgressDecision,
        baseRevision: Long,
    ) = Unit
    fun openDealStage() = Unit
    fun submitDealStage(stage: com.toptomcruise.missy.v2.data.deal.DealPhase) = Unit
    fun dismissDealStage() = Unit

    /** 票 #396：往來紀錄（null＝新增）與品牌備註；都只走連網。 */
    fun openNote(noteId: String?) = Unit
    fun closeNote() = Unit
    fun submitNote(text: String, date: java.time.LocalDate?) = Unit
    fun deleteNote() = Unit
    fun openUpdateRecord(suggestionId: String) = Unit
    fun dismissUpdateRecord() = Unit
    fun openBrandNote() = Unit
    fun dismissBrandNote() = Unit
    fun submitBrandNote(text: String) = Unit
    fun submitDealName(name: String, status: String) = Unit
    fun dismissDealName() = Unit
    /** 從品牌頁的個案卡進去看案情（S9）。 */
    fun openDeal(dealId: String) = Unit
    /** 案情頁返回品牌頁。 */
    fun backToBrand() = Unit
    /** 票 #224：案子頁「更新狀況」：開輸入面板、打字／貼上、送出、離開確認。 */
    fun openStatusUpdate(dealId: String) = Unit
    fun setStatusUpdateText(text: String) = Unit
    fun pasteStatusUpdate() = Unit
    fun requestLeaveStatusUpdate() = Unit
    fun keepEditingStatusUpdate() = Unit
    fun discardStatusUpdate() = Unit
    fun submitStatusUpdate() = Unit
    /** 票 #224 B：逐項看、按完成、復原、收掉章、套用失敗重試／放棄。 */
    fun openStatusPager(dealId: String, suggestionId: String) = Unit
    fun openStatusPagerAt(index: Int) = Unit
    fun closeStatusPager() = Unit
    fun completeStatusUpdate(dealId: String, suggestionId: String) = Unit
    fun chooseStatusProgress(suggestionId: String, index: Int, useNew: Boolean) = Unit
    fun finishStatusStamp(todoId: String) = Unit
    fun retryStatusUpdateApply(clientMutationId: String): Boolean = false
    fun discardStatusUpdateApply(clientMutationId: String): Boolean = false
    /** 希望卡上的「改成已確認」；右滑與按鈕同一個入口。 */
    fun promoteFact(factId: String) = Unit
    /** 希望卡上的「稍後」；左滑與按鈕同一個入口，明天 09:00（台北）再問。 */
    fun snoozeFact(factId: String) = Unit
    /** 連網送出失敗：同一個 client_mutation_id 再送一次。 */
    fun retryFactAction(clientMutationId: String): Boolean = false
    /** 放棄一筆失敗的事實動作：本機本來就沒被改過，回到雲端原狀。 */
    fun discardFactAction(clientMutationId: String): Boolean = false
    /** 票 #60：按連接／重新連接才向 Google 要授權（已存可重試的嘗試時改送同一個 id 與授權碼）。 */
    fun connectGmail() = Unit
    /** 同一個 client_mutation_id 與授權碼重送，不再向 Google 要第二個授權碼。 */
    fun retryGmailConnect() = Unit
    /** 放棄等重試的連接，丟掉記憶體裡的授權碼。 */
    fun abandonGmailConnect() = Unit
    fun askDisconnectGmail() = Unit
    fun cancelDisconnectGmail() = Unit
    fun confirmDisconnectGmail() = Unit
    /** 票 #185：設定總覽點「讀取的行事曆」、三個子頁返回、允許／重讀／勾選／完成。 */
    fun openCalendarSettings() = Unit
    fun closeCalendarSettings() = Unit
    fun askCalendarPermission() = Unit
    fun retryCalendar() = Unit
    fun setCalendarSelected(calendarId: String, selected: Boolean) = Unit
    fun finishCalendarSelection() = Unit

    /** 票 #257：待錄頁與權限流程。 */
    fun openArmedPage() = Unit; fun closeArmedPage() = Unit; fun enableArmed() = Unit; fun disableArmed() = Unit
    fun toggleArmedEvent(occurrenceKey: String, checked: Boolean) = Unit; fun askArmedMicrophone() = Unit; fun askArmedNotifications() = Unit

    /** 票 #230：聯絡人只寫本機。 */
    fun openAddContact(brandId: String) = Unit
    fun openEditContact(contactId: String) = Unit
    fun changeContactField(field: ContactField, value: String) = Unit
    fun toggleContactMore() = Unit
    fun toggleContactBrand(brandId: String) = Unit
    /** 票 #246：選「＋ 新增『X』」只先記在畫面，不建立任何東西。 */
    fun stageContactNewBrand(rawName: String) = Unit
    fun requestContactEditorBack() = Unit
    fun dismissContactLeave() = Unit
    fun discardContactLeave() = Unit
    fun saveContact() = Unit
    fun deleteContact() = Unit
    fun showExistingContact() = Unit
    /** 票 #292：刪除沒送出去的那張卡：重試同一筆，或放棄（聯絡人留著）。 */
    fun retryContactDelete(contactId: String) = Unit
    fun dismissContactDelete(contactId: String) = Unit
    fun dismissCallNameSave() = Unit
    fun dismissExistingContact() = Unit
    fun openContactCardScan() = Unit
    fun dismissContactCardScanSource() = Unit
    fun requestContactCardCamera() = Unit
    fun requestContactCardPhoto() = Unit
    fun openContactCardCameraSettings() = Unit
    fun useManualContactInput() = Unit
    fun retryContactCardRecognition() = Unit
    /** 信稿收件人：一般「加收件人」與從缺 Email 某一列進來、選品牌聯絡人與存回 Email。 */
    fun openMailRecipientPicker(letterId: String) = Unit
    fun openMailRowRecipientPicker(letterId: String, rowIndex: Int) = Unit
    fun dismissMailRecipientPicker() = Unit
    fun pickMailRecipient(letterId: String, contactId: String) = Unit
    fun setContactMailEmail(letterId: String, text: String) = Unit
    fun storeBackContactEmail(letterId: String) = Unit

    /** 票 #183：設定列的「通話自動錄音」入口與頁面動作。 */
    fun openCallHelperPage() = Unit
    fun closeCallHelperPage() = Unit

    /** 使用者主動重查（卡內重新確認或頂欄重新確認）：進入正在確認再查，不觸發補送。 */
    fun recheckCallHelper() = Unit
    fun openCallHelperApp() = Unit
    fun openCallHelperDownloadNotice() = Unit
    fun openCallHelperUpdateNotice() = Unit
    fun dismissCallHelperSheet() = Unit
}

object NoActions : T1Actions

data class T1Ui(
    val screen: T1Screen = T1Screen.Home, val watches: List<com.toptomcruise.missy.v2.WatchRule> = emptyList(),
    /** 票 #340：這一頁的編號；返回時是原頁的編號，捲動位置靠它找回。 */
    val visit: Int = 0,
    val home: HomeView = HomeView(),
    val skipped: SkippedView = SkippedView(),
    val deletePrompt: DraftDeletePromptView? = null,
    /** 票 #342：Missy 面板；null = 沒開。 */
    val missy: MissyView? = null,
    val recording: RecordingView? = null,
    val processing: ProcessingView? = null,
    val draft: DraftView? = null,
    val brandPage: BrandPageView? = null,
    /** 票 #366：品牌分頁的清單；只有在清單頁才有。 */
    val brandList: BrandListView? = null,
    /** 票 #366：新增品牌／改名稱的面板；null＝沒開。 */
    val brandNamePanel: BrandNamePanelView? = null,
    /** 票 #367：新增商機／改名稱的面板；null＝沒開。 */
    val dealNamePanel: DealNamePanelView? = null,
    /** 票 #395：「階段紀錄」面板；null＝沒開。 */
    val dealStagePanel: DealStagePanelView? = null,
    val expectedClosePanel: ExpectedClosePanelView? = null,
    /** 「改用」「略過」送出中。 */
    val expectedCloseBusy: Boolean = false,
    /** 推進清單有一筆送出中（票 #413）。 */
    val dealProgressBusy: Boolean = false,
    val noteEditor: NoteEditorView? = null,
    val brandNotePanel: BrandNotePanelView? = null,
    val updateRecord: UpdateRecordView? = null,
    /** 個案頁（S9）的案情卡；目前開著的那一案，沒開就是 null。 */
    val dealPage: DealSummaryView? = null,
    /** 票 #224：更新狀況的全螢幕輸入、送出中與待處理建議卡。 */
    val statusCompose: StatusUpdateComposeView? = null,
    val statusProcessing: StatusUpdateProcessingView? = null,
    val dealUpdates: List<DealUpdateCardView> = emptyList(),
    val statusPager: StatusUpdatePagerView? = null,
    val dealUpdateSkipped: List<DealUpdateSkippedView> = emptyList(),
    val statusApplyActive: Boolean = false,
    /** 票 #230：新增／編輯聯絡人全頁；null＝不在編輯頁。 */
    val contactEditor: ContactEditorView? = null,
    /** 票 #375：編輯既有聯絡人時那一張卡。 */
    val contactCard: ContactCardState? = null,
    /** 票 #230：信稿收件人選單；草稿未確認品牌時 null。 */
    val mailContacts: MailContactsView? = null,
    val callNameSave: CallNameSaveView? = null,
    val due: DueView? = null,
    val dueEdit: DueEditView? = null,
    val transcript: TranscriptView? = null,
    val sync: SyncView = SyncView(),
    val login: LoginView = LoginView(),
    val settings: SettingsView = SettingsView(),
    val gmail: GmailView = GmailView(),
    val armed: ArmedPageUi = ArmedPageUi(),
    val calendar: CalendarView = CalendarView(),
    val calendarPage: CalendarPage = CalendarPage.NONE,
    val callHelper: CallHelperView = CallHelperView(),
    val callHelperSheet: CallHelperSheetKind? = null,
    val sheet: SheetState? = null,
    val notice: NoticeView? = null,
    val playback: PlaybackView? = null,
    val tab: DraftTab = DraftTab.Summary,
    val mailMode: MailMode = MailMode.Email,
    val sendStage: SendStage? = null,
    val pagerIndex: Int? = null,
    val notificationVisible: Boolean = false,
    val busy: Boolean = false,
    val stateId: T1StateId? = null,
)

/** 票 #366：清單一列。[dealCount] 是 null＝商機清單還沒讀到，不寫數字也不寫「還沒有」。 */
data class BrandRowView(
    val brandId: String,
    val name: String,
    val dealCount: Int?,
    /** 票 #395：長條與列尾的階段、分區；沒有商機的品牌算潛在。 */
    val stage: com.toptomcruise.missy.v2.data.deal.DealPhase = com.toptomcruise.missy.v2.data.deal.DealPhase.PROSPECT,
    val section: com.toptomcruise.missy.v2.data.deal.BrandSection = com.toptomcruise.missy.v2.data.deal.BrandSection.PROSPECT,
    /** 票 #396：最後一次聯絡；null＝本機算不到。 */
    val lastContact: java.time.LocalDate? = null,
)

/** [ready]＝品牌清單讀到過；false 時不寫「還沒有品牌」。[loading]＝正在讀。 */
data class BrandListView(val rows: List<BrandRowView>, val ready: Boolean, val loading: Boolean, val import: BrandImportView? = null)

/**
 * 票 #366：新增品牌（[brandId] 是 null）或改名稱的面板。[token] 認這一次開啟：
 * 晚到的結果只在同一次面板上作用。[conflictName]＝送出時發現別處剛改成的名稱。
 */
data class BrandNamePanelView(
    val token: Int,
    val brandId: String?,
    val initialName: String,
    val others: List<BrandRowView>,
    val online: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
    val conflictName: String? = null,
    /** 票 #380：從對話卡片打開的，面板畫在對話裡。 */
    val fromChat: Boolean = false,
)

/** 票 #380：按開始錄音會不會真的開始（權限與空間兩道關，同 T1Presenter.checkMicrophoneAndContinue）。 */
internal fun MissyRepository?.canStartRecording(): Boolean =
    this != null && hasMicrophonePermission() && availableRecordingMinutes() !in 0..29

/** 票 #367：[dealId] 為 null＝新增；[others] 是同一品牌的其他商機（拿來比同名）。 */
data class DealNamePanelView(
    val token: Int,
    val brandId: String,
    val brandName: String,
    val dealId: String?,
    val initialName: String,
    val others: List<DealOptionView>,
    val online: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
    val conflictName: String? = null,
    /** 對話卡片打開的：畫在對話裡，不跟著頁面走。 */
    val fromChat: Boolean = false,
)

/** 一筆階段紀錄；[atMs] 是雲端記下的時間。 */
data class DealStageChangeView(
    val from: com.toptomcruise.missy.v2.data.deal.DealPhase,
    val to: com.toptomcruise.missy.v2.data.deal.DealPhase,
    val atMs: Long,
)

/**
 * 票 #395：「階段紀錄」面板。[current] 是打開時（或別處改過後）看到的階段；
 * [conflict]＝送出時發現別處剛改成的階段。
 */
data class DealStagePanelView(
    val token: Int,
    val dealId: String,
    val current: com.toptomcruise.missy.v2.data.deal.DealPhase,
    val online: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
    val conflict: com.toptomcruise.missy.v2.data.deal.DealPhase? = null,
)

/**
 * 票 #396：新增（[noteId] 是 null）或編輯往來紀錄。[token] 認這一次開啟。
 * [conflict]＝送出時發現別處剛改過；打到一半的字留在畫面上。
 */
data class NoteEditorView(
    val token: Int,
    val dealId: String,
    val brandName: String,
    val noteId: String?,
    val initialText: String,
    /** null＝匯入時看不出哪一天。 */
    val initialDate: java.time.LocalDate?,
    val today: java.time.LocalDate,
    val online: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
    val conflict: NoteConflictView? = null,
)

/** [latest] 是 null＝這筆已經在別處刪掉了。 */
data class NoteConflictView(val latest: String?)

/** 票 #396：品牌備註面板；[conflict]＝別處剛改成的內容。 */
data class BrandNotePanelView(
    val token: Int,
    val brandId: String,
    val initial: String,
    val online: Boolean,
    val busy: Boolean = false,
    val error: String? = null,
    val conflict: String? = null,
)

/** 票 #396：往來上「更新狀況」點開看到的內容（唯讀）。 */
data class UpdateRecordView(val timeLabel: String, val items: List<UpdateRecordItemView>)

/** 套用過的一項：種類與它改成了什麼。 */
data class UpdateRecordItemView(val kind: DealUpdateItemKindUi, val lines: List<String>)
