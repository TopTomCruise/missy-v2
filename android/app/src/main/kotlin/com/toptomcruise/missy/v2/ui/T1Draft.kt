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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import kotlin.math.roundToInt
import kotlin.math.abs
import com.toptomcruise.missy.v2.designsystem.missyMillis
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.missySharedElement
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.LocalMissyImeVisible
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.R
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.domain.answeredState
import com.toptomcruise.missy.v2.data.domain.facetState
import com.toptomcruise.missy.v2.data.draft.PendingAnswerAvailability
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyInPlaceSwap
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissyNoticeBar
import com.toptomcruise.missy.v2.designsystem.MissySnackbarSlot
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.concentricRadius
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import com.toptomcruise.missy.v2.designsystem.missyDashedBorder
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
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

class DraftSession(
    private val ui: T1Ui,
) {
    val state = ui.stateId
    var tab by mutableStateOf(
        when {
            ui.stateId == T1StateId.D13 || ui.stateId == T1StateId.D13F || ui.stateId == T1StateId.D13N -> DraftTab.Meddic
            ui.stateId in setOf(T1StateId.D5, T1StateId.D5H, T1StateId.D5L, T1StateId.D5O, T1StateId.D5Q, T1StateId.D5R, T1StateId.D5A, T1StateId.D5X, T1StateId.D6) -> DraftTab.Todo
            ui.stateId in setOf(T1StateId.D7, T1StateId.D7G, T1StateId.D7E, T1StateId.D7A, T1StateId.D7L, T1StateId.D8, T1StateId.D9, T1StateId.D10, T1StateId.D7R) -> DraftTab.Mail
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
    /** 每一題各自留住打到一半的字：翻走再翻回來還在，不會把上一題的字帶過來。 */
    private val fillDrafts = mutableStateMapOf<String, String>()

    fun draftOf(pendingId: String): String =
        fillDrafts[pendingId] ?: if (ui.stateId == T1StateId.D3E && pendingId == "q1") fillText else ""

    fun setDraft(pendingId: String, text: String) {
        fillDrafts[pendingId] = text
        if (ui.stateId == T1StateId.D3E && pendingId == "q1") fillText = text
    }
    var sheet by mutableStateOf<SheetKind?>(
        when (ui.stateId) {
            T1StateId.D4 -> SheetKind.Partial
            T1StateId.D11V, T1StateId.D11F, T1StateId.D11E -> SheetKind.Vocab
            T1StateId.D11S, T1StateId.D11N -> SheetKind.Speaker
            T1StateId.E1, T1StateId.E1P, T1StateId.E1F, T1StateId.E2, T1StateId.E3, T1StateId.E4 -> SheetKind.Source
            else -> ui.sheet?.kind
        },
    )
    var moreKind by mutableStateOf<String?>(null)
    var sendStage by mutableStateOf(ui.sendStage)
    var mailMode by mutableStateOf(if (ui.stateId == T1StateId.D7L) MailMode.Line else ui.mailMode)
    val editor = LetterEditor(
        ui.draft?.letters.orEmpty(),
        when (ui.stateId) {
            T1StateId.D7E -> LetterField.LETTER_FIELD_SUBJECT
            T1StateId.D8, T1StateId.D10 -> LetterField.LETTER_FIELD_BODY
            else -> null
        }?.let { field ->
            ui.draft?.letters?.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }?.let { Pair(it, field) }
        },
    )
    /** 系統檔案選取器開著：這時退到背景不送字。 */
    var pickingFile = false
    /** 這一版建議已經攤開給人看過：之後開編輯也不收回去。 */
    var revealedSuggestionId by mutableStateOf<String?>(null)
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
            T1StateId.S2 -> NoticeView(
                "已移到〈晴禾選品・品牌官網改版〉",
                UndoView("demo-assign", "已移到〈晴禾選品・品牌官網改版〉"),
            )
            T1StateId.D5L -> NoticeView("已移到稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}12月14日（一）09:00 再出現", UndoView("demo-later", "已移到稍後"))
            T1StateId.D6 -> NoticeView(
                "已移除這張待辦卡",
                UndoView("demo-remove", "已移除這張待辦卡"),
                reasons = TODO_REMOVAL_REASON_LABELS,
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
    var meetingStarted by mutableStateOf(false)
}

@Composable
fun DraftScreen(ui: T1Ui, actions: T1Actions, brandPickerSeed: BrandPickerSeed? = null) {
    val draft = ui.draft ?: return
    val transcript = if (draft.remoteOnly) null else ui.transcript ?: draft.transcript
    val session = remember(ui.stateId, draft.draftId) { DraftSession(ui) }
    session.editor.letters = draft.letters
    SaveLetterEditsOnLeave(session.editor, actions) { session.pickingFile }
    val callMatch = draft.callMatch
    var dealPickerOpen by remember(draft.draftId) { mutableStateOf(false) }
    var callNewDealKey by remember(draft.draftId) { mutableIntStateOf(0) }
    val autoAssigned = draft.deal?.autoAssigned == true
    val useUnifiedCard = callMatch != null && draft.deal != null && !autoAssigned
    // 「改選」面板的「新增商機」與輸入框共用這一個條件：品牌已確認且合併卡在畫面上才出現。
    val onCallNewDeal: (() -> Unit)? = if (useUnifiedCard && !callMatch?.chosenBrandId.isNullOrBlank()) ({ callNewDealKey++ }) else null
    var callSheet by remember(draft.draftId) {
        mutableStateOf<CallSheetKind?>(
            if (brandPickerSeed != null && callMatch?.chosenBrandId == null) CallSheetKind.Brand else null,
        )
    }
    var candidatePickerShown by remember(draft.draftId) { mutableStateOf(false) }
    LaunchedEffect(ui.openDealPickerForDraftId, draft.draftId) {
        if (ui.openDealPickerForDraftId == draft.draftId) {
            actions.consumeDraftDealPickerRequest()
            if (callMatch != null) {
                callSheet = CallSheetKind.ChangeBrand
            } else if (draft.deal != null) {
                dealPickerOpen = true
                actions.loadAllDeals()
            }
        }
    }
    LaunchedEffect(draft.draftId, callMatch?.awaitingRemember) {
        if (callMatch?.awaitingRemember == true) callSheet = CallSheetKind.Remember
        else if (callSheet == CallSheetKind.Remember) callSheet = null
    }
    LaunchedEffect(draft.draftId, callMatch?.showCandidates) {
        if (callMatch?.showCandidates == true && !candidatePickerShown) {
            candidatePickerShown = true
            callSheet = CallSheetKind.Brand
        }
    }
    val tabSwitch = remember { mutableStateOf<((DraftTab) -> Unit)?>(null) }
    LaunchedEffect(ui.sendStage) { session.sendStage = ui.sendStage }
    LaunchedEffect(ui.tab, draft.remoteOnly) {
        session.tab = if (draft.remoteOnly && ui.tab == DraftTab.Transcript) DraftTab.Summary else ui.tab
    }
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
            delay(MissySnackbarTiming.durationMillis(undoable = current.undo != null))
            if (session.notice === current) {
                session.notice = null
                session.localUndo = null
                session.undoReasons = emptyList()
            }
        }
    }
    val draftMenu = buildList {
        if (callMatch != null || draft.deal != null) {
            add(
                CardMenuItem(
                    label = "改歸到別的商機",
                    enabled = ui.sync.online && !draft.autoBusy,
                    disabledHint = offlineDisabledHint(ui.sync.online),
                    onClick = {
                        if (callMatch != null) {
                            callSheet = CallSheetKind.ChangeBrand
                        } else {
                            dealPickerOpen = true
                            actions.loadAllDeals()
                        }
                    },
                ),
            )
        }
        add(
            CardMenuItem(
                label = "刪除",
                onClick = { actions.askDeleteDraft(draft.draftId) },
            ),
        )
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = if (draft.callLabel != null || callMatch != null) "通話草稿" else "會後草稿",
                recording = ui.home.recording != null,
                onBack = actions::goBack,
                sub = true,
                moreMenu = draftMenu,
                moreDescription = "草稿更多動作",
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
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(bottom = 112.dp),
            ) {
                if (callMatch != null) {
                    CallMatchCard(
                        draft, callMatch, onOpenName = { callSheet = CallSheetKind.Name },
                        onChangeBrand = { callSheet = CallSheetKind.ChangeBrand }, onOpenPager = { actions.openPagerById(draft.draftId) },
                        showChangeBrand = !useUnifiedCard,
                    )
                    Spacer(Modifier.height(MissySpacing.x12))
                    if (useUnifiedCard && draft.deal != null) {
                        CallBrandDealCard(
                            draftId = draft.draftId, match = callMatch, deal = draft.deal,
                            online = ui.sync.online, autoBusy = draft.autoBusy, actions = actions,
                            onOpenBrandPicker = { callSheet = CallSheetKind.Brand; actions.loadAllDeals() },
                            onChangeBrandPicker = { callSheet = CallSheetKind.ChangeBrand; actions.loadAllDeals() },
                            newDealRequestKey = callNewDealKey,
                        )
                    } else {
                        if (callMatch.chosenBrandId == null) {
                            CallMatchQuestionCard(callMatch, online = ui.sync.online, onOpenPicker = { callSheet = CallSheetKind.Brand; actions.loadAllDeals() },
                                onConfirmSuggested = { actions.confirmSuggestedCallBrand(draft.draftId) })
                            Spacer(Modifier.height(MissySpacing.x12))
                        }
                        CallMatchSync(callMatch, actions, ui.sync.online)
                    }
                } else {
                    DraftHeader(
                        draft,
                        // 回首頁時用不相干的 key，只有去品牌頁才和品牌頁共用同一個品牌字標。
                        sharedKey = if (ui.screen == T1Screen.Home) "draft-mono:${draft.draftId}" else "brand-monogram",
                        onPartial = { session.sheet = SheetKind.Partial },
                    )
                }
                if (callMatch == null && draft.deal != null && !autoAssigned) {
                    DealAssignmentCard(
                        draft.deal,
                        draft.draftId,
                        actions,
                        online = ui.sync.online,
                        autoBusy = draft.autoBusy,
                        brandPickerSeed = brandPickerSeed,
                        showCrossBrandSync = true,
                    )
                }
                DraftMissyAutoSection(
                    draft,
                    online = ui.sync.online,
                    busy = draft.autoBusy,
                    includeAssignmentCard = autoAssigned,
                    brandPickerSeed = if (callMatch == null) brandPickerSeed else null,
                    actions = actions,
                )
                if (draft.terminologySuggestions.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        draft.terminologySuggestions.forEach { suggestion ->
                            TerminologySuggestionCard(suggestion, session, actions)
                        }
                    }
                    Spacer(Modifier.height(MissySpacing.x12))
                }
                if (draft.pending.isNotEmpty()) {
                    PendingStrip(draft) { actions.openPagerById(draft.draftId) }
                }
                DraftTabs(draft, session, actions) { tab ->
                    val switch = tabSwitch.value
                    if (switch != null) {
                        switch(tab)
                    } else {
                        // 內容還沒量到寬度（極少數第一幀就點）：直接換，不留死按鈕。
                        session.editor.leave(actions)
                        session.tab = tab
                        session.fillOpen = null
                        actions.setDraftTab(tab)
                    }
                }
                TabContent(
                    ui = ui,
                    draft = draft,
                    transcript = transcript,
                    session = session,
                    actions = actions,
                    onSwitchReady = { tabSwitch.value = it },
                )
            }
        }
        DraftSheets(ui, draft, transcript, session, actions)
        val currentDeal = draft.deal
        if (dealPickerOpen && currentDeal != null) {
            BrandPickerSheet(
                brands = currentDeal.brandGroups.map { group ->
                    BrandPickerBrand(
                        brandId = group.brandId,
                        displayName = group.brandDisplayName,
                        deals = group.deals.map { BrandPickerDeal(it.dealId, it.shortName) },
                    )
                },
                currentBrandId = currentDeal.brandId,
                online = ui.sync.online,
                sameBrandEnabled = currentDeal.actions.pick,
                onPickBrand = { brandId ->
                    dealPickerOpen = false
                    if (brandId != currentDeal.brandId) {
                        actions.assignDealToBrand(draft.draftId, brandId, "")
                    }
                },
                onPickDeal = { brandId, dealId ->
                    dealPickerOpen = false
                    if (brandId == currentDeal.brandId && dealId == currentDeal.dealId &&
                        currentDeal.status == DealAssignmentStateUi.SUGGESTED
                    ) {
                        actions.confirmDeal(draft.draftId)
                    } else if (brandId == currentDeal.brandId) {
                        actions.assignDeal(draft.draftId, dealId)
                    } else {
                        actions.assignDealToBrand(draft.draftId, brandId, dealId)
                    }
                },
                onCreateBrand = { name -> actions.createBrandForDraft(draft.draftId, name) },
                onDismiss = { dealPickerOpen = false },
            )
        }
        if (callMatch != null) {
            CallMatchSheets(ui, draft, callSheet, { callSheet = it }, actions, onNewDeal = onCallNewDeal)
        }
        session.notice?.let { notice ->
            MissySnackbarSlot {
                MissyNoticeBar(
                    message = notice.message,
                    actionLabel = notice.undo?.let { stringResource(R.string.missy_snackbar_undo) },
                    onAction = {
                        notice.undo?.let { undo ->
                            if (session.localUndo != null) session.localUndo?.invoke() else actions.undo(undo.clientMutationId)
                        }
                        session.editor.closeIfUndone(actions)
                        session.notice = null
                        session.undoReasons = emptyList()
                    },
                    reasons = notice.reasons,
                    onReason = { reason ->
                        val mapped = suppressionReasonOfLabel(reason)
                        val undo = notice.undo
                        if (undo != null && mapped != null) {
                            actions.recordTodoRemovalReason(undo.clientMutationId, mapped)
                        }
                        session.undoReasons = session.undoReasons + reason
                        session.notice = session.notice?.copy(
                            message = "已記下原因：$reason",
                            reasons = emptyList(),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun DraftHeader(draft: DraftView, sharedKey: String, onPartial: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = MissySpacing.x4, bottom = MissySpacing.x8),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        BrandMonogram(
            draft.brandMonogram,
            40,
            // 只有按「看這兩個案子／看所有案子」進品牌頁時 key 才和品牌頁相同；回首頁不共用。
            modifier = Modifier.missySharedElement(sharedKey, "shared-brand-monogram"),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
            val label = draft.callLabel
            if (draft.meetingTitle != null) {
                T1Text(draft.meetingTitle, MissyType.titleEntity, modifier = Modifier.testTag("draft-page-meeting-title"))
                Meta(metaLine(listOf(draft.dateLabel, draft.durationLabel)))
            } else if (label != null) {
                T1Text(label.title, MissyType.titleEntity)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    label.directionLabel?.let { CallDirectionChip(it) }
                    Meta(metaLine(listOf(draft.dateLabel, draft.durationLabel)))
                }
            } else {
                T1Text(draft.title, MissyType.titleEntity)
                Meta(metaLine(listOf(draft.dateLabel, draft.durationLabel)))
            }
            if (draft.personalCall) {
                SuspectedPrivateChip()
            }
            if (draft.savedContactCall) SavedContactChip()
            if (draft.skipped) {
                SmallPillButton("部分內容 ›", onClick = onPartial)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Icon(Icons.Rounded.DateRange, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(18.dp))
                Meta(
                    if (draft.remoteOnly) {
                        "這台手機只有同步草稿；逐字稿與原音只留在原手機。"
                    } else {
                        draft.audioUntilLabel?.let { "原音保留到 $it" } ?: "原音保留在手機"
                    },
                )
            }
        }
    }
}

@Composable
private fun TerminologySuggestionCard(
    suggestion: TerminologySuggestionView,
    session: DraftSession,
    actions: T1Actions,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.x16)
            .testTag("terminology-suggestion:${suggestion.term}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("記住這個詞？", MissyType.titleRow)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            T1Text(
                "聽成 ${suggestion.heardAs} → 記成 ${suggestion.term}",
                MissyType.body,
                modifier = Modifier.weight(1f),
            )
            SmallPillButton(
                "記住",
                onClick = {
                    val undo = actions.rememberTerm(suggestion.heardAs, suggestion.term)
                    if (undo != null) {
                        session.localUndo = undo
                        session.notice = NoticeView(
                            "已記住「${suggestion.term}」",
                            UndoView("local-terminology-${suggestion.term}", "已記住這個詞"),
                        )
                    }
                },
                modifier = Modifier.testTag("terminology-suggestion-remember:${suggestion.term}"),
            )
        }
    }
}

