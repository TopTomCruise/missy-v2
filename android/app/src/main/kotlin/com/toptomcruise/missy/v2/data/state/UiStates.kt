package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.calendar.OccurrenceKey
import com.toptomcruise.missy.v2.data.armed.ArmedPageUi
import com.toptomcruise.missy.v2.data.brief.HomeBriefUi
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import com.toptomcruise.missy.v2.data.deal.FactActionAvailability
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.PendingAnswerAvailability
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability

/**
 * 首頁「下一場」三態（票 #186 第一半）：
 * - [Absent]：沒有權限、沒勾任何行事曆、沒有可用快照，或重讀失敗且挑不到可顯示的下一場；
 *   卡片不出現，也不寫「今天沒有下一場了」。
 * - [None]：已允許、有勾選且讀到可用快照，今天真的沒有下一場。
 * - [Present]：今天還沒結束的最早一場定時行程；[updated] 只在同一場改時間後為 true。
 */
sealed interface NextEventUi {
    data object Absent : NextEventUi
    data object None : NextEventUi
    /** 冷啟動已允許且有舊快照，但第一次行事曆讀取還沒回來：先骨架，不先說今天沒有。 */
    data object Loading : NextEventUi
    data class Present(
        val occurrenceKey: OccurrenceKey,
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val timeLabel: String,
        val countdownLabel: String,
        val startClock: String,
        val calendarName: String,
        val updated: Boolean,
        /** 票 #200／#435：使用者確認過的對應商機文字；沒有對應時為 null，不顯示。 */
        val dealLabel: String? = null,
    ) : NextEventUi
}

/** 畫面只讀這些型別；repo 之外的網路、資料庫細節都不外流（android/AGENTS.md §2）。 */
data class HomeUi(
    val nextEvent: NextEventUi = NextEventUi.Absent,
    val armed: ArmedPageUi = ArmedPageUi(),
    val armedPrompt: Boolean = false,
    val liveRecording: RecordingUi?,
    val interrupted: InterruptedUi?,
    /** 首頁每場沒做完的處理各自一張，不再只看最新一場；只放真的還在跑的。 */
    val processings: List<ProcessingUi>,
    /** 票 #535：沒聽到說話、沒有草稿的錄音，首頁收成可刪的一行。 */
    val silentRecordings: List<ProcessingUi> = emptyList(),
    /** 待處理的草稿，新的在前。 */
    val drafts: List<DraftCardUi>,
    /** 已按稍後、還沒到喚回時間的草稿。 */
    val snoozedDrafts: List<DraftCardUi>,
    /** 已處理收據：今天的場次一場一列。 */
    val handledToday: List<DraftCardUi>,
    /** 已處理收據：更早的場次，首頁收成一列。 */
    val handledEarlier: List<DraftCardUi>,
    /** 今天或更早到期、已加入的待辦；逾期最久的在前，今天的在最後。 */
    val dueTodos: List<HomeDueUi> = emptyList(),
    /** 票 #431：首頁最上面的「今天先追」。 */
    val brief: HomeBriefUi = HomeBriefUi(),
    /** 票 #444：匯入名單完成後的「近期有機會」（不在今天先追裡、7 天內未處理）。 */
    val opportunities: List<com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi> = emptyList(),
    /** 這份快照的當地日期（手機時區）；畫面拿它跟 [dueTodos] 的日期比。 */
    val todayIso: String = "",
    /** 這份快照所用的時鐘；畫面格式化「今天／明天」用。 */
    val nowMs: Long,
    val online: Boolean,
    val signedIn: Boolean,
    /** 雲端說過這個登入過期了：一樣算登入，資料照讀照改，只是送不出去。 */
    val expired: Boolean = false,
    /** 票 #339：略過中、還救得回來的通話數。 */
    val skippedCount: Int = 0,
)

/**
 * 首頁「今天到期」一列：只給畫面需要的東西。
 * [dueDate] 與 [todayIso] 都是手機時區的當地日期，畫面不自己換時區。
 */
