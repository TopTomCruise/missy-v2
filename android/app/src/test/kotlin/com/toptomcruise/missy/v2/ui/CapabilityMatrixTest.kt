package com.toptomcruise.missy.v2.ui

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 票 #282：人機能力對照表。每一個會改資料的 Android 使用者動作都要在表裡，
 * 表裡也不能留下已經不存在的動作。掃描來源是 [T1Actions] 介面與 ui/ 下的 *Controller.kt 公開動作；
 * 只改畫面、尚未送出的輸入、導覽、讀取、丟掉待送動作與本機提示旗標列在 [NON_MUTATING]，
 * 新動作若沒有列進表或這裡，測試就紅。
 */
class CapabilityMatrixTest {
    private val module = File(".")
    private val tableFile = File(System.getProperty("missy.aiCapabilities") ?: "../../contract/ai-capabilities.json")
    private val uiDir = File(module, "src/main/kotlin/com/toptomcruise/missy/v2/ui")

    private data class Row(
        val action: String,
        val ai: String,
        val reason: String?,
        val ticket: String?,
        val evidence: String?,
        val sources: List<String>,
        val noPhoneEntry: String? = null,
    )

    private fun rows(): List<Row> {
        assertTrue(tableFile.isFile, "找不到能力對照表 $tableFile")
        val root = JSONObject(tableFile.readText())
        val actions = root.optJSONArray("actions") ?: error("對照表缺少 actions 陣列")
        return (0 until actions.length()).map { index ->
            val item = actions.getJSONObject(index)
            Row(
                action = item.getString("action"),
                ai = item.getString("ai"),
                reason = item.optString("reason").takeIf { item.has("reason") && it.isNotBlank() },
                ticket = item.optString("ticket").takeIf { item.has("ticket") && it.isNotBlank() },
                evidence = item.optString("evidence").takeIf { item.has("evidence") && it.isNotBlank() },
                sources = item.optJSONArray("sources").orEmptyStrings(),
                noPhoneEntry = item.optString("noPhoneEntry").takeIf { item.has("noPhoneEntry") && it.isNotBlank() },
            )
        }
    }

    private fun JSONArray?.orEmptyStrings(): List<String> {
        if (this == null) return emptyList()
        return (0 until length()).map { getString(it) }
    }

    private fun scannedAndroidSources(): Set<String> {
        val t1 = t1Actions()
        assertTrue(t1.size > 150, "T1Actions 掃描只得到 ${t1.size} 個動作，解析規則可能壞了")
        val controllers = controllerActions()
        assertTrue(
            controllers["ContactEditorController"]?.containsAll(setOf("save", "delete", "undoDelete")) == true,
            "ContactEditorController 公開動作掃描不完整：${controllers["ContactEditorController"]}",
        )
        return (t1.map { "android:T1Actions.$it" } +
            cardActions().map { "android:ContactCardActions.$it" } +
            importActions().map { "android:BrandImportActions.$it" } +
            onboardingActions().map { "android:OnboardingActions.$it" } +
            controllers.flatMap { (name, methods) -> methods.map { "android:$name.$it" } }).toSet()
    }

    /** 介面裡每一個 fun 名稱都算一個動作（同名多載只算一次，表以名稱對應）。 */
    private fun t1Actions(): Set<String> {
        val file = File(uiDir, "T1Actions.kt")
        assertTrue(file.isFile, "找不到 T1Actions.kt：$file")
        val text = file.readText()
        val start = text.indexOf("interface T1Actions {")
        assertTrue(start >= 0, "T1Actions.kt 找不到 T1Actions 介面")
        return Regex("""fun\s+(\w+)\s*\(""")
            .findAll(text.substring(start))
            .map { it.groupValues[1] }
            .toSet()
    }