@Composable
private fun PendingStrip(draft: DraftView, onOpen: () -> Unit) {
    val open = draft.pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN }
    // 全部答完就不顯示，不留一條「都補好了」。
    if (open <= 0) return
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(RoundedCornerShape(MissyRadii.compactMin))
            .background(MissyColors.highlighterTint)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("還有 ${numberWithUnit(open, "題")}待查", MissyType.label, MissyColors.highlighterText, Modifier.weight(1f))
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.highlighterText)
    }
    Spacer(Modifier.height(MissySpacing.x12))
}

@Composable
private fun DraftTabs(
    draft: DraftView,
    session: DraftSession,
    actions: T1Actions,
    onTabClick: (DraftTab) -> Unit,
) {
    // 數量不進標籤：件數改放在待辦內容標題，分頁只留名稱，選中只換顏色與底線。
    // 換手機（同步草稿且本機無場次）：沒有本機逐字稿，整頁不提供逐字稿分頁。
    val tabs = DraftTab.entries.filter { it != DraftTab.Transcript || !draft.remoteOnly }.map { it to it.title }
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
                    .clickable(role = Role.Tab) { onTabClick(tab) }
                    .testTag("draft-tab:${tab.name}")
                    .padding(horizontal = MissySpacing.x12)
                    .drawBehind {
                        if (session.tab == tab) {
                            val thickness = 3.dp.toPx()
                            drawRect(
                                color = MissyColors.textPrimary,
                                topLeft = Offset(0f, size.height - thickness),
                                size = Size(size.width, thickness),
                            )
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                T1Text(
                    label,
                    MissyType.meta,
                    if (session.tab == tab) MissyColors.textPrimary else MissyColors.textSecondary,
                    Modifier.padding(vertical = MissySpacing.x12),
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
    onSwitchReady: ((DraftTab) -> Unit) -> Unit,
) {
    val tabs = DraftTab.entries.filter { it != DraftTab.Transcript || !draft.remoteOnly }
    val reduced = LocalMissyReducedMotion.current
    val keyboardOpen = LocalMissyImeVisible.current
    val scope = rememberCoroutineScope()
    var shift by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var animJob by remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var width by remember { mutableIntStateOf(0) }
    val fling = with(LocalDensity.current) { MissyMotion.SWIPE_FLING_DP_PER_SEC.dp.toPx() }

    fun commit(next: DraftTab) {
        session.editor.leave(actions)
        session.tab = next
        session.fillOpen = null
        actions.setDraftTab(next)
    }

    // 點分頁名稱也走同一個換頁動畫：內容先照方向出去，再從另一側接回。
    // 用直接註冊的函式而不是 state，點擊當下就能啟動，不必等下一次重組。
    androidx.compose.runtime.SideEffect {
        onSwitchReady { target ->
            if (width <= 0) return@onSwitchReady
            if (target !in tabs) return@onSwitchReady
            if (target == session.tab) {
                // 已經在這一頁：回一個明確動作，並把半途的位移收回原位。
                actions.setDraftTab(target)
                scope.launch {
                    androidx.compose.animation.core.animate(
                        shift,
                        0f,
                        animationSpec = MissyMotion.settle(),
                    ) { value, _ -> shift = value }
                }
                return@onSwitchReady
            }
            val direction = if (tabs.indexOf(target) > tabs.indexOf(session.tab)) 1 else -1
            animJob?.cancel()
            animJob = scope.launch {
                androidx.compose.animation.core.animate(
                    shift,
                    -direction * width.toFloat(),
                    animationSpec = tween(missyMillis(MissyMotion.POP_MILLIS, reduced)),
                ) { value, _ -> shift = value }
                shift = direction * width.toFloat()
                commit(target)
                androidx.compose.animation.core.animate(
                    shift,
                    0f,
                    animationSpec = tween(missyMillis(MissyMotion.POP_MILLIS, reduced)),
                ) { value, _ -> shift = value }
            }
        }
    }

    fun settleFrom(velocity: Float) {
        val index = tabs.indexOf(session.tab)
        val threshold = width * 0.22f
        val direction = when {
            shift < -threshold || (velocity < -fling && shift < -24f) -> 1
            shift > threshold || (velocity > fling && shift > 24f) -> -1
            else -> 0
        }
        val next = index + direction
        animJob?.cancel()
        animJob = scope.launch {
            if (direction != 0 && next in tabs.indices) {
                // 跟手：內容照手指方向出去，換頁後從另一側接回，方向一致。
                androidx.compose.animation.core.animate(
                    shift,
                    -direction * width.toFloat(),
                    animationSpec = tween(missyMillis(MissyMotion.POP_MILLIS, reduced)),
                ) { value, _ -> shift = value }
                shift = direction * width.toFloat()
                commit(tabs[next])
                androidx.compose.animation.core.animate(
                    shift,
                    0f,
                    animationSpec = tween(missyMillis(MissyMotion.POP_MILLIS, reduced)),
                ) { value, _ -> shift = value }
            } else {
                androidx.compose.animation.core.animate(
                    shift,
                    0f,
                    initialVelocity = velocity,
                    animationSpec = MissyMotion.settle(),
                ) { value, _ -> shift = value }
            }
        }
    }

    Box(
        Modifier
            .fillMaxWidth()
            .onSizeChanged { width = it.width }
            .pointerInput(keyboardOpen, reduced, width) {
                if (keyboardOpen || reduced || width == 0) return@pointerInput
                val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                detectHorizontalDragGestures(
                    onDragStart = {
                        animJob?.cancel()
                        tracker.resetTracking()
                    },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        // 跟手：直接更新位移，不經過協程排隊，畫面才不會慢半拍。
                        shift += delta
                    },
                    onDragEnd = { settleFrom(tracker.calculateVelocity().x) },
                    onDragCancel = { settleFrom(0f) },
                )
            },
    ) {
        val leaving = if (width > 0) (abs(shift) / width).coerceIn(0f, 1f) else 0f
        Column(
            Modifier
                .fillMaxWidth()
                .offset { IntOffset(shift.roundToInt(), 0) }
                .alpha(1f - leaving * 0.4f)
                .testTag("draft-tab-content"),
        ) {
            when (session.tab) {
                DraftTab.Summary -> SummaryTab(ui, draft, session, actions)
                DraftTab.Meddic -> MeddicTab(ui, draft, session, actions)
                DraftTab.Todo -> TodoTab(ui, draft, session, actions)
                DraftTab.Mail -> MailTab(ui, draft, session, actions)
                DraftTab.Transcript ->
                    if (draft.remoteOnly) SummaryTab(ui, draft, session, actions) else TranscriptTab(ui, draft, transcript, session, actions)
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
    DraftProgressSection(draft.draftId, draft.progress, ui.sync.online && !ui.dealProgressBusy, ui.sync.online, actions)
    Spacer(Modifier.height(MissySpacing.x16))
    val total = draft.framework.facets.size
    val basis = facetBasis(draft)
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
        T1Text("${basis.covered}／$total 有依據", MissyType.label, modifier = Modifier.weight(1f))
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
                        PendingBlock(pending, point.text, ui, session, actions)
                    }
                }
                if (!draft.remoteOnly) {
                    point.timecode?.let { TimecodeChip(it) { openSource(point.sourceRef, it, point.text, draft, session, actions) } }
                }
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

private fun facetTone(facet: FacetView, draft: DraftView): EvidenceTone {
    val pending = draft.pending.firstOrNull { it.id == facet.pendingId }
    return when (facetState(facet.status, facet.pendingId != null, pending?.status, facet.note, pending?.answeredWith)) {
        MeddicState.CONFIRMED, MeddicState.EVIDENCE -> EvidenceTone.Pen
        MeddicState.MANUAL -> EvidenceTone.Manual
        MeddicState.NEEDS_REVIEW -> EvidenceTone.Pending
        MeddicState.GAP -> EvidenceTone.Gap
    }
}

/** 摘要與 MEDDIC 共用同一份判斷：進度條畫的 tones 與「N／6 有依據」的 covered 出自同一張清單。 */
private class FacetBasis(val tones: List<EvidenceTone>, val covered: Int)

/**
 * MEDDIC 六個有字的格子：M E D D I C。
 * 有依據＝實心（客戶原話 pen、你補的墨色）＋白勾；待確認＝highlighter 底加描邊＋問號；缺口＝虛線空心。
 * 顏色之外，填色與勾／問號／虛線三種形狀也分得出來；點一格會捲到那一張卡。
 */
@Composable
private fun FacetCells(facets: List<FacetView>, tones: List<EvidenceTone>, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        facets.forEachIndexed { index, facet ->
            val tone = tones.getOrNull(index) ?: EvidenceTone.Gap
            val shape = RoundedCornerShape(MissyRadii.chip)
            val (fill, ink) = when (tone) {
                EvidenceTone.Pen -> MissyColors.pen to MissyColors.textInverse
                EvidenceTone.Manual -> MissyColors.textPrimary to MissyColors.textInverse
                EvidenceTone.Pending -> MissyColors.highlighterTint to MissyColors.highlighterText
                EvidenceTone.Gap -> MissyColors.raised to MissyColors.textSecondary
            }
            val state = when (tone) {
                EvidenceTone.Pen, EvidenceTone.Manual -> "有依據"
                EvidenceTone.Pending -> "待確認"
                EvidenceTone.Gap -> "沒有依據"
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = MissySizes.minTouch)
                    .clip(shape)
                    .background(fill)
                    .then(
                        when (tone) {
                            EvidenceTone.Pending -> Modifier.border(
                                MissyBorders.emphasis,
                                MissyColors.highlighterText.copy(alpha = 0.6f),
                                shape,
                            )
                            EvidenceTone.Gap -> Modifier.missyDashedBorder(MissyColors.borderUi, cornerRadius = MissyRadii.chip)
                            else -> Modifier
                        },
                    )
                    .clickable(role = Role.Button, onClick = { onPick(index) })
                    .semantics { contentDescription = "${facet.key.take(1)} ${facet.label}，$state" }
                    .padding(vertical = MissySpacing.x8, horizontal = MissySpacing.x4),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                T1Text(facet.key.take(1), MissyType.titleRow, ink)
                when (tone) {
                    EvidenceTone.Pen, EvidenceTone.Manual ->
                        Icon(Icons.Rounded.Check, contentDescription = null, tint = ink, modifier = Modifier.size(14.dp))
                    EvidenceTone.Pending -> T1Text("?", MissyType.micro, ink)
                    EvidenceTone.Gap -> Box(Modifier.height(14.dp))
                }
            }
        }
    }
}

private fun facetBasis(draft: DraftView): FacetBasis {
    val tones = draft.framework.facets.map { facetTone(it, draft) }
    return FacetBasis(
        tones = tones,
        covered = tones.count { it == EvidenceTone.Pen || it == EvidenceTone.Manual },
    )
}

@Composable
private fun MeddicTab(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    val facets = draft.framework.facets
    val basis = facetBasis(draft)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        T1Text("${basis.covered}／${facets.size} 有依據", MissyType.label)
    }
    Spacer(Modifier.height(MissySpacing.x8))
    val scope = rememberCoroutineScope()
    val reveals = remember(facets.size) { List(facets.size) { BringIntoViewRequester() } }
    // 沒網路或這一題還有動作在路上時試著右滑：只閃一下離線圖示，不送、不排隊（票 #109）。
    var offlineFlash by remember { mutableStateOf(false) }
    LaunchedEffect(offlineFlash) {
        if (offlineFlash) {
            kotlinx.coroutines.delay(700)
            offlineFlash = false
        }
    }
    FacetCells(facets, basis.tones) { index ->
        scope.launch {
            reveals.getOrNull(index)?.bringIntoView()
        }
    }
    Spacer(Modifier.height(MissySpacing.x12))
    facets.forEachIndexed { index, facet ->
        val pendingId = facet.pendingId
        val pending = pendingId?.let { id -> draft.pending.firstOrNull { it.id == id } }
        val canAnswer = pending?.status == PendingStatus.PENDING_STATUS_OPEN
        val statement = pendingId?.takeIf { canAnswer }?.let { draft.confirmableStatements[it] }
        // 能不能確認只問資料層那一個答案：亮著就不能是「滑了沒反應」。
        val confirm = pendingId?.let { draft.pendingActions[it] } ?: PendingAnswerAvailability.None
        // 右滑只給「確認無誤」（票 #372：右滑是同意）；「補答」要打字，點待查列，讀屏另有自訂動作。
        val onRight: (() -> Unit)? = if (statement != null && pendingId != null) {
            {
                actions.confirmPending(pendingId)
                session.fillOpen = null
            }
        } else {
            null
        }
        val answer: List<CustomAccessibilityAction> = if (pendingId != null && canAnswer) {
            listOf(
                CustomAccessibilityAction("補答") {
                    session.tab = DraftTab.Meddic
                    session.fillOpen = pendingId
                    true
                },
            )
        } else {
            emptyList()
        }
        Box {
            SwipeCard(
                rightLabel = if (onRight != null) "確認無誤" else null,
                onRight = onRight,
                extraActions = answer,
                nudge = actions.swipeNudge("facet"),
                // 確認無誤是連網送出：不行的時候手勢拉不動、鬆手回彈。
                rightBlocked = statement != null && !confirm.confirm,
                onGestureBlocked = { offlineFlash = true },
                // 手勢與 TalkBack 自訂動作是同一個入口：同一個標記列舉，按得到就要跟資料層同一個答案。
                tag = pendingId?.let { "pending-action-swipe:$it" },
                modifier = Modifier
                    .padding(bottom = MissySpacing.x12)
                    .bringIntoViewRequester(reveals[index]),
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
                        T1Text(facet.label, MissyType.label, modifier = Modifier.weight(1f).swipeCardActions())
                        if (facet.status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED) {
                            Chip("已確認", MissyColors.sunken, MissyColors.textPrimary)
                        }
                    }
                    if (facet.point.isNotBlank()) Body(facet.point)
                    if (!draft.remoteOnly) {
                        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                            facet.timecodes.forEachIndexed { index, stamp ->
                                TimecodeChip(stamp) { openSource(facet.sourceRefs.getOrNull(index), stamp, facet.point, draft, session, actions) }
                            }
                        }
                    }
                    // 展開時由輸入框顯示一次；收合時才在這裡補給使用者看。
                    if (statement != null && statement.trim() != facet.point.trim() && session.fillOpen != pendingId) {
                        ConfirmSentenceBlock(statement)
                    }
                    if (pendingId != null) {
                        val pending = draft.pending.firstOrNull { it.id == pendingId }
                        if (pending != null) PendingBlock(pending, facet.point, ui, session, actions, confirmBySwipe = statement != null)
                    }
                }
            }
            // 沒網路時試著滑：只閃一下圖示，不加說明文字。
            androidx.compose.animation.AnimatedVisibility(
                visible = offlineFlash,
                modifier = Modifier.align(Alignment.TopEnd).padding(MissySpacing.x8),
                enter = androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.fadeOut(),
            ) {
                OfflineFlashIcon()
            }
        }
    }
}