data class HomeDueUi(
    val todoId: String,
    val draftId: String,
    val text: String,
    /** 這件待辦現在歸的品牌；空字串＝還沒歸品牌。 */
    val brandName: String = "",
    /** 這件待辦現在歸的商機短名稱；沒有歸商機時空字串。 */
    val dealName: String = "",
    val dueDate: String,
    val todayIso: String,
    /** 完成被雲端拒絕、還停在沒送出：列留在首頁，點進去可以再送一次。 */
    val notSent: Boolean,
    /** 這件待辦現在能不能完成、稍後、移除、改期限（跟單件頁與商機頁共用同一份答案）。 */
    val actions: TodoActionAvailability = TodoActionAvailability.None,
)

data class RecordingUi(
    val recordingId: String,
    val startedAtMs: Long,
    val elapsedMs: Long,
    val segmentsSaved: Int,
    val silencedSinceMs: Long?,
    val levels: List<Float>,
    val autoStopAtMs: Long,
    val error: String?,
)

data class InterruptedUi(
    val recordingId: String,
    val savedDurationMs: Long,
    val segmentsSaved: Int,
    val interruptedAtMs: Long,
)

/**
 * 本機通話標籤投影（票 #182）：只有原手機、本帳號的 Vault 有；沒有就是 null，整段省略。
 * [direction] 為 null 是公司電話與 Meet：沒有來電去電之分。
 */
data class CallLabelUi(val direction: com.toptomcruise.missy.v2.data.domain.CallDirection?, val displayName: String?)

data class ProcessingUi(
    val recordingId: String,
    val startedAtMs: Long,
    val phase: String,
    val segmentsTotal: Int,
    val segmentsSaved: Int,
    val segmentsDone: Int,
    /** 每段自己的狀態（SEGMENT_STATE_*）；進度條照這個畫，不從完成數推算。 */
    val segmentStates: List<String>,
    val failedSegments: List<Int>,
    val skippedSegments: List<Int>,
    val missingRanges: List<TimeRange>,
    val draftId: String?,
    val quotaResetsAt: String?,
    val detail: String,
    val callLabel: CallLabelUi? = null,
    /** 本機行程標題（票 #186）：只有原手機、本帳號的 Vault 有；沒有就是 null。 */
    val meetingTitle: String? = null,
    /** 已結束場次的時長；通話摘要卡顯示用，不從筆數推算。 */
    val durationMs: Long = 0,
    /** 開始整理超過三分鐘（票 #402）：從開始整理算，不是從開始錄音算。 */
    val draftingSlow: Boolean = false,
)

data class DraftCardUi(
    val draftId: String,
    val recordingId: String,
    /** 開會時間＝錄音開始時間；首頁據此排序與判斷是不是今天。 */
    val startedAtMs: Long,
    val conclusion: String,
    val pendingOpen: Int,
    val pendingAnswered: Int,
    val todoOpen: Int,
    val letterCount: Int,
    val read: Boolean,
    val snoozedUntilMs: Long?,
    /** 即時推導：看過＋沒有未答待查＋沒有還沒決定的待辦。 */
    val handled: Boolean,
    val callLabel: CallLabelUi? = null,
    val meetingTitle: String? = null,
    /** 票 #233：判斷結果是私人（只有草稿卡／頁顯示「可能是私人」）。 */
    val personalCall: Boolean = false,
    /** 票 #233：助手交來的通話草稿，才有「這是私人通話」入口。 */
    val callDraft: Boolean = false,
)

/**
 * B：每一筆變更的同步狀態。已同步＝這個實體沒有等待中或被拒絕的變更。
 * 畫面靠這三態分辨「已同步、等待同步、被拒絕」，不必自己數仟列。
 */
enum class MutationSyncState { SYNCED, WAITING, REJECTED }

