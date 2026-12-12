package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySnackbar
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.delay

data class TermEditState(
    val base: String,
    val replacement: String,
    val line: Int,
    val occurrence: Int = 0,
    val all: Boolean = true,
    val remember: Boolean = false,
    val fromLine: Boolean = false,
    val editedAfter: String? = null,
)

class DraftSession(ui: T1Ui) {
    val state = ui.stateId
    var tab by mutableStateOf(
        when {
            ui.stateId == T1StateId.D13 || ui.stateId == T1StateId.D13F || ui.stateId == T1StateId.D13N -> DraftTab.Meddic
            ui.stateId in setOf(T1StateId.D5, T1StateId.D5H, T1StateId.D5L, T1StateId.D5O, T1StateId.D5Q, T1StateId.D5R, T1StateId.D5A, T1StateId.D5M, T1StateId.D5X, T1StateId.D6) -> DraftTab.Todo
            ui.stateId in setOf(T1StateId.D7, T1StateId.D7G, T1StateId.D7E, T1StateId.D7A, T1StateId.D7L, T1StateId.D8, T1StateId.D9, T1StateId.D10, T1StateId.D7R, T1StateId.D14, T1StateId.D15, T1StateId.D16, T1StateId.D17, T1StateId.D18) -> DraftTab.Mail
            ui.stateId in setOf(T1StateId.D11, T1StateId.D11T, T1StateId.D11G, T1StateId.D11W, T1StateId.D11A, T1StateId.D11V, T1StateId.D11F, T1StateId.D11E, T1StateId.D11S, T1StateId.D11N, T1StateId.D11P, T1StateId.D11Q, T1StateId.D11D) -> DraftTab.Transcript
            else -> ui.tab
        },
    )
    var fillOpen by mutableStateOf<String?>(
        when (ui.stateId) {
            T1StateId.D3 -> "q1"
            T1StateId.D3E -> "q1"
            T1StateId.D13F -> "q2"
            else -> null
        },
    )
    var fillText by mutableStateOf(
        if (ui.stateId == T1StateId.D3E) {
            ui.draft?.pending?.firstOrNull { it.id == "q1" }?.localAnswer.orEmpty()
        } else {
            ""
        },
    )
    var sheet by mutableStateOf<SheetKind?>(
        when (ui.stateId) {
            T1StateId.D4 -> SheetKind.Partial
            T1StateId.D5M -> SheetKind.More
            T1StateId.D11V, T1StateId.D11F, T1StateId.D11E -> SheetKind.Vocab
            T1StateId.D11S, T1StateId.D11N -> SheetKind.Speaker
            T1StateId.E1, T1StateId.E1P, T1StateId.E1F, T1StateId.E2, T1StateId.E3, T1StateId.E4 -> SheetKind.Source
            else -> ui.sheet?.kind
        },
    )
    var moreKind by mutableStateOf(if (ui.stateId == T1StateId.D5M) "todo" else null)
    var moreId by mutableStateOf(if (ui.stateId == T1StateId.D5M) ui.draft?.todos?.firstOrNull()?.id else null)
    var sendStage by mutableStateOf(
        when (ui.stateId) {
            T1StateId.D14 -> SendStage.Review
            T1StateId.D15 -> SendStage.Sending
            T1StateId.D16 -> SendStage.Sent
            T1StateId.D17 -> SendStage.Hold
            else -> ui.sendStage
        },
    )
    var receiptOpen by mutableStateOf(false)
    var mailMode by mutableStateOf(if (ui.stateId == T1StateId.D7L) MailMode.Line else ui.mailMode)
    var edit by mutableStateOf<LetterFieldUi?>(
        when (ui.stateId) {
            T1StateId.D7E -> LetterFieldUi.Subject
            T1StateId.D8, T1StateId.D10 -> LetterFieldUi.Body
            else -> null
        },
    )
    var bodyDraft by mutableStateOf<String?>(null)
    var subjectDraft by mutableStateOf(ui.draft?.letters?.firstOrNull()?.subject.orEmpty())
    var toDraft by mutableStateOf(
        ui.draft?.letters?.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }?.to?.joinToString(", ") { recipientLabel(it) }.orEmpty(),
    )
    var newSuggestion by mutableStateOf(ui.stateId == T1StateId.D10)
    var suggestion by mutableStateOf<SuggestionView?>(
        if (ui.stateId == T1StateId.D7R) ui.draft?.suggestions?.firstOrNull() else null,
    )
    var rewriting by mutableStateOf<String?>(null)
    var lineEdit by mutableStateOf<Int?>(if (ui.stateId == T1StateId.D11T) 0 else null)
    var lineDraft by mutableStateOf(if (ui.stateId == T1StateId.D11T) ui.transcript?.lines?.firstOrNull()?.text.orEmpty() else "")
    var term by mutableStateOf(
        when (ui.stateId) {
            T1StateId.D11G -> TermEditState("度度", "肚肚", 0, all = true, fromLine = true)
            T1StateId.D11W -> TermEditState("九一APP", "", 0)
            else -> null
        },
    )
    var vocabEdit by mutableStateOf<Int?>(if (ui.stateId == T1StateId.D11E) 0 else null)
    var vocabDraft by mutableStateOf<TermView?>(
        if (ui.stateId == T1StateId.D11E) ui.transcript?.terms?.firstOrNull() else null,
    )
    var vocabBase by mutableStateOf(if (ui.stateId == T1StateId.D11F) "吳寧良" else "")
    var vocabGood by mutableStateOf(if (ui.stateId == T1StateId.D11F) "無印良品" else "")
    var vocabFound by mutableStateOf(if (ui.stateId == T1StateId.D11F) "吳寧良" else "")
    var vocabRemember by mutableStateOf(false)
    var spkLine by mutableStateOf<Int?>(
        when (ui.stateId) {
            T1StateId.D11S -> 3
            T1StateId.D11N -> 0
            else -> null
        },
    )
    var spkRename by mutableStateOf(ui.stateId == T1StateId.D11N)
    var renameDraft by mutableStateOf("")
    var source by mutableStateOf<SourceView?>(
        if (ui.stateId in setOf(T1StateId.E1, T1StateId.E1P, T1StateId.E1F, T1StateId.E2, T1StateId.E3, T1StateId.E4)) {
            val line = ui.transcript?.lines?.firstOrNull()
            SourceView(
                availability = when (ui.stateId) {
                    T1StateId.E1, T1StateId.E1P, T1StateId.E1F -> SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO
                    T1StateId.E2 -> SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED
                    T1StateId.E3 -> SourceAvailability.SOURCE_AVAILABILITY_TRANSCRIPT_EXPIRED
                    else -> SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE
                },
                timecode = line?.timecode ?: "04:12",
                text = line?.text.orEmpty(),
                excerpt = "總部只看 POS 匯出格式對不對得上",
                title = ui.draft?.title.orEmpty(),
                dateLabel = ui.draft?.dateLabel,
                audioUntilLabel = ui.draft?.audioUntilLabel,
                transcriptUntilLabel = ui.draft?.transcriptUntilLabel,
                audioPath = null,
                speakerName = line?.speakerName?.takeIf { it.isNotBlank() },
            )
        } else {
            null
        },
    )
    var notice by mutableStateOf<NoticeView?>(
        when (ui.stateId) {
            T1StateId.D5L -> NoticeView("已移到稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}12月14日（一）09:00 再出現", UndoView("demo-later", "已移到稍後"))
            T1StateId.D6 -> NoticeView(
                "已移除這張待辦卡",
                UndoView("demo-remove", "已移除這張待辦卡"),
                reasons = listOf("已私下處理", "時機太早", "以後別推這類"),
            )
            T1StateId.D11A -> NoticeView(
                "已改 3 處「九一APP」→「91APP」",
                UndoView("demo-term", "已改 3 處「九一APP」→「91APP」"),
            )
            T1StateId.D11P -> NoticeView(
                "已把這 3 段改成講者 2",
                UndoView("demo-speaker", "已把這 3 段改成講者 2"),
            )
            T1StateId.D11Q -> NoticeView(
                "已把「講者 2」改名，全場 7 段一起改",
                UndoView("demo-rename", "已改名"),
            )
            T1StateId.D11D -> NoticeView(
                "已拆成兩段；兩段可以各自改講者",
                UndoView("demo-split", "已拆成兩段"),
            )
            else -> null
        },
    )
    var localUndo: (() -> Unit)? = null
    var undoReasons by mutableStateOf(emptyList<String>())
    var stamp by mutableStateOf<String?>(if (ui.stateId == T1StateId.D5X) ui.draft?.todos?.firstOrNull()?.id else null)
    var half by mutableStateOf(ui.stateId == T1StateId.D5H)
    var other by mutableStateOf<String?>(
        when (ui.stateId) {
            T1StateId.D5O, T1StateId.D5R -> ui.draft?.todos?.getOrNull(1)?.id
            else -> null
        },
    )
    var otherText by mutableStateOf(
        when (ui.stateId) {
            T1StateId.D5O -> "等他們資訊部回覆後再排"
            T1StateId.D5R -> "提前到這週五"
            else -> ""
        },
    )
    /** 待辦回覆送出後先留著原文；被拒絕時放回輸入框，資料層有 replyText 就以它為準。 */
    var replyDraft by mutableStateOf<Map<String, String>>(emptyMap())
    var todoExpanded by mutableStateOf<Set<String>>(emptySet())
    var meetingStarted by mutableStateOf(false)

    fun commitBody(actions: T1Actions, letter: LetterView?) {
        if (edit == LetterFieldUi.Body && bodyDraft != null && letter != null) {
            actions.editLetter(letter.id, LetterField.LETTER_FIELD_BODY, bodyDraft.orEmpty())
        }
        edit = null
        bodyDraft = null
    }
}