/** 說明文字已經含客戶原話時，不再另外放一行藍字；用字串包含判斷，不猜語意。 */
private fun quoteAlreadyInReason(reason: String, quote: String): Boolean {
    val q = quote.trim('「', '」').trim()
    return q.isNotEmpty() && reason.contains(q)
}

@Composable
fun PendingBlock(
    pending: PendingView,
    sentence: String,
    ui: T1Ui,
    session: DraftSession,
    actions: T1Actions,
    autoOpen: Boolean = false,
    showClose: Boolean = true,
    sourceEnabled: Boolean = true,
    corner: Dp = concentricRadius(MissyRadii.card, MissySpacing.cardPadding),
    /** 這張卡可以右滑確認無誤：輸入框裡就不再放同一個動作的按鈕（票 #372）。 */
    confirmBySwipe: Boolean = false,
) {
    val sync = ui.draft?.pendingSync?.get(pending.id) ?: MutationSyncView.Synced
    val statement = ui.draft?.confirmableStatements?.get(pending.id)
    val online = ui.sync.online
    val open = pending.status == PendingStatus.PENDING_STATUS_OPEN
    val stage = when {
        session.fillOpen == pending.id || (autoOpen && open) -> 2
        !open -> 1
        else -> 0
    }
    MissyInPlaceSwap(stage, modifier = Modifier.testTag("pending-inplace")) { target ->
        when (target) {
            2 -> PendingFillBox(
                pending,
                sentence,
                statement,
                sync,
                session,
                actions,
                online,
                ui.draft,
                showClose,
                sourceEnabled,
                corner,
                hideTimecode = ui.draft?.remoteOnly == true,
                confirmBySwipe = confirmBySwipe,
            )
            1 -> AnsweredPendingBlock(pending, statement, sync, online, session, actions, corner)
            else -> OpenPendingBlock(pending, sync, online, session, actions, corner)
        }
    }
}