data class MutationSyncUi(
    val state: MutationSyncState,
    /** 被拒絕時要交給 retryRejected／discardRejected 的那一筆；其他狀態是 null。 */
    val clientMutationId: String? = null,
    /** 被拒絕的可顯示原因類別（版本衝突、內容不合法、找不到、無權限、額度用完、其他）。 */
    val rejection: MutationRejection? = null,
    /**
     * 這一張待辦有等待中或被拒絕的 REPLY 時，使用者送出的原文（重開 App 也在，因為存在佇列裡）。
     * 畫面用它把「Missy 正在照你的回覆改期限」寫回卡片；其他狀態是 null。
     */
    val replyText: String? = null,
    /**
     * 這是連網送出的待辦狀態動作（完成、稍後、移除），不是離線佇列：
     * 卡上只留「送出中」或重試圖示，不顯示佇列的等待／放棄那一大塊。
     */
    val onlineAction: Boolean = false,
    /**
     * 整批附件被拒時，還沒拿到回執的檔名（依選取順序）：
     * 畫面要點名哪些檔案沒送成，不是只說一句「沒有送出」。
     */
    val pendingAttachmentNames: List<String> = emptyList(),
    /** 這筆是被拒／送出中的待辦改內容：走信稿欄位那種黃底說明與重試／放棄。 */
    val textEdit: Boolean = false,
) {
    /** 版本衝突才是停住；看不懂的期限（4xx）仍算一般修改。 */
    val stopped: Boolean
        get() = state == MutationSyncState.REJECTED && rejection == MutationRejection.VERSION_CONFLICT

    companion object {
        val Synced = MutationSyncUi(MutationSyncState.SYNCED)
    }
}

/** 把升級前的舊列收成畫面看得懂的三態；同一實體多筆時，被拒絕優先於等待中。 */
object MutationSync {
    /** [rows] 照寫入順序（Vault 的查詢順序），最後一筆就是使用者最後一次輸入。 */
    fun of(rows: List<LegacyWrite>): MutationSyncUi {
        val replyText = replyTextOf(rows)
        // 版本衝突是「這個實體停住」的記號：即使後面又排了同欄位的修改，也要讓使用者看得到重試／放棄。
        val conflict = rows.firstOrNull {
            it.status == LegacyWriteStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT
        }
        // 後面又有同一個意圖的新變更在等，舊的 4xx 拒絕就由它取代，不再要求處理。
        val rejected = conflict ?: rows.withIndex().lastOrNull { (index, row) ->
            row.status == LegacyWriteStatus.REJECTED && rows.drop(index + 1).none {
                it.status == LegacyWriteStatus.PENDING && it.route == row.route && it.field == row.field
            }
        }?.value
        if (rejected != null) {
            return MutationSyncUi(
                state = MutationSyncState.REJECTED,
                clientMutationId = rejected.clientMutationId,
                rejection = MutationRejection.of(rejected.lastError),
                replyText = replyText,
            )
        }
        if (rows.any { it.status == LegacyWriteStatus.PENDING }) {
            return MutationSyncUi(MutationSyncState.WAITING, replyText = replyText)
        }
        return MutationSyncUi.Synced
    }

    /** 等待中或被拒絕的最後一則 REPLY 原文；回覆後又按了「稍後」或「加入待辦」也還看得到。 */
    private fun replyTextOf(rows: List<LegacyWrite>): String? =
        rows.asReversed().filter {
            it.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.TODO_ACTION &&
                (it.status == LegacyWriteStatus.PENDING || it.status == LegacyWriteStatus.REJECTED)
        }
            .firstNotNullOfOrNull { row ->
                runCatching {
                    com.toptomcruise.missy.v2.TodoAction.newBuilder()
                        .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(row.bodyJson, it) }
                        .build()
                }.getOrNull()?.takeIf {
                    it.kind == com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY && it.replyText.isNotBlank()
                }?.replyText
            }
}

/** 因更新狀況建議收掉的來源（票 #223 #224）；業務自己按完成的待辦不會有這個。 */
data class DealTodoCloseUi(val suggestionId: String, val quote: String, val closedAtMs: Long)

