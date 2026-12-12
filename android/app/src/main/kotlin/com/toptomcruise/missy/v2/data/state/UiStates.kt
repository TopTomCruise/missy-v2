package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftItem
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.UpcomingMeeting

/** 畫面只讀這些型別；repo 之外的網路、資料庫細節都不外流（android/AGENTS.md §2）。 */
data class HomeUi(
    val nextMeeting: UpcomingMeeting?,
    val liveRecording: RecordingUi?,
    val interrupted: InterruptedUi?,
    val processing: ProcessingUi?,
    val draftCard: DraftCardUi?,
    val online: Boolean,
    val signedIn: Boolean,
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

data class ProcessingUi(
    val recordingId: String,
    val startedAtMs: Long,
    val phase: String,
    val segmentsTotal: Int,
    val segmentsSaved: Int,
    val segmentsDone: Int,
    val failedSegments: List<Int>,
    val skippedSegments: List<Int>,
    val missingRanges: List<TimeRange>,
    val draftId: String?,
    val quotaResetsAt: String?,
    val detail: String,
)

data class DraftCardUi(
    val draftId: String,
    val recordingId: String,
    val conclusion: String,
    val pendingOpen: Int,
    val pendingAnswered: Int,
    val todoOpen: Int,
    val letterCount: Int,
    val items: List<DraftItem>,
    val readAt: String?,
    val state: String,
)

data class DraftUi(
    val draft: Draft,
    val pending: List<PendingQuestion>,
    val localAnswers: Map<String, String>,
    val todos: List<TodoCard>,
    val letters: List<Letter>,
    val suggestions: List<Suggestion>,
    val humanFields: Map<String, Set<String>>,
    val pendingEntities: Set<String>,
    /**
     * pendingId → 可確認的陳述（A）。沒有可確認的陳述時查不到（等於 null），
     * 畫面不要自己從 reason、問句或摘要字面推那句話。
     */
    val confirmableStatements: Map<String, String> = emptyMap(),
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
)

data class TranscriptUi(
    val recordingId: String,
    val lines: List<TranscriptLineUi>,
    val missingRanges: List<TimeRange>,
    val audioExpiresAtMs: Long,
    val transcriptExpiresAtMs: Long,
    val audioRemoved: Boolean,
    val terms: List<com.toptomcruise.missy.v2.RememberedTerm>,
)

data class SourcePanelUi(
    val availability: SourceAvailability,
    val excerpt: String,
    val expiresAtMs: Long?,
    val audioPath: String?,
)

data class ConsentUi(
    val acceptedVersion: Int,
    val requiredVersion: Int,
    val requiresAcceptance: Boolean,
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