@Composable
fun DraftScreen(ui: T1Ui, actions: T1Actions) {
    val draft = ui.draft ?: return
    val transcript = ui.transcript ?: draft.transcript
    val session = remember(ui.stateId, draft.draftId) { DraftSession(ui) }
    LaunchedEffect(ui.sendStage) { if (ui.sendStage != null) session.sendStage = ui.sendStage }
    LaunchedEffect(ui.tab) { session.tab = ui.tab }
    LaunchedEffect(ui.mailMode) { session.mailMode = ui.mailMode }
    LaunchedEffect(ui.notice) {
        if (ui.notice != null) {
            session.localUndo = null
            session.notice = ui.notice
        }
    }
    LaunchedEffect(session.notice) {
        val current = session.notice
        if (current != null) {
            delay(MissySnackbarTimingUi.UNDO_MILLIS)
            if (session.notice === current) {
                session.notice = null
                session.localUndo = null
                session.undoReasons = emptyList()
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "會後草稿",
                recording = ui.home.recording != null,
                onBack = actions::backHome,
                sub = true,
            )
            if (!ui.sync.online) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x4),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Chip("離線", MissyColors.raised, MissyColors.textPrimary, outlined = true)
                }
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(bottom = 112.dp),
            ) {
                DraftHeader(draft, onPartial = { session.sheet = SheetKind.Partial })
                if (draft.pending.isNotEmpty()) {
                    PendingStrip(draft, session)
                }
                DraftTabs(draft, session, actions)
                TabContent(ui, draft, transcript, session, actions)
            }
        }
        DraftSheets(ui, draft, transcript, session, actions)
        session.notice?.let { notice ->
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = MissySpacing.x12, vertical = 92.dp)) {
                NoticeBar(
                    notice = notice,
                    onUndo = {
                        notice.undo?.let { undo ->
                            if (session.localUndo != null) session.localUndo?.invoke() else actions.undo(undo.clientMutationId)
                        }
                        session.notice = null
                        session.undoReasons = emptyList()
                    },
                    onReason = { reason ->
                        session.undoReasons = session.undoReasons + reason
                        session.notice = session.notice?.copy(reasons = emptyList())
                        actions.notice("已記下原因：$reason")
                    },
                )
            }
        }
    }
}