    /** 聯絡人卡的動作另成一個介面（對話和聯絡人頁共用），一樣每個都要登記。 */
    private fun cardActions(): Set<String> {
        val text = File(uiDir, "ContactCardState.kt").readText()
        val start = text.indexOf("interface ContactCardActions {")
        val end = text.indexOf("object None", start)
        assertTrue(start >= 0 && end > start, "找不到 ContactCardActions 介面")
        return Regex("""fun\s+(\w+)\s*\(""").findAll(text.substring(start, end)).map { it.groupValues[1] }.toSet()
    }

    /** 票 #442：匯入名單畫面的動作也自成一個介面。 */
    private fun importActions(): Set<String> {
        val text = File(uiDir, "T1BrandImport.kt").readText()
        val start = text.indexOf("interface BrandImportActions {")
        val end = text.indexOf("object None", start)
        assertTrue(start >= 0 && end > start, "找不到 BrandImportActions 介面")
        return Regex("""fun\s+(\w+)\s*\(""").findAll(text.substring(start, end)).map { it.groupValues[1] }.toSet()
    }

    /** 票 #498：第一次打開的動作也自成一個介面（控制器裡是 `override fun`，下面掃不到）。 */
    private fun onboardingActions(): Set<String> {
        val text = File(uiDir, "OnboardingViews.kt").readText()
        val start = text.indexOf("interface OnboardingActions {")
        assertTrue(start >= 0, "找不到 OnboardingActions 介面")
        val names = Regex("""fun\s+(\w+)\s*\(""").findAll(text.substring(start)).map { it.groupValues[1] }.toSet()
        assertTrue("finishQuestionnaire" in names && "saveEditor" in names, "OnboardingActions 掃描不完整：$names")
        return names
    }