@Composable
private fun OpenPendingBlock(
    pending: PendingView,
    sync: MutationSyncView,
    online: Boolean,
    session: DraftSession,
    actions: T1Actions,
    corner: Dp,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x8)
            .clip(RoundedCornerShape(corner))
            .clickable(role = Role.Button) {
                session.fillOpen = pending.id
                // 被拒時卡片回到原狀、打的字還在 localAnswer：再打開輸入框就接回去。
                if (session.draftOf(pending.id).isEmpty() && pending.localAnswer.isNotEmpty()) {
                    session.setDraft(pending.id, pending.localAnswer)
                }
            }
            .testTag("pending-open:${pending.id}")
            .heightIn(min = MissySizes.minTouch)
            .background(MissyColors.highlighterTint)
            .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            PendingChip()
            T1Text(pending.reason, MissyType.meta, MissyColors.textPrimary, Modifier.weight(1f))
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.highlighterText)
        }
        // 藍字只給客戶原話；沒有原話就只留上面那句原因，不拿 Missy 自己的句子頂替。
        if (pending.quote.isNotBlank() && !quoteAlreadyInReason(pending.reason, pending.quote)) {
            T1Text("「${pending.quote.trim('「', '」')}」", MissyType.meta, MissyColors.pen)
        }
        MutationSyncBlock(sync, actions, online = online, corner = concentricRadius(corner, MissySpacing.x12))
    }
}