@Composable
fun NoticeBar(notice: NoticeView, onUndo: () -> Unit, onReason: (String) -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        if (notice.reasons.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
                notice.reasons.forEach { reason ->
                    SmallPillButton(reason, onClick = { onReason(reason) })
                }
            }
        }
        MissySnackbar(
            message = notice.message,
            actionLabel = notice.undo?.let { "復原" },
            onAction = onUndo,
        )
    }
}

private object MissySnackbarTimingUi {
    const val UNDO_MILLIS = 4_000L
}

@Composable
private fun DraftHeader(draft: DraftView, onPartial: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = MissySpacing.x4, bottom = MissySpacing.x8),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        BrandMonogram(draft.brandMonogram, 40)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            T1Text(draft.title, MissyType.titleEntity)
            Meta(metaLine(listOf(draft.dateLabel, draft.durationLabel)))
            if (draft.skipped) {
                SmallPillButton("部分內容 ›", onClick = onPartial)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Icon(Icons.Rounded.DateRange, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(18.dp))
                Meta(draft.audioUntilLabel?.let { "原音保留到 $it" } ?: "原音保留在手機")
            }
        }
    }
}

@Composable
private fun PendingStrip(draft: DraftView, session: DraftSession) {
    val total = draft.pending.size
    val syncedDone = draft.pending.count {
        it.status != PendingStatus.PENDING_STATUS_OPEN &&
            (draft.pendingSync[it.id]?.state ?: MutationSyncStateUi.SYNCED) == MutationSyncStateUi.SYNCED
    }
    val done = syncedDone == total
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMin))
            .background(if (done) MissyColors.doneTint else MissyColors.highlighterTint)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text(
            if (done) "待查都補好了${NO_BREAK_SPACE}·${NO_BREAK_SPACE}$syncedDone／$total" else "待查${NO_BREAK_SPACE}·${NO_BREAK_SPACE}已補 $syncedDone／$total",
            MissyType.label,
            if (done) MissyColors.done else MissyColors.highlighterText,
            Modifier.weight(1f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            draft.pending.forEach { pending ->
                val isDone = pending.status != PendingStatus.PENDING_STATUS_OPEN &&
                    (draft.pendingSync[pending.id]?.state ?: MutationSyncStateUi.SYNCED) == MutationSyncStateUi.SYNCED
                Box(
                    modifier = Modifier
                        .size(width = MissySizes.minTouch, height = MissySizes.minTouch)
                        .clickable(
                            enabled = session.fillOpen != pending.id,
                            role = Role.Button,
                        ) {
                            session.fillOpen = pending.id
                            session.tab = if (draft.summary.points.any { it.pendingId == pending.id }) DraftTab.Summary else DraftTab.Meddic
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(0.6f)
                            .height(8.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(if (isDone) MissyColors.textPrimary else MissyColors.highlighter)
                            .then(
                                if (isDone) Modifier else Modifier.border(
                                    MissyBorders.emphasis,
                                    MissyColors.highlighterText.copy(alpha = 0.6f),
                                    RoundedCornerShape(percent = 50),
                                ),
                            ),
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(MissySpacing.x12))
}

@Composable
private fun DraftTabs(draft: DraftView, session: DraftSession, actions: T1Actions) {
    val openTodos = draft.todos.count {
        it.state != TodoState.TODO_STATE_ADDED &&
            it.state != TodoState.TODO_STATE_DISMISSED &&
            it.state != TodoState.TODO_STATE_SNOOZED &&
            it.state != TodoState.TODO_STATE_DONE
    }
    val tabs = listOf(
        DraftTab.Summary to "摘要",
        DraftTab.Meddic to "MEDDIC",
        DraftTab.Todo to "待辦 $openTodos",
        DraftTab.Mail to "信稿",
        DraftTab.Transcript to "逐字稿",
    )
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(bottom = MissySpacing.x8),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        verticalAlignment = Alignment.Bottom,
    ) {
        tabs.forEach { (tab, label) ->
            Column(
                modifier = Modifier
                    .heightIn(min = MissySizes.minTouch)
                    .clickable(role = Role.Tab) {
                        session.commitBody(actions, draft.letters.firstOrNull())
                        session.tab = tab
                        session.fillOpen = null
                        actions.setDraftTab(tab)
                    }
                    .padding(horizontal = MissySpacing.x12),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                T1Text(
                    label,
                    if (session.tab == tab) MissyType.label else MissyType.meta,
                    if (session.tab == tab) MissyColors.textPrimary else MissyColors.textSecondary,
                    Modifier.padding(vertical = MissySpacing.x12),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(if (session.tab == tab) MissyColors.textPrimary else Color.Transparent),
                )
            }
        }
    }
}

@Composable
private fun TabContent(
    ui: T1Ui,
    draft: DraftView,
    transcript: TranscriptView?,
    session: DraftSession,
    actions: T1Actions,
) {
    val tabs = DraftTab.entries
    Box(
        Modifier
            .fillMaxWidth()
            .pointerInput(session.tab) {
                var total = 0f
                detectHorizontalDragGestures(
                    onDragEnd = {
                        val index = tabs.indexOf(session.tab)
                        val next = if (total < -80f) index + 1 else if (total > 80f) index - 1 else index
                        if (next in tabs.indices && next != index) {
                            session.commitBody(actions, draft.letters.firstOrNull())
                            session.tab = tabs[next]
                            actions.setDraftTab(tabs[next])
                        }
                        total = 0f
                    },
                    onHorizontalDrag = { _, delta -> total += delta },
                )
            },
    ) {
        Column(Modifier.fillMaxWidth()) {
            when (session.tab) {
                DraftTab.Summary -> SummaryTab(ui, draft, session, actions)
                DraftTab.Meddic -> MeddicTab(ui, draft, session, actions)
                DraftTab.Todo -> TodoTab(ui, draft, session, actions)
                DraftTab.Mail -> MailTab(ui, draft, session, actions)
                DraftTab.Transcript -> TranscriptTab(ui, draft, transcript, session, actions)
            }
        }
    }
}

@Composable
private fun SummaryTab(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {    if (draft.handled) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = MissySpacing.x16)
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.doneTint)
                .padding(MissySpacing.x16),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            DoneChip("已處理")
            RowText("這場都處理好了")
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.hero))
            .background(MissyColors.textPrimary)
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x20),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("結論", MissyType.micro, MissyColors.textInverse.copy(alpha = 0.72f))
        T1Text(draft.summary.conclusion, MissyType.titleCard, MissyColors.textInverse)
    }
    Spacer(Modifier.height(MissySpacing.x16))
    val facets = draft.framework.facets
    val covered = facets.count { facet ->
        when {
            facet.pendingId != null -> draft.pending.firstOrNull { it.id == facet.pendingId }?.status != PendingStatus.PENDING_STATUS_OPEN
            else -> facet.status != FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .clickable(role = Role.Button) { session.tab = DraftTab.Meddic }
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .padding(MissySpacing.cardPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text(draft.framework.name, MissyType.titleRow)
        Box(Modifier.width(120.dp)) {
            EvidenceBar(
                segments = facets.map { facetTone(it, draft) },
            )
        }
        T1Text("$covered／${facets.size} 有依據", MissyType.label, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
    SectionLabel("重點")
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x8),
    ) {
        draft.summary.points.forEach { point ->
            if (point.text.isBlank() && point.pendingId == null && point.timecode == null) return@forEach
            Column(Modifier.padding(vertical = MissySpacing.x4)) {
                if (point.text.isNotBlank()) Body(point.text)
                point.pendingId?.let { pendingId ->
                    val pending = draft.pending.firstOrNull { it.id == pendingId }
                    if (pending != null) {
                        PendingBlock(pending, point.text, ui, session, actions, "sum")
                    }
                }
                point.timecode?.let { TimecodeChip(it) { openSource(point.sourceRef, it, point.text, draft, session, actions) } }
            }
        }
    }
    draft.summary.suggestion?.let { suggestion ->
        Spacer(Modifier.height(MissySpacing.x16))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text("Missy 建議", MissyType.micro)
            Body(suggestion)
        }
    }
}

