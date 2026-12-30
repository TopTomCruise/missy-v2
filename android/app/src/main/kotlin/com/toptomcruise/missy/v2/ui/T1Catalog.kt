package com.toptomcruise.missy.v2.ui

import java.time.LocalDate
import com.toptomcruise.missy.v2.data.timeline.timelineSpine
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import com.toptomcruise.missy.v2.data.timeline.TimelineItem
import com.toptomcruise.missy.v2.data.brandimport.Additions
import com.toptomcruise.missy.v2.data.brandimport.ImportDraft
import com.toptomcruise.missy.v2.data.brandimport.ImportItem
import com.toptomcruise.missy.v2.data.brandimport.ImportKind
import com.toptomcruise.missy.v2.data.brandimport.ImportSession
import com.toptomcruise.missy.v2.data.brandimport.ImportStage
import com.toptomcruise.missy.v2.data.brandimport.ImportedContact
import com.toptomcruise.missy.v2.data.brandimport.ItemOutcome
import com.toptomcruise.missy.v2.data.brandimport.UnclearRow
import com.toptomcruise.missy.v2.data.deal.BrandSection
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.domain.StageSuggestion
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.MeddicSource
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.domain.meddicCells

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.R
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import androidx.compose.runtime.CompositionLocalProvider
import com.toptomcruise.missy.v2.data.armed.ArmedBlocker
import com.toptomcruise.missy.v2.data.armed.ArmedPageUi
import com.toptomcruise.missy.v2.data.armed.ArmedRowUi
import com.toptomcruise.missy.v2.data.contact.ContactProblem
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import com.toptomcruise.missy.v2.data.deal.FactActionAvailability
import com.toptomcruise.missy.v2.data.draft.RewriteChoice
import com.toptomcruise.missy.v2.data.handoff.LastHandoffReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperProblem
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReport
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperState
import com.toptomcruise.missy.v2.data.handoff.RecorderSource
import com.toptomcruise.missy.v2.data.handoff.RecorderSourceKind
import com.toptomcruise.missy.v2.data.draft.PendingAnswerAvailability
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.MissyNoticeBar
import com.toptomcruise.missy.v2.designsystem.MissyScreenSwap
import com.toptomcruise.missy.v2.designsystem.MissySnackbarSlot
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.localSourceRef
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 示意稿各狀態的測試／預覽入口。真實 App 走 T1App + T1Presenter；
 * 這裡只把同一批畫面元件用固定資料點亮，讓每個狀態都能單獨截圖與驗收。
 */
@Composable
fun T1CatalogApp(
    id: T1StateId,
    insets: androidx.compose.foundation.layout.WindowInsets? = null,
    actions: T1Actions = NoActions,
    onOpenSettings: () -> Unit = {},
    onRequestMicrophone: () -> Unit = {},
) {
    T1CatalogScreen(catalogUi(id), insets, actions, onOpenSettings, onRequestMicrophone, testTag = "t1:${id.name}")
}