@Composable
private fun AnsweredPendingBlock(
    pending: PendingView,
    statement: String?,
    sync: MutationSyncView,
    online: Boolean,
    session: DraftSession,
    actions: T1Actions,
    corner: Dp,
) {
    val state = answeredState(pending.answeredWith)
    val how = when (pending.status) {
        PendingStatus.PENDING_STATUS_ANSWERED ->
            if (pending.localAnswer.isEmpty()) "confirm" else "text"
        PendingStatus.PENDING_STATUS_NOT_DISCUSSED -> "none"
        else -> "skip"
    }
    val answered = sync.state == MutationSyncStateUi.SYNCED
    val innerCorner = concentricRadius(corner, MissySpacing.x12)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x8)
            .clip(RoundedCornerShape(corner))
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
                        // 和商機頁同一套判斷、同一個字（票 #412）。
                        state.label() to if (state == MeddicState.CONFIRMED) {
                            MissyColors.sunken to MissyColors.textPrimary
                        } else {
                            MissyColors.textPrimary to MissyColors.textInverse
                        },
                    )
                }
                chips.forEach { (label, colors) -> Chip(label, colors.first, colors.second) }
            }
        }
        when (how) {
            "text" -> {
                T1Text(pending.localAnswer, MissyType.body, MissyColors.textPrimary)
                if (!answered) MutationSyncBlock(sync, actions, online = online, corner = innerCorner)
            }
            "confirm" -> {
                T1Text(if (answered) "你確認這句沒問題" else "你確認的句子", MissyType.meta, MissyColors.textPrimary)
                statement?.let { Body(it) }
                if (!answered) MutationSyncBlock(sync, actions, online = online, corner = innerCorner)
            }
            // 「這場沒談到」「不再問」由上面的 chip 說明結果，不再重講一次。
            else -> if (!answered) MutationSyncBlock(sync, actions, online = online, corner = innerCorner)
        }
        if (sync.state != MutationSyncStateUi.REJECTED) {
            SmallPillButton("改這筆", onClick = {
                session.fillOpen = pending.id
                session.setDraft(pending.id, pending.localAnswer)
            })
        }
    }
}