private fun facetTone(facet: FacetView, draft: DraftView): EvidenceTone = when {
    facet.pendingId != null -> {
        val pending = draft.pending.firstOrNull { it.id == facet.pendingId }
        if (pending != null && pending.status != PendingStatus.PENDING_STATUS_OPEN) {
            if (pending.status == PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN) EvidenceTone.Gap else EvidenceTone.Manual
        } else {
            EvidenceTone.Pending
        }
    }
    facet.note.isNotEmpty() || facet.status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_USER -> EvidenceTone.Manual
    facet.status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING -> EvidenceTone.Pending
    facet.status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED -> EvidenceTone.Gap
    else -> EvidenceTone.Pen
}

@Composable
private fun MeddicTab(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    val facets = draft.framework.facets
    val covered = facets.count { facet ->
        when {
            facet.pendingId != null -> draft.pending.firstOrNull { it.id == facet.pendingId }?.status != PendingStatus.PENDING_STATUS_OPEN
            else -> facet.status != FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        T1Text("框架", MissyType.label)
        Chip(draft.framework.name, MissyColors.sunken, MissyColors.textPrimary)
        T1Text("$covered／${facets.size} 有依據", MissyType.label)
    }
    Spacer(Modifier.height(MissySpacing.x8))
    EvidenceBar(
        segments = facets.map { facetTone(it, draft) },
        full = true,
        onSegment = { index ->
            val facet = facets[index]
            if (facet.pendingId != null) {
                session.tab = DraftTab.Meddic
                session.fillOpen = facet.pendingId
            }
        },
        enabledIndices = facets.indices
            .filter { facets[it].pendingId != null && facets[it].pendingId != session.fillOpen }
            .toSet(),
    )
    Spacer(Modifier.height(MissySpacing.x12))
    facets.forEachIndexed { index, facet ->
        val pendingId = facet.pendingId
        val pending = pendingId?.let { id -> draft.pending.firstOrNull { it.id == id } }
        val canAnswer = pending?.status == PendingStatus.PENDING_STATUS_OPEN
        val statement = pendingId?.takeIf { canAnswer }?.let { draft.confirmableStatements[it] }
        val rightLabel = when {
            statement != null -> "確認無誤"
            pendingId != null && canAnswer -> "補答"
            else -> null
        }
        val onRight: (() -> Unit)? = when {
            statement != null && pendingId != null -> {
                {
                    actions.confirmPending(pendingId)
                    session.fillOpen = null
                }
            }
            pendingId != null && canAnswer -> {
                {
                    session.tab = DraftTab.Meddic
                    session.fillOpen = pendingId
                }
            }
            else -> null
        }
        SwipeCard(
            rightLabel = rightLabel,
            leftLabel = null,
            onRight = onRight,
            onLeft = null,
            onLongPress = {
                session.moreKind = "facet"
                session.moreId = facet.key + ":" + index
                session.sheet = SheetKind.More
            },
            modifier = Modifier.padding(bottom = MissySpacing.x12),
            corner = MissyRadii.row,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .background(MissyColors.raised)
                    .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                    .padding(MissySpacing.x12),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    T1Text(facet.key.take(1), MissyType.titleCard, MissyColors.textPrimary)
                    T1Text(facet.label, MissyType.label, modifier = Modifier.weight(1f))
                    if (facet.status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED) {
                        Chip("已確認", MissyColors.sunken, MissyColors.textPrimary)
                    }
                    T1MoreIcon(onClick = {
                        session.moreKind = "facet"
                        session.moreId = facet.key + ":" + index
                        session.sheet = SheetKind.More
                    })
                }
                if (facet.point.isNotBlank()) Body(facet.point)
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    facet.timecodes.forEachIndexed { index, stamp ->
                        TimecodeChip(stamp) { openSource(facet.sourceRefs.getOrNull(index), stamp, facet.point, draft, session, actions) }
                    }
                }
                if (statement != null && statement.trim() != facet.point.trim()) {
                    ConfirmSentenceBlock(statement)
                }
                if (pendingId != null) {
                    val pending = draft.pending.firstOrNull { it.id == pendingId }
                    if (pending != null) PendingBlock(pending, facet.point, ui, session, actions, "med")
                }
            }
        }
    }
}

