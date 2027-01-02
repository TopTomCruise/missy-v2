package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.decideSuggestion
import com.toptomcruise.missy.v2.data.createDealForDraft
import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 通用死按鈕探測：每個示意狀態都重新組一次，逐一按每個可點節點。
 * 按完必須有看得到的語意變化，或呼叫到一個真的 T1Actions；只有 unsupported 不算。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1AllActionsTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.A0)
    private val generation = mutableIntStateOf(0)
    private val recorder = Recorder()

    @Test
    fun everyClickableNodeHasAVisibleChangeOrARealAction() {
        compose.setContent {
            key(state.value, generation.intValue) {
                T1CatalogApp(
                    id = state.value,
                    actions = recorder,
                    onOpenSettings = recorder::openSettings,
                    onRequestMicrophone = recorder::requestMicrophone,
                )
            }
        }

        probeAll(T1StateId.entries.map { id -> id.name to { render(id) } })
    }

    /** 票 #527：對話傳檔的每個狀態（含選檔、收音、改值面板）每一顆都要有反應。 */
    @Test
    fun everyChatFileButtonHasAVisibleChangeOrARealAction() {
        val shown = mutableStateOf(chatFileStates.first().second)
        compose.setContent {
            key(generation.intValue) {
                T1CatalogScreen(catalogUi(T1StateId.K3))
                MissyTheme { MissySheet(MissyView(chat = shown.value), recorder) {} }
            }
        }
        probeAll(
            chatFileStates.map { (name, chat) ->
                name to {
                    shown.value = chat
                    generation.intValue++
                    compose.waitForIdle()
                }
            },
        )
    }

    /** 票 #498：第一次打開的問卷、示範、記真客戶與首頁多出來的幾塊，每一顆都要有反應。 */
    @Test
    fun everyOnboardingButtonHasAVisibleChangeOrARealAction() {
        val shown = mutableStateOf(onboardingStates.first().second)
        val actions = OnboardingRecorder(recorder::record)
        compose.setContent {
            key(generation.intValue) {
                val (view, home) = shown.value
                MissyTheme {
                    Box(Modifier.fillMaxSize()) {
                        if (view != null) {
                            OnboardingPage(view, home, actions, recorder, recorder::openSettings)
                        } else {
                            val block = checkNotNull(home)
                            Column { OnboardingHomeBlocks(block, true, actions, recorder) }
                            OnboardingHomeOverlays(block, actions, recorder::openSettings)
                        }
                    }
                }
            }
        }
        probeAll(
            onboardingStates.map { (name, state) ->
                name to {
                    shown.value = state
                    generation.intValue++
                    compose.waitForIdle()
                }
            },
        )
    }

    private class OnboardingRecorder(private val record: (String) -> Unit) : OnboardingActions {
        override fun retryStartup() = record("retryStartup")
        override fun edit(field: OnboardingField, value: String) = record("edit")
        override fun editUrl(value: String) = record("editUrl")
        override fun finishQuestionnaire() = record("finishQuestionnaire")
        override fun record(field: OnboardingField?) = record.invoke("record")
        override fun micAnswered(granted: Boolean) = record("micAnswered")
        override fun closeMicSheet() = record("closeMicSheet")
        override fun cancelRecording() = record("cancelRecording")
        override fun finishRecording() = record("finishRecording")
        override fun resendRecording() = record("resendRecording")
        override fun discardRecording() = record("discardRecording")
        override fun hideListening() = record("hideListening")
        override fun interruptRecording() = record("interruptRecording")
        override fun demoLeft() = record("demoLeft")
        override fun openNotificationSheet() = record("openNotificationSheet")
        override fun closeNotificationSheet() = record("closeNotificationSheet")
        override fun allowNotifications(openSettings: () -> Unit) = record("allowNotifications")
        override fun readUrl() = record("readUrl")
        override fun dismissUrlStatus() = record("dismissUrlStatus")
        override fun openPicker() = record("openPicker")
        override fun closePicker() = record("closePicker")
        override fun retryDemo() = record("retryDemo")
        override fun useGenericDemo() = record("useGenericDemo")
        override fun resumeDemo() = record("resumeDemo")
        override fun endDemo() = record("endDemo")
        override fun addDemoTodo() = record("addDemoTodo")
        override fun demoHome() = record("demoHome")
        override fun demoBrands() = record("demoBrands")
        override fun demoDeal() = record("demoDeal")
        override fun demoMissy() = record("demoMissy")
        override fun closeCapture() = record("closeCapture")
        override fun send(text: String): Boolean {
            record("send")
            return true
        }

        override fun speak() = record("speak")
        override fun feature(phrase: String) = record("feature")
        override fun dismissFeatures() = record("dismissFeatures")
        override fun undoDismissFeatures() = record("undoDismissFeatures")
        override fun openEditor() = record("openEditor")
        override fun closeEditor() = record("closeEditor")
        override fun saveEditor(values: List<String>) = record("saveEditor")
    }

    private fun probeAll(screens: List<Pair<String, () -> Unit>>) {
        val failures = mutableListOf<String>()
        screens.forEach { (name, show) ->
            show()
            val clickableCount = clickableNodes().size
            for (index in 0 until clickableCount) {
                show()
                val nodes = clickableNodes()
                if (index >= nodes.size) continue
                val node = nodes[index]
                val description = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("、").orEmpty()
                // MEDDIC 格子的動作是「捲到那張卡」；卡片已在畫面內時不會有可見位移，通用探測看不到。
                if (description.contains("，有依據") || description.contains("，待確認") || description.contains("，沒有依據")) continue
                val label = nodeLabel(node)
                val before = snapshot()
                recorder.reset()
                val action = node.config.getOrNull(SemanticsActions.OnClick)?.action
                val clicked = runCatching { action?.invoke() ?: false }.getOrDefault(false)
                if (!clicked) {
                    failures += "$name｜$label｜點擊失敗"
                    continue
                }
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
                compose.waitForIdle()
                val after = snapshot()
                if (recorder.real.isEmpty() && before == after) {
                    failures += "$name｜$label｜沒有可見變化，動作=${recorder.seen.ifEmpty { "無" }}"
                }
                val openedSourceSheet = !before.contains("播放") && after.contains("播放")
                if (openedSourceSheet && recorder.real.none { it == "source" }) {
                    failures += "$name｜$label｜來源面板不是從資料層開的（沒有呼叫 source）"
                }
            }
        }
        val report = java.io.File("build/reports/t1-all-actions-failures.txt").apply {
            parentFile?.mkdirs()
            writeText(failures.joinToString("\n"), Charsets.UTF_8)
        }
        assertTrue("按了沒反應的節點（詳見 ${report.absolutePath}）：\n${failures.joinToString("\n")}", failures.isEmpty())
    }

    private fun render(id: T1StateId) {
        state.value = id
        generation.intValue++
        compose.waitForIdle()
    }

    private fun clickableNodes(): List<androidx.compose.ui.semantics.SemanticsNode> {
        val all = compose.onAllNodes(SemanticsMatcher("所有節點") { true }).fetchSemanticsNodes()
        val dialogs = all.filter { it.config.getOrNull(SemanticsProperties.IsDialog) != null }
        val textFields = all.filter { it.config.getOrNull(SemanticsActions.SetText) != null }
        val visibleRoot = if (dialogs.isEmpty()) {
            all
        } else {
            all.filter { node -> dialogs.any { dialog -> dialog.contains(node) } }
        }
        return visibleRoot.filter { node ->
            val insideTextField = textFields.any { field -> field !== node && field.contains(node) }
            !insideTextField &&
                node.config.getOrNull(SemanticsActions.OnClick) != null &&
                node.config.getOrNull(SemanticsActions.SetText) == null &&
                node.config.getOrNull(SemanticsProperties.Disabled) == null &&
                node.boundsInRoot.width > 0f &&
                node.boundsInRoot.height > 0f
        }
    }

    private fun androidx.compose.ui.semantics.SemanticsNode.contains(other: androidx.compose.ui.semantics.SemanticsNode): Boolean =
        this === other || children.any { it.contains(other) }

    private fun nodeLabel(node: androidx.compose.ui.semantics.SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
            ?: node.config.getOrNull(SemanticsProperties.EditableText)?.text
            ?: node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString("、")
            ?: node.config.getOrNull(SemanticsProperties.Role)?.toString()
            ?: "（沒有文字）"

    private fun snapshot(): String {
        val nodes = compose.onAllNodes(SemanticsMatcher("所有節點") { true }).fetchSemanticsNodes()
        return nodes.joinToString("\n") { node ->
            buildString {
                append("|top=").append(node.boundsInRoot.top.toInt())
                node.config.getOrNull(SemanticsProperties.Text)?.let { append(it.joinToString("") { span -> span.text }) }
                node.config.getOrNull(SemanticsProperties.EditableText)?.let { append("|edit=").append(it.text) }
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.let { append("|desc=").append(it.joinToString("、")) }
                node.config.getOrNull(SemanticsProperties.Selected)?.let { append("|selected=").append(it) }
                node.config.getOrNull(SemanticsProperties.ToggleableState)?.let { append("|toggle=").append(it) }
                node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.let { append("|progress=").append(it.current) }
            }
        }
    }

    private class Recorder : T1Actions {
        override val chatFiles: ChatFileActions = object : ChatFileActions {
            override fun openPicker() = record("file.openPicker")
            override fun closePicker() = record("file.closePicker")
            override fun takePhoto() = record("file.takePhoto")
            override fun pickPhoto() = record("file.pickPhoto")
            override fun removeAttached() = record("file.removeAttached")
            override fun quick(save: Boolean) = record("file.quick:$save")
            override fun choose(entryId: String, save: Boolean) = record("file.choose:$save")
            override fun discard(entryId: String) = record("file.discard")
            override fun cancelQueued(entryId: String) = record("file.cancelQueued")
            override fun openUnclear(entryId: String, index: Int) = record("file.openUnclear:$index")
            override fun closeUnclear() = record("file.closeUnclear")
            override fun confirmUnclear(value: String) = record("file.confirmUnclear")
            override fun startVoice() = record("file.startVoice")
            override fun finishVoice() = record("file.finishVoice")
            override fun cancelVoice() = record("file.cancelVoice")
        }

        override fun retryChat(entryId: String) = record("retryChat")
        override fun sendChat(text: String) = record("sendChat")
        override fun undoChatCard(entryId: String) = record("undoChatCard")
        val real = mutableListOf<String>()
        val unsupportedCalls = mutableListOf<String>()
        val seen: String get() = (real + unsupportedCalls.map { "unsupported:$it" }).joinToString("、")

        fun reset() {
            real.clear()
            unsupportedCalls.clear()
        }

        fun record(name: String) {
            real += name
        }

        override fun openMeetingPrep(occurrenceKey: String) = record("openMeetingPrep:$occurrenceKey")

        /** 聯絡人卡的動作（票 #375）是另一個介面，一樣算真的動作。 */
        override val contactCards: ContactCardActions = object : ContactCardActions {
            override fun edit(contactId: String, field: ContactField, host: String) = record("contactCard.edit:${field.name}")
            override fun toggleMore(contactId: String) = record("contactCard.toggleMore")
            override fun setBrands(contactId: String, brandIds: List<String>, newNames: List<String>) = record("contactCard.setBrands")
        }
        /** 匯入名單的動作（票 #442）也是另一個介面。 */
        override val brandImport: BrandImportActions = object : BrandImportActions {
            override fun close() = record("brandImport.close")
            override fun discard() = record("brandImport.discard")
            override fun apply() = record("brandImport.apply")
            override fun retry() = record("brandImport.retry")
            override fun undo() = record("brandImport.undo")
            override fun finish() = record("brandImport.finish")
        }
        /** 公司資料頁（票 #526）的導覽也是另一個介面。 */
        override val companyPage: CompanyInfoPageActions = object : CompanyInfoPageActions {
            override fun open() = record("companyPage.open")
            override fun openFromChat(infoId: String?) = record("companyPage.openFromChat")
            override fun back() = record("companyPage.back")
            override fun openDetail(infoId: String) = record("companyPage.openDetail")
            override fun openEdit() = record("companyPage.openEdit")
            override fun discardEdit() = record("companyPage.discardEdit")
            override fun openDeleted() = record("companyPage.openDeleted")
            override fun supplement() = record("companyPage.supplement")
            override fun show(filter: CompanyInfoFilter) = record("companyPage.show")
        }
        override fun setCompanyInfoEnabled(enabled: Boolean, insteadOfDelete: Boolean) = record("setCompanyInfoEnabled:$enabled")
        override fun deleteCompanyInfo() = record("deleteCompanyInfo")
        override fun restoreCompanyInfo(infoId: String) = record("restoreCompanyInfo:$infoId")
        override fun pickCompanyInfoChoice(group: Int, option: String) = record("pickCompanyInfoChoice:$group")
        override fun saveCompanyInfoEdit(content: String) = record("saveCompanyInfoEdit")
        override fun openSettings() = record("openSettings")
        override fun closeSettings() = record("closeSettings")
        override fun askLogoutAll() = record("askLogoutAll")
        override fun cancelLogoutAll() = record("cancelLogoutAll")
        override fun confirmLogoutAll() = record("confirmLogoutAll")
        override fun openCalendarSettings() = record("openCalendarSettings")
        override fun closeCalendarSettings() = record("closeCalendarSettings")
        override fun askCalendarPermission() = record("askCalendarPermission")
        override fun retryCalendar() = record("retryCalendar")
        override fun setCalendarSelected(calendarId: String, selected: Boolean) = record("setCalendarSelected:$calendarId:$selected")
        override fun finishCalendarSelection() = record("finishCalendarSelection")
        override fun openArmedPage() = record("openArmedPage")
        override fun closeArmedPage() = record("closeArmedPage")
        override fun enableArmed() = record("enableArmed")
        override fun disableArmed() = record("disableArmed")
        override fun toggleArmedEvent(occurrenceKey: String, checked: Boolean) = record("toggleArmedEvent:$occurrenceKey:$checked")
        override fun askArmedMicrophone() = record("askArmedMicrophone")
        override fun askArmedNotifications() = record("askArmedNotifications")
        fun requestMicrophone() = record("requestMicrophone")

        override fun startRecording() = record("startRecording")
        override fun startRecordingAnyway() = record("startRecordingAnyway")
        override fun signInWithGoogle() = record("signInWithGoogle")
        override fun openStopConfirm() = record("openStopConfirm")
        override fun stopRecording() = record("stopRecording")
        override fun extendRecording() = record("extendRecording")
        override fun resumeRecording(recordingId: String) = record("resumeRecording")
        override fun finishInterrupted(recordingId: String) = record("finishInterrupted")
        override fun retrySegment(recordingId: String, index: Int) = record("retrySegment")
        override fun skipSegment(recordingId: String, index: Int) = record("skipSegment")
        override fun retryProcessing(recordingId: String) = record("retryProcessing")
        override fun openDraft(tab: DraftTab) = record("openDraft")
        override fun openDraftById(draftId: String, tab: DraftTab) = record("openDraftById")
        override fun openTodoById(todoId: String) = record("openTodoById")
        override fun askDeleteDraft(draftId: String) = record("askDeleteDraft:$draftId")
        override fun dismissDeleteDraft() = record("dismissDeleteDraft")
        override fun deleteDraft(draftId: String, alwaysSkip: Boolean) = record("deleteDraft:$draftId:$alwaysSkip")
        override fun deleteSilentRecording(recordingId: String) = record("deleteSilentRecording:$recordingId")
        override fun openSkippedCalls() = record("openSkippedCalls")
        override fun closeSkippedCalls() = record("closeSkippedCalls")
        override fun rescueSkippedCall(recordingId: String) = record("rescueSkippedCall:$recordingId")
        override fun removeSkipRule(ruleId: String) = record("removeSkipRule:$ruleId")
        override fun addSkipRuleFromSkippedCall(recordingId: String, alias: String) = record("addSkipRuleFromSkippedCall:$recordingId:$alias")
        override fun openDueEdit() = record("openDueEdit")
        override fun closeDueEdit() = record("closeDueEdit")
        override fun setDueText(text: String) = record("setDueText")
        override fun submitDue() = record("submitDue")
        override fun openTranscript(recordingId: String) = record("openTranscript")
        override fun openDraftTab(tab: DraftTab) = record("openDraftTab")
        override fun openProcessing(recordingId: String) = record("openProcessing")
        override fun openRecording() = record("openRecording")
        override fun openMissy() = record("openMissy")
        override fun closeMissy() = record("closeMissy")
        override fun missyRecord() = record("missyRecord")
        override fun missyUpdateStatus() = record("missyUpdateStatus")
        override fun missyPickDeal(brandId: String, dealId: String) = record("missyPickDeal:$brandId:$dealId")
        override fun expandHomeDraftCard(draftId: String) = record("expandHomeDraftCard:$draftId")
        override fun consumeHomeDraftCardExpand() = record("consumeHomeDraftCardExpand")
        override fun snoozeDraftWithUndo(draftId: String) = record("snoozeDraftWithUndo:$draftId")
        override fun dismissNotification() = record("dismissNotification")
        override fun openPager() = record("openPager")
        override fun openPagerById(draftId: String) = record("openPagerById")
        override fun snoozeDraft(draftId: String) = record("snoozeDraft")
        override fun restoreDraft(draftId: String) = record("restoreDraft")
        override fun refreshHome() = record("refreshHome")
        override fun closePager() = record("closePager")
        override fun nextPager() = record("nextPager")
        override fun prevPager() = record("prevPager")
        override fun openPagerAt(index: Int) = record("openPagerAt")
        override fun backHome() = record("backHome")
        override fun goBack() = record("goBack")
        override fun dismissSheet() = record("dismissSheet")

        override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
            record("answerPending")
            return "cm_answer"
        }

        override fun confirmPending(pendingId: String): String? {
            record("confirmPending")
            return "cm_confirm"
        }

        override fun retryRejected(clientMutationId: String): String? {
            record("retryRejected")
            return "cm_retry"
        }

        override fun loadAllDeals() = record("loadAllDeals")

        override fun assignDealToBrand(draftId: String, brandId: String, dealId: String) = record("assignDealToBrand")
        override fun pickCallBrand(draftId: String, brandId: String) = record("pickCallBrand:$brandId")
        override fun changeCallBrand(draftId: String, brandId: String) = record("changeCallBrand:$brandId")
        override fun confirmSuggestedCallBrand(draftId: String) = record("confirmSuggestedCallBrand")
        override fun rememberCallContact(draftId: String) = record("rememberCallContact")
        override fun declineRememberCall(draftId: String) = record("declineRememberCall")
        override fun saveCallContactName(draftId: String, name: String) = record("saveCallContactName:$name")
        override fun undoCallPrefill(draftId: String) = record("undoCallPrefill")
        override fun confirmDisambiguatedContact(draftId: String, contactId: String) = record("confirmDisambiguatedContact:$contactId")
        override fun createSeparateCallContact(draftId: String, name: String) = record("createSeparateCallContact:$name")
        override fun pickSuggestedCounterpartOption(draftId: String, optionName: String) = record("pickSuggestedCounterpartOption:$optionName")

        override fun createBrandForDraft(draftId: String, rawName: String): com.toptomcruise.missy.v2.data.deal.NewBrandStart {
            record("createBrandForDraft:$rawName")
            return com.toptomcruise.missy.v2.data.deal.NewBrandStart.Started("cm_new_brand", rawName.trim())
        }

        override fun retryCrossBrand(clientMutationId: String): Boolean {
            record("retryCrossBrand")
            return true
        }

        override fun discardRejected(clientMutationId: String): Boolean {
            record("discardRejected")
            return true
        }

        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: SuppressionReason?,
        ): String? {
            record("todo")
            return "cm_todo"
        }

        override fun editLetter(
            letterId: String,
            field: LetterField,
            text: String,
            recipients: List<Recipient>,
            paragraphIndex: Int,
            whenFree: Boolean,
        ): String? {
            record("editLetter")
            return "cm_letter"
        }

        override fun addAttachment(letterId: String, attachmentId: String, fileName: String, sizeBytes: Long): String? {
            record("addAttachment")
            return "cm_attachment"
        }

        override fun removeAttachment(letterId: String, attachmentId: String): String? {
            record("removeAttachment")
            return "cm_attachment"
        }

        override fun rewrite(letterId: String, field: LetterField, paragraphIndex: Int, ask: String): String? {
            record("rewrite")
            return "cm_rewrite"
        }

        override fun decideSuggestion(suggestionId: String, accept: Boolean): String? {
            record("decideSuggestion")
            return "cm_suggestion"
        }

        override fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) = record("editTranscriptLine")
        override fun renameSpeaker(recordingId: String, speakerLabel: String, displayName: String) = record("renameSpeaker")

        override fun rememberTerm(original: String, replacement: String): (() -> Unit)? {
            record("rememberTerm")
            return {}
        }

        override fun forgetTerm(original: String) = record("forgetTerm")

        override fun source(ref: SourceTargetView): SourceView {
            record("source")
            return SourceView(
                availability = SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO,
                timecode = T1Format.timecode(ref.startMs),
                text = ref.excerpt,
                excerpt = ref.excerpt,
                title = "會議",
                dateLabel = "12月11日（五）",
                audioUntilLabel = "12月18日（五）",
                transcriptUntilLabel = "1月10日（日）",
                audioPath = null,
                speakerName = "講者 1",
            )
        }

        override fun undo(clientMutationId: String) = record("undo")
        override fun refreshDraft(draftId: String) = record("refreshDraft")
        override fun copyToClipboard(text: String) = record("copyToClipboard")
        override fun playAudio(path: String?, timecode: String, startMs: Long, endMs: Long) = record("playAudio")
        override fun stopAudio() = record("stopAudio")
        override fun notice(message: String) = record("notice:$message")
        override fun unsupported(message: String) {
            unsupportedCalls += message
        }

        override fun clearNotice() = record("clearNotice")
        override fun setDraftTab(tab: DraftTab) = record("setDraftTab")
        override fun setMailMode(mode: MailMode) = record("setMailMode")
        override fun confirmDeal(draftId: String) = record("confirmDeal")
        override fun assignDeal(draftId: String, dealId: String) = record("assignDeal")
        override fun undoDraftAssignment(draftId: String) = record("undoDraftAssignment:$draftId")
        override fun undoDraftTodo(draftId: String, todoId: String) = record("undoDraftTodo:$draftId:$todoId")
        override fun undoDraftAutoAll(draftId: String) = record("undoDraftAutoAll:$draftId")
        override fun undoDraftProgress(draftId: String, itemId: String) = record("undoDraftProgress:$itemId")
        override fun undoDraftStage(draftId: String) = record("undoDraftStage")
        override fun undoDraftExpectedClose(draftId: String) = record("undoDraftExpectedClose")
        override fun applyDraftStage(draftId: String, stage: com.toptomcruise.missy.v2.data.deal.DealPhase) = record("applyDraftStage:${stage.name}")
        override fun assignDraftTodoDeal(draftId: String, todoId: String, dealId: String) = record("assignDraftTodoDeal:$draftId:$todoId:$dealId")
        override fun createDealForDraft(draftId: String, shortName: String) = record("createDealForDraft")
        override fun snoozeDeal(draftId: String) = record("snoozeDeal")
        override fun restoreDeal(draftId: String) = record("restoreDeal")
        override fun openBrand(brandId: String) = record("openBrand")
        override fun openBrands() = record("openBrands")
        override fun openNewBrand() = record("openNewBrand")
        override fun openRenameBrand(fromChat: String?) = record("openRenameBrand")
        override fun submitBrandName(name: String) = record("submitBrandName")
        override fun dismissBrandName() = record("dismissBrandName")
        override fun openNewDeal() = record("openNewDeal")
        override fun openRenameDeal(fromChat: String?) = record("openRenameDeal")
        override fun openDealOf(brandId: String, dealId: String) = record("openDealOf:$brandId:$dealId")
        override fun submitDealName(name: String, status: String) = record("submitDealName")
        override fun dismissDealName() = record("dismissDealName")
        override fun openExpectedClose() = record("openExpectedClose")
        override fun dismissExpectedClose() = record("dismissExpectedClose")
        override fun saveExpectedClose(date: String) = record("saveExpectedClose")
        override fun decideExpectedClose(adopt: Boolean) = record("decideExpectedClose:$adopt")
        override fun openExpectedCloseSource(draftId: String) = record("openExpectedCloseSource:$draftId")
        override fun checkDealProgress(itemId: String, done: Boolean, note: String) = record("checkDealProgress:$itemId")
        override fun saveDealTerm(itemId: String, value: com.toptomcruise.missy.v2.DealTermValue?) = record("saveDealTerm:$itemId")
        override fun confirmStageSuggestion() = record("confirmStageSuggestion")
        override fun dismissStageSuggestion() = record("dismissStageSuggestion")
        override fun openDealStage() = record("openDealStage")
        override fun submitDealStage(stage: com.toptomcruise.missy.v2.data.deal.DealPhase) = record("submitDealStage")
        override fun dismissDealStage() = record("dismissDealStage")
        override fun openNote(noteId: String?) = record("openNote")
        override fun closeNote() = record("closeNote")
        override fun submitNote(text: String, date: java.time.LocalDate?) = record("submitNote")
        override fun deleteNote() = record("deleteNote")
        override fun openUpdateRecord(suggestionId: String) = record("openUpdateRecord")
        override fun dismissUpdateRecord() = record("dismissUpdateRecord")
        override fun openBrandNote() = record("openBrandNote")
        override fun dismissBrandNote() = record("dismissBrandNote")
        override fun submitBrandNote(text: String) = record("submitBrandNote")
        override fun openDeal(dealId: String) = record("openDeal:$dealId")
        override fun backToBrand() = record("backToBrand")
        override fun promoteFact(factId: String) = record("promoteFact:$factId")
        override fun snoozeFact(factId: String) = record("snoozeFact:$factId")
        override fun openStatusUpdate(dealId: String) = record("openStatusUpdate:$dealId")
        override fun setStatusUpdateText(text: String) = record("setStatusUpdateText")
        override fun pasteStatusUpdate() = record("pasteStatusUpdate")
        override fun requestLeaveStatusUpdate() = record("requestLeaveStatusUpdate")
        override fun keepEditingStatusUpdate() = record("keepEditingStatusUpdate")
        override fun discardStatusUpdate() = record("discardStatusUpdate")
        override fun submitStatusUpdate() = record("submitStatusUpdate")
        override fun openStatusPager(dealId: String, suggestionId: String) = record("openStatusPager:$suggestionId")
        override fun openStatusPagerAt(index: Int) = record("openStatusPagerAt:$index")
        override fun closeStatusPager() = record("closeStatusPager")
        override fun chooseStatusProgress(suggestionId: String, index: Int, useNew: Boolean) = record("chooseStatusProgress:$suggestionId:$index:$useNew")
        override fun completeStatusUpdate(dealId: String, suggestionId: String) = record("completeStatusUpdate:$suggestionId")
        override fun finishStatusStamp(todoId: String) = record("finishStatusStamp:$todoId")
        override fun retryStatusUpdateApply(clientMutationId: String): Boolean {
            record("retryStatusUpdateApply:$clientMutationId")
            return true
        }
        override fun discardStatusUpdateApply(clientMutationId: String): Boolean {
            record("discardStatusUpdateApply:$clientMutationId")
            return true
        }
        override fun retryFactAction(clientMutationId: String): Boolean {
            record("retryFactAction:$clientMutationId")
            return true
        }
        override fun discardFactAction(clientMutationId: String): Boolean {
            record("discardFactAction:$clientMutationId")
            return true
        }
        override fun connectGmail() = record("connectGmail")
        override fun retryGmailConnect() = record("retryGmailConnect")
        override fun abandonGmailConnect() = record("abandonGmailConnect")
        override fun askDisconnectGmail() = record("askDisconnectGmail")
        override fun cancelDisconnectGmail() = record("cancelDisconnectGmail")
        override fun confirmDisconnectGmail() = record("confirmDisconnectGmail")
        override fun openCallHelperPage() = record("openCallHelperPage")
        override fun closeCallHelperPage() = record("closeCallHelperPage")
        override fun recheckCallHelper() = record("recheckCallHelper")
        override fun openCallHelperApp() = record("openCallHelperApp")
        override fun openCallHelperDownloadNotice() = record("openCallHelperDownloadNotice")
        override fun openCallHelperUpdateNotice() = record("openCallHelperUpdateNotice")
        override fun dismissCallHelperSheet() = record("dismissCallHelperSheet")
        override fun openAddContact(brandId: String) = record("openAddContact:$brandId")
        override fun openEditContact(contactId: String) = record("openEditContact:$contactId")
        override fun changeContactField(field: ContactField, value: String) = record("changeContactField:${field.name}")
        override fun toggleContactMore() = record("toggleContactMore")
        override fun toggleContactBrand(brandId: String) = record("toggleContactBrand:$brandId")
        override fun stageContactNewBrand(rawName: String) = record("stageContactNewBrand:$rawName")
        override fun requestContactEditorBack() = record("requestContactEditorBack")
        override fun dismissContactLeave() = record("dismissContactLeave")
        override fun discardContactLeave() = record("discardContactLeave")
        override fun saveContact() = record("saveContact")
        override fun deleteContact() = record("deleteContact")
        override fun showExistingContact() = record("showExistingContact")
        override fun retryContactDelete(contactId: String) = record("retryContactDelete:$contactId")
        override fun dismissContactDelete(contactId: String) = record("dismissContactDelete:$contactId")
        override fun dismissCallNameSave() = record("dismissCallNameSave")
        override fun dismissExistingContact() = record("dismissExistingContact")
        override fun openContactCardScan() = record("openContactCardScan")
        override fun dismissContactCardScanSource() = record("dismissContactCardScanSource")
        override fun requestContactCardCamera() = record("requestContactCardCamera")
        override fun requestContactCardPhoto() = record("requestContactCardPhoto")
        override fun openContactCardCameraSettings() = record("openContactCardCameraSettings")
        override fun useManualContactInput() = record("useManualContactInput")
        override fun retryContactCardRecognition() = record("retryContactCardRecognition")
        override fun openMailRecipientPicker(letterId: String) = record("openMailRecipientPicker:$letterId")
        override fun openMailRowRecipientPicker(letterId: String, rowIndex: Int) = record("openMailRowRecipientPicker:$rowIndex")
        override fun dismissMailRecipientPicker() = record("dismissMailRecipientPicker")
        override fun pickMailRecipient(letterId: String, contactId: String) = record("pickMailRecipient:$contactId")
        override fun setContactMailEmail(letterId: String, text: String) = record("setContactMailEmail")
        override fun storeBackContactEmail(letterId: String) = record("storeBackContactEmail:$letterId")
    }
}