@Composable
private fun PendingFillBox(
    pending: PendingView,
    sentence: String,
    statement: String?,
    sync: MutationSyncView,
    session: DraftSession,
    actions: T1Actions,
    online: Boolean,
    draft: DraftView?,
    showClose: Boolean = true,
    sourceEnabled: Boolean = true,
    corner: Dp = concentricRadius(MissyRadii.card, MissySpacing.cardPadding),
    hideTimecode: Boolean = false,
    confirmBySwipe: Boolean = false,
) {
    val innerCorner = concentricRadius(corner, MissySpacing.x12)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x8)
            .testTag("pending-fill")
            .clip(RoundedCornerShape(corner))
            .border(MissyBorders.emphasis, MissyColors.textPrimary, RoundedCornerShape(corner))
            .background(MissyColors.raised)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PendingChip()
            Spacer(Modifier.weight(1f))
            if (showClose) {
                T1IconButton("收合", { session.fillOpen = null }) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textPrimary)
                }
            }
        }
        T1Text(pending.reason, MissyType.meta, MissyColors.textPrimary)
        // 藍字只給客戶原話；沒有原話就不放藍字，也不拿 Missy 自己的句子頂替。
        if (pending.quote.isNotBlank() && !quoteAlreadyInReason(pending.reason, pending.quote)) {
            T1Text("「${pending.quote.trim('「', '」')}」", MissyType.body, MissyColors.pen)
        }
        if (!hideTimecode) {
            pending.timecode?.let { timecode ->
                if (sourceEnabled) {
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
                } else {
                    // 逐項處理的快速卡沒有來源面板，時間碼只顯示不假裝可點。
                    TimecodeChip(timecode)
                }
            }
        }
        // 卡片標題已經寫了同一句時不再重放；不一樣才顯示確認框。
        if (statement != null && statement.trim() != sentence.trim()) ConfirmSentenceBlock(statement, corner = innerCorner)
        MutationSyncBlock(sync, actions, online = online, corner = innerCorner)
        val typed = session.draftOf(pending.id)
        // 能不能按只問資料層那一個答案；打的字也算在同一個判斷裡。
        val availability = draft?.pendingActions?.get(pending.id) ?: PendingAnswerAvailability.None
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            val options = buildList {
                if (statement != null && !confirmBySwipe) add("確認無誤" to PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM)
                add("這場沒談到" to PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED)
                add("不用再問" to PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN)
            }
            options.forEach { (option, kind) ->
                SmallPillButton(
                    text = option,
                    onClick = {
                        val id = when (kind) {
                            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> actions.confirmPending(pending.id)
                            else -> actions.answerPending(pending.id, kind, "")
                        }
                        if (id != null) session.fillOpen = null
                    },
                    modifier = Modifier.weight(1f).testTag("pending-action:${kind.name.removePrefix("PENDING_ANSWER_KIND_")}:${pending.id}"),
                    enabled = availability.allows(kind, typed),
                    fill = true,
                )
            }
        }
        val enabled = availability.allows(PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, typed)
        T1Input(
            value = typed,
            onValueChange = { session.setDraft(pending.id, it) },
            placeholder = "直接打你知道的",
            maxLines = 5,
            modifier = Modifier.testTag("pending-fill-input"),
            action = {
                Box(
                    Modifier
                        .size(MissySizes.minTouch)
                        .testTag("pending-action:TEXT:${pending.id}")
                        .clip(RoundedCornerShape(percent = 50))
                        .background(if (enabled) MissyColors.textPrimary else MissyColors.sunken)
                        .clickable(enabled = enabled, role = Role.Button) {
                            val id = actions.answerPending(pending.id, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, typed.trim())
                            if (id != null) {
                                // 打的字先留著：被拒時再打開輸入框就還在（送出成功後卡片以 localAnswer 顯示）。
                                session.fillOpen = null
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    T1Text("送出", MissyType.micro, if (enabled) MissyColors.textInverse else MissyColors.textSecondary)
                }
            },
        )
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
            MissyBottomSheet(
                title = "部分內容",
                onDismissRequest = { session.sheet = null },
                actions = {
                    PrimaryPillButton("重新轉這段", onClick = {
                        session.sheet = null
                        actions.retryProcessing(draft.recordingId)
                    })
                },
            ) {
                val range = draft.transcript?.missingRanges?.firstOrNull() ?: transcript?.missingRanges?.firstOrNull()
                Body(
                    if (range != null) {
                        "第 ${T1Format.range(range.startMs, range.endMs)} 沒有轉成逐字稿，摘要和待辦沒有用到這段。"
                    } else {
                        "有段落沒有轉成逐字稿，摘要和待辦沒有用到那段。"
                    },
                )
                Meta(draft.audioUntilLabel?.let { "這段的聲音還在手機裡，保留到 $it。" } ?: "這段的聲音還在手機裡。")
            }
        }
        SheetKind.More -> MoreSheet(ui, draft, session, actions)
        SheetKind.Vocab -> VocabSheet(draft, transcript, session, actions)
        SheetKind.Speaker -> SpeakerSheet(ui, draft, transcript, session, actions)
        SheetKind.Source -> if (!draft.remoteOnly) SourceSheet(ui, session, actions)
        else -> Unit
    }
    if (session.sendStage == SendStage.Review || session.sendStage == SendStage.Sending) {
        val stage = session.sendStage ?: SendStage.Review
        val letter = draft.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
        if (letter != null) {
            // 寄出排在 T3：面板元件與 sendStage 同步留著，目前沒有任何入口會把它設成非 null。
            ReviewSheet(
                letter = letter,
                stage = stage,
                onDismiss = { session.sendStage = null },
            )
        }
    }
}