data class DealTodoUi(
    val todoId: String,
    val text: String,
    val dueDate: String?,
    val done: Boolean = false,
    val revision: Long = 0,
    val closeSource: DealTodoCloseUi? = null,
    /** 剛套用要蓋一次「已收掉」章；重開 App 從快照來的不算。 */
    val justClosedByUpdate: Boolean = false,
    /** 這件待辦現在能做哪些動作：跟首頁、草稿頁與 [MissyRepository.todoActions] 同一個答案。 */
    val actions: TodoActionAvailability = TodoActionAvailability.None,
    /** 連網送出中／被拒（等重試）；null＝沒有要畫的同步列。 */
    val sync: MutationSyncUi? = null,
    /** 按過稍後、喚回時間還在。 */
    val hasWakeTime: Boolean = false,
)

/** 案子的雲端資料讀到了沒（票 #337）：還沒讀到時，空清單不代表沒有東西。 */
enum class DealDataState { READY, LOADING, UNREAD }

data class DealSummaryUi(
    val dealId: String,
    val shortName: String,
    /** 最新事實：已確認與客戶希望各自一筆，順序照雲端（先寫入的先列）。 */
    val facts: List<DealFactUi>,
    val todos: List<DealTodoUi>,
    /** 更新狀況上次沒套用的項目；跟 [facts] 是同一次投影，不可另外從記憶體讀（票 #328）。 */
    val updateSkipped: List<com.toptomcruise.missy.v2.data.deal.DealUpdateSkippedItem> = emptyList(),
    val data: DealDataState = DealDataState.READY,
    /** 票 #395：目前階段與紀錄（舊到新）。 */
    val stage: com.toptomcruise.missy.v2.data.deal.DealPhase = com.toptomcruise.missy.v2.data.deal.DealPhase.PROSPECT,
    val stageHistory: List<com.toptomcruise.missy.v2.DealStageChange> = emptyList(),
    /** 票 #412：預期成交日；null＝這個商機的快照還沒讀到。 */
    val expectedClose: com.toptomcruise.missy.v2.ExpectedClose? = null,
    /** 票 #396：往來脊（新到舊，含「今天」）與套用過的更新狀況內容。 */
    val timeline: List<com.toptomcruise.missy.v2.data.timeline.SpineEntry> = emptyList(),
    val appliedUpdates: List<com.toptomcruise.missy.v2.DealUpdateSuggestion> = emptyList(),
    /** 票 #411：這一案各場合起來的 MEDDIC 六格。 */
    val meddic: List<com.toptomcruise.missy.v2.data.domain.MeddicCell> =
        com.toptomcruise.missy.v2.data.domain.meddicCells(emptyList()),
    /** 票 #413：推進清單；null＝這個商機的快照還沒讀到。 */
    val progress: DealProgressUi? = null,
    /** 票 #509：Missy 直接記到這一案的推進、階段與預期成交日。 */
    val autoActions: List<com.toptomcruise.missy.v2.DraftAutoAction> = emptyList(),
)

/** [entries] 是雲端存的勾與值（項目編號 → 那一項），[done] 再加上會議與小蛇卡算出來的。 */
data class DealProgressUi(
    val revision: Long = 0,
    val entries: Map<String, com.toptomcruise.missy.v2.DealProgressEntry> = emptyMap(),
    val done: Set<String> = emptySet(),
    val suggestion: com.toptomcruise.missy.v2.data.domain.StageSuggestion? = null,
    /** 日期欄沒填時從今天開始（V0 同）。 */
    val today: java.time.LocalDate = java.time.LocalDate.EPOCH,
    /** 票 #509：各場草稿還停在待按的推進建議（衝突時讓使用者選留目前／用這次）。 */
    val candidates: List<com.toptomcruise.missy.v2.DealProgressCandidate> = emptyList(),
)