    /** ui/ 底下每個 *Controller.kt 的公開方法（4 空格縮排、沒有 private/internal 修飾字）。 */
    private fun controllerActions(): Map<String, Set<String>> {
        val files = uiDir.listFiles { file -> file.isFile && file.name.endsWith("Controller.kt") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue(files.isNotEmpty(), "找不到任何 *Controller.kt：$uiDir")
        return files.associate { file ->
            val name = file.name.removeSuffix(".kt")
            val methods = Regex("""(?m)^    fun\s+(\w+)\s*\(""")
                .findAll(file.readText())
                .map { it.groupValues[1] }
                .toSet()
            name to methods
        }
    }

    private fun androidSources(rows: List<Row>): Set<String> =
        rows.flatMap { it.sources }.filter { it.startsWith("android:") }.toSet()

    @Test
    fun `對照表欄位與狀態規則正確`() {
        val rows = rows()
        assertTrue(rows.isNotEmpty(), "對照表沒有任何動作")
        val allowed = setOf("supported", "human-only", "planned")
        val actionNames = rows.map { it.action }
        assertEquals(actionNames.distinct().size, actionNames.size, "action 名稱重複：$actionNames")

        for (row in rows) {
            assertTrue(row.action.matches(Regex("""[a-z][a-zA-Z0-9]*(\.[a-zA-Z0-9]+)+""")), "action 命名不合法：${row.action}")
            assertTrue(row.ai in allowed, "${row.action} 的 ai 不是 supported／human-only／planned：${row.ai}")
            assertTrue(row.sources.isNotEmpty(), "${row.action} 沒有任何來源")
            for (source in row.sources) {
                assertTrue(
                    source.matches(Regex("""^(android|cloud):.+""")),
                    "${row.action} 的來源格式不對：$source",
                )
            }
            when (row.ai) {
                "human-only" -> assertFalse(row.reason.isNullOrBlank(), "${row.action} 是 human-only 但沒有 reason")
                "planned" -> assertTrue(
                    row.ticket?.matches(Regex("""#\d+""")) == true,
                    "${row.action} 是 planned 但 ticket 不是 #票號：${row.ticket}",
                )
                "supported" -> assertFalse(
                    row.evidence.isNullOrBlank(),
                    "${row.action} 是 supported 但沒有指出雲端或 prompt 對應處（evidence）",
                )
            }
        }
    }

    /** 票 #368：雲端做得到、手機沒入口的列；寫了 noPhoneEntry 原因的才放行。 */
    private fun withoutPhoneEntry(rows: List<Row>): List<String> = rows
        .filter { row -> row.noPhoneEntry == null && row.sources.none { it.startsWith("android:T1Actions.") } }
        .map { it.action }

    @Test
    fun `每個使用者動作都有手機入口_沒有的要在同一列寫原因`() {
        val missing = withoutPhoneEntry(rows())
        assertEquals(emptyList<String>(), missing, "這些動作手機沒有入口（補 android:T1Actions.*，或寫 noPhoneEntry 原因）：$missing")
        // 寫了「不需要手機入口」又列了入口，原因就是過期的。
        val stale = rows().filter { it.noPhoneEntry != null && it.sources.any { source -> source.startsWith("android:T1Actions.") } }
        assertEquals(emptyList<String>(), stale.map { it.action }, "noPhoneEntry 與手機入口互相矛盾")
    }

    @Test
    fun `只有雲端路由的列會紅_寫了原因才放行`() {
        fun row(sources: List<String>, reason: String? = null) =
            Row("demo.create", "supported", null, null, "x", sources, reason)
        val cloudOnly = row(listOf("cloud:POST /v1/demo"))
        val controllerOnly = row(listOf("android:DemoController.submit", "cloud:POST /v1/demo"))
        assertEquals(listOf("demo.create", "demo.create"), withoutPhoneEntry(listOf(cloudOnly, controllerOnly)))
        assertEquals(emptyList<String>(), withoutPhoneEntry(listOf(row(listOf("cloud:POST /v1/demo"), "只由排程執行"))))
        assertEquals(emptyList<String>(), withoutPhoneEntry(listOf(row(listOf("android:T1Actions.demo")))))
    }

    @Test
    fun `掃描到的 Android 動作都在表裡且表裡沒有已不存在的動作`() {
        val scanned = scannedAndroidSources()
        val listed = androidSources(rows())

        val missing = scanned - listed - NON_MUTATING
        val unknown = listed - scanned
        val staleExclusions = NON_MUTATING - scanned
        val overlap = listed.intersect(NON_MUTATING)

        assertEquals(emptySet<String>(), missing, "Android 有動作沒列進對照表：${missing.sorted()}")
        assertEquals(emptySet<String>(), unknown, "對照表列了不存在的 Android 動作：${unknown.sorted()}")
        assertEquals(emptySet<String>(), staleExclusions, "非改資料清單列了不存在的動作：${staleExclusions.sorted()}")
        assertEquals(emptySet<String>(), overlap, "動作同時列在表裡與非改資料清單：${overlap.sorted()}")
    }

    private companion object {
        /** 只讀畫面、導覽、尚未送出的輸入暫存、讀取、丟掉待送動作與本機一次性提示；不改業務資料。 */
        val NON_MUTATING: Set<String> = setOf(
            // 票 #498：第一次打開。問卷暫存、收音、示範（假資料只在手機設定欄）與面板開關；
            // 結束示範時重送的是「好了，開始」那一次還沒寫成的自我介紹，寫入登記在那幾顆上。
            "android:OnboardingController.bind",
            "android:OnboardingActions.retryStartup",
            "android:OnboardingActions.edit",
            "android:OnboardingActions.editUrl",
            "android:OnboardingActions.record",
            "android:OnboardingActions.micAnswered",
            "android:OnboardingActions.closeMicSheet",
            "android:OnboardingActions.cancelRecording",
            "android:OnboardingActions.discardRecording",
            "android:OnboardingActions.hideListening",
            "android:OnboardingActions.interruptRecording",
            "android:OnboardingActions.demoLeft",
            "android:OnboardingActions.openNotificationSheet",
            "android:OnboardingActions.closeNotificationSheet",
            "android:OnboardingActions.allowNotifications",
            "android:OnboardingActions.dismissUrlStatus",
            "android:OnboardingActions.closePicker",
            "android:OnboardingActions.retryDemo",
            "android:OnboardingActions.useGenericDemo",
            "android:OnboardingActions.resumeDemo",
            "android:OnboardingActions.endDemo",
            "android:OnboardingActions.addDemoTodo",
            "android:OnboardingActions.demoHome",
            "android:OnboardingActions.demoBrands",
            "android:OnboardingActions.demoDeal",
            "android:OnboardingActions.demoMissy",
            "android:OnboardingActions.closeCapture",
            "android:OnboardingActions.speak",
            "android:OnboardingActions.dismissFeatures",
            "android:OnboardingActions.undoDismissFeatures",
            "android:OnboardingActions.openEditor",
            "android:OnboardingActions.closeEditor",
            // 票 #442：匯入名單只讀檔、整理、改手機上還沒加入的預覽
            "android:BrandImportActions.start",
            "android:BrandImportActions.pickFile",
            "android:BrandImportActions.takeFirst",
            "android:BrandImportActions.resume",
            "android:BrandImportActions.close",
            "android:BrandImportActions.discard",
            "android:BrandImportActions.finish",
            "android:BrandImportActions.edit",
            "android:BrandImportActions.exclude",
            "android:BrandImportActions.merge",
            "android:BrandImportActions.separate",
            "android:BrandImportActions.addRow",
            "android:BrandImportActions.dropRow",
            "android:BrandImportController.view",
            "android:BrandImportController.reset",
            // 票 #495：開關改內容面板、開始與放棄收音、刪掉還沒送出的錄音
            "android:ChatController.invite", // 公司資料頁「去對話補充」：只在手機對話裡放一句 Missy 的話
            "android:CompanyInfoController.known", // 讀手機裡的公司資料副本
            // 票 #527：對話傳檔的畫面狀態、手機暫存（收下檔案、收音）與到期清理；讀檔寫公司資料走 sendAttached／retry。
            "android:ChatController.opened",
            "android:ChatFileController.view",
            "android:ChatFileController.lines",
            "android:ChatFileController.history", // 組對話歷史用：讀檔回覆只帶一句標記
            "android:ChatFileController.owner", // 系統相機、選照片回來時核對是不是同一個帳號
            "android:ChatFileController.earlierFile",
            "android:ChatFileController.takeOver", // 送出流程內部：雲端要看時把同一句帶上檔案再送
            "android:ChatFileController.take",
            "android:ChatFileController.recordVoice",
            "android:ChatFileController.cameraDenied",
            "android:ChatFileController.cameraUnavailable",
            "android:ChatFileController.microphoneDenied",
            "android:ChatFileController.reset",
            "android:T1Actions.openProfileEditor",
            "android:T1Actions.closeProfileEditor",
            "android:T1Actions.startProfileRecording",
            "android:T1Actions.cancelProfileRecording",
            "android:T1Actions.discardProfileRecording",
            "android:ChatController.startProfileRecording",
            "android:ChatController.profileMicDenied",
            // 票 #463：開關公司資料修改面板與出處預覽面板
            "android:T1Actions.openCompanyCitation",
            "android:T1Actions.closeCompanyCitation",
            // 票 #495：面板與收音的畫面狀態、讀手機快取、刪掉還沒送出的錄音；真正的寫入是 saveEditor
            "android:ProfileController.editorView",
            "android:ProfileController.recorderView",
            "android:ProfileController.reset",
            "android:ProfileController.cached",
            "android:ProfileController.remember",
            "android:ProfileController.mutationId",
            "android:ProfileController.openEditor",
            "android:ProfileController.closeEditor",
            "android:ProfileController.startRecording",
            "android:ProfileController.stopRecording",
            "android:ProfileController.cancelRecording",
            "android:ProfileController.closeProcessing",
            "android:ProfileController.hasRecording",
            "android:ProfileController.deleteRecording",
            // 畫面／對話框／導覽／分頁
            "android:T1Actions.openStopConfirm",
            "android:T1Actions.openSettings",
            "android:T1Actions.closeSettings",
            "android:T1Actions.askLogoutAll",
            "android:T1Actions.cancelLogoutAll",
            "android:T1Actions.openDraft",
            "android:T1Actions.openDraftById",
            "android:T1Actions.openDraftDealPicker",
            "android:T1Actions.consumeDraftDealPickerRequest",
            "android:T1Actions.openMeddicSource",
            "android:T1Actions.openTodoById",
            "android:T1Actions.openDueEditForTodo",
            "android:T1Actions.openDueEdit",
            "android:T1Actions.closeDueEdit",
            "android:T1Actions.setDueText",
            "android:T1Actions.openTranscript",
            "android:T1Actions.openDraftTab",
            "android:T1Actions.openProcessing",
            "android:T1Actions.openRecording",
            "android:T1Actions.openMissy",
            "android:T1Actions.closeMissy",
            // 票 #421：對話的出處只確認那一筆還在、再打開原畫面。
            "android:T1Actions.openChatSource",
            "android:ChatController.openSource",
            "android:NoteController.openWhenLoaded",
            "android:T1Actions.missyRecord",
            "android:T1Actions.missyUpdateStatus",
            "android:T1Actions.missyPickDeal",
            // 票 #375：從對話的商機卡打開那一案
            "android:T1Actions.openDealOf",
            // 票 #374：打到一半的字只留在對話畫面；讀取與換帳號清空不改業務資料
            "android:T1Actions.setChatDraft",
            "android:ChatController.setDraft",
            "android:ChatController.view",
            "android:ChatController.reset",
            "android:T1Actions.expandHomeDraftCard",
            "android:T1Actions.consumeHomeDraftCardExpand",
            "android:T1Actions.dismissNotification",
            "android:T1Actions.openPager",
            "android:T1Actions.openPagerById",
            "android:T1Actions.refreshHome",
            "android:T1Actions.closePager",
            "android:T1Actions.nextPager",
            "android:T1Actions.prevPager",
            "android:T1Actions.openPagerAt",
            "android:T1Actions.backHome",
            "android:T1Actions.goBack",
            "android:T1Actions.dismissSheet",
            "android:T1Actions.openBrand",
            "android:T1Actions.openBrands",
            "android:T1Actions.openNewBrand",
            "android:T1Actions.openRenameBrand",
            "android:T1Actions.dismissBrandName",
            "android:T1Actions.openDeal",
            "android:T1Actions.backToBrand",
            "android:T1Actions.openStatusUpdate",
            "android:T1Actions.setStatusUpdateText",
            "android:T1Actions.pasteStatusUpdate",
            "android:T1Actions.requestLeaveStatusUpdate",
            "android:T1Actions.keepEditingStatusUpdate",
            "android:T1Actions.discardStatusUpdate",
            "android:T1Actions.openStatusPager",
            "android:T1Actions.openStatusPagerAt",
            "android:T1Actions.chooseStatusProgress",
            "android:T1Actions.closeStatusPager",
            "android:T1Actions.finishStatusStamp",
            "android:T1Actions.openCalendarSettings",
            "android:T1Actions.closeCalendarSettings",
            // 票 #435：會前準備頁導覽與換帳號清空（不改業務資料）
            "android:T1Actions.openMeetingPrep",
            "android:MeetingPrepController.resetForAccountSwitch",
            "android:T1Actions.askCalendarPermission",
            "android:T1Actions.retryCalendar",
            "android:T1Actions.finishCalendarSelection",
            "android:T1Actions.openArmedPage",
            "android:T1Actions.closeArmedPage",
            "android:T1Actions.askArmedMicrophone",
            "android:T1Actions.askArmedNotifications",
            "android:T1Actions.openCallHelperPage",
            "android:T1Actions.closeCallHelperPage",
            "android:T1Actions.recheckCallHelper",
            "android:T1Actions.openCallHelperApp",
            "android:T1Actions.openCallHelperDownloadNotice",
            "android:T1Actions.openCallHelperUpdateNotice",
            "android:T1Actions.dismissCallHelperSheet",
            "android:T1Actions.openSkippedCalls",
            "android:T1Actions.closeSkippedCalls",
            "android:T1Actions.askDeleteDraft",
            "android:T1Actions.dismissDeleteDraft",
            // 讀取／本機提示／剪貼簿／播放／快訊
            "android:T1Actions.todoNudgeSeen",
            "android:T1Actions.markTodoNudgeSeen",
            "android:T1Actions.letterDraft",
            "android:T1Actions.setLetterDraft",
            "android:T1Actions.discardLetterDraft",
            "android:T1Actions.letterDraftUndone",
            "android:T1Actions.todoDraft",
            "android:T1Actions.setTodoDraft",
            "android:T1Actions.source",
            "android:T1Actions.refreshDraft",
            "android:T1Actions.copyToClipboard",
            "android:T1Actions.playAudio",
            "android:T1Actions.stopAudio",
            "android:T1Actions.notice",
            "android:T1Actions.unsupported",
            "android:T1Actions.clearNotice",
            "android:T1Actions.setDraftTab",
            "android:T1Actions.setMailMode",
            "android:T1Actions.loadAllDeals",
            "android:T1Actions.rememberDealName",
            "android:DraftAutoActionsController.reset",
            // 丟掉還沒送出的動作或本地重試狀態（不改已確認資料）
            "android:T1Actions.discardStatusUpdateApply",
            "android:T1Actions.discardFactAction",
            "android:T1Actions.discardRejected",
            "android:T1Actions.discardDealAssignment",
            "android:T1Actions.discardCrossBrand",
            "android:T1Actions.abandonGmailConnect",
            "android:T1Actions.askDisconnectGmail",
            "android:T1Actions.cancelDisconnectGmail",
            "android:T1Actions.declineRememberCall",
            // 聯絡人表單／名片掃描輸入流程（真正寫入在 save／delete）
            "android:T1Actions.openAddContact",
            "android:T1Actions.openEditContact",
            "android:T1Actions.changeContactField",
            "android:T1Actions.toggleContactMore",
            "android:T1Actions.toggleContactBrand",
            "android:T1Actions.stageContactNewBrand",
            "android:T1Actions.requestContactEditorBack",
            "android:T1Actions.dismissContactLeave",
            "android:T1Actions.dismissCallNameSave",
            "android:T1Actions.discardContactLeave",
            "android:T1Actions.showExistingContact",
            "android:T1Actions.dismissExistingContact",
            "android:T1Actions.openContactCardScan",
            "android:T1Actions.dismissContactCardScanSource",
            "android:T1Actions.requestContactCardCamera",
            "android:T1Actions.requestContactCardPhoto",
            "android:T1Actions.openContactCardCameraSettings",
            "android:T1Actions.useManualContactInput",
            "android:T1Actions.retryContactCardRecognition",
            // 信稿收件人待補／輸入流程（真正寫入走 editLetter）
            "android:T1Actions.openMailRecipientPicker",
            "android:T1Actions.openMailRowRecipientPicker",
            "android:T1Actions.dismissMailRecipientPicker",
            "android:T1Actions.setContactMailEmail",
            // ContactEditorController：表單、掃描與查詢；只有 save／delete／undoDelete 改資料
            "android:ContactEditorController.reset",
            "android:ContactEditorController.cardsForBrand",
            "android:ContactEditorController.runAfterGuard",
            "android:ContactEditorController.restoreDraft",
            "android:ContactEditorController.openAdd",
            "android:ContactEditorController.openEdit",
            "android:ContactEditorController.changeField",
            "android:ContactEditorController.toggleMore",
            "android:ContactEditorController.toggleBrand",
            "android:ContactEditorController.stageNewBrand",
            "android:ContactEditorController.syncKnownBrands",
            "android:ContactEditorController.back",
            "android:ContactEditorController.openScanSource",
            "android:ContactEditorController.dismissScanSource",
            "android:ContactEditorController.useManualInput",
            "android:ContactEditorController.showCameraPermissionDenied",
            "android:ContactEditorController.retryRecognition",
            "android:ContactEditorController.finishPhotoPick",
            "android:ContactEditorController.finishCameraCapture",
            "android:ContactEditorController.dismissLeave",
            "android:ContactEditorController.discardLeave",
            "android:ContactEditorController.showExisting",
            "android:ContactEditorController.dismissExisting",
            // 聯絡人卡：讀取、打到一半的字、展開欄位（票 #375）
            "android:ContactCardActions.edit",
            "android:ContactCardActions.type",
            "android:ContactCardActions.cancel",
            "android:ContactCardActions.toggleMore",
            "android:ContactCardActions.cancelBrands",
            "android:ContactCardController.reset",
            "android:ContactCardController.contact",
            "android:ContactCardController.state",
            "android:ContactCardController.cloudState",
            "android:ContactCardController.cloudId",
            "android:ContactCardController.sameName",
            "android:ContactCardController.duplicate",
            "android:ContactCardController.hasUnsaved",
            "android:ContactCardController.hasFailed",
            "android:ContactCardController.discard",
            // BrandNameController：清單與面板狀態
            "android:BrandNameController.reset",
            "android:BrandNameController.list",
            "android:BrandNameController.panelView",
            "android:BrandNameController.chatPanelView",
            "android:BrandNameController.seen",
            "android:BrandNameController.openNew",
            "android:BrandNameController.openRename",
            "android:BrandNameController.dismiss",
            "android:BrandNameController.close",
            // DealNameController：面板狀態（票 #367）
            "android:T1Actions.openNewDeal",
            "android:T1Actions.openRenameDeal",
            "android:T1Actions.dismissDealName",
            "android:DealNameController.reset",
            "android:DealNameController.panelView",
            "android:DealNameController.openNew",
            "android:DealNameController.openRename",
            "android:DealNameController.chatPanelView",
            "android:DealNameController.seen",
            "android:DealNameController.close",
            // DealTodoController：讀取（票 #375）；新增與收回是對話的待辦卡用的
            "android:DealTodoController.dealName",
            "android:DealTodoController.seen",
            // DealStageController：階段紀錄面板狀態（票 #395）
            "android:T1Actions.openDealStage",
            "android:T1Actions.dismissDealStage",
            "android:T1Actions.openExpectedClose",
            "android:T1Actions.dismissExpectedClose",
            "android:T1Actions.openExpectedCloseSource",
            "android:DealCloseController.open",
            "android:DealCloseController.close",
            "android:DealCloseController.panelView",
            "android:DealCloseController.reset",
            "android:DealStageController.reset",
            "android:DealStageController.panelView",
            "android:DealStageController.open",
            "android:DealStageController.close",
            // DealProgressController：換帳號清掉送出中的狀態（票 #413）
            "android:DealProgressController.reset",
            // 票 #396：往來紀錄編輯頁、更新狀況唯讀面板、備註面板的開關與畫面投影
            "android:T1Actions.openNote",
            "android:T1Actions.closeNote",
            "android:T1Actions.openUpdateRecord",
            "android:T1Actions.dismissUpdateRecord",
            "android:T1Actions.openBrandNote",
            "android:T1Actions.dismissBrandNote",
            "android:NoteController.reset",
            "android:NoteController.view",
            "android:NoteController.openedRecord",
            "android:NoteController.open",
            "android:NoteController.close",
            "android:NoteController.openRecord",
            "android:NoteController.closeRecord",
            "android:BrandNoteController.reset",
            "android:BrandNoteController.view",
            "android:BrandNoteController.open",
            "android:BrandNoteController.close",
            // WatchController：讀取單筆追蹤（票 #434）
            "android:WatchController.find",
            // TodoAskController：提問待辦的來源檢視、讀取與畫面投影（票 #543）
            "android:T1Actions.openTodoAskSource",
            "android:TodoAskController.reset",
            "android:TodoAskController.mergeInto",
            "android:TodoAskController.refresh",
        )
    }
}