@Composable
fun PendingBlock(
    pending: PendingView,
    sentence: String,
    ui: T1Ui,
    session: DraftSession,
    actions: T1Actions,
    where: String,
    compact: Boolean = false,
) {
    val sync = ui.draft?.pendingSync?.get(pending.id) ?: MutationSyncView.Synced
    val statement = ui.draft?.confirmableStatements?.get(pending.id)
    val online = ui.sync.online
    val open = pending.status == PendingStatus.PENDING_STATUS_OPEN
    if (session.fillOpen == pending.id) {
        PendingFillBox(pending, statement, sync, session, actions, online, ui.draft)
        return
    }
    if (!open) {
        val how = when (pending.status) {
            PendingStatus.PENDING_STATUS_ANSWERED -> if (pending.localAnswer.isNotEmpty()) "text" else "confirm"
            PendingStatus.PENDING_STATUS_NOT_DISCUSSED -> "none"
            else -> "skip"
        }
        val answered = sync.state == MutationSyncStateUi.SYNCED
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = MissySpacing.x8)
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            if (answered) {
                Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    val chips = when (how) {
                        "skip" -> listOf("不再問" to (MissyColors.sunken to MissyColors.textPrimary))
                        "none" -> listOf("這場沒談到" to (MissyColors.sunken to MissyColors.textPrimary))
                        else -> listOf(
                            "已補" to (MissyColors.doneTint to MissyColors.done),
                            "你補的" to (MissyColors.textPrimary to MissyColors.textInverse),
                        )
                    }
                    chips.forEach { (label, colors) -> Chip(label, colors.first, colors.second) }
                }
            }
            when (how) {
                "text" -> {
                    T1Text("你補的：${pending.localAnswer}", MissyType.meta, MissyColors.textPrimary)
                    if (!answered) MutationSyncBlock(sync, actions, online = online)
                }
                "confirm" -> {
                    T1Text(if (answered) "你確認這句沒問題" else "你確認的句子", MissyType.meta, MissyColors.textPrimary)
                    statement?.let { Body(it) }
                    if (!answered) MutationSyncBlock(sync, actions, online = online)
                }
                "none" -> {
                    T1Text("你說這場沒談到", MissyType.meta, MissyColors.textPrimary)
                    T1Text("這一場沒談到，不會記成品牌事實", MissyType.meta)
                    if (!answered) MutationSyncBlock(sync, actions, online = online)
                }
                else -> {
                    T1Text("你說這題不重要", MissyType.meta, MissyColors.textPrimary)
                    T1Text("之後不再問這題", MissyType.meta)
                    if (!answered) MutationSyncBlock(sync, actions, online = online)
                }
            }
            if (answered) {
                T1Text(
                    when (how) {
                        "skip" -> "之後不再問這題"
                        "none" -> "只存在這一場的紀錄裡"
                        else -> "已存成這場會議的資料，之後可以引用"
                    },
                    MissyType.meta,
                )
            }
            if (sync.state != MutationSyncStateUi.REJECTED) {
                SmallPillButton("改這筆", onClick = {
                    session.fillOpen = pending.id
                    session.fillText = pending.localAnswer
                })
            }
        }
        return
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x8)
            .clip(RoundedCornerShape(MissyRadii.compactMin))
            .clickable(role = Role.Button) { session.fillOpen = pending.id }
            .background(MissyColors.highlighterTint)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8), verticalAlignment = Alignment.CenterVertically) {
            Chip("待查", MissyColors.raised, MissyColors.textPrimary)
            T1Text("點這裡補", MissyType.label, MissyColors.highlighterText)
        }
        T1Text(pending.reason, MissyType.meta, MissyColors.textPrimary)
        MutationSyncBlock(sync, actions, online = online)
    }
}