@Composable
private fun MoreSheet(ui: T1Ui, draft: DraftView, session: DraftSession, actions: T1Actions) {
    val kind = session.moreKind
    MissyBottomSheet(title = "更多動作", onDismissRequest = { session.sheet = null }) {
        when (kind) {
            "mail" -> {
                MoreRow("複製全文") {
                    session.sheet = null
                    val email = draft.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
                    actions.copyToClipboard(email?.let { fullLetterText(session.editor.shown(it)) }.orEmpty())
                    actions.notice("已複製信稿全文")
                }
            }
        }
    }
}

@Composable
internal fun MoreRow(label: String, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(
            label,
            MissyType.titleRow,
            color = if (enabled) MissyColors.textPrimary else MissyColors.iconMuted,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MissyColors.iconMuted.copy(alpha = if (enabled) 1f else 0.4f),
        )
    }
}

@Composable
internal fun SourceSheet(ui: T1Ui, session: DraftSession, actions: T1Actions) {
    SourceSheet(ui, session.source, { session.sheet = null }, actions)
}

@Composable
internal fun SourceSheet(ui: T1Ui, source: SourceView?, onDismiss: () -> Unit, actions: T1Actions) {
    source ?: return
    val playback = ui.playback?.takeIf { it.timecode == source.timecode }
    val playing = playback?.playing == true
    DisposableEffect(Unit) {
        onDispose { actions.stopAudio() }
    }
    MissyBottomSheet(title = "來源${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${source.timecode}", onDismissRequest = onDismiss) {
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
            delay(MissySnackbarTiming.durationMillis(undoable = current.undo != null))
            if (session.notice === current) {
                session.notice = null
                session.localUndo = null
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "逐字稿", recording = false, onBack = actions::goBack, sub = true)
            Column(
                Modifier
                    .fillMaxSize()
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(bottom = 112.dp),
            ) {
                if (transcript?.meetingTitle != null) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = MissySpacing.x8, bottom = MissySpacing.x12),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                    ) {
                        T1Text(transcript.meetingTitle, MissyType.titleEntity)
                    }
                } else {
                    transcript?.callLabel?.let { label ->
                        Column(
                            Modifier.fillMaxWidth().padding(top = MissySpacing.x8, bottom = MissySpacing.x12),
                            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                        ) {
                            T1Text(label.title, MissyType.titleEntity)
                            label.directionLabel?.let { CallDirectionChip(it) }
                        }
                    }
                }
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
            MissySnackbarSlot {
                MissyNoticeBar(
                    message = notice.message,
                    actionLabel = notice.undo?.let { stringResource(R.string.missy_snackbar_undo) },
                    onAction = {
                        if (session.localUndo != null) session.localUndo?.invoke() else notice.undo?.let { actions.undo(it.clientMutationId) }
                        session.notice = null
                        session.localUndo = null
                    },
                    reasons = notice.reasons,
                    onReason = { reason ->
                        val mapped = suppressionReasonOfLabel(reason)
                        val undo = notice.undo
                        if (undo != null && mapped != null) {
                            actions.recordTodoRemovalReason(undo.clientMutationId, mapped)
                        }
                        session.notice = session.notice?.copy(
                            message = "已記下原因：$reason",
                            reasons = emptyList(),
                        )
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
    if (draft?.remoteOnly == true) return
    openSource(ref, timecode, text, draft, actions) { resolved ->
        session.source = resolved
        session.sheet = SheetKind.Source
    }
}

internal fun openSource(
    ref: LocalSourceRef?,
    timecode: String,
    text: String,
    draft: DraftView?,
    actions: T1Actions,
    onOpen: (SourceView) -> Unit,
) {
    // 換手機只有同步草稿：不提供原音面板或播放。
    if (draft?.remoteOnly == true) return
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
    onOpen(
        resolved ?: SourceView(
            availability = SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE,
            timecode = timecode,
            text = text,
            excerpt = text,
            title = draft?.title.orEmpty(),
            dateLabel = draft?.dateLabel,
            audioUntilLabel = draft?.audioUntilLabel,
            transcriptUntilLabel = draft?.transcriptUntilLabel,
            speakerName = draft?.transcript?.lines?.firstOrNull { it.timecode == timecode }?.speakerName?.takeIf { it.isNotBlank() },
        ),
    )
}