/** 同一份骨架，但畫面狀態由呼叫端提供：debug 目錄的示範入口會改這份狀態來走真流程。 */
@Composable
fun T1CatalogScreen(
    ui: T1Ui,
    insets: androidx.compose.foundation.layout.WindowInsets? = null,
    actions: T1Actions = NoActions,
    onOpenSettings: () -> Unit = {},
    onRequestMicrophone: () -> Unit = {},
    testTag: String? = null,
) {
    MissyTheme {
        Box(Modifier.fillMaxSize().then(if (testTag != null) Modifier.testTag(testTag) else Modifier)) {
            CompositionLocalProvider(LocalArmedStatus provides ui.armed.enabled) {
            T1InsetsFrame(dark = ui.screen == T1Screen.Recording, insets = insets) {
                Box(Modifier.fillMaxSize()) {
                    if (ui.contactEditor != null) {
                        ContactEditorScreen(ui, actions)
                    } else {
                        MissyScreenSwap(ui.screen, rank = ::screenRank, modifier = Modifier.fillMaxSize()) { screen ->
                            Box(Modifier.fillMaxSize().testTag("missy-screen:${screen.name}")) {
                                when (screen) {
                                    T1Screen.Home -> HomeScreen(ui, actions, onOpenSettings = onOpenSettings, onRequestMicrophone = onRequestMicrophone)
                                    T1Screen.Recording -> RecordingScreen(ui, actions)
                                    T1Screen.Processing -> ProcessingScreen(ui, actions)
                                    T1Screen.Transcript -> TranscriptOnlyScreen(ui, actions)
                                    T1Screen.Pager -> PagerScreen(ui, actions)
                                    T1Screen.Draft -> DraftScreen(ui, actions, brandPickerSeed = catalogBrandPickerSeed(ui.stateId))
                                    T1Screen.Due -> DueScreen(ui, actions)
                                    T1Screen.Settings -> SettingsScreen(ui, actions)
                                    T1Screen.Armed -> ArmedScreen(ui, actions)
                                    T1Screen.CallRecording -> CallHelperScreen(ui, actions)
                                    T1Screen.BrandList -> BrandListScreen(ui, actions)
                                    T1Screen.Brand -> BrandScreen(ui, actions)
                                    T1Screen.Deal -> DealScreen(ui, actions)
                                    T1Screen.Skipped -> SkippedCallsScreen(ui, actions); T1Screen.MeetingPrep -> Unit
                                    T1Screen.CompanyInfo -> CompanyInfoScreen(ui, actions)
                                }
                            }
                        }
                    }
                    ui.deletePrompt?.let { DraftDeleteSheet(it, actions) }
                    if (ui.screen != T1Screen.Draft && ui.screen != T1Screen.Transcript) {
                        ui.notice?.let { notice ->
                            MissySnackbarSlot(aboveBottomNav = ui.screen == T1Screen.Home || ui.screen == T1Screen.BrandList || ui.screen == T1Screen.Brand) {
                                MissyNoticeBar(
                                    message = notice.message,
                                    actionLabel = notice.undo?.let { stringResource(R.string.missy_snackbar_undo) },
                                    onAction = { notice.undo?.let { actions.undo(it.clientMutationId) } },
                                    reasons = notice.reasons,
                                    onReason = { reason ->
                                        val mapped = suppressionReasonOfLabel(reason)
                                        val undo = notice.undo
                                        if (undo != null && mapped != null) {
                                            actions.recordTodoRemovalReason(undo.clientMutationId, mapped)
                                        }
                                        actions.notice("已記下原因：$reason")
                                    },
                                )
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

internal fun catalogUi(id: T1StateId): T1Ui {
    if (id.group == SKIP_CATALOG_GROUP) return skipCatalogUi(id).copy(stateId = id)
    if (id.group == COMPANY_INFO_CATALOG_GROUP) return companyInfoCatalogUi(id).copy(stateId = id)
    val draft = draftFixture(id)
    val transcript = transcriptFixture(id)
    val processing = processingFixture(id)
    val recording = recordingFixture(id)
    val home = homeFixture(id, draft, processing)
    var sync = SyncView(true, 0)
    if (id == T1StateId.C2 || id == T1StateId.C10 || id == T1StateId.D8 ||
        id == T1StateId.D9 || id == T1StateId.G5 || id == T1StateId.S3O
    ) {
        sync = SyncView(false, 1)
    }
    val sheet = when (id) {
        T1StateId.A4 -> SheetState(SheetKind.Storage)
        T1StateId.B3 -> SheetState(SheetKind.StopConfirm)
        else -> null
    }
    val callHelper = callHelperFixture(id)
    return T1Ui(
        screen = when {
            id in CALL_HELPER_RECORDING_STATES -> T1Screen.CallRecording
            id == T1StateId.H1 || id == T1StateId.H2 -> T1Screen.Settings
            id in setOf(
                T1StateId.A0, T1StateId.A0E, T1StateId.A1, T1StateId.A3, T1StateId.A4,
                T1StateId.A5, T1StateId.A6, T1StateId.A7, T1StateId.A8,
                T1StateId.B4, T1StateId.C8, T1StateId.D0, T1StateId.D1, T1StateId.D1B,
            ) || id in setOf(T1StateId.F1, T1StateId.F2, T1StateId.F3, T1StateId.F4, T1StateId.F5, T1StateId.F6, T1StateId.F7) -> T1Screen.Home
            id in setOf(T1StateId.B1, T1StateId.B2, T1StateId.B3) -> T1Screen.Recording
            id in setOf(T1StateId.C1, T1StateId.C2, T1StateId.C3, T1StateId.C4, T1StateId.C5, T1StateId.C6, T1StateId.C7, T1StateId.C9, T1StateId.C10) -> T1Screen.Processing
            id == T1StateId.C9T -> T1Screen.Transcript
            id == T1StateId.D1P || id == T1StateId.FP -> T1Screen.Pager
            id in setOf(T1StateId.N3, T1StateId.N10, T1StateId.N12) -> T1Screen.Due
            id == T1StateId.S4 || id == T1StateId.K3 || id == T1StateId.K11 || id == T1StateId.K30 -> T1Screen.Brand
            id == T1StateId.K19 || id == T1StateId.K33 || id == T1StateId.K34 || id == T1StateId.K35 -> T1Screen.BrandList
            id in setOf(
                T1StateId.S9, T1StateId.S9C, T1StateId.S9L, T1StateId.S9F,
                T1StateId.S27, T1StateId.S27H, T1StateId.S27U,
                T1StateId.S28, T1StateId.S29, T1StateId.S30, T1StateId.S31, T1StateId.S32, T1StateId.S33,
                T1StateId.S8, T1StateId.S23, T1StateId.S24, T1StateId.S25,
                T1StateId.K1, T1StateId.K2, T1StateId.G1, T1StateId.G3, T1StateId.G5,
                T1StateId.S34, T1StateId.S35, T1StateId.S36, T1StateId.S37, T1StateId.S38, T1StateId.S39,
            ) -> T1Screen.Deal
            id in setOf(
                T1StateId.K4, T1StateId.K5, T1StateId.K6, T1StateId.K7, T1StateId.K8, T1StateId.K9, T1StateId.K10,
                T1StateId.K17, T1StateId.K18, T1StateId.K20, T1StateId.K21, T1StateId.K22, T1StateId.K23,
                T1StateId.K24, T1StateId.K25, T1StateId.K26, T1StateId.K27,
                T1StateId.K28, T1StateId.K29, T1StateId.K31,
            ) -> T1Screen.Deal
            id == T1StateId.G2 || id == T1StateId.G4 -> T1Screen.Settings
            id in setOf(T1StateId.CAL10, T1StateId.CAL11, T1StateId.CAL12, T1StateId.CAL13) -> T1Screen.Settings
            id == T1StateId.ARM_A1 || id == T1StateId.ARM_A2 -> T1Screen.Home
            id in setOf(T1StateId.ARM_B1, T1StateId.ARM_B2, T1StateId.ARM_B4, T1StateId.ARM_B5, T1StateId.ARM_B6, T1StateId.ARM_B7, T1StateId.ARM_B8, T1StateId.ARM_B9, T1StateId.ARM_B11, T1StateId.ARM_B12, T1StateId.ARM_B13) -> T1Screen.Armed
            else -> T1Screen.Draft
        },
        callHelper = callHelper?.first ?: CallHelperView(),
        callHelperSheet = callHelper?.second,
        home = home,
        recording = recording,
        processing = processing,
        draft = if (id in setOf(T1StateId.S1, T1StateId.S2, T1StateId.S3, T1StateId.S5) || id in BRAND_PICKER_STATES) {
            when (id) {
                T1StateId.S1, T1StateId.S5 -> draft?.copy(
                    title = "門市導入訪談",
                    brand = null,
                    brandMonogram = "會",
                    dateLabel = "12月10日（四）",
                    deal = dealFixture(id),
                )
                T1StateId.S2 -> draft?.copy(
                    title = "官網改版討論",
                    brand = null,
                    brandMonogram = "會",
                    dateLabel = "12月18日（五）",
                    durationLabel = T1Format.duration(36 * 60_000L),
                    deal = dealFixture(id),
                )
                T1StateId.S3, T1StateId.S3Q, T1StateId.S3A, T1StateId.S3N, T1StateId.S3I, T1StateId.S3O -> draft?.copy(
                    title = "品牌合作討論",
                    brand = null,
                    brandMonogram = "會",
                    dateLabel = "12月15日（二）",
                    durationLabel = T1Format.duration(22 * 60_000L),
                    deal = dealFixture(id),
                )
                else -> draft
            }
        } else draft,
        brandPage = if (
            id == T1StateId.S4 || id == T1StateId.G1 || id == T1StateId.G3 || id == T1StateId.G5 ||
            id in setOf(
                T1StateId.S9, T1StateId.S9C, T1StateId.S9L, T1StateId.S9F,
                T1StateId.S27, T1StateId.S27H, T1StateId.S27U,
                T1StateId.S28, T1StateId.S29, T1StateId.S30, T1StateId.S31, T1StateId.S32, T1StateId.S33,
                T1StateId.S8, T1StateId.S23, T1StateId.S24, T1StateId.S25,
                T1StateId.K1, T1StateId.K2, T1StateId.K3, T1StateId.K11, T1StateId.K30,
            )
        ) {
            if (id == T1StateId.K11) {
                brandLifeFixture()
            } else {
                brandFixture(
                    when (id) {
                        T1StateId.K1 -> emptyList()
                        T1StateId.K2 -> listOf(catalogChen)
                        T1StateId.K3 -> listOf(catalogLin, catalogChen)
                        T1StateId.K30 -> listOf(catalogLin.copy(deleteFailed = true), catalogChen)
                        else -> emptyList()
                    },
                )
            }
        } else null,
        brandList = when (id) {
            T1StateId.K19 -> BrandListView(emptyList(), ready = true, loading = false)
            T1StateId.K33 -> BrandListView(catalogStagedBrands, ready = true, loading = false)
            T1StateId.K34, T1StateId.K35 -> BrandListView(
                catalogStagedBrands,
                ready = true,
                loading = false,
                import = catalogImport(applied = id == T1StateId.K35),
            )
            else -> null
        },
        dealPage = when (id) {
            T1StateId.S34, T1StateId.S35 -> catalogStagedDeal
            T1StateId.S36 -> catalogSuggestedDeal
            T1StateId.S37 -> catalogProgressDeal
            T1StateId.S38 -> catalogManyMeetingsDeal
            T1StateId.S39 -> catalogPendingDeal
            else -> dealDetailFixture(id)
        },
        dealStagePanel = if (id == T1StateId.S34) {
            DealStagePanelView(token = 1, dealId = "deal_wudian", current = DealPhase.PROPOSAL, online = true)
        } else {
            null
        },
        expectedClosePanel = if (id == T1StateId.S35) {
            ExpectedClosePanelView(
                token = 1, dealId = "deal_wudian", current = "2027-01-30", basis = catalogCloseBasis, missy = true,
                today = java.time.LocalDate.of(2026, 12, 24), online = true,
            )
        } else {
            null
        },
        statusCompose = when (id) {
            T1StateId.S28 -> StatusUpdateComposeView("deal_wudian", "")
            T1StateId.S29 -> StatusUpdateComposeView("deal_wudian", CATALOG_UPDATE_LONG)
            T1StateId.S31 -> StatusUpdateComposeView("deal_wudian", "今天聊了一下", StatusUpdateAlertUi.UNCLEAR)
            T1StateId.S32 -> StatusUpdateComposeView("deal_wudian", CATALOG_UPDATE_NOTE, StatusUpdateAlertUi.OFFLINE)
            T1StateId.S33 -> StatusUpdateComposeView("deal_wudian", CATALOG_UPDATE_NOTE, leaveConfirm = true)
            else -> null
        },
        statusProcessing = if (id == T1StateId.S30) {
            StatusUpdateProcessingView("deal_wudian", CATALOG_UPDATE_NOTE, CATALOG_UPDATE_AT)
        } else {
            null
        },
        statusPager = if (id == T1StateId.S8 || id == T1StateId.S25) {
            val todos = dealDetailFixture(T1StateId.S8)?.todos.orEmpty()
            StatusUpdatePagerView(
                dealId = "deal_wudian",
                suggestionId = "sugg_catalog",
                index = 1,
                brandName = "晴禾選品",
                shortName = "五店擴點",
                brandMonogram = "晴",
                timeLabel = CATALOG_UPDATE_AT,
                quotes = listOf(CATALOG_UPDATE_NOTE),
                suggestedFacts = listOf(
                    DealUpdateItemView(DealUpdateItemKindUi.ADD_FACT, "暫緩", CATALOG_UPDATE_NOTE),
                ),
                updatedTodos = listOf(
                    DealUpdateItemView(
                        DealUpdateItemKindUi.UPDATE_TODO,
                        "週五寄五店導入時程給林經理",
                        CATALOG_UPDATE_NOTE,
                        dueLabel = "12月25日（五）",
                        newText = "下週一寄五店導入時程給林經理",
                        previousDueLabel = "12月18日（五）",
                    ),
                ),
                revisedLetters = listOf(
                    DealUpdateItemView(
                        DealUpdateItemKindUi.REVISE_LETTER,
                        "Email 信稿：今日門市導入訪談重點與下週三對齊",
                        CATALOG_UPDATE_NOTE,
                        reason = "上線延期到 4\u00A0月\u00A06\u00A0日",
                        changes = listOf(
                            DealUpdateFieldChangeView(
                                "主旨",
                                "今日門市導入訪談重點與下週三對齊",
                                "門市導入改為 4\u00A0月\u00A06\u00A0日上線",
                            ),
                            DealUpdateFieldChangeView(
                                "內文",
                                "林經理您好：今天聊到門市 POS 導入與欄位對照。",
                                "林經理您好：上線改到 4\u00A0月\u00A06\u00A0日，下週三照常對欄位。",
                            ),
                        ),
                    ),
                ),
                progressItems = listOf(
                    DealUpdateItemView(DealUpdateItemKindUi.SET_PROGRESS, "勾選「議價結果」", CATALOG_UPDATE_NOTE, index = 3),
                    DealUpdateItemView(
                        DealUpdateItemKindUi.SET_PROGRESS,
                        "付款方式：匯款",
                        CATALOG_UPDATE_NOTE,
                        newText = "匯款",
                        targetText = "支票",
                        index = 4,
                    ),
                ),
                todos = todos,
                closeTodoIds = setOf("todo_wudian_2"),
            )
        } else {
            null
        },
        dealUpdates = if (id == T1StateId.S23) {
            listOf(
                DealUpdateCardView(
                    suggestionId = "sugg_catalog",
                    dealId = "deal_wudian",
                    timeLabel = CATALOG_UPDATE_AT,
                    quotes = listOf(CATALOG_UPDATE_NOTE),
                    items = listOf(
                        DealUpdateItemView(DealUpdateItemKindUi.ADD_FACT, "暫緩", CATALOG_UPDATE_NOTE),
                        DealUpdateItemView(
                            DealUpdateItemKindUi.CLOSE_TODO,
                            "週五寄五店導入時程給林經理",
                            CATALOG_UPDATE_NOTE,
                            dueLabel = "12月18日（五）",
                        ),
                    ),
                    previewTitle = "暫緩",
                ),
            )
        } else {
            emptyList()
        },
        statusApplyActive = id == T1StateId.S24,
        contactEditor = contactEditorFixture(id),
        contactCard = contactEditorFixture(id)?.let(::catalogContactCard),
        mailContacts = mailContactsFixture(id),
        callNameSave = when (id) {
            T1StateId.CALL_C7 -> draft?.let { CallNameSaveView(it.draftId, "周明德", error = "沒有網路，連上後再試") }
            T1StateId.CALL_C7X -> draft?.let {
                CallNameSaveView(
                    it.draftId, "周明德", error = "這筆聯絡人已在其他裝置更新，請確認後再存",
                    cloudNotice = ContactCloudNoticeView("周明得", "店長", "chou@qinghe.example", listOf("晴禾選品")),
                )
            }
            else -> null
        },
        gmail = when (id) {
            T1StateId.G2 -> GmailView(
                state = com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi.CONNECTED,
                email = "tom@mg.example",
            )
            T1StateId.G3 -> GmailView(
                state = com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi.EXPIRED,
                email = "tom@mg.example",
            )
            T1StateId.G4 -> GmailView(
                state = com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi.NOT_CONNECTED,
                busy = true,
                retryAvailable = true,
            )
            T1StateId.G5 -> GmailView(
                state = com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi.EXPIRED,
                email = "tom@mg.example",
                message = "連不上 Gmail，請檢查網路後再試一次。",
                retryAvailable = true,
            )
            else -> GmailView()
        },
        armed = armedCatalogFixture(id),
        calendar = when (id) {
            T1StateId.ARM_B11 -> CalendarView(allowed = true, calendars = listOf("work" to "工作", "personal" to "個人", "family" to "家庭", "holiday" to "假日").map { (id, name) -> CalendarRowView(id, name, if (id == "personal") "tom@personal.example" else if (id == "family") "shared@family.example" else "tom@toptom.example", false) }, selectedCount = 0, summaryLabel = "0${NO_BREAK_SPACE}個", catalogLoaded = true)
            T1StateId.CAL12, T1StateId.CAL13 -> CalendarView(
                allowed = true,
                readFailed = id == T1StateId.CAL13,
                calendars = listOf(
                    CalendarRowView("work", "工作", "tom@toptom.example", selected = true),
                    CalendarRowView("personal", "個人", "tom@personal.example", selected = false),
                    CalendarRowView("family", "家庭", "shared@family.example", selected = false),
                    CalendarRowView("holiday", "假日", "tom@toptom.example", selected = false),
                ),
                selectedCount = 1,
                summaryLabel = if (id == T1StateId.CAL13) "讀取失敗" else "1${NO_BREAK_SPACE}個",
                lastSuccessLabel = if (id == T1StateId.CAL13) "今天 09:10" else null,
                catalogLoaded = true,
            )
            T1StateId.CAL10, T1StateId.CAL11 -> CalendarView(allowed = false, summaryLabel = "未允許")
            else -> CalendarView()
        },
        calendarPage = when (id) {
            T1StateId.CAL11 -> CalendarPage.NOT_ALLOWED
            T1StateId.CAL12 -> CalendarPage.SELECTION
            T1StateId.CAL13 -> CalendarPage.READ_FAILED
            T1StateId.ARM_B11 -> CalendarPage.SELECTION
            else -> CalendarPage.NONE
        },
        due = dueFixture(id),
        transcript = transcript,
        deletePrompt = when (id) {
            T1StateId.D2M -> catalogCallDeletePrompt
            T1StateId.D2D -> catalogManualDeletePrompt
            else -> null
        },
        sync = sync,
        sheet = sheet,
        tab = when (id) {
            T1StateId.D13, T1StateId.D13F, T1StateId.D13N -> DraftTab.Summary
            T1StateId.D5, T1StateId.D5H, T1StateId.D5L, T1StateId.D5O, T1StateId.D5Q, T1StateId.D5R, T1StateId.D5A, T1StateId.D5X, T1StateId.D6, T1StateId.D12A -> DraftTab.Todo
            T1StateId.D7, T1StateId.D7G, T1StateId.D7E, T1StateId.D7A, T1StateId.D7L, T1StateId.D8, T1StateId.D9, T1StateId.D10, T1StateId.D7R -> DraftTab.Mail
            T1StateId.D11, T1StateId.D11T, T1StateId.D11G, T1StateId.D11W, T1StateId.D11A, T1StateId.D11V, T1StateId.D11F, T1StateId.D11E, T1StateId.D11S, T1StateId.D11N, T1StateId.D11P, T1StateId.D11Q, T1StateId.D11D -> DraftTab.Transcript
            in CONTACT_MAIL_STATES -> DraftTab.Mail
            else -> DraftTab.Summary
        },
        mailMode = if (id == T1StateId.D7L) MailMode.Line else MailMode.Email,
        login = if (id == T1StateId.A0E) LoginView(message = "登入沒有成功，再試一次") else LoginView(),
        notificationVisible = id == T1StateId.D0,
        notice = when (id) {
            T1StateId.S27U -> NoticeView(
                "已完成「整理 POS 欄位對照表寄給林經理」",
                UndoView("cm_demo_deal_todo", "已完成「整理 POS 欄位對照表寄給林經理」"),
            )
            T1StateId.S24 -> NoticeView("已更新案情", UndoView("cm_demo_status_apply", "已更新案情"))
            T1StateId.S25 -> NoticeView("已復原")
            else -> null
        },
        pagerIndex = if (id == T1StateId.D1P || id == T1StateId.FP) 0 else null,
        playback = when (id) {
            T1StateId.E1P -> PlaybackView("04:12", playing = true, positionMs = 3_000, durationMs = 8_000)
            T1StateId.E1F -> PlaybackView("04:12", playing = false, positionMs = 0, durationMs = 8_000, error = "這段原音暫時打不開")
            else -> null
        },
        stateId = id,
    )
}

private fun dueFixture(id: T1StateId): DueView? {
    if (id != T1StateId.N3 && id != T1StateId.N10 && id != T1StateId.N12) return null
    val done = id == T1StateId.N10
    val removed = id == T1StateId.N12
    val dueState = when {
        removed -> TodoState.TODO_STATE_DISMISSED
        done -> TodoState.TODO_STATE_DONE
        else -> TodoState.TODO_STATE_ADDED
    }
    return DueView(
        todoId = "todo_catalog",
        draftId = "draft_1",
        text = "整理 POS 欄位對照表",
        dueChip = "今天到期",
        dueDateLabel = "12月14日（一）",
        todayLabel = "12月14日（一）${NO_BREAK_SPACE}·${NO_BREAK_SPACE}今天",
        timecode = "04:12",
        quote = "總部只看 POS 匯出格式對不對得上",
        sourceRef = localSourceRef {
            deviceId = "device_test"
            recordingId = "rec_1"
            startMs = 252_000
            endMs = 260_000
            localDigest = "digest_1"
            excerpt = "總部只看 POS 匯出格式對不對得上"
        },
        state = dueState,
        done = done,
        removed = removed,
        sync = MutationSyncView.Synced,
        nextTodoId = if (done) "todo_catalog_next" else null,
        othersCount = if (done) 1 else 0,
        actions = catalogActions(dueState),
    )
}

private fun catalogActions(state: TodoState) = TodoActionAvailability(
    complete = state == TodoState.TODO_STATE_ADDED || state == TodoState.TODO_STATE_SUGGESTED,
    snooze = state != TodoState.TODO_STATE_SNOOZED,
    remove = state != TodoState.TODO_STATE_DISMISSED,
    // 示意稿也要跟資料層同一個答案：加入只給還沒決定的卡，回覆只給還開著的卡。
    add = state == TodoState.TODO_STATE_SUGGESTED,
    reply = state == TodoState.TODO_STATE_ADDED || state == TodoState.TODO_STATE_SUGGESTED,
    editText = state == TodoState.TODO_STATE_ADDED || state == TodoState.TODO_STATE_SUGGESTED,
)

private fun nextEventFixture(
    title: String = "晴禾選品門市導入訪談",
    timeLabel: String = "14:00–15:00",
    countdownLabel: String = "還有 ${numberWithUnit(25, "分鐘")}",
    startClock: String = "14:00",
    calendarName: String = "工作",
    updated: Boolean = false,
    key: String = "work|ev_catalog|0",
) = HomeNextEvent.Present(
    occurrenceKey = key,
    title = title,
    timeLabel = timeLabel,
    countdownLabel = countdownLabel,
    startClock = startClock,
    calendarName = calendarName,
    updated = updated,
)

private fun armedRow(key: String, title: String, meta: String, checked: Boolean) = ArmedRowUi(key, title, meta, checked)
private val armE5 = armedRow("e5", "采盟實業・合作洽談", "15:45–16:15\u00A0·\u00A0工作", false); private val armE2 = armedRow("e2", "拜訪晴禾選品・五店擴點討論", "14:00–15:00\u00A0·\u00A0工作", true)
private val armE3 = armedRow("e3", "每週進度會議", "15:00–15:30\u00A0·\u00A0工作", true); private val armE6 = armedRow("e6", "泓宇科技・年度提案", "16:30–17:30\u00A0·\u00A0工作", true)
private val armE4 = armedRow("e4", "晚間聚餐", "19:00–20:00\u00A0·\u00A0工作", false)
private fun armedCatalogFixture(id: T1StateId): ArmedPageUi = when (id) {
    T1StateId.ARM_A2 -> ArmedPageUi(enabled = true); T1StateId.ARM_B1 -> ArmedPageUi(enabled = false)
    T1StateId.ARM_B2 -> ArmedPageUi(enabled = true, judging = true)
    T1StateId.ARM_B4 -> ArmedPageUi(enabled = true, attention = listOf(armE5), willRecord = listOf(armE2, armE3, armE6), others = listOf(armE4))
    T1StateId.ARM_B5 -> ArmedPageUi(enabled = true, attention = listOf(armE5), willRecord = listOf(armE3, armE6), others = listOf(armE2.copy(checked = false), armE4))
    T1StateId.ARM_B6 -> ArmedPageUi(blocker = ArmedBlocker.MICROPHONE); T1StateId.ARM_B7 -> ArmedPageUi(blocker = ArmedBlocker.NOTIFICATIONS)
    T1StateId.ARM_B8 -> ArmedPageUi(blocker = ArmedBlocker.CALENDAR); T1StateId.ARM_B9 -> ArmedPageUi(blocker = ArmedBlocker.CALENDAR_SELECTION)
    T1StateId.ARM_B12 -> ArmedPageUi(enabled = true, modelOffline = true, attention = listOf(armE2.copy(checked = false), armE5, armE6.copy(checked = false), armE4), willRecord = listOf(armE3))
    T1StateId.ARM_B13 -> ArmedPageUi(enabled = true, others = listOf(armE4)); else -> ArmedPageUi()
}

private fun homeFixture(id: T1StateId, draft: DraftView?, processing: ProcessingView?): HomeView {
    val armedHome = id == T1StateId.ARM_A1 || id == T1StateId.ARM_A2
    val meeting = HomeView(
        nextEvent = if (armedHome) nextEventFixture(title = "拜訪晴禾選品・五店擴點討論", countdownLabel = "還有 ${numberWithUnit(if (id == T1StateId.ARM_A2) 22 else 25, "分鐘")}") else nextEventFixture(),
        armedPrompt = id == T1StateId.ARM_A1,
        online = id != T1StateId.C2,
        signedIn = true,
    )
    return when (id) {
        T1StateId.A0, T1StateId.A0E -> meeting.copy(signedIn = false)
        T1StateId.A1, T1StateId.A3, T1StateId.A4 -> meeting.copy(microphoneDenied = id == T1StateId.A3)
        T1StateId.A5 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "晴禾選品・五店擴點討論",
                timeLabel = "14:00–15:00",
                countdownLabel = "還有 ${numberWithUnit(25, "分鐘")}",
                calendarName = "工作",
            ),
        )
        T1StateId.A6 -> meeting.copy(nextEvent = HomeNextEvent.None)
        T1StateId.A7 -> meeting.copy(nextEvent = HomeNextEvent.Absent)
        T1StateId.A8 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "晴禾選品・五店擴點討論",
                timeLabel = "15:30–16:30",
                countdownLabel = "還有 ${numberWithUnit(1, "小時")} ${numberWithUnit(55, "分鐘")}",
                startClock = "15:30",
                calendarName = "工作",
                updated = true,
            ),
        )
        T1StateId.B1, T1StateId.B2 -> meeting.copy(recording = recordingFixture(id))
        T1StateId.B3 -> meeting.copy(recording = recordingFixture(id))
        T1StateId.B4 -> meeting.copy(
            interrupted = InterruptedView(
                recordingId = "rec_1",
                savedDurationLabel = T1Format.durationShort(32 * 60_000L),
                segmentsSaved = 3,
                interruptedLabel = "錄音在 14:32 中斷",
            ),
        )
        T1StateId.C1, T1StateId.C2, T1StateId.C3, T1StateId.C4, T1StateId.C5, T1StateId.C6, T1StateId.C7, T1StateId.C9, T1StateId.C10 ->
            meeting.copy(processings = listOfNotNull(processing), online = id != T1StateId.C10)
        T1StateId.C8 -> meeting.copy(processings = listOfNotNull(processing))
        T1StateId.D0, T1StateId.D1, T1StateId.D1B ->
            meeting.copy(drafts = listOf(draftCard(draft)))
        T1StateId.D12 -> meeting.copy(drafts = listOf(draftCard(draft)))
        T1StateId.F1 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "晴禾選品門市導入訪談",
                timeLabel = "09:30–10:30",
                countdownLabel = "還有 ${numberWithUnit(35, "分鐘")}",
                startClock = "09:30",
            ),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.F2 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "山霧設計品牌合作討論",
                timeLabel = "14:00–15:00",
                countdownLabel = "還有 ${numberWithUnit(10, "分鐘")}",
                startClock = "14:00",
            ),
            drafts = listOf(homeDraftCard("draft_a", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 2, todos = 3, letters = 1)),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.F3 -> meeting.copy(
            nextEvent = HomeNextEvent.None,
            drafts = listOf(
                homeDraftCard("draft_a", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 2, todos = 3, letters = 1),
                homeDraftCard("draft_b", "今天 14:00", "先合作一檔換季活動，費用與檔期下週再談。", pending = 1, todos = 2, letters = 1, brand = "山霧設計"),
            ),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.F4 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "泓宇科技季度回顧",
                timeLabel = "16:30–17:30",
                countdownLabel = "還有 ${numberWithUnit(1, "小時")} ${numberWithUnit(50, "分鐘")}",
                startClock = "16:30",
            ),
            processings = listOf(processingFixture(T1StateId.C1)!!.copy(startedLabel = "今天 14:00")),
            drafts = listOf(homeDraftCard("draft_a", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 2, todos = 3, letters = 1)),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.F5 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "泓宇科技季度回顧",
                timeLabel = "16:30–17:30",
                countdownLabel = "現在",
                startClock = "16:30",
            ),
            recording = recordingFixture(T1StateId.B1)!!.copy(elapsedLabel = "12:40", segmentsSaved = 2),
            drafts = listOf(
                homeDraftCard("draft_a", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 2, todos = 3, letters = 1),
                homeDraftCard("draft_b", "今天 14:00", "先合作一檔換季活動，費用與檔期下週再談。", pending = 1, todos = 2, letters = 1, brand = "山霧設計"),
            ),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.F6 -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "泓宇科技季度回顧",
                timeLabel = "16:30–17:30",
                countdownLabel = "還有 ${numberWithUnit(1, "小時")} ${numberWithUnit(5, "分鐘")}",
                startClock = "16:30",
            ),
            handledToday = listOf(
                homeDraftCard("draft_done", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 0, todos = 0, letters = 1, handled = true),
            ),
            drafts = listOf(homeDraftCard("draft_b", "今天 14:00", "先合作一檔換季活動，費用與檔期下週再談。", pending = 1, todos = 2, letters = 1, brand = "山霧設計")),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.F7 -> meeting.copy(
            nextEvent = HomeNextEvent.None,
            interrupted = InterruptedView(
                recordingId = "rec_1",
                savedDurationLabel = T1Format.durationShort(32 * 60_000L),
                segmentsSaved = 3,
                interruptedLabel = "錄音在 14:32 中斷",
            ),
            drafts = listOf(homeDraftCard("draft_a", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 2, todos = 3, letters = 1)),
            nextSnoozeLabel = "今天 17:00",
        )
        T1StateId.FP -> meeting.copy(
            nextEvent = nextEventFixture(
                title = "山霧設計品牌合作討論",
                timeLabel = "14:00–15:00",
                countdownLabel = "還有 ${numberWithUnit(10, "分鐘")}",
                startClock = "14:00",
            ),
            drafts = listOf(homeDraftCard("draft_a", "今天 09:30", "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入。", pending = 2, todos = 3, letters = 1)),
            nextSnoozeLabel = "今天 17:00",
        )
        else -> meeting
    }
}

private fun homeDraftCard(
    id: String,
    startedLabel: String,
    conclusion: String,
    pending: Int,
    todos: Int,
    letters: Int,
    handled: Boolean = false,
    brand: String? = null,
    startedToday: Boolean = true,
): DraftCardView = DraftCardView(
    draftId = id,
    recordingId = "rec_$id",
    brand = brand,
    brandMonogram = brand?.take(1) ?: "會",
    startedLabel = startedLabel,
    startedToday = startedToday,
    conclusion = conclusion,
    pendingOpen = pending,
    pendingAnswered = 0,
    todoOpen = todos,
    letterCount = letters,
    handled = handled,
    snoozedUntilMs = null,
    snoozedUntilLabel = null,
)

private fun draftCard(draft: DraftView?): DraftCardView = DraftCardView(
    draftId = draft?.draftId ?: "draft_1",
    recordingId = "rec_1",
    brand = "晴禾選品",
    brandMonogram = "晴",
    conclusion = draft?.summary?.conclusion ?: "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入",
    pendingOpen = draft?.pending?.count { it.status == PendingStatus.PENDING_STATUS_OPEN } ?: 2,
    pendingAnswered = draft?.pending?.count { it.status != PendingStatus.PENDING_STATUS_OPEN } ?: 0,
    todoOpen = draft?.todos?.count { it.state != TodoState.TODO_STATE_ADDED } ?: 3,
    letterCount = draft?.letters?.count { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL } ?: 1,
    handled = draft?.handled ?: false,
    callLabel = draft?.callLabel,
    personalCall = draft?.personalCall ?: false,
    callDraft = draft?.callDraft ?: false,
)

private fun recordingFixture(id: T1StateId): RecordingView? = when (id) {
    T1StateId.B1, T1StateId.B2, T1StateId.B3, T1StateId.B4 -> RecordingView(
        recordingId = "rec_1",
        elapsedLabel = "48:12",
        startedLabel = "14:00 開始",
        autoStopLabel = "15:10 自動停止",
        segmentsSaved = 5,
        levels = listOf(
            0.35f, 0.55f, 0.8f, 0.45f, 0.7f, 0.95f, 0.55f, 0.4f,
            0.75f, 0.6f, 0.42f, 0.68f, 0.5f, 0.3f, 0.62f, 0.44f,
        ),
        silencedLabel = if (id == T1StateId.B2) {
            "麥克風可能被其他 App 用走了，已 1${NO_BREAK_SPACE}分${NO_BREAK_SPACE}20${NO_BREAK_SPACE}秒沒收到聲音。"
        } else {
            null
        },
    )
    else -> null
}

private fun processingFixture(id: T1StateId): ProcessingView? = when (id) {
    T1StateId.C1, T1StateId.C2, T1StateId.C3, T1StateId.C4, T1StateId.C5, T1StateId.C6, T1StateId.C7, T1StateId.C8, T1StateId.C9, T1StateId.C9T, T1StateId.C10 -> {
        val empty = id == T1StateId.C9 || id == T1StateId.C9T
        val offline = id == T1StateId.C10
        val phase = when (id) {
            T1StateId.C2, T1StateId.C10 -> ProcessingPhases.Uploading
            T1StateId.C4, T1StateId.C5 -> ProcessingPhases.Drafting
            T1StateId.C6 -> ProcessingPhases.Failed
            T1StateId.C7 -> ProcessingPhases.Quota
            T1StateId.C8 -> ProcessingPhases.Uploading
            T1StateId.C9, T1StateId.C9T -> ProcessingPhases.Failed
            else -> ProcessingPhases.Uploading
        }
        val total = if (empty || offline) 1 else 5
        val done = when {
            empty -> 1
            offline -> 0
            id == T1StateId.C8 -> 2
            id in setOf(T1StateId.C4, T1StateId.C5, T1StateId.C6, T1StateId.C7) -> 5
            else -> 2
        }
        ProcessingView(
            recordingId = "rec_1",
            phase = phase,
            headline = when {
                empty -> "這段錄音沒有聽到說話"
                offline -> "等網路中"
                id == T1StateId.C2 -> "等網路中"
                id == T1StateId.C3 -> "有一段轉不出來"
                id == T1StateId.C4 -> "逐字稿好了，正在整理"
                id == T1StateId.C5 -> "比平常久一點，還在整理"
                id == T1StateId.C6 -> "摘要還沒整理出來"
                id == T1StateId.C7 -> "今天的整理次數用完了"
                id == T1StateId.C8 -> "正在整理這場會議"
                else -> "正在轉逐字稿"
            },
            subline = when {
                empty -> "麥克風有開著，但沒有收到能轉成文字的聲音。這場沒有摘要、信稿與待辦。"
                offline -> "聲音都安全存在手機，連上網路會自動接著轉"
                id == T1StateId.C2 -> "錄好的聲音都安全存在手機，連上網路會自動接著轉"
                id == T1StateId.C3 -> "其他段落照常繼續"
                id == T1StateId.C6 -> "逐字稿已存好在手機"
                id == T1StateId.C7 -> "逐字稿已存好在手機，明天 00:00 後會自動整理"
                else -> "可以先離開這頁，好了會通知你"
            },
            segmentsTotal = total,
            segmentsDone = done,
            segmentsSaved = total,
            segmentStates = (0 until total).map { index ->
                when {
                    id == T1StateId.C3 && index == 2 -> ProcessingCoordinator.PHASE_FAILED
                    index < done -> ProcessingCoordinator.PHASE_TRANSCRIBED
                    index == done -> ProcessingCoordinator.PHASE_UPLOADING
                    else -> ProcessingCoordinator.PHASE_LOCAL
                }
            },
            failedSegments = if (id == T1StateId.C3) listOf(2) else emptyList(),
            skippedSegments = emptyList(),
            missingRanges = if (id == T1StateId.C3) listOf(RangeView(20 * 60_000L, 30 * 60_000L)) else emptyList(),
            draftId = if (id in setOf(T1StateId.C4, T1StateId.C5, T1StateId.C6, T1StateId.C7)) "draft_1" else null,
            quotaLabel = null,
            detail = if (empty) ProcessingPhases.EmptyTranscript else "",
            durationLabel = T1Format.duration(48 * 60_000L + 12_000L),
            transcriptUntilLabel = "1月10日（日）",
        )
    }
    else -> null
}

private fun dealChoice(
    dealId: String,
    brandId: String,
    shortName: String,
    facts: Int,
    todos: Int,
) = DealChoiceView(dealId, brandId, shortName, facts, todos)

private fun dealSummaryFixtures(): Pair<DealSummaryView, DealSummaryView> {
    val wudian = DealSummaryView(
        dealId = "deal_wudian",
        shortName = "五店擴點",
        meddic = catalogMeddic,
        facts = listOf(
            DealFactView("fact_wudian_1", "五店：第一階段展店範圍", DealFactStateUi.CONFIRMED),
            DealFactView("fact_wudian_2", "商品主檔：由我方遠端協助匯入", DealFactStateUi.CONFIRMED),
        ),
        todos = listOf(
            DealTodoView("todo_wudian_1", "整理 POS 欄位對照表寄給林經理", "12月14日（一）"),
            DealTodoView("todo_wudian_2", "安排首週遠端協助匯入", "12月21日（一）"),
        ),
    )
    val web = DealSummaryView(
        dealId = "deal_web",
        shortName = "品牌官網改版",
        facts = listOf(
            DealFactView("fact_web_1", "官網改版範圍：首頁＋商品頁", DealFactStateUi.CONFIRMED),
            DealFactView("fact_web_2", "會員系統：改版後一起接上", DealFactStateUi.CONFIRMED),
        ),
        todos = listOf(
            DealTodoView("todo_web_1", "寄改版報價給林經理", "12月23日（三）"),
            DealTodoView("todo_web_2", "整理現有商品頁清單", "12月25日（五）"),
        ),
    )
    return wudian to web
}

private val BRAND_PICKER_STATES = setOf(
    T1StateId.S3Q, T1StateId.S3A, T1StateId.S3N, T1StateId.S3I, T1StateId.S3O,
)

private fun catalogBrandPickerSeed(id: T1StateId?): BrandPickerSeed? = when (id) {
    T1StateId.CALL_C4, T1StateId.CALL_C9 -> BrandPickerSeed()
    T1StateId.S3Q -> BrandPickerSeed(query = "晴禾")
    T1StateId.S3A -> BrandPickerSeed(query = "山霧設計")
    T1StateId.S3N -> BrandPickerSeed(query = "晴禾選品", confirming = true)
    T1StateId.S3I -> BrandPickerSeed(query = "一".repeat(41))
    T1StateId.S3O -> BrandPickerSeed(
        query = "山霧設計",
        confirming = true,
        error = com.toptomcruise.missy.v2.data.deal.NewBrandStart.NO_NETWORK,
    )
    else -> null
}

private fun dealFixture(id: T1StateId): DraftDealView? {
    if (id in BRAND_PICKER_STATES) return dealFixture(T1StateId.S3)
    val (wudian, web) = dealSummaryFixtures()
    val wudianChoice = dealChoice("deal_wudian", "brand_qinghe", "五店擴點", 2, 2)
    val webChoice = dealChoice("deal_web", "brand_qinghe", "品牌官網改版", 2, 2)
    val all = listOf(
        wudianChoice,
        webChoice,
        dealChoice("deal_anniv", "brand_qinghe_life", "週年活動", 1, 1),
        dealChoice("deal_review", "brand_hongyu", "第四季回顧", 1, 1),
    )
    return when (id) {
        T1StateId.S1 -> DraftDealView(
            brandId = "brand_qinghe",
            brandDisplayName = "晴禾選品",
            dealId = "deal_wudian",
            shortName = "五店擴點",
            status = DealAssignmentStateUi.SUGGESTED,
            suggestedShortName = "門市導入",
            choices = listOf(webChoice),
            brandGroups = catalogBrandGroups,
            allChoices = all,
            // 示意狀態的按鈕都要真的按得下去（T1AllActionsTest 逐顆按）。
            actions = DealAssignmentAvailability(confirm = true, pick = true, create = true),
        )
        T1StateId.S5 -> DraftDealView(
            brandId = "brand_qinghe",
            brandDisplayName = "晴禾選品",
            dealId = "deal_wudian",
            shortName = "五店擴點",
            status = DealAssignmentStateUi.CONFIRMED,
            autoAssigned = true,
            suggestedShortName = "門市導入",
            choices = listOf(webChoice),
            brandGroups = catalogBrandGroups,
            allChoices = all,
            actions = DealAssignmentAvailability(confirm = false, pick = true, create = true),
        )
        T1StateId.S2 -> DraftDealView(
            brandId = "brand_qinghe",
            brandDisplayName = "晴禾選品",
            dealId = "deal_web",
            shortName = "品牌官網改版",
            status = DealAssignmentStateUi.CONFIRMED,
            suggestedShortName = "門市導入",
            choices = listOf(wudianChoice),
            allChoices = all,
            previousDeal = wudian,
            actions = DealAssignmentAvailability(confirm = true, pick = true, create = true),
        )
        T1StateId.S3 -> DraftDealView(
            brandId = "brand_shanwu",
            brandDisplayName = "未命名品牌",
            dealId = "",
            shortName = "",
            status = DealAssignmentStateUi.UNASSIGNED,
            suggestedShortName = "品牌合作",
            choices = emptyList(),
            allChoices = all,
            // 選品牌或案子：依品牌分組列出所有品牌的案子（S3）；猜不到的品牌沒有自己的案子，
            // 所以第一組就是清單上的第一個品牌。
            brandGroups = catalogBrandGroups,
            actions = DealAssignmentAvailability(confirm = true, pick = true, create = true),
        )
        else -> null
    }
}

private val catalogBrandGroups = listOf(
    BrandDealGroupView(
        brandId = "brand_qinghe",
        brandDisplayName = "晴禾選品",
        deals = listOf(
            DealOptionView("deal_wudian", "五店擴點"),
            DealOptionView("deal_web", "品牌官網改版"),
        ),
    ),
    BrandDealGroupView(
        brandId = "brand_qinghe_life",
        brandDisplayName = "晴禾生活",
        deals = listOf(DealOptionView("deal_anniv", "週年活動")),
    ),
    BrandDealGroupView(
        brandId = "brand_hongyu",
        brandDisplayName = "泓宇科技",
        deals = listOf(DealOptionView("deal_review", "第四季回顧")),
    ),
)

private val catalogBrands = listOf(
    KnownBrandView("brand_qinghe", "晴禾選品"),
    KnownBrandView("brand_qinghe_life", "晴禾生活"),
    KnownBrandView("brand_hongyu", "泓宇科技"),
)
private val catalogChen = ContactCardView(
    id = "contact_chen", name = "陳怡君", title = "行銷主任", company = "晴禾選品股份有限公司",
    brandNames = listOf("晴禾選品"), phoneMasked = "0922-***-222", email = "chen@qinghe.example",
    brandIds = listOf("brand_qinghe"),
)
private val catalogLin = ContactCardView(
    id = "contact_lin", name = "林彥廷", title = "採購經理", company = "晴禾選品股份有限公司",
    brandNames = listOf("晴禾選品", "晴禾生活"), phoneMasked = "0912-***-678", email = "lin@qinghe.example",
    brandIds = listOf("brand_qinghe", "brand_qinghe_life"),
)
private fun contactEditorFixture(id: T1StateId): ContactEditorView? {
    val base = ContactEditorView(
        contextBrandId = "brand_qinghe", contextBrandName = "晴禾選品",
        selectedBrandIds = listOf("brand_qinghe"), knownBrands = catalogBrands,
    )
    val filled = base.copy(
        name = "林彥廷", phone = "0912-345-678", lineName = "彥廷 Lin", email = "lin@qinghe.example",
        selectedBrandIds = listOf("brand_qinghe", "brand_qinghe_life"), dirty = true,
    )
    val reviewed = base.copy(
        name = "林彥廷", phone = "0912-345-678", lineName = "彥廷 Lin", email = "lin@qinghe.example",
        company = "晴禾選品股份有限公司", title = "採購經理", companyPhone = "02-2712-3456",
        phoneExtension = "208", taxId = "24567891",
        origin = com.toptomcruise.missy.v2.data.contact.ContactOrigin.CARD,
        selectedBrandIds = listOf("brand_qinghe"), dirty = true,
        scan = CardScanView(CardScanPhase.REVIEW, source = CardScanSource.PICKER, progress = 1f, placeholder = CardPreviewPlaceholder.SAMPLE_CARD),
    )
    return when (id) {
        T1StateId.K4 -> base.copy(problems = listOf(ContactProblem.NAME_REQUIRED, ContactProblem.CONTACT_METHOD_REQUIRED))
        T1StateId.K5 -> filled.copy(
            moreExpanded = true, company = "晴禾選品股份有限公司", title = "採購經理",
            companyPhone = "02-2712-3456", phoneExtension = "208", taxId = "24567891",
        )
        T1StateId.K6 -> base.copy(
            name = "另一個人", phone = "0922-111-222", lineName = "另一人的 LINE", email = "another@example.com",
            existing = catalogChen, existingReason = "手機", dirty = true,
        )
        T1StateId.K7 -> filled.copy(leaveConfirm = true)
        T1StateId.K8 -> filled.copy(failed = true)
        T1StateId.K9 -> filled.copy(saving = true)
        T1StateId.K10 -> filled.copy(
            contactId = "contact_lin", moreExpanded = true, dirty = false,
            company = "晴禾選品股份有限公司", title = "採購經理",
            companyPhone = "02-2712-3456", phoneExtension = "208", taxId = "24567891",
        )
        T1StateId.K17 -> filled.copy(
            pendingNewBrands = listOf(PendingNewBrandView("新光茶飲", "brand_req_catalog_1")),
            dirty = true,
        )
        T1StateId.K18 -> filled.copy(
            pendingNewBrands = listOf(PendingNewBrandView("新光茶飲", "brand_req_catalog_2")),
            failed = true,
            saveError = "沒有網路，連上後再試",
            dirty = true,
        )
        T1StateId.K20 -> base.copy(scan = CardScanView(CardScanPhase.SOURCE))
        T1StateId.K21 -> base.copy(scan = CardScanView(CardScanPhase.RECOGNIZING, source = CardScanSource.PICKER, progress = 0.64f, placeholder = CardPreviewPlaceholder.SAMPLE_CARD))
        T1StateId.K22 -> reviewed
        T1StateId.K23 -> base.copy(scan = CardScanView(CardScanPhase.FAILED, source = CardScanSource.PICKER))
        T1StateId.K24 -> base.copy(scan = CardScanView(CardScanPhase.UNREADABLE, source = CardScanSource.PICKER))
        T1StateId.K25 -> base.copy(scan = CardScanView(CardScanPhase.PERMISSION_DENIED))
        T1StateId.K26 -> base.copy(
            problems = listOf(ContactProblem.NAME_REQUIRED, ContactProblem.CONTACT_METHOD_REQUIRED),
            dirty = true,
            scan = CardScanView(CardScanPhase.REVIEW, source = CardScanSource.PICKER, progress = 1f, noFieldsRecognized = true, placeholder = CardPreviewPlaceholder.BLANK_PAPER),
        )
        T1StateId.K27 -> reviewed.copy(leaveConfirm = true)
        // 別台改過／刪掉的提示只剩「既有聯絡人掃名片後核對」這條表單路會出現（票 #375 起平常是點字就改）。
        T1StateId.K28 -> reviewed.copy(
            contactId = "contact_lin",
            cloudNotice = ContactCloudNoticeView("林彥廷", "採購副理", "lin.new@qinghe.example", listOf("晴禾選品")),
        )
        T1StateId.K29 -> reviewed.copy(contactId = "contact_lin", goneElsewhere = true)
        T1StateId.K31 -> filled.copy(contactId = "contact_lin", failed = true, failedTitle = "沒有刪除", saveError = "沒有網路，連上後再試")
        else -> null
    }
}

/** 聯絡人頁是同一張卡（票 #375）：已存在的那一位照表單的字畫。 */
private fun catalogContactCard(ed: ContactEditorView): ContactCardState? = ed.contactId?.let { id ->
    ContactCardState(
        contactId = id,
        values = mapOf(
            ContactField.NAME to ed.name,
            ContactField.PHONE to ed.phone,
            ContactField.LINE_NAME to ed.lineName,
            ContactField.EMAIL to ed.email,
            ContactField.COMPANY to ed.company,
            ContactField.TITLE to ed.title,
            ContactField.COMPANY_PHONE to ed.companyPhone,
            ContactField.EXTENSION to ed.phoneExtension,
            ContactField.TAX_ID to ed.taxId,
        ),
        brandIds = ed.selectedBrandIds,
        knownBrands = ed.knownBrands,
        expanded = ed.moreExpanded,
    )
}

private val catalogLinNoEmail = catalogLin.copy(email = "")
private val CONTACT_MAIL_STATES = setOf(
    T1StateId.K12, T1StateId.K13, T1StateId.K14, T1StateId.K15, T1StateId.K16, T1StateId.K32,
)

private fun mailContactsFixture(id: T1StateId): MailContactsView? = when (id) {
    T1StateId.K12 -> MailContactsView(
        letterId = "letter_email", brandId = "brand_qinghe", brandName = "晴禾選品",
        contacts = listOf(catalogLinNoEmail, catalogChen),
        recipients = listOf(MailRecipientRowView(0, "林彥廷", "", editingEmail = true, pendingContactName = "林彥廷")),
        recipientContactId = "contact_lin", recipientNoEmail = true, pendingRecipientName = "林彥廷",
    )
    T1StateId.K13 -> MailContactsView(
        letterId = "letter_email", brandId = "brand_qinghe", brandName = "晴禾選品",
        contacts = listOf(catalogLinNoEmail, catalogChen),
        recipients = listOf(MailRecipientRowView(0, "林彥廷", "", editingEmail = true, pendingContactName = "林彥廷")),
        recipientContactId = "contact_lin", recipientNoEmail = true, pendingRecipientName = "林彥廷",
        pickerOpen = true, pickerRowIndex = 0,
    )
    T1StateId.K14 -> MailContactsView(
        letterId = "letter_email", brandId = "brand_qinghe", brandName = "晴禾選品",
        contacts = listOf(catalogLin, catalogChen),
        recipients = listOf(MailRecipientRowView(0, "林彥廷", "lin@qinghe.example")),
        recipientContactId = "contact_lin",
    )
    T1StateId.K15 -> MailContactsView(
        letterId = "letter_email", brandId = "brand_qinghe", brandName = "晴禾選品",
        contacts = listOf(catalogLinNoEmail, catalogChen),
        recipients = listOf(
            MailRecipientRowView(
                0,
                "林彥廷",
                "",
                editingEmail = true,
                emailDraft = "lin@qinghe.example",
                updateFailed = "聯絡人已存好，信稿沒有更新，可以再試一次",
                pendingContactName = "林彥廷",
            ),
        ),
        recipientContactId = "contact_lin", recipientNoEmail = true, pendingRecipientName = "林彥廷",
        emailDraft = "lin@qinghe.example", updateFailed = "聯絡人已存好，信稿沒有更新，可以再試一次",
    )
    T1StateId.K16 -> MailContactsView(
        letterId = "letter_email", brandId = "brand_qinghe", brandName = "晴禾選品",
        contacts = listOf(catalogLin, catalogChen),
        recipients = listOf(MailRecipientRowView(0, "林彥廷", "lin@qinghe.example")),
        changedNotice = "收件人有變動，請再選一次",
    )
    T1StateId.K32 -> MailContactsView(
        letterId = "letter_email", brandId = "brand_qinghe", brandName = "晴禾選品",
        contacts = listOf(catalogLin, catalogChen),
        recipients = listOf(
            MailRecipientRowView(
                0,
                "林彥廷",
                "",
                editingEmail = true,
                emailDraft = "lin@qinghe.example",
                updateFailed = "這筆聯絡人已在其他裝置更新，請確認後再存",
                pendingContactName = "林彥廷",
                cloudNotice = ContactCloudNoticeView("林彥廷", "採購副理", "lin.new@qinghe.example", listOf("晴禾選品")),
            ),
        ),
        recipientContactId = "contact_lin", recipientNoEmail = true, pendingRecipientName = "林彥廷",
        emailDraft = "lin@qinghe.example",
    )
    else -> null
}

private val catalogStagedBrands = listOf(
    BrandRowView("brand_qinghe", "晴禾選品", 2, DealPhase.PROPOSAL, BrandSection.ACTIVE),
    BrandRowView("brand_shanlan", "山嵐茶屋", 1, DealPhase.PROSPECT, BrandSection.PROSPECT),
    BrandRowView("brand_empty", "木語生活", 0),
    BrandRowView("brand_xingsen", "星森書店", 1, DealPhase.WON, BrandSection.ENDED),
)

/** 票 #411：三格有依據、一格待確認、兩格缺口，五種樣式都看得到。 */
internal val catalogMeddic: List<MeddicCell> by lazy {
    fun source(key: String, state: MeddicState, day: Int, statement: String, quote: String = "", answer: String = "") =
        MeddicSource(
            draftId = "draft_meddic_$day",
            facetKey = key,
            state = state,
            atMs = day.toLong(),
            date = java.time.LocalDate.of(2026, 12, day),
            title = if (day == 10) "擴點月會" else "匯入時程確認",
            kindLabel = "會議",
            statement = statement,
            quotes = listOfNotNull(quote.ifEmpty { null }),
            answer = answer,
        )
    meddicCells(
        listOf(
            source("E", MeddicState.EVIDENCE, 10, "總部決定預算", "總部這邊就能簽"),
            source("E", MeddicState.NEEDS_REVIEW, 3, "還不確定是誰簽"),
            source("M", MeddicState.NEEDS_REVIEW, 10, "省下多少人工還沒講清楚"),
            source("D1", MeddicState.CONFIRMED, 10, "要能接現有 POS", "要能接我們現在的收銀系統"),
            source("D2", MeddicState.MANUAL, 3, "先試一家再全上", answer = "先在一家店試兩週"),
        ),
    )
}

internal val catalogCloseBasis = com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder()
    .setDraftId("draft_catalog")
    .setQuote("預計 ${numberWithUnit(1, "月")} ${numberWithUnit(30, "日")}簽約")
    .setOccurredAt(com.google.protobuf.Timestamp.newBuilder().setSeconds(1_797_465_600L))
    .build()

private val catalogStagedDeal = DealSummaryView(
    dealId = "deal_wudian",
    shortName = "五店擴點",
    facts = emptyList(),
    todos = emptyList(),
    stage = DealPhase.PROPOSAL,
    stageHistory = listOf(
        DealStageChangeView(DealPhase.PROSPECT, DealPhase.PROPOSAL, 1_797_465_600_000L),
    ),
    expectedClose = com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
        .setDate("2027-01-30")
        .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY)
        .setRevision(1)
        .setBasis(catalogCloseBasis)
        .build(),
    meddic = catalogMeddic,
    autoActions = catalogAutoActions,
)