@Composable
private fun PendingFillBox(
    pending: PendingView,
    statement: String?,
    sync: MutationSyncView,
    session: DraftSession,
    actions: T1Actions,
    online: Boolean,
    draft: DraftView?,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x8)
            .clip(RoundedCornerShape(MissyRadii.card))
            .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PendingChip()
            Spacer(Modifier.weight(1f))
            T1IconButton("收合", { session.fillOpen = null }) {
                Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
            }
        }
        T1Text(pending.reason, MissyType.meta, MissyColors.textPrimary)
        T1Text(pending.quote.ifEmpty { pending.sentence }, MissyType.body, MissyColors.pen)
        pending.timecode?.let { timecode ->
            TimecodeChip(timecode) {
                openSource(
                    pending.sourceRef,
                    timecode,
                    pending.quote.ifEmpty { pending.sentence },
                    draft,
                    session,
                    actions,
                )
            }
        }
        statement?.let { ConfirmSentenceBlock(it) }
        MutationSyncBlock(sync, actions, online = online)
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            val options = buildList {
                if (statement != null) add("確認無誤")
                add("改成我知道的")
                add("這場沒談到")
                add("不用再問")
            }
            options.forEach { option ->
                SmallPillButton(option, onClick = {
                    when (option) {
                        "確認無誤" -> {
                            if (actions.confirmPending(pending.id) != null) {
                                session.fillText = ""
                                session.fillOpen = null
                            }
                        }
                        "改成我知道的" -> session.fillText = pending.sentence
                        "這場沒談到" -> {
                            if (actions.answerPending(pending.id, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED, "") != null) {
                                session.fillOpen = null
                            }
                        }
                        else -> {
                            val id = actions.answerPending(pending.id, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")
                            if (id != null) {
                                session.notice = NoticeView(
                                    "之後不再問這題",
                                    UndoView(id, "之後不再問這題"),
                                )
                                session.fillOpen = null
                            }
                        }
                    }
                })
            }
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Input(
                value = session.fillText,
                onValueChange = { session.fillText = it },
                placeholder = "直接打你知道的",
                maxLines = 5,
                modifier = Modifier.weight(1f),
            )
            val enabled = session.fillText.isNotBlank()
            Box(
                Modifier
                    .size(MissySizes.minTouch)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(if (enabled) MissyColors.textPrimary else MissyColors.sunken)
                    .clickable(enabled = enabled, role = Role.Button) {
                        val id = actions.answerPending(pending.id, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, session.fillText.trim())
                        if (id != null) {
                            session.fillText = ""
                            session.fillOpen = null
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                T1Text("送出", MissyType.micro, if (enabled) MissyColors.textInverse else MissyColors.textSecondary)
            }
        }
    }
}