/**
 * 事實的確認層級（票 #58）：已確認＝有人看過並按了確認；客戶希望＝客戶的期望，還沒有人確認。
 * 缺欄位的舊資料一律當已確認（跟雲端升級同一個語意）。
 */
enum class DealFactState { CONFIRMED, CUSTOMER_HOPE }

/** 客戶希望從哪裡來：哪場會議、那句原話、原話的時間點。 */
data class DealFactSourceUi(
    val draftId: String,
    val quote: String,
    val startMs: Long,
    val occurredAtMs: Long? = null,
    /** 業務補充（更新狀況）：中性墨色，不當客戶原話。 */
    val isBusinessSupplement: Boolean = false,
    /** 票 #539：跳逐字稿定位用；逐字稿是否還在由手機本機金庫決定。 */
    val endMs: Long = 0,
    val recordingId: String = "",
    val deviceId: String = "",
    val localDigest: String = "",
    val transcriptAvailable: Boolean = false,
)

/**
 * 案情卡上的一筆事實。
 * [asksNow]：現在要不要問「要不要改成已確認」。稍後只延後這個提問，事實照樣列出來。
 */
data class DealFactUi(
    val factId: String,
    val text: String,
    val state: DealFactState,
    val source: DealFactSourceUi? = null,
    val confirmedAtMs: Long? = null,
    val laterUntilMs: Long? = null,
    val revision: Long = 1,
    val asksNow: Boolean = state == DealFactState.CUSTOMER_HOPE && laterUntilMs == null,
    /** 這張卡現在能按哪些動作：畫面與資料層共用同一個答案。 */
    val actions: FactActionAvailability = FactActionAvailability.None,
    /** 連網送出的動作正在路上或被拒（等重試）；null＝沒有要畫的同步列。 */
    val sync: MutationSyncUi? = null,
    /** 票 #539：合併多場會議後的完整出處清單（最新在前）；舊資料退回單一 source。 */
    val sources: List<DealFactSourceUi> = listOfNotNull(source),
)

data class DealChoiceUi(
    val dealId: String,
    val brandId: String,
    val shortName: String,
    val factCount: Int,
    val todoCount: Int,
)

/** 選案清單上的一案：分組靠品牌，不需要事實與待辦的張數。 */
data class DealOptionUi(val dealId: String, val shortName: String)

/** 選案清單的一組：同一個品牌底下的案子；猜到的品牌排第一組。 */
data class BrandDealGroupUi(
    val brandId: String,
    val brandDisplayName: String,
    val deals: List<DealOptionUi>,
)

data class DraftDealUi(
    val brandId: String,
    val brandDisplayName: String = "",
    val dealId: String,
    val shortName: String,
    val status: DraftAssignmentStatus,
    /** 票 #508：Missy 直接歸到這裡（可復原）；舊草稿與人工歸案是 false。 */
    val autoAssigned: Boolean = false,
    /** 票 #577：Missy 只歸了品牌、沒有商機；一樣要給復原入口。 */
    val brandByMissy: Boolean = false,
    val suggestedShortName: String,
    val choices: List<DealChoiceUi>,
    val allChoices: List<DealChoiceUi>,
    /** 稍後再問的時間（已排序成「今天 17:00」）；時間到就變回 null。 */
    val snoozedLabel: String? = null,
    /** 最近一次移案前原本猜的案子；改選後顯示「原本猜的案子」且看不到這場的草稿或待辦。 */
    val previousDeal: DealSummaryUi? = null,
    /** 選案清單依品牌分組：所有品牌的案子都列出來，猜到的品牌排第一組。 */
    val brandGroups: List<BrandDealGroupUi> = emptyList(),
    /** 跨品牌選案正在送出（4 秒窗過了、雲端還沒回覆）。 */
    val crossBrandSending: Boolean = false,
    /** 跨品牌選案失敗（斷線或被拒）：留重試的 client_mutation_id。 */
    val crossBrandRetryId: String? = null,
    /** 失敗的原因（斷線＝OTHER）；畫面照實說，也決定要不要留重試。 */
    val crossBrandRejection: MutationRejection? = null,
    /** 新建品牌失敗時照實說的原因；其他跨品牌選案為 null。 */
    val crossBrandError: String? = null,
    /** 新建品牌失敗時保留的名字（面板重開先填回去）。 */
    val newBrandName: String = "",
    /** 新建品牌失敗時照實說的原因。 */
    val newBrandError: String? = null,
    /** 確認、改選、開新案三種動作能不能按（含開新案打的字）；跟資料層收不收同一個答案。 */
    val assignmentActions: DealAssignmentAvailability = DealAssignmentAvailability.None,
    /** 歸案的連網動作正在送出（4 秒窗過了、雲端還沒回覆）。 */
    val assignmentSending: Boolean = false,
    /** 歸案失敗（斷線或被拒）：留重試的 client_mutation_id。 */
    val assignmentRetryId: String? = null,
    /** 歸案失敗的原因（斷線＝OTHER）；畫面照實說。 */
    val assignmentRejection: MutationRejection? = null,
    /** 開新案打到一半的名字（存在本機，斷網或重開都還在）。 */
    val newDealName: String = "",
)