/** 票 #412：你定過日期、Missy 又估另一天。 */
private val catalogSuggestedDeal = catalogStagedDeal.copy(
    expectedClose = com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
        .setDate("2027-01-15")
        .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN)
        .setRevision(2)
        .setSuggestion(
            com.toptomcruise.missy.v2.ExpectedCloseSuggestion.newBuilder().setDate("2027-01-30").setBasis(catalogCloseBasis),
        )
        .build(),
)

/** 票 #413：這一階做完了、有建議；勾選類帶備註、條件類有填值。 */
internal val catalogProgressDeal = catalogStagedDeal.copy(
    stage = DealPhase.NEGOTIATION,
    progress = DealProgressUi(
        revision = 3,
        entries = listOf(
            com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("negotiation_outcome").setDone(true).setNote("折扣談定").setRevision(1)
                .setRecordedAt(com.google.protobuf.Timestamp.newBuilder().setSeconds(1_797_465_600L)),
            com.toptomcruise.missy.v2.DealProgressEntry.newBuilder()
                .setItemId("payment_method").setRevision(1).setValue(
                    com.toptomcruise.missy.v2.DealTermValue.newBuilder()
                        .setPaymentMethod(com.toptomcruise.missy.v2.DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER),
                ),
        ).map { it.build() }.associateBy { it.itemId },
        done = setOf("negotiation_outcome", "payment_method"),
        suggestion = StageSuggestion(DealPhase.WON, listOf("negotiation_outcome", "payment_method")),
        today = LocalDate.of(2026, 12, 15),
    ),
)