@Composable
private fun DraftSheets(
    ui: T1Ui,
    draft: DraftView,
    transcript: TranscriptView?,
    session: DraftSession,
    actions: T1Actions,
) {
    when (session.sheet) {
        SheetKind.Partial -> {
            MissyBottomSheet(title = "部分內容", onDismissRequest = { session.sheet = null }) {
                val range = draft.transcript?.missingRanges?.firstOrNull() ?: transcript?.missingRanges?.firstOrNull()
                Body(
                    if (range != null) {
                        "第 ${T1Format.range(range.startMs, range.endMs)} 沒有轉成逐字稿，摘要和待辦沒有用到這段。"
                    } else {
                        "有段落沒有轉成逐字稿，摘要和待辦沒有用到那段。"
                    },
                )
                Meta(draft.audioUntilLabel?.let { "這段的聲音還在手機裡，保留到 $it。" } ?: "這段的聲音還在手機裡。")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    PrimaryPillButton("重新轉這段", onClick = {
                        session.sheet = null
                        actions.retryProcessing(draft.recordingId)
                    })
                }
            }
        }
        SheetKind.More -> MoreSheet(ui, draft, session, actions)
        SheetKind.Vocab -> VocabSheet(draft, transcript, session, actions)
        SheetKind.Speaker -> SpeakerSheet(ui, draft, transcript, session, actions)
        SheetKind.Source -> SourceSheet(ui, session, actions)
        else -> Unit
    }
    if (session.sendStage == SendStage.Review || session.sendStage == SendStage.Sending) {
        val stage = session.sendStage ?: SendStage.Review
        val letter = draft.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
        if (letter != null) {
            ReviewSheet(
                letter = letter,
                stage = stage,
                revision = letter.revision,
                onDismiss = { session.sendStage = null },
                onConfirm = { actions.confirmSend() },
            )
        }
    }
}

@Composable
private fun MoreSheet(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    val kind = session.moreKind
    MissyBottomSheet(title = "更多動作", onDismissRequest = { session.sheet = null }) {
        when (kind) {
            "todo" -> {
                val todo = draft.todos.firstOrNull { it.id == session.moreId } ?: draft.todos.firstOrNull()
                if (todo != null) {
                    MoreRow("移除這張待辦卡") {
                        session.sheet = null
                        val id = actions.todo(todo.id, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REMOVE)
                        session.notice = NoticeView(
                            "已移除這張待辦卡",
                            id?.let { UndoView(it, "已移除這張待辦卡") },
                            reasons = listOf("已私下處理", "時機太早", "以後別推這類"),
                        )
                    }
                    MoreRow("看原話") {
                        session.sheet = null
                        val timecode = todo.timecode
                        if (timecode != null) {
                            openSource(todo.sourceRef, timecode, todo.quote, draft, session, actions)
                        } else {
                            session.todoExpanded = session.todoExpanded + todo.id
                        }
                    }
                }
            }
            "mail" -> {
                MoreRow("複製全文") {
                    session.sheet = null
                    actions.copyToClipboard(draft.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }?.let { fullLetterText(it) }.orEmpty())
                    actions.notice("已複製信稿全文")
                }
            }
            "facet" -> {
                val index = session.moreId?.substringAfterLast(":")?.toIntOrNull() ?: 0
                val facet = draft.framework.facets.getOrNull(index)
                val pendingId = facet?.pendingId
                val canAnswer = pendingId?.let { id -> draft.pending.firstOrNull { it.id == id }?.status == PendingStatus.PENDING_STATUS_OPEN } == true
                val statement = pendingId?.takeIf { canAnswer }?.let { draft.confirmableStatements[it] }
                if (statement != null) ConfirmSentenceBlock(statement)
                if (statement != null && pendingId != null) {
                    MoreRow("確認無誤") {
                        session.sheet = null
                        actions.confirmPending(pendingId)
                    }
                } else if (pendingId != null) {
                    MoreRow("補答") {
                        session.sheet = null
                        session.fillOpen = pendingId
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreRow(label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(label, MissyType.titleRow, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

@Composable
internal fun SourceSheet(ui: T1Ui, session: DraftSession, actions: T1Actions) {
    val source = session.source ?: return
    val playback = ui.playback?.takeIf { it.timecode == source.timecode }
    val playing = playback?.playing == true
    DisposableEffect(Unit) {
        onDispose { actions.stopAudio() }
    }
    MissyBottomSheet(title = "來源${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${source.timecode}", onDismissRequest = { session.sheet = null }) {
        Meta(metaLine(listOf(source.dateLabel, source.title)))
        when (source.availability) {
            SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO -> {
                T1Text("「${source.text}」", MissyType.body, MissyColors.pen)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.penTint)
                        .padding(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    SmallPillButton(if (playing) "停止" else "播放", onClick = {
                        if (playing) {
                            actions.stopAudio()
                        } else {
                            actions.playAudio(source.audioPath, source.timecode, source.audioStartMs, source.audioEndMs)
                        }
                    })
                    val duration = playback?.durationMs?.takeIf { it > 0 }
                        ?: (source.audioEndMs - source.audioStartMs).coerceAtLeast(1)
                    val fraction = (playback?.positionMs ?: 0L).toFloat().div(duration.toFloat()).coerceIn(0f, 1f)
                    Box(
                        Modifier
                            .weight(1f)
                            .height(6.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(MissyColors.pen.copy(alpha = 0.25f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .height(6.dp)
                                .clip(RoundedCornerShape(percent = 50))
                                .background(MissyColors.pen),
                        )
                    }
                    T1Text(source.timecode, MissyType.micro, MissyColors.pen)
                }
                playback?.error?.let { error ->
                    T1Text(error, MissyType.meta, MissyColors.highlighterText)
                }
                Meta(source.speakerName?.let { "這句是 $it 說的" } ?: "逐字稿中有這句話，無法辨識發言者")
                Meta(source.audioUntilLabel?.let { "原音保留到 $it，之後只留逐字稿" } ?: "原音保留在手機")
            }
            SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED -> {
                T1Text("「${source.text}」", MissyType.body, MissyColors.pen)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.sunken)
                        .padding(MissySpacing.x12),
                ) {
                    Body(source.audioUntilLabel?.let { "原音已在 $it 自動清除，逐字稿保留到 ${source.transcriptUntilLabel}。" } ?: "原音已自動清除，逐字稿還在。")
                }
            }
            SourceAvailability.SOURCE_AVAILABILITY_TRANSCRIPT_EXPIRED -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.sunken)
                        .padding(MissySpacing.x12),
                ) {
                    Body(source.transcriptUntilLabel?.let { "這段原話已在 $it 隨逐字稿自動清除，摘要與待辦會保留。" } ?: "這段原話已隨逐字稿自動清除，摘要與待辦會保留。")
                }
            }
            else -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(MissyRadii.compactMin))
                        .background(MissyColors.sunken)
                        .padding(MissySpacing.x12),
                ) {
                    Body("原始音檔僅存於原錄音裝置，此處保留當時摘錄紀錄")
                }
                Meta("當時摘錄：${source.excerpt}")
            }
        }
    }
}

