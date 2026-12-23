package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffIntake
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException

/** 票 #232：通話配對從真的資料層走到草稿頁、共用選品牌面板、記住面板與補姓名。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = TestWorkApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallBrandUiTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock
    private val brandA = "brand_qinghe"
    private val brandB = "brand_qinghe_life"
    private val brandC = "brand_shanwu"

    @After
    fun tearDown() {
        presenterScope.cancel()
    }

    @Test
    fun 未存號碼選品牌記住補姓名下一通自動配到_畫面不露電話全碼() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        val phone = "0900-000-123"
        val (stored, draftId) = accept(account, "hnd_232_ui_1", phone = phone)
        val presenter = presenter(app)

        // 處理中畫面不顯示電話全碼。
        compose.runOnUiThread { presenter.openProcessing(stored.recordingId) }
        awaitIdle { presenter.ui.value.screen == T1Screen.Processing }
        assertFalse(textExists(phone))
        assertFalse(textExists("0900000123"))

        finishProcessing(account, stored.recordingId)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        assertTrue(textExists("品牌未定"))
        assertTrue(textExists("這通通話"))
        assertFalse("草稿不露電話全碼", textExists(phone))
        assertFalse(textExists("0900000123"))

        // 共用選品牌面板：可搜尋，選既有品牌後問一次記住。
        clickTag("call-pick-brand")
        awaitTag("brand-picker-search")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("brand-picker-search"))).performTextReplacement("晴禾生活")
        compose.waitForIdle()
        clickTag("brand-pick-brand:$brandB")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitTag("call-remember-confirm")
        awaitText("記住這支電話？")
        awaitText("姓名可之後再補")
        clickTag("call-remember-confirm")
        awaitIdle { account.vault.allContacts().size == 1 }
        val contact = account.vault.allContacts().single()
        assertEquals("", contact.name)
        assertEquals(ContactOrigin.PHONE_REMEMBER, contact.origin)
        assertEquals(listOf(brandB), contact.brandIds)
        awaitText("已記住")
        awaitText("姓名待補")
        assertFalse("問過就不再開", compose.onAllNodesWithTag("call-remember-confirm").fetchSemanticsNodes().isNotEmpty())

        // 補姓名：姓名空白儲存不能按，填入後存回同一位。
        clickTag("call-name-open")
        awaitTag("call-name-input")
        compose.onNodeWithTag("call-name-save").assertIsNotEnabled()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("call-name-input"))).performTextInput("周明德")
        compose.waitForIdle()
        clickTag("call-name-save")
        awaitIdle { account.vault.contact(contact.id)?.name == "周明德" }
        awaitText("周明德")
        assertFalse(textExists(phone))

        // 下一通同號碼：自動配到晴禾生活，不問記住也不建第二位。
        val (next, nextDraft) = accept(account, "hnd_232_ui_2", phone = "+886 900 000 123")
        finishProcessing(account, next.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        comeBack(presenter, nextDraft)
        awaitTag("call-match-card")
        awaitText("晴禾生活")
        awaitText("周明德")
        assertTrue("第二通沒有記住面板", compose.onAllNodesWithTag("call-remember-confirm").fetchSemanticsNodes().isEmpty())
        assertEquals(1, account.vault.allContacts().size)
        assertEquals(brandB, account.vault.draft(nextDraft).brandId)
    }

    @Test
    fun LINE未存名稱記住LINE名稱_不送名稱到雲端() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        val secretLine = "小周私賴"
        val (stored, draftId) = accept(account, "hnd_232_line_1", lineName = secretLine)
        val presenter = presenter(app)
        finishProcessing(account, stored.recordingId)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitText("這通 LINE 通話")
        awaitText("LINE 名稱 $secretLine")
        clickTag("call-pick-brand")
        awaitTag("brand-picker-search")
        clickTag("brand-pick-brand:$brandA")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitText("記住這個 LINE 名稱？")
        awaitText("LINE 名稱 $secretLine")
        clickTag("call-remember-confirm")
        awaitIdle { account.vault.allContacts().size == 1 }
        val contact = account.vault.allContacts().single()
        assertEquals("", contact.name)
        assertEquals(secretLine, contact.lineName)
        assertEquals(ContactOrigin.LINE_REMEMBER, contact.origin)
        assertEquals(listOf(brandA), contact.brandIds)
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        assertTrue(fallback.brandAssignCalls.none { it.bodyJson.contains(secretLine) })
        assertTrue(fallback.draftCalls.none { it.toString().contains(secretLine) })
    }

    @Test
    fun 先不要不建立聯絡人待記住號碼清掉同一通不再問() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        val phone = "0900-000-555"
        val (stored, draftId) = accept(account, "hnd_232_decline", phone = phone)
        val presenter = presenter(app)
        finishProcessing(account, stored.recordingId)
        comeBack(presenter, draftId)
        clickTag("call-pick-brand")
        awaitTag("brand-picker-search")
        clickTag("brand-pick-brand:$brandA")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitText("記住這支電話？")
        clickTag("call-remember-decline")
        awaitIdle { account.vault.localCallMatch(stored.recordingId)?.rememberPrompted == true }
        assertTrue(account.vault.allContacts().isEmpty())
        assertNull(account.vault.localCallMatch(stored.recordingId)?.phoneNorm)
        assertFalse(compose.onAllNodesWithTag("call-remember-confirm").fetchSemanticsNodes().isNotEmpty())
        presenter.backHome()
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        assertFalse("同一通重開不再問", compose.onAllNodesWithTag("call-remember-confirm").fetchSemanticsNodes().isNotEmpty())
    }




    @Test
    fun 已配對通話草稿在草稿頁仍應看得到逐字稿等草稿分頁() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        account.vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0900-000-123"))
        val (stored, draftId) = accept(account, "hnd_tabs_red", phone = "0900-000-123")
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        assertTrue("已配對通話草稿在草稿頁必須保留「逐字稿」等分頁", compose.onAllNodesWithTag("draft-tab:Transcript").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 同號碼多個品牌只列候選不代選也不問記住() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        val phone = "0912-345-678"
        account.vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA, brandB), phone = phone, title = "採購經理"))
        val (stored, draftId) = accept(account, "hnd_232_multi_ui", phone = phone)
        val presenter = presenter(app)
        finishProcessing(account, stored.recordingId)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitText("林彥廷")
        awaitTag("brand-picker-search")
        compose.onAllNodesWithTag("brand-pick-brand:$brandA").assertCountEquals(1)
        compose.onAllNodesWithTag("brand-pick-brand:$brandB").assertCountEquals(1)
        assertTrue(compose.onAllNodesWithTag("brand-pick-brand:$brandC").fetchSemanticsNodes().isEmpty())
        clickTag("brand-pick-brand:$brandB")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitIdle { account.vault.draft(draftId).brandId == brandB }
        assertTrue("已存聯絡人不問記住", compose.onAllNodesWithTag("call-remember-confirm").fetchSemanticsNodes().isEmpty())
        assertEquals(1, account.vault.allContacts().size)
    }

    @Test
    fun 改掉配錯品牌只改這一通聯絡人與其他通話不動() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        val phone = "0912-345-678"
        val contact = (account.vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = phone)) as ContactWriteResult.Saved).contact
        val (first, firstDraft) = accept(account, "hnd_232_ov_1", phone = phone)
        finishProcessing(account, first.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        assertEquals(brandA, account.vault.draft(firstDraft).brandId)
        val (second, secondDraft) = accept(account, "hnd_232_ov_2", phone = phone)
        finishProcessing(account, second.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        assertEquals(brandA, account.vault.draft(secondDraft).brandId)
        val presenter = presenter(app)
        comeBack(presenter, secondDraft)
        awaitTag("call-match-card")
        clickTag("call-change-brand")
        awaitTag("brand-picker-search")
        clickTag("brand-pick-brand:$brandB")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitIdle { account.vault.draft(secondDraft).brandId == brandB }
        awaitText("已改到 晴禾生活，其他通話不變")
        assertEquals(brandA, account.vault.draft(firstDraft).brandId)
        assertEquals(listOf(brandA), account.vault.contact(contact.id)!!.brandIds)
        val match = account.vault.localCallMatch(second.recordingId)!!
        assertEquals(brandB, match.chosenBrandId)
        assertEquals(brandA, match.brandOverrideFrom)
        assertTrue("一般改品牌不問記住", compose.onAllNodesWithTag("call-remember-confirm").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 找不到時用內容建議品牌_確認後只問一次記住() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrands(account)
        val phone = "0900-000-777"
        val (stored, draftId) = accept(
            account, "hnd_232_suggest_ui", phone = phone,
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
        )
        val presenter = presenter(app)
        finishProcessing(account, stored.recordingId)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitText("Missy 建議")
        awaitText("晴禾選品")
        clickTag("call-confirm-brand")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitText("記住這支電話？")
        clickTag("call-remember-confirm")
        awaitIdle { account.vault.allContacts().size == 1 }
        assertEquals(brandA, account.vault.allContacts().single().brandIds.single())
    }

    @Test
    fun 歸品牌沒網路照實說可重試且配對結果留著() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        seedBrands(account)
        val phone = "0912-345-678"
        account.vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = phone))
        val (stored, draftId) = accept(account, "hnd_232_offline_ui", phone = phone)
        fallback.brandAssignFailure = ApiException.network(IOException("offline"))
        val presenter = presenter(app)
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitTag("call-brand-retry")
        awaitText("沒有網路，連上後再試")
        assertTrue("同畫面不能重複出現第二組歸案卡重試入口", compose.onAllNodesWithTag("deal-cross-retry").fetchSemanticsNodes().isEmpty())
        assertEquals(brandA, account.vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        awaitText("晴禾選品")
        clickTag("call-brand-retry")
        awaitIdle { account.vault.draft(draftId).brandId == brandA }
        assertTrue(compose.onAllNodesWithTag("call-brand-retry").fetchSemanticsNodes().isEmpty())
    }

    private fun seedBrands(account: com.toptomcruise.missy.v2.data.account.AccountData) {
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.seedBrand(brandA, "晴禾選品")
        fallback.seedBrand(brandB, "晴禾生活")
        fallback.seedBrand(brandC, "山霧設計")
        account.vault.replaceBrandCache(fallback.brands.values.toList())
    }

    private fun presenter(app: com.toptomcruise.missy.v2.data.AppContainer): T1Presenter {
        val p = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, p) } }
        compose.waitForIdle()
        return p
    }

    private fun accept(
        account: com.toptomcruise.missy.v2.data.account.AccountData,
        handoffId: String,
        phone: String? = null,
        lineName: String? = null,
        draftBrandId: String? = null,
        draftBrandName: String? = null,
        suggested: Boolean = false,
    ): Pair<CallHandoffResult.Stored, String> {
        val draftId = "draft_${handoffId}"
        val recordingId = HandoffProtocol.recordingIdFor(handoffId)
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = account.workspaceId
                    this.recordingId = call.recordingId
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "這通先記一下，週五再聯絡。"
                segments.add(transcriptSegment {
                    speakerLabel = "講者 1"; startMs = 0; endMs = 1_000; text = "這通先記一下，週五再聯絡。"
                })
            }
        }
        fallback.draft = Draft.newBuilder()
            .setWorkspaceId(account.workspaceId)
            .setDraftId(draftId)
            .setRecordingId(recordingId)
            .setRevision(1)
            .setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "五店導入先緩一下，週五的時程先不用寄。" })
            .setBrandId(draftBrandId ?: "brand_fallback_$handoffId")
            .setBrandDisplayName(draftBrandName ?: "未命名品牌")
            .setBrandAssignmentStatus(
                if (suggested) DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED
                else DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            )
            .build()
        var payload = HandoffFixtures.payload(handoffId = handoffId, segments = 1)
        if (phone != null) {
            payload = payload.replace("\"callerName\":null", "\"callerName\":null,\"verifiedPhoneNumber\":\"$phone\"")
        }
        if (lineName != null) {
            payload = payload.replace("\"PHONE_INCOMING\"", "\"LINE_CALL\"")
                .replace("\"callerName\":null", "\"callerName\":null,\"lineName\":\"$lineName\"")
        }
        val step = HandoffIntake.of(payload) as HandoffIntake.Step.Accept
        val result = account.repository.acceptCallHandoff(
            step.handoff,
            HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            VerifiedCallerName.read(payload, step.handoff),
            VerifiedCallerName.readPhone(payload, step.handoff),
            VerifiedCallerName.readLineName(payload, step.handoff),
        )
        assertTrue("預期收下：$result", result is CallHandoffResult.Stored)
        return (result as CallHandoffResult.Stored) to draftId
    }

    private fun finishProcessing(account: com.toptomcruise.missy.v2.data.account.AccountData, recordingId: String) {
        runBlocking { processingWork(appRef!!.accounts, account.workspaceId, recordingId) }
    }

    private var appRef: com.toptomcruise.missy.v2.data.AppContainer? = null

    private fun comeBack(presenter: T1Presenter, draftId: String) {
        if (presenter.ui.value.screen != T1Screen.Draft) {
            presenter.backHome()
        }
        presenter.openDraftById(draftId, DraftTab.Summary)
        compose.waitForIdle()
    }

    private fun awaitIdle(condition: () -> Boolean) {
        repeat(800) {
            compose.waitForIdle()
            if (condition()) return
            Thread.sleep(15)
        }
        error("畫面狀態沒有到：${compose.onAllNodes(SemanticsMatcher("all") { true }).fetchSemanticsNodes().size} 個節點")
    }

    private fun awaitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }

    private fun awaitText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
        compose.waitForIdle()
    }

    private fun clickTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag) and hasClickAction(), 10_000)
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun textExists(text: String): Boolean =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace('\u00A0', ' ').contains(text) }
        }
}