data class BrandPageUi(
    val brandId: String,
    val brandDisplayName: String = "",
    val deals: List<DealSummaryUi>,
    /** 更新狀況建議與套用狀態的版號：只變那些狀態時，投影內容不變也要讓案子頁重畫（票 #297）。 */
    val statusUpdateRevision: Long = 0,
    /** 案子清單讀到了沒（票 #337）：還沒讀到時，沒有案子不代表真的沒有。 */
    val data: DealDataState = DealDataState.READY,
    /** 票 #396：品牌備註；目錄還沒讀到這個品牌時是 null（不知道有沒有，也改不了）。 */
    val brandNote: String? = null,
)

data class CallBrandUi(val brandId: String, val displayName: String)

data class CallContactOptionUi(val contactId: String, val name: String, val title: String? = null)

/** 票 #232／#541：通話品牌配對與預填投影；電話正規化值與待記住內容不上畫面，LINE 名稱只顯示給 LINE 通話。 */
data class CallMatchUi(
    val source: com.toptomcruise.missy.v2.data.contact.CallSource,
    val lineName: String? = null,
    val contactName: String? = null,
    val contactTitle: String? = null,
    val remembered: Boolean = false,
    val awaitingRemember: Boolean = false,
    val showCandidates: Boolean = false,
    val matched: Boolean = false,
    val suggestedBrandName: String? = null,
    val candidateBrands: List<CallBrandUi> = emptyList(),
    val chosenBrandId: String? = null,
    val chosenBrandName: String? = null,
    val canChangeBrand: Boolean = false,
    val allBrands: List<CallBrandUi> = emptyList(),
    val brandSending: Boolean = false,
    val brandRetryId: String? = null,
    val brandRejection: com.toptomcruise.missy.v2.data.draft.MutationRejection? = null,
    val brandError: String? = null,
    val pendingBrandId: String? = null,
    val pendingBrandName: String? = null,
    val prefillState: com.toptomcruise.missy.v2.data.contact.CallPrefillState = com.toptomcruise.missy.v2.data.contact.CallPrefillState.NONE,
    val brandAutoPrefilled: Boolean = false,
    val suggestedOptions: List<String> = emptyList(),
    val disambiguationContacts: List<CallContactOptionUi> = emptyList(),
)