/**
 * 處理頁「看逐字稿」的獨立畫面：只靠 recordingId 載入這一場逐字稿，
 * 沒有草稿也能改字、改講者與記住詞；不借用任何其他場次的草稿。
 */
@Composable
fun TranscriptOnlyScreen(ui: T1Ui, actions: T1Actions) {
    val transcript = ui.transcript
    val session = remember(ui.transcript?.recordingId) {
        DraftSession(ui.copy(draft = null, transcript = transcript, stateId = null, tab = DraftTab.Transcript))
    }
    LaunchedEffect(ui.notice) {
        if (ui.notice != null) {
            session.localUndo = null
            session.notice = ui.notice
        }
    }
    LaunchedEffect(session.notice) {
        val current = session.notice
        if (current != null) {
            delay(MissySnackbarTimingUi.UNDO_MILLIS)
            if (session.notice === current) {
                session.notice = null
                session.localUndo = null
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "逐字稿", recording = false, onBack = actions::backHome, sub = true)
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(bottom = 112.dp),
            ) {
                TranscriptTab(ui, draft = null, transcript = transcript, session, actions)
            }
        }
        when (session.sheet) {
            SheetKind.Vocab -> VocabSheet(null, transcript, session, actions)
            SheetKind.Speaker -> SpeakerSheet(ui, null, transcript, session, actions)
            SheetKind.Source -> SourceSheet(ui, session, actions)
            else -> Unit
        }
        session.notice?.let { notice ->
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = MissySpacing.x12, vertical = 92.dp)) {
                NoticeBar(
                    notice = notice,
                    onUndo = {
                        if (session.localUndo != null) session.localUndo?.invoke() else notice.undo?.let { actions.undo(it.clientMutationId) }
                        session.notice = null
                        session.localUndo = null
                    },
                    onReason = { reason ->
                        session.notice = session.notice?.copy(reasons = emptyList())
                        actions.notice("已記下原因：$reason")
                    },
                )
            }
        }
    }
}

fun fullLetterText(letter: LetterView): String = buildString {
    append("主旨：").append(letter.subject).append("\n\n")
    letter.paragraphs.forEachIndexed { index, paragraph ->
        if (index > 0) append("\n\n")
        append(paragraph.text)
    }
}

/** 藍色時間碼的唯一入口：有 LocalSourceRef 就交給資料層判斷 E1～E4，沒有就只顯示摘錄。 */
internal fun openSource(
    ref: LocalSourceRef?,
    timecode: String,
    text: String,
    draft: DraftView?,
    session: DraftSession,
    actions: T1Actions,
) {
    val resolved = ref?.let {
        actions.source(
            SourceTargetView(
                recordingId = it.recordingId,
                startMs = it.startMs,
                endMs = it.endMs,
                digest = it.localDigest,
                excerpt = it.excerpt.ifEmpty { text },
                deviceId = it.deviceId,
            ),
        )
    }
    session.source = resolved ?: SourceView(
        availability = SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE,
        timecode = timecode,
        text = text,
        excerpt = text,
        title = draft?.title.orEmpty(),
        dateLabel = draft?.dateLabel,
        audioUntilLabel = draft?.audioUntilLabel,
        transcriptUntilLabel = draft?.transcriptUntilLabel,
        speakerName = draft?.transcript?.lines?.firstOrNull { it.timecode == timecode }?.speakerName?.takeIf { it.isNotBlank() },
    )
    session.sheet = SheetKind.Source
}