/** 票 #396：往來的三種列（會議、人工紀錄、更新狀況），讓整頁按鈕掃描按得到。 */
private val catalogTimeline = timelineSpine(
    listOf(
        TimelineItem(TimelineKind.MEETING, LocalDate.of(2026, 12, 15), 1, hasTranscript = true, draftId = "draft_catalog"),
        TimelineItem(TimelineKind.NOTE, LocalDate.of(2026, 12, 18), 2, title = "寄了樣品給王經理", noteId = "note_catalog"),
        TimelineItem(TimelineKind.UPDATE, LocalDate.of(2026, 12, 19), 3, suggestionId = "upd_catalog", updateCount = 2),
    ),
    LocalDate.of(2026, 12, 20),
)

private fun brandLifeFixture(): BrandPageView = BrandPageView(
    brandId = "brand_qinghe_life",
    note = "付款走月結 60\u00A0天",
    brandDisplayName = "晴禾生活",
    deals = listOf(
        DealSummaryView(
            dealId = "deal_anniv",
            shortName = "週年活動",
            facts = listOf(DealFactView("fact_anniv", "週年活動想擴大合作", DealFactStateUi.CONFIRMED, asksNow = false)),
            todos = emptyList(),
        ),
    ),
    contacts = listOf(catalogLin),
)