data class DraftUi(
    val draft: Draft,
    /** 本機 read_at；補拉雲端 payload 時不能被洗掉。 */
    val read: Boolean,
    val pending: List<PendingQuestion>,
    val localAnswers: Map<String, String>,
    val todos: List<TodoCard>,
    val letters: List<Letter>,
    val suggestions: List<Suggestion>,
    /** 路上的改寫請求：letterId → 按了哪一顆。 */
    val rewriting: Map<String, String> = emptyMap(),
    val humanFields: Map<String, Set<String>>,
    val pendingEntities: Set<String>,
    /**
     * pendingId → 可確認的陳述（A）。沒有可確認的陳述時查不到（等於 null），
     * 畫面不要自己從 reason、問句或摘要字面推那句話。
     */
    val confirmableStatements: Map<String, String> = emptyMap(),
    /** pendingId → 同步狀態（B）。每題都有一筆，預設 SYNCED。 */
    val pendingSync: Map<String, MutationSyncUi> = emptyMap(),
    /** pendingId → 能不能按哪一種答案；畫面與資料層共用同一個答案。 */
    val pendingActions: Map<String, PendingAnswerAvailability> = emptyMap(),
    /** suggestionId → 能不能按採用／保留原文；跟建議目前的版本與在路上那一筆同一個答案。 */
    val suggestionActions: Map<String, SuggestionDecisionAvailability> = emptyMap(),
    /** todoId → 同步狀態（B）。每張卡都有一筆，預設 SYNCED。 */
    val todoSync: Map<String, MutationSyncUi> = emptyMap(),
    /** todoId → 完成／稍後／移除可不可以做；畫面與資料層共用同一個答案。 */
    val todoActions: Map<String, TodoActionAvailability> = emptyMap(),
    /** letterId → 同步狀態（B）。每封信都有一筆，預設 SYNCED。 */
    val letterSync: Map<String, MutationSyncUi> = emptyMap(),
    /** letterId → 改字／附件可不可以做；畫面與資料層共用同一個答案（票 #110）。 */
    val letterActions: Map<String, com.toptomcruise.missy.v2.data.draft.LetterActionAvailability> = emptyMap(),
    /** 這場屬於哪個案子與可選清單；舊版沒有歸案欄位的草稿為 null（不硬猜）。 */
    val deal: DraftDealUi? = null,
    /** 這場建議勾的推進項目（票 #413）。 */
    val progress: List<com.toptomcruise.missy.v2.data.deal.DraftProgressRow> = emptyList(),
    /** 票 #509：Missy 直接記到商機的項目（推進、階段、預期成交日）。 */
    val autoActions: List<com.toptomcruise.missy.v2.DraftAutoAction> = emptyList(),
    val callLabel: CallLabelUi? = null,
    val meetingTitle: String? = null,
    /** 本機 Vault 有這一場的 recording_session；同步草稿沒有本機場次時為 false（換手機）。 */
    val localSession: Boolean = true,
    /** 這一場開始收音的時間；沒有本機場次就沒有。重開 App 後草稿標題下的日期靠它。 */
    val startedAtMs: Long? = null,
    val personalCall: Boolean = false,
    val callDraft: Boolean = false,
    /** 票 #339：這通的對象已存成聯絡人（一律照常整理，也不能加入略過）。 */
    val savedContactCall: Boolean = false,
    val callMatch: CallMatchUi? = null,
)

/**
 * 點期限提醒進來的那一件待辦：只顯示這一張卡需要的資料。
 * 期限日與今天都用 ISO 當地日期，畫面才不用自己換時區；[othersDueToday] 是「還有 N 件」的來源。
 * [remindAgain] 只從提醒規則與已記錄的提醒算：改成這個期限後，那天早上還會不會再響一次。
 */
data class DueUi(
    val todoId: String,
    val draftId: String,
    val text: String,
    val dueDate: String?,
    val todayIso: String,
    val state: com.toptomcruise.missy.v2.TodoState,
    /** 原話起點；沒有座標時為 null，就不畫時間碼。 */
    val startMs: Long?,
    val quote: String,
    val sourceRef: LocalSourceRef?,
    val sync: MutationSyncUi,
    val othersDueToday: List<String>,
    val remindAgain: Boolean = false,
    /** 這張卡目前的本機版號；回覆送出後版號真的前進，才算雲端讀完並改好。 */
    val revision: Long = 0,
    /** 既有稍後的喚回時間（毫秒）；不是稍後狀態時為 null。 */
    val snoozedUntilMs: Long? = null,
    /** 稍後中（[com.toptomcruise.missy.v2.data.domain.TodoSnooze.isSnoozing] 的結果）。 */
    val snoozing: Boolean = false,
    /** 完成／稍後／移除可不可以做；跟草稿卡共用同一個答案。 */
    val actions: TodoActionAvailability = TodoActionAvailability.None,
)

