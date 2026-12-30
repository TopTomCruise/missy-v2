package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.deal.NewBrandStart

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
    /** 票 #536：從長按選單選「改期限」：打開單件待辦頁並直接展開改期限區。 */
    fun openDueEditForTodo(todoId: String) = openTodoById(todoId)
    /** 票 #536：從首頁草稿長按選單選「改歸到別的商機」：進草稿詳情並打開改選面板。 */
    fun openDraftDealPicker(draftId: String) = openDraftById(draftId, DraftTab.Summary)
    fun consumeDraftDealPickerRequest() = Unit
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
    /** 票 #543：對話框裡的推進提問。 */
    fun answerProgressAsk(questionId: String, intent: com.toptomcruise.missy.v2.ProgressAskIntent, text: String) = Unit
    fun undoProgressAsk(questionId: String) = Unit
    fun openProgressAskSource(questionId: String) = Unit
    fun confirmDealWonFromAsk(dealId: String) = Unit
    fun missyRecord() = Unit
    fun missyUpdateStatus() = Unit
    fun missyPickDeal(brandId: String, dealId: String) = Unit
    /** 票 #374：和 Missy 的對話。 */
    fun setChatDraft(text: String) = Unit
    fun sendChat(text: String) = Unit
    /** 票 #527：對話裡的圖檔與「用說的」。 */
    val chatFiles: ChatFileActions get() = ChatFileActions.None
    fun retryChat(entryId: String) = Unit
    fun undoChatCard(entryId: String) = Unit
    /** 票 #495：「Missy 記得你什麼」。[values] 依序是公司、賣什麼、最適合的客戶、其他。 */
    fun openProfileEditor() = Unit
    fun closeProfileEditor() = Unit
    fun saveProfile(values: List<String>) = Unit
    fun startProfileRecording() = Unit
    fun finishProfileRecording() = Unit
    fun cancelProfileRecording() = Unit
    fun discardProfileRecording(entryId: String) = Unit
    /** 票 #463：公司與產品資料卡片點列修改與出處預覽。 */
    /** 票 #526：公司資料頁的導覽；下面的寫入動作列在能力對照表。 */
    val companyPage: CompanyInfoPageActions get() = object : CompanyInfoPageActions {}
    fun setCompanyInfoEnabled(enabled: Boolean, insteadOfDelete: Boolean = false) = Unit
    fun deleteCompanyInfo() = Unit
    fun restoreCompanyInfo(infoId: String) = Unit
    fun pickCompanyInfoChoice(group: Int, option: String) = Unit
    fun saveCompanyInfoEdit(content: String) = Unit
    fun openCompanyCitation(citationId: String) = Unit
    fun closeCompanyCitation() = Unit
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
    /** 票 #535：刪掉沒有草稿、沒聽到說話的錄音，4 秒內可復原，到期清手機原音。 */
    fun deleteSilentRecording(recordingId: String) = Unit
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
    fun undoDraftAssignment(draftId: String) = Unit
    fun undoDraftTodo(draftId: String, todoId: String) = Unit
    fun undoDraftAutoAll(draftId: String) = Unit
    /** 票 #509：復原這份草稿直接記的推進、階段或預期成交日。 */
    fun undoDraftProgress(draftId: String, itemId: String) = Unit
    fun undoDraftStage(draftId: String) = Unit
    fun undoDraftExpectedClose(draftId: String) = Unit
    fun undoDraftCareItem(draftId: String, factId: String) = Unit
    /** 票 #509：待確認的階段按「用這次」才改。 */
    fun applyDraftStage(draftId: String, stage: com.toptomcruise.missy.v2.data.deal.DealPhase) = Unit
    /** 票 #508：回答分不出商機的待辦要歸哪個商機並直接加入。 */
    fun assignDraftTodoDeal(draftId: String, todoId: String, dealId: String) = Unit
    /** 票 #510：在草稿頁直接點新建品牌／商機名稱改名；相近候選直接點選。 */
    fun renameDraftBrand(draftId: String, brandId: String, newName: String) = Unit
    fun renameDraftDeal(draftId: String, dealId: String, newName: String) = Unit
    fun pickSimilarBrand(draftId: String, brandId: String) = Unit
    fun pickSimilarDeal(draftId: String, brandId: String, dealId: String) = Unit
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
    /** 票 #541：復原 Missy 填的聯絡人與品牌歸屬；確認同名候選／另建／點矛盾選項。 */
    fun undoCallPrefill(draftId: String) = Unit
    fun confirmDisambiguatedContact(draftId: String, contactId: String) = Unit
    fun createSeparateCallContact(draftId: String, name: String) = Unit
    fun pickSuggestedCounterpartOption(draftId: String, optionName: String) = Unit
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