private fun brandFixture(contacts: List<ContactCardView> = emptyList()): BrandPageView {
    val (wudian, web) = dealSummaryFixtures()
    return BrandPageView(
        brandId = "brand_qinghe",
        brandDisplayName = "晴禾選品",
        deals = listOf(wudian, web),
        contacts = contacts,
    )
}

/** S9：已確認＋客戶希望；S9C 改成已確認後；S9L 稍後中；S9F 送出失敗等重試。 */
private const val CATALOG_UPDATE_NOTE = "林經理剛來電，說本季先暫緩"
private const val CATALOG_UPDATE_AT = "12月22日（二）15:58"
private const val CATALOG_UPDATE_LONG = "林經理 12/22 15:42\n剛跟你們業務通完電話：本季先暫緩，等五店改善案確認後再重啟。\n週五的導入時程先不用寄，商品主檔匯入也先停。\n等改善案有結果我再跟你說，謝謝。"

private fun dealDetailFixture(id: T1StateId): DealSummaryView? {
    if (id in setOf(T1StateId.S8, T1StateId.S23, T1StateId.S24, T1StateId.S25)) {
        val todoActions = TodoActionAvailability(complete = true, snooze = true, remove = true, editText = true)
        val closed = id == T1StateId.S24
        val todos = listOf(
            DealTodoView("todo_wudian_1", "整理 POS 欄位對照表寄給林經理", "12月14日（一）", actions = todoActions),
            DealTodoView(
                "todo_wudian_2",
                "週五寄五店導入時程給林經理",
                "12月18日（五）",
                closedByUpdate = closed,
                actions = if (closed) TodoActionAvailability.None else todoActions,
            ),
            DealTodoView("todo_wudian_3", "安排首週遠端協助匯入", "12月21日（一）", actions = todoActions),
        )
        val facts = mutableListOf(
            DealFactView("fact_wudian_confirmed", "五店：第一階段展店範圍", DealFactStateUi.CONFIRMED, asksNow = false),
            DealFactView("fact_wudian_main", "商品主檔：由我方遠端協助匯入", DealFactStateUi.CONFIRMED, asksNow = false),
            DealFactView(
                factId = "fact_wudian_hope",
                text = "五店同月上線",
                state = DealFactStateUi.CUSTOMER_HOPE,
                source = DealFactSourceView(quote = "希望五店同月上線", chip = "會議 00:12"),
                asksNow = true,
                actions = FactActionAvailability(promote = true, snooze = true),
            ),
        )
        if (closed) {
            facts += DealFactView(
                factId = "fact_update_1",
                text = "暫緩",
                state = DealFactStateUi.CONFIRMED,
                source = DealFactSourceView(
                    quote = CATALOG_UPDATE_NOTE,
                    chip = "你補充的",
                    isBusinessSupplement = true,
                    timeLabel = CATALOG_UPDATE_AT,
                ),
                asksNow = false,
            )
        }
        return DealSummaryView("deal_wudian", "五店擴點", facts, todos)
    }
    if (id in setOf(
            T1StateId.S27, T1StateId.S27H, T1StateId.S27U,
            T1StateId.S28, T1StateId.S29, T1StateId.S30, T1StateId.S31, T1StateId.S32, T1StateId.S33,
        )
    ) {
        val todoActions = TodoActionAvailability(complete = true, snooze = true, remove = true, editText = true)
        val allTodos = listOf(
            DealTodoView("todo_wudian_1", "整理 POS 欄位對照表寄給林經理", "12月14日（一）", actions = todoActions),
            DealTodoView("todo_wudian_2", "週五寄五店導入時程給林經理", "12月18日（五）", actions = todoActions),
            DealTodoView("todo_wudian_3", "安排首週遠端協助匯入", "12月21日（一）", actions = todoActions),
        )
        val confirmed = DealFactView("fact_wudian_confirmed", "五店：第一階段展店範圍", DealFactStateUi.CONFIRMED, asksNow = false)
        val source = DealFactSourceView(quote = "希望五店同月上線", chip = "會議 00:12")
        val hope = DealFactView(
            factId = "fact_wudian_hope",
            text = "五店同月上線",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = source,
            asksNow = true,
            actions = FactActionAvailability(promote = true, snooze = true),
        )
        return DealSummaryView(
        timeline = catalogTimeline,
            dealId = "deal_wudian",
            shortName = "五店擴點",
            facts = listOf(confirmed, hope),
            todos = if (id == T1StateId.S27U) allTodos.drop(1) else allTodos,
        )
    }
    if (id !in setOf(
            T1StateId.S9, T1StateId.S9C, T1StateId.S9L, T1StateId.S9F, T1StateId.K1, T1StateId.K2,
            T1StateId.G1, T1StateId.G3, T1StateId.G5,
        )
    ) {
        return null
    }
    val confirmed = DealFactView(
        factId = "fact_wudian_confirmed",
        text = "五店：第一階段展店範圍",
        state = DealFactStateUi.CONFIRMED,
        asksNow = false,
    )
    val source = DealFactSourceView(quote = "希望五店同月上線", chip = "會議 00:12")
    val hope = when (id) {
        T1StateId.S9C -> DealFactView(
            factId = "fact_wudian_hope",
            text = "五店同月上線",
            state = DealFactStateUi.CONFIRMED,
            source = source,
            asksNow = false,
        )
        T1StateId.S9L -> DealFactView(
            factId = "fact_wudian_hope",
            text = "五店同月上線",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = source,
            asksNow = false,
            laterUntilMs = 1_767_000_000_000L,
        )
        T1StateId.S9F -> DealFactView(
            factId = "fact_wudian_hope",
            text = "五店同月上線",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = source,
            asksNow = true,
            actions = FactActionAvailability.None,
            sync = MutationSyncView(
                state = MutationSyncStateUi.REJECTED,
                clientMutationId = "cm_fact_demo",
                rejection = MutationRejectionUi.OTHER,
                onlineAction = true,
                retryEnabled = true,
            ),
        )
        else -> DealFactView(
            factId = "fact_wudian_hope",
            text = "五店同月上線",
            state = DealFactStateUi.CUSTOMER_HOPE,
            source = source,
            asksNow = true,
            actions = FactActionAvailability(promote = true, snooze = true),
        )
    }
    return DealSummaryView(
        dealId = "deal_wudian",
        shortName = "五店擴點",
        facts = listOf(confirmed, hope),
        todos = emptyList(),
        meddic = catalogMeddic,
    )
}