data class TranscriptLineUi(
    val ordinal: Int,
    val segmentIndex: Int,
    val speakerLabel: String,
    val speakerName: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val humanEdited: Boolean,
    val sourceRef: LocalSourceRef? = null,
)

data class TranscriptUi(
    val recordingId: String,
    val lines: List<TranscriptLineUi>,
    val missingRanges: List<TimeRange>,
    val audioExpiresAtMs: Long,
    val transcriptExpiresAtMs: Long,
    val audioRemoved: Boolean,
    val terms: List<com.toptomcruise.missy.v2.RememberedTerm>,
    val callLabel: CallLabelUi? = null,
    val meetingTitle: String? = null,
)

data class SourcePanelUi(
    val availability: SourceAvailability,
    val excerpt: String,
    val expiresAtMs: Long?,
    val audioPath: String?,
    /** 這一段錄音在整場時間軸的起訖；播放時用來換算檔內位置。 */
    val segmentStartMs: Long = 0,
    val segmentEndMs: Long = 0,
)

data class SyncUi(
    val online: Boolean,
    val pendingMutations: Int,
)

/** 給 source panel 的定位結果；audioPath 只有 E1 才有值。 */
data class SourceTarget(
    val ref: LocalSourceRef,
    val recordingId: String,
    val audioPath: String?,
)

/** 票 #60：Gmail 連接三態；UNSPECIFIED 一律當未連接，不另外當第四種畫面狀態。 */
enum class GmailConnectionStateUi { NOT_CONNECTED, CONNECTED, EXPIRED }

/** 畫面只看這個；未連接時 email 一律空白（不在本機另存上次看到的帳號）。 */
data class GmailConnectionUi(
    val state: GmailConnectionStateUi = GmailConnectionStateUi.NOT_CONNECTED,
    val email: String = "",
)

/** 連接／中斷失敗的白話分類；畫面照這個挑一句話，不顯示 HTTP 碼或上游訊息。 */
enum class GmailConnectFailure {
    CANCELLED,
    MISSING_READ_SCOPE,
    WRONG_ACCOUNT,
    INVALID_CODE,
    NETWORK,
    UNAUTHORIZED,
    OTHER,
}

sealed interface GmailConnectResult {
    data class Connected(val email: String) : GmailConnectResult
    data class Failed(val failure: GmailConnectFailure, val retryable: Boolean) : GmailConnectResult
}

sealed interface GmailDisconnectResult {
    data object Disconnected : GmailDisconnectResult
    data class Failed(val failure: GmailConnectFailure, val retryable: Boolean) : GmailDisconnectResult
}

/** 票 #185：手機上的一本行事曆與勾選狀態（畫面只讀這一組）。 */
data class PhoneCalendarUi(
    val id: String,
    val displayName: String,
    val accountName: String,
    val selected: Boolean,
)

/**
 * 讀取的行事曆（票 #185）唯一一份畫面狀態：權限、上次讀到的行事曆清單與勾選、是否讀取失敗、
 * 上次成功時間、有沒有上次成功的快照。未允許時清單一律空的，不把舊清單或舊行程帶到畫面。
 */
data class CalendarSettingsUi(
    val allowed: Boolean = false,
    val readFailed: Boolean = false,
    val calendars: List<PhoneCalendarUi> = emptyList(),
    val selectedCount: Int = 0,
    val lastSuccessAtMs: Long? = null,
    val hasSnapshot: Boolean = false,
    val catalogLoaded: Boolean = false,
)