private fun draftFixture(id: T1StateId): DraftView? {
    val isDraftState = id.name.startsWith("D") || id.name.startsWith("E") || id.name.startsWith("CALL_") || id == T1StateId.FP ||
        id in setOf(T1StateId.S1, T1StateId.S2, T1StateId.S3, T1StateId.S5) || id in CONTACT_MAIL_STATES || id in BRAND_PICKER_STATES
    if (!isDraftState) return null
    val answeredQ1 = id == T1StateId.D3S || id == T1StateId.D3E || id == T1StateId.D12 || id == T1StateId.D2W
    val answeredBoth = id == T1StateId.D12
    val q1Statement = if (answeredQ1) "預算由總部營運長核准" else "預算由總部財務長核准"
    val t1State = when (id) {
        T1StateId.D12, T1StateId.D12A, T1StateId.D5A, T1StateId.S5 -> TodoState.TODO_STATE_ADDED
        T1StateId.D5L -> TodoState.TODO_STATE_SNOOZED
        else -> TodoState.TODO_STATE_SUGGESTED
    }
    val t2State = when (id) {
        T1StateId.D12, T1StateId.D12A, T1StateId.S5 -> TodoState.TODO_STATE_ADDED
        T1StateId.D6 -> TodoState.TODO_STATE_DISMISSED
        else -> TodoState.TODO_STATE_SUGGESTED
    }
    val t3State = if (id == T1StateId.D12 || id == T1StateId.D12A || id == T1StateId.S5) TodoState.TODO_STATE_ADDED else TodoState.TODO_STATE_SUGGESTED
    val todos = listOf(
        TodoView(
            id = "t1",
            text = "整理 POS 欄位對照表寄給林經理",
            dueLabel = "12月14日（一）",
            dueState = TodoDueState.TODO_DUE_STATE_FIXED,
            timecode = "11:05",
            quote = "週一我請資訊部把現在 POS 匯出的欄位範例整理一份給你。",
            state = t1State,
            autoState = if (id == T1StateId.S5) com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED else com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED,
            dealLabel = if (id == T1StateId.S5) "五店擴點" else "",
            snoozedUntil = if (id == T1StateId.D5L) 1_766_000_000_000L else null,
            acceptsInput = false,
            quickReplies = emptyList(),
            actions = catalogActions(t1State),
        ),
        TodoView(
            id = "t2",
            text = "安排首週遠端協助匯入商品主檔",
            dueLabel = if (id == T1StateId.D5Q) "12月14日（一）" else "期限待確認",
            dueState = if (id == T1StateId.D5Q) TodoDueState.TODO_DUE_STATE_FIXED else TodoDueState.TODO_DUE_STATE_PENDING,
            dueSource = if (id == T1StateId.D5Q) com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY else com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT,
            timecode = "09:42",
            quote = "導入第一週如果能遠端先幫我們把商品主檔對好，推廣會順利很多。",
            state = t2State,
            autoState = if (id == T1StateId.S5) com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_MODIFIED else com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED,
            dealLabel = if (id == T1StateId.S5) "品牌官網改版" else "",
            snoozedUntil = null,
            acceptsInput = true,
            quickReplies = listOf("這週五前", "下週一前"),
            actions = catalogActions(t2State),
        ),
        TodoView(
            id = "t3",
            text = "下週三（12月16日）14:00 和林經理對欄位與導入起始日",
            dueLabel = "12月16日（三）",
            dueState = TodoDueState.TODO_DUE_STATE_FIXED,
            timecode = "13:20",
            quote = "下週三下午兩點我這邊空著，我們直接對欄位跟導入起始日。",
            state = t3State,
            autoState = if (id == T1StateId.S5) com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED else com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED,
            dealLabel = if (id == T1StateId.S5) "五店擴點" else "",
            snoozedUntil = null,
            acceptsInput = false,
            quickReplies = emptyList(),
            actions = catalogActions(t3State),
        ),
    ) + if (id == T1StateId.S5) listOf(
        TodoView(
            id = "t4",
            text = "寄送官網改版報價給林經理",
            dueLabel = "12月15日（二）",
            dueState = TodoDueState.TODO_DUE_STATE_FIXED,
            timecode = "14:10",
            quote = "下週二前我把官網改版報價寄給你。",
            state = TodoState.TODO_STATE_ADDED,
            autoState = com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED,
            dealLabel = "品牌官網改版",
            snoozedUntil = null,
            acceptsInput = false,
            quickReplies = emptyList(),
            actions = catalogActions(TodoState.TODO_STATE_ADDED),
        ),
        TodoView(
            id = "t5",
            text = "約林經理確認第二家門市上線時間",
            dueLabel = "期限待確認",
            dueState = TodoDueState.TODO_DUE_STATE_PENDING,
            timecode = "15:10",
            quote = "第二家門市的時間我再跟同事確認。",
            state = TodoState.TODO_STATE_SUGGESTED,
            snoozedUntil = null,
            acceptsInput = false,
            quickReplies = emptyList(),
            actions = catalogActions(TodoState.TODO_STATE_SUGGESTED),
        ),
    ) else emptyList()
    val attachment = AttachmentView("att_1", "POS欄位對照表.xlsx", "48${NO_BREAK_SPACE}KB")
    val withAttachment = id == T1StateId.D7A
    val emailParagraphs = listOf(
        ParagraphView("林經理您好：", null),
        ParagraphView("謝謝今天撥空。我們先以兩家旗艦門市導入，商品主檔由我們在首週遠端協助匯入。", null),
        ParagraphView("週一收到 POS 欄位範例後，我會整理對照表給您。", null),
        ParagraphView("下週三（12月16日）14:00 我們再對欄位與導入起始日。", null),
    )
    val email = LetterView(
        id = "letter_email",
        channel = LetterChannel.LETTER_CHANNEL_EMAIL,
        to = when (id) {
            T1StateId.K12, T1StateId.K13, T1StateId.K15, T1StateId.K32 -> listOf(Recipient.newBuilder().setName("林彥廷").setEmail("").build())
            T1StateId.K14, T1StateId.K16 -> listOf(Recipient.newBuilder().setName("林彥廷").setEmail("lin@qinghe.example").build())
            else -> listOf(Recipient.newBuilder().setName("林經理").setEmail("lin@qinghe.example").build())
        },
        cc = emptyList(),
        bcc = emptyList(),
        subject = "今日門市導入訪談重點與下週三對齊",
        // D7G 是空段落回歸情境：資料層曾把空行拆成一段，畫面必須自己濾掉。
        paragraphs = if (id == T1StateId.D7G) {
            listOf(
                emailParagraphs[0],
                ParagraphView("", null),
                emailParagraphs[1],
                ParagraphView("   ", null),
                emailParagraphs[2],
                emailParagraphs[3],
            )
        } else {
            emailParagraphs
        },
        attachments = if (withAttachment) listOf(attachment) else emptyList(),
        revision = 2,
        editedByHuman = id in setOf(T1StateId.D9, T1StateId.D10),
        // 示意稿沒有資料層；按鈕維持可按，才看得到要示範的編輯狀態。
        actions = com.toptomcruise.missy.v2.data.draft.LetterActionAvailability(
            editable = true,
            removableAttachmentIds = setOf(attachment.id),
        ),
    )
    val line = LetterView(
        id = "letter_line",
        channel = LetterChannel.LETTER_CHANNEL_LINE,
        to = emptyList(),
        cc = emptyList(),
        bcc = emptyList(),
        subject = "",
        paragraphs = listOf(
            ParagraphView(
                "林經理您好，謝謝今天撥空。我們先從兩家旗艦店開始，週一收到 POS 欄位範例後我會整理對照表給您，下週三（12月16日）14:00 再對欄位。",
                null,
            ),
        ),
        attachments = emptyList(),
        revision = 2,
        editedByHuman = false,
        actions = com.toptomcruise.missy.v2.data.draft.LetterActionAvailability(editable = true),
    )
    val pending = listOf(
        PendingView(
            id = "q1",
            label = "預算由誰核准",
            sentence = "預算由總部財務長核准",
            reason = "原話只說「總部這邊就能簽」，沒有提到是誰",
            quote = "「總部這邊就能簽」",
            timecode = "04:18",
            status = when {
                answeredBoth -> PendingStatus.PENDING_STATUS_ANSWERED
                answeredQ1 -> PendingStatus.PENDING_STATUS_ANSWERED
                else -> PendingStatus.PENDING_STATUS_OPEN
            },
            localAnswer = when {
                id == T1StateId.D2W -> ""
                answeredQ1 -> "林經理說由總部營運長核准"
                else -> ""
            },
        ),
        PendingView(
            id = "q2",
            label = "量化目標",
            sentence = "目標是兩家店第一個月客單提升 15%",
            reason = "原話只說「客單有沒有拉起來」，沒有提到數字",
            quote = "「如果第一個月兩家店的客單有拉起來，其他六家就會跟」",
            timecode = "31:05",
            status = if (answeredBoth) PendingStatus.PENDING_STATUS_ANSWERED else PendingStatus.PENDING_STATUS_OPEN,
            localAnswer = if (answeredBoth) "兩家店第一個月客單提升 10%" else "",
        ),
    )
    val framework = FrameworkView(
        name = "MEDDIC",
        facets = listOf(
            FacetView("M", "量化指標", "目標是兩家店第一個月客單提升 15%", emptyList(), "q2", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING),
            FacetView("E", "預算決策者", "預算由總部財務長核准", emptyList(), "q1", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING),
            FacetView("D1", "決策標準", "POS 匯出格式對得上就能簽", listOf("04:18"), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
            FacetView("D2", "決策流程", "資訊部週一給欄位範例，下週三（12月16日）對欄位，再由總部簽", listOf("11:05", "13:20"), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
            FacetView("I", "痛點", "店長很忙，導入首週需要遠端協助對好商品主檔", listOf("09:42"), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE),
            FacetView("C", "支持者", "林經理主動約下週三對欄位與導入起始日", listOf("13:20"), null, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED),
        ),
    )
    val suggestion = SuggestionView(
        id = "sugg_1",
        letterId = "letter_email",
        field = LetterField.LETTER_FIELD_BODY,
        paragraphIndex = 1,
        originalText = "謝謝今天撥空。我們先以兩家旗艦門市導入，商品主檔由我們在首週遠端協助匯入。",
        proposedText = "謝謝撥空。先從兩家旗艦店導入，首週我們遠端協助匯入商品主檔。",
        ask = RewriteChoice.SHORTER,
        pending = true,
    )
    val statements = buildMap {
        put("q1", q1Statement)
        put("q2", "目標是兩家店第一個月客單提升 15%")
        if (id == T1StateId.D13N) remove("q1")
    }
    val base = DraftView(
        draftId = "draft_1",
        recordingId = "rec_1",
        title = "晴禾選品門市導入訪談",
        brand = "晴禾選品",
        brandMonogram = "晴",
        dateLabel = "12月11日（五）",
        durationLabel = T1Format.duration(48 * 60_000L + 12_000L),
        audioUntilLabel = "12月18日（五）",
        transcriptUntilLabel = "1月10日（日）",
        handled = id == T1StateId.D12,
        skipped = id == T1StateId.D4,
        summary = SummaryView(
            conclusion = "先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入",
            points = listOf(
                SummaryPointView("總部只看 POS 匯出格式對不對得上，對上就能簽", null, "04:18"),
                SummaryPointView("店長很忙，首週希望我們遠端先把商品主檔對好", null, "09:42"),
                SummaryPointView("資訊部週一（12月14日）會給 POS 欄位範例", null, "11:05"),
                SummaryPointView(q1Statement, "q1", null),
                SummaryPointView("下週三（12月16日）14:00 對欄位與導入起始日", null, "13:20"),
            ).let { points ->
                // 示意「改這筆」的截圖把要改的那一題放第一，編輯框才在首屏。
                if (id == T1StateId.D3E) points.filter { it.pendingId == "q1" } else points
            },
            suggestion = "先回信確認週一會收到 POS 欄位範例，再約下週三的會。",
        ),
        framework = framework,
        pending = pending,
        todos = todos,
        autoActionsEnabled = id == T1StateId.S5,
        autoActions = if (id == T1StateId.S5) catalogAutoActions else emptyList(),
        letters = listOf(email, line),
        suggestions = if (id in setOf(T1StateId.D7R, T1StateId.D10)) listOf(suggestion) else emptyList(),
        transcript = null,
        read = id != T1StateId.D0,
        confirmableStatements = statements,
        pendingSync = if (id == T1StateId.D2W) {
            mapOf("q1" to MutationSyncView(MutationSyncStateUi.WAITING))
        } else {
            emptyMap()
        },
        // 示意稿也要跟資料層同一個答案：可確認的題目才有「確認無誤」，輸入框有字才能送出。
        pendingActions = pending.associate { card ->
            card.id to PendingAnswerAvailability(
                confirm = statements.containsKey(card.id),
                text = true,
                notDiscussed = true,
                neverAskAgain = true,
            )
        },
        suggestionActions = mapOf("sugg_1" to SuggestionDecisionAvailability(accept = true, keepOriginal = true)),
        todoSync = when (id) {
            T1StateId.D5R -> mapOf(
                "t2" to MutationSyncView(
                    MutationSyncStateUi.REJECTED,
                    "cm_demo_reject",
                    MutationRejectionUi.VERSION_CONFLICT,
                    replyText = "提前到這週五",
                ),
            )
            T1StateId.D5A -> mapOf(
                "t1" to MutationSyncView(
                    MutationSyncStateUi.REJECTED,
                    "cm_demo_add_reject",
                    MutationRejectionUi.VERSION_CONFLICT,
                ),
            )
            else -> emptyMap()
        },
        letterSync = if (id == T1StateId.D8 || id == T1StateId.D9) {
            mapOf("letter_email" to MutationSyncView(MutationSyncStateUi.WAITING))
        } else {
            emptyMap()
        },
        callLabel = if (id in setOf(T1StateId.D1B, T1StateId.D2B, T1StateId.D2M)) {
            CallLabelView("來電", "和林玉芬的通話")
        } else {
            null
        },
        personalCall = id in setOf(T1StateId.D1B, T1StateId.D2B, T1StateId.D2M),
        callDraft = id in setOf(T1StateId.D1B, T1StateId.D2B, T1StateId.D2M),
        deal = if (id in CONTACT_MAIL_STATES) {
            DraftDealView(
                brandId = "brand_qinghe",
                brandDisplayName = "晴禾選品",
                dealId = "deal_wudian",
                shortName = "五店擴點",
                status = DealAssignmentStateUi.CONFIRMED,
                suggestedShortName = "",
                choices = emptyList(),
                allChoices = emptyList(),
            )
        } else null,
    )
    if (id.name.startsWith("CALL_")) {
        val line = id == T1StateId.CALL_C9 || id == T1StateId.CALL_C10
        val brands = catalogBrands.map { CallBrandOptionView(it.id, it.name) }
        val match = when (id) {
            T1StateId.CALL_C4 -> CallMatchView(com.toptomcruise.missy.v2.data.contact.CallSource.PHONE_CALL, allBrands = brands)
            T1StateId.CALL_C5 -> CallMatchView(com.toptomcruise.missy.v2.data.contact.CallSource.PHONE_CALL, awaitingRemember = true, chosenBrandId = "brand_qinghe", chosenBrandName = "晴禾選品")
            T1StateId.CALL_C6, T1StateId.CALL_C7, T1StateId.CALL_C7X -> CallMatchView(com.toptomcruise.missy.v2.data.contact.CallSource.PHONE_CALL, contactName = "", remembered = true, chosenBrandId = "brand_qinghe", chosenBrandName = "晴禾選品")
            T1StateId.CALL_C9 -> CallMatchView(com.toptomcruise.missy.v2.data.contact.CallSource.LINE_CALL, lineName = "小周", allBrands = brands)
            T1StateId.CALL_C10 -> CallMatchView(com.toptomcruise.missy.v2.data.contact.CallSource.LINE_CALL, lineName = "小周", awaitingRemember = true, chosenBrandId = "brand_qinghe", chosenBrandName = "晴禾選品")
            else -> null
        }
        return base.copy(
            dateLabel = "12月20日（日）", durationLabel = numberWithUnit(if (line) 5 else 3, "分鐘"),
            pending = base.pending.take(1), todos = base.todos.take(2), letters = base.letters.take(1),
            callLabel = CallLabelView(if (line) "LINE 通話" else "來電", if (line) "這通 LINE 通話" else "這通通話"),
            callDraft = true, personalCall = false, callMatch = match,
        )
    }
    return base
}

private fun transcriptFixture(id: T1StateId): TranscriptView? {
    if (id == T1StateId.C9T) {
        return TranscriptView(
            recordingId = "rec_1",
            lines = emptyList(),
            missingRanges = emptyList(),
            audioExpiresLabel = "12月18日（五）",
            transcriptExpiresLabel = "1月10日（日）",
            audioRemoved = false,
            terms = emptyList(),
            audioExpiresAtMs = System.currentTimeMillis() + 7L * 86_400_000L,
            transcriptExpiresAtMs = System.currentTimeMillis() + 30L * 86_400_000L,
        )
    }
    val isTranscriptState = id.name.startsWith("D11") || id.name.startsWith("E") ||
        id in setOf(T1StateId.D2, T1StateId.D3, T1StateId.D3S, T1StateId.D4, T1StateId.D13, T1StateId.D13F,
            T1StateId.C1, T1StateId.C2, T1StateId.C3, T1StateId.C4, T1StateId.C5, T1StateId.C6, T1StateId.C7)
    if (!isTranscriptState) return null
    val corrected = id == T1StateId.D11A
    val speaker2Renamed = id == T1StateId.D11Q
    val lines = listOf(
        "我們現在線上店用${if (corrected) "91APP" else "九一APP"}，門市這邊是度度的 POS，會員點數放在 O card。",
        "POS 匯出格式只要對得上，總部這邊就能簽。",
        "了解，那吳寧良那邊也是這樣接嗎？",
        "對，他們之前也是用九一APP，後來才換掉。",
        "門市店長平常很忙，導入第一週如果能遠端先幫我們把商品主檔對好，推廣會順利很多。",
        "週一我請資訊部把現在 POS 匯出的欄位範例整理一份給你。",
        "度度那邊的欄位名稱跟你們不一樣，要對一下。",
        "下週三下午兩點我這邊空著，我們直接對欄位跟導入起始日。",
        "好，O card 的會員點數我們會一起看。",
        "九一APP 的訂單匯出也要對，不然會少一段。",
        "吳寧良的門市比較多，他們當初導了三個月。",
        "會員點數這塊先不動，等第二階段再說。",
        "O card 那邊我先問，看能不能匯出會員等級。",
        "如果第一個月兩家店的客單有拉起來，其他六家就會跟。好，那我們下週三見。",
    )
    val times = listOf("04:12", "04:18", "07:26", "09:40", "09:42", "11:05", "12:38", "13:20", "16:52", "18:05", "21:14", "22:30", "26:05", "31:05")
    val speakers = listOf("s2", "s2", "s1", "s1", "s1", "s1", "s2", "s2", "s1", "s2", "s2", "s1", "s2", "s2")
    val linesView = lines.mapIndexed { index, text ->
        val speaker = when {
            id == T1StateId.D11P && index in 3..5 -> "s2"
            else -> speakers[index]
        }
        TranscriptLineView(
            ordinal = index,
            speakerLabel = speaker,
            speakerName = when {
                id == T1StateId.D11Q && speaker == "s2" -> "林經理"
                speaker == "s1" -> "講者 1"
                else -> "講者 2"
            },
            startMs = times[index].split(":").let { it[0].toLong() * 60_000 + it[1].toLong() * 1000 },
            timecode = times[index],
            text = text,
            humanEdited = corrected,
            splitHint = if (index == 13) "好，" else null,
        )
    }
    return TranscriptView(
        recordingId = "rec_1",
        lines = linesView,
        missingRanges = if (id == T1StateId.D4) listOf(RangeView(20 * 60_000L, 30 * 60_000L)) else emptyList(),
        audioExpiresLabel = "12月18日（五）",
        transcriptExpiresLabel = "1月10日（日）",
        audioRemoved = id == T1StateId.E2 || id == T1StateId.E3,
        terms = listOf(
            TermView("賽博", "Cyberbiz", "11月20日（五）"),
            TermView("愛卡拉", "iKala", "11月20日（五）"),
            TermView("小舖", "Shopline", "12月2日（三）"),
        ),
        suspectTerms = setOf("九一APP", "吳寧良", "度度", "O card"),
        suggestions = mapOf(
            "九一APP" to "91APP",
            "吳寧良" to "無印良品",
            "度度" to "肚肚",
            "O card" to "Ocard",
        ),
        speakerSuggestions = listOf("林經理"),
        audioExpiresAtMs = when (id) {
            T1StateId.E2, T1StateId.E3 -> System.currentTimeMillis() - 86_400_000L
            else -> System.currentTimeMillis() + 7L * 86_400_000L
        },
        transcriptExpiresAtMs = when (id) {
            T1StateId.E3 -> System.currentTimeMillis() - 86_400_000L
            else -> System.currentTimeMillis() + 30L * 86_400_000L
        },
    )
}

// Keep the source panel's availability readable for catalog snapshots.
internal fun catalogSource(id: T1StateId): SourceAvailability = when (id) {
    T1StateId.E1 -> SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO
    T1StateId.E2 -> SourceAvailability.SOURCE_AVAILABILITY_AUDIO_EXPIRED
    T1StateId.E3 -> SourceAvailability.SOURCE_AVAILABILITY_TRANSCRIPT_EXPIRED
    else -> SourceAvailability.SOURCE_AVAILABILITY_OTHER_DEVICE
}

// 票 #183 目錄狀態：文字與數字都走同一份 CallHelperProjection，示意稿 E1–E12 的範例資料只在這裡。
private val CALL_HELPER_RECORDING_STATES = setOf(
    T1StateId.H3, T1StateId.H4, T1StateId.H4D, T1StateId.H5, T1StateId.H6, T1StateId.H6D,
    T1StateId.H7, T1StateId.H8, T1StateId.H9, T1StateId.H10,
)
private val CALL_HELPER_ZONE: ZoneId = ZoneId.of("Asia/Taipei")
private val CALL_HELPER_NOW: Long =
    LocalDateTime.of(2026, 12, 19, 14, 38).atZone(CALL_HELPER_ZONE).toInstant().toEpochMilli()

private fun catalogTime(hour: Int, minute: Int): Long =
    LocalDateTime.of(2026, 12, 19, hour, minute).atZone(CALL_HELPER_ZONE).toInstant().toEpochMilli()

private fun catalogSources(vararg enabled: RecorderSourceKind): List<RecorderSource> =
    RecorderSourceKind.entries.map { kind -> RecorderSource(kind, kind in enabled) }

private fun callHelperFixture(id: T1StateId): Pair<CallHelperView, CallHelperSheetKind?>? {
    fun view(
        reading: RecorderHelperReading?,
        checking: Boolean = false,
        last: LastHandoffReading = LastHandoffReading.None,
    ): CallHelperView = CallHelperProjection.view(reading, checking, last, CALL_HELPER_NOW, CALL_HELPER_ZONE)

    return when (id) {
        T1StateId.H1 -> view(null, checking = true) to null
        T1StateId.H2 -> view(
            RecorderHelperReading.Report(
                RecorderHelperReport(
                    RecorderHelperState.READY, null, 0, null,
                    catalogSources(RecorderSourceKind.PHONE, RecorderSourceKind.LINE_CALL),
                ),
            ),
            last = LastHandoffReading.Stored(catalogTime(14, 20)),
        ) to null
        T1StateId.H3 -> view(null, checking = true) to null
        T1StateId.H4 -> view(RecorderHelperReading.NotInstalled) to null
        T1StateId.H4D -> view(RecorderHelperReading.NotInstalled) to CallHelperSheetKind.DOWNLOAD_NOTICE
        T1StateId.H5 -> view(
            RecorderHelperReading.Report(
                RecorderHelperReport(RecorderHelperState.SETUP_INCOMPLETE, null, 0, null, catalogSources()),
            ),
        ) to null
        T1StateId.H6 -> view(
            RecorderHelperReading.UpdateRequired,
            last = LastHandoffReading.Stored(catalogTime(13, 40)),
        ) to null
        T1StateId.H6D -> view(
            RecorderHelperReading.UpdateRequired,
            last = LastHandoffReading.Stored(catalogTime(13, 40)),
        ) to CallHelperSheetKind.UPDATE_NOTICE
        T1StateId.H7 -> view(
            RecorderHelperReading.Report(
                RecorderHelperReport(
                    RecorderHelperState.UNAVAILABLE,
                    RecorderHelperProblem.NOT_RESTORED_AFTER_BOOT,
                    2,
                    catalogTime(13, 34),
                    catalogSources(RecorderSourceKind.PHONE),
                ),
            ),
            last = LastHandoffReading.Stored(catalogTime(13, 20)),
        ) to null
        T1StateId.H8 -> view(
            RecorderHelperReading.Report(
                RecorderHelperReport(
                    RecorderHelperState.READY, null, 0, null,
                    catalogSources(RecorderSourceKind.PHONE, RecorderSourceKind.LINE_CALL),
                ),
            ),
            last = LastHandoffReading.Stored(catalogTime(14, 20)),
        ) to null
        T1StateId.H9 -> view(RecorderHelperReading.Untrusted) to null
        T1StateId.H10 -> view(RecorderHelperReading.Unreadable) to null
        else -> null
    }
}

/** 票 #442：示意稿的那一批（35 家新的、3 家已經有、2 列看不懂）。 */
private fun catalogImport(applied: Boolean): BrandImportView {
    fun item(id: Int, name: String, person: String, phone: String = "") =
        ImportItem(id, name, listOf(ImportedContact(person, phone = phone)), note = "")
    val fresh = listOf(item(0, "山霧美業", "陳老闆", "0912-000-000"), item(1, "禾日選物", "周店長", "0922-000-000")) +
        (2 until 35).map { item(it, "虛構品牌 ${it + 1}", "王經理") }
    val existing = listOf("晴禾選品", "泓宇餐飲", "雲朵童裝").mapIndexed { index, name ->
        item(35 + index, name, "林經理").copy(kind = ImportKind.EXISTING, brandId = "brand_$index")
    }
    val session = ImportSession(
        batch = "catalog",
        rows = emptyList(),
        total = 40,
        over = false,
        stage = if (applied) ImportStage.APPLIED else ImportStage.PREVIEW,
        draft = ImportDraft(
            fresh + existing,
            listOf(UnclearRow(39, "", "周小姐 想要目錄"), UnclearRow(40, "", "下次再聊")),
        ),
        outcomes = if (applied) fresh.take(3).associate { it.id to ItemOutcome(done = true, brandId = "b${it.id}", createdBrand = true) } else emptyMap(),
    )
    return BrandImportView(
        open = true,
        // 加入後只示範三家，清單短一點。
        session = if (applied) session.copy(draft = session.draft.copy(items = fresh.take(3))) else session,
        additions = existing.associate { it.id to Additions("", 1) },
    )
}
