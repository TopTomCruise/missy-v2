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
import com.toptomcruise.missy.v2.data.state.undoCallPrefill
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
    private val dealA1 = "deal_qinghe_five"
    private val dealA2 = "deal_qinghe_web"
    private val dealB1 = "deal_life_member"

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
    fun LINE未存名稱只帶進整理草稿請求_不進歸品牌或雲端聯絡人() {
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
        assertTrue("歸品牌請求不得帶 LINE 名稱", fallback.brandAssignCalls.none { it.bodyJson.contains(secretLine) })
        assertTrue("整理草稿請求只在 line_call 暫時帶 LINE 名稱", fallback.draftCalls.all { it.source == "line_call" && it.counterpartLineName == secretLine })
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
    fun 找不到時模型有把握品牌_自動歸好不用按確認並可復原() {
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
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitText("晴禾選品")
        assertTrue("自動歸好後不再需要按確認", compose.onAllNodesWithTag("call-confirm-brand").fetchSemanticsNodes().isEmpty())
        assertEquals(brandA, account.vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        assertTrue(account.vault.localCallMatch(stored.recordingId)?.brandAutoPrefilled == true)
        awaitText("記住這支電話？")
        clickTag("call-remember-confirm")
        awaitIdle { account.vault.allContacts().size == 1 }
        assertEquals(brandA, account.vault.allContacts().single().brandIds.single())
        // 電話號碼絕不上雲。
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        assertTrue(fallback.draftCalls.none { it.toString().contains(phone) || it.toString().contains("0900000777") })
    }

    @Test
    fun 自動預填品牌商機與對方姓名_標明Missy填的_復原後重開不填回() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val counterpart = com.toptomcruise.missy.v2.SuggestedCounterpart.newBuilder()
            .setName("陳怡君")
            .setConfidence(com.toptomcruise.missy.v2.CounterpartConfidence.COUNTERPART_CONFIDENCE_HIGH)
            .build()
        val (stored, draftId) = accept(
            account, "hnd_541_full_prefill", lineName = "晴禾-陳怡君",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            draftDealId = dealA1, draftDealShortName = "五店擴點",
            counterpart = counterpart,
        )
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitText("陳怡君")
        awaitText("Missy 填的")
        awaitText("Missy 建議")
        assertTrue("商機只是建議時保留確認鈕", compose.onAllNodesWithTag("call-confirm-brand").fetchSemanticsNodes().isNotEmpty())
        assertTrue("單一復原鈕不重複", compose.onAllNodesWithTag("call-prefill-undo").fetchSemanticsNodes().size == 1)
        assertEquals(1, account.vault.allContacts().size)
        val contact = account.vault.allContacts().single()
        assertEquals("陳怡君", contact.name)
        assertEquals("晴禾-陳怡君", contact.lineName)
        assertEquals(listOf(brandA), contact.brandIds)

        // 按復原 → 未改過的自動聯絡人與歸屬一起收回，重開不再填回。
        clickTag("call-prefill-undo")
        awaitIdle { account.vault.allContacts().isEmpty() }
        assertEquals(com.toptomcruise.missy.v2.data.contact.CallPrefillState.USER_UNDONE, account.vault.localCallMatch(stored.recordingId)?.prefillState)
        presenter.backHome()
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        assertTrue("重開不再建回聯絡人", account.vault.allContacts().isEmpty())
    }

    @Test
    fun 同一品牌已有同名聯絡人_不新建改問是不是這一位與另一個人() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val existing = (account.vault.createContact(ContactDraft(name = "林經理", brandIds = listOf(brandA), phone = "0911-000-001", title = "採購")) as ContactWriteResult.Saved).contact
        val counterpart = com.toptomcruise.missy.v2.SuggestedCounterpart.newBuilder()
            .setName("林經理")
            .setConfidence(com.toptomcruise.missy.v2.CounterpartConfidence.COUNTERPART_CONFIDENCE_HIGH)
            .build()
        val (stored, draftId) = accept(
            account, "hnd_541_same_name", phone = "0922-000-002",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            counterpart = counterpart,
        )
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-disambiguate")
        awaitText("是不是這一位？")
        assertEquals("不新建也不合併", 1, account.vault.allContacts().size)
        clickTag("call-disambiguate:${existing.id}")
        awaitIdle { account.vault.localCallMatch(stored.recordingId)?.matchedContactId == existing.id }
        assertEquals(1, account.vault.allContacts().size)
    }

    @Test
    fun 矛盾選項留空並顯示可按選項_點了直接建立聯絡人() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val counterpart = com.toptomcruise.missy.v2.SuggestedCounterpart.newBuilder()
            .setConfidence(com.toptomcruise.missy.v2.CounterpartConfidence.COUNTERPART_CONFIDENCE_LOW)
            .addAllOptions(listOf("陳怡君", "王大明"))
            .build()
        val (stored, draftId) = accept(
            account, "hnd_541_conflict", lineName = "王大明",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            counterpart = counterpart,
        )
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-counterpart-options")
        awaitText("不確定是哪一位")
        assertTrue("矛盾時不硬建", account.vault.allContacts().isEmpty())
        clickTag("call-option:0")
        awaitIdle { account.vault.allContacts().size == 1 }
        assertEquals("陳怡君", account.vault.allContacts().single().name)
    }

    @Test
    fun 改過Missy填的姓名後按復原_保留聯絡人只收回自動歸屬() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val counterpart = com.toptomcruise.missy.v2.SuggestedCounterpart.newBuilder()
            .setName("周明德")
            .setConfidence(com.toptomcruise.missy.v2.CounterpartConfidence.COUNTERPART_CONFIDENCE_HIGH)
            .build()
        val (stored, draftId) = accept(
            account, "hnd_541_edit_undo", phone = "0933-111-222",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            counterpart = counterpart,
        )
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitText("周明德")
        clickTag("call-name-open")
        awaitTag("call-name-input")
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("call-name-input"))).performTextReplacement("周明德（總監）")
        compose.waitForIdle()
        clickTag("call-name-save")
        awaitIdle { account.vault.allContacts().singleOrNull()?.name == "周明德（總監）" }
        // 使用者改過名字後就變成 USER_OVERRIDDEN；按資料層復原也必保留該聯絡人。
        val undoRes = account.repository.undoCallPrefill(draftId)
        assertTrue(undoRes.undone)
        assertEquals("周明德（總監）", account.vault.allContacts().single().name)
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

    @Test
    fun 品牌未定只顯示一張問品牌卡_不出現第二張也不寫第一次看到這個品牌() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, draftId) = accept(
            account, "hnd_546_unknown", phone = "0900-000-210",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-match-card")
        awaitTag("call-brand-question")
        assertTrue("品牌未定不得同時出現第二張未歸屬商機卡", compose.onAllNodesWithTag("deal-unassigned").fetchSemanticsNodes().isEmpty())
        assertFalse("還不知道品牌時不寫「第一次看到這個品牌」", textExists("第一次看到這個品牌"))
        assertFalse("還不知道品牌時不重複問商機", textExists("這場是哪個商機？"))
        assertTrue(textExists("這通電話是哪個品牌？"))
    }

    @Test
    fun 選完品牌同一張卡接著問商機_可直接按既有商機或新增商機() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, draftId) = accept(
            account, "hnd_546_step2", phone = "0900-000-211",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-brand-question")
        clickTag("call-pick-brand")
        awaitTag("brand-picker-search")
        clickTag("brand-pick-brand:$brandA")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        // 記住詢問仍照舊出現一次。
        awaitText("記住這支電話？")
        clickTag("call-remember-decline")
        awaitTag("call-deal-question")
        assertTrue("不該同時出現第二張未歸屬商機卡", compose.onAllNodesWithTag("deal-unassigned").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("call-brand-question").fetchSemanticsNodes().isEmpty())
        assertTrue("既有商機直接列出來可以按", compose.onAllNodesWithTag("deal-action:PICK:$dealA1").fetchSemanticsNodes().isNotEmpty())
        assertTrue("也有新增商機入口", compose.onAllNodesWithTag("call-new-deal").fetchSemanticsNodes().isNotEmpty())
        clickTag("deal-action:PICK:$dealA1")
        awaitTag("call-brand-deal-settled")
        awaitText("晴禾選品・五店擴點")
        clock.now += 4_000
        runBlocking { account.repository.flushOnlineAssignments() }
        assertEquals(brandA, account.vault.draft(draftId).brandId)
        assertEquals(dealA1, account.vault.draft(draftId).dealId)
    }

    @Test
    fun 第一步直接挑到某個商機_品牌跟著填好不再問第二次() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, draftId) = accept(
            account, "hnd_546_direct_deal", phone = "0900-000-212",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-brand-question")
        clickTag("call-pick-brand")
        awaitTag("brand-picker-search")
        clickTag("deal-pick-row:$dealB1")
        awaitTag("call-brand-deal-settled")
        awaitText("晴禾生活・會員整合")
        assertTrue("不再問第二次品牌", compose.onAllNodesWithTag("call-brand-question").fetchSemanticsNodes().isEmpty())
        assertTrue("不再問第二次商機", compose.onAllNodesWithTag("call-deal-question").fetchSemanticsNodes().isEmpty())
        assertTrue("不出現第二張未歸屬商機卡", compose.onAllNodesWithTag("deal-unassigned").fetchSemanticsNodes().isEmpty())
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitText("記住這支電話？")
        clickTag("call-remember-decline")
        assertEquals(brandB, account.vault.draft(draftId).brandId)
        assertEquals(dealB1, account.vault.draft(draftId).dealId)
    }

    @Test
    fun 已經知道品牌的通話直接從商機開始問_換品牌時舊商機不殘留() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        account.vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-678"))
        val (stored, draftId) = accept(
            account, "hnd_546_known_brand", phone = "0912-345-678",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-deal-question")
        assertTrue("已知道品牌直接跳過品牌題", compose.onAllNodesWithTag("call-brand-question").fetchSemanticsNodes().isEmpty())
        assertTrue("不出現第二張未歸屬商機卡", compose.onAllNodesWithTag("deal-unassigned").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("deal-action:PICK:$dealA1").fetchSemanticsNodes().isNotEmpty())
        clickTag("deal-action:PICK:$dealA1")
        clock.now += 4_000
        runBlocking { account.repository.flushOnlineAssignments() }
        awaitTag("call-brand-deal-settled")
        awaitText("晴禾選品・五店擴點")
        // 換品牌不選商機：舊商機不能殘留，回到新品牌的選商機步驟。
        clickTag("call-change-brand")
        awaitTag("brand-picker-search")
        clickTag("brand-pick-brand:$brandB")
        awaitTag("call-deal-question")
        assertFalse("換品牌後舊商機不能殘留", textExists("五店擴點"))
        assertTrue(compose.onAllNodesWithTag("deal-action:PICK:$dealB1").fetchSemanticsNodes().isNotEmpty())
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        assertEquals(brandB, account.vault.draft(draftId).brandId)
        assertEquals("", account.vault.draft(draftId).dealId)
    }

    @Test
    fun 選品牌後離線送出失敗停在對的那一步不掉品牌_同步後重開也停在只差商機() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val fallback = cloud(HandoffFixtures.WORKSPACE).reference.fallback
        val (stored, draftId) = accept(
            account, "hnd_546_offline_reopen", phone = "0900-000-213",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        val firstPresenter = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        val holder = mutableStateOf(firstPresenter)
        compose.setContent { MissyTheme { T1AccountHost(app.accounts, holder.value) } }
        compose.waitForIdle()
        comeBack(firstPresenter, draftId)
        awaitTag("call-brand-question")
        clickTag("call-pick-brand")
        awaitTag("brand-picker-search")
        clickTag("brand-pick-brand:$brandA")
        fallback.brandAssignFailure = ApiException.network(IOException("offline"))
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        awaitTag("call-brand-retry")
        awaitText("沒有網路，連上後再試")
        assertTrue("失敗後仍留在選商機步驟，不掉已選品牌", compose.onAllNodesWithTag("call-deal-question").fetchSemanticsNodes().isNotEmpty())
        assertTrue(textExists("晴禾選品"))
        // 連回來重試成功後，重開 App 仍停在只差商機，不掉已選品牌。
        clickTag("call-brand-retry")
        awaitIdle { account.vault.draft(draftId).brandId == brandA }
        awaitText("記住這支電話？")
        clickTag("call-remember-decline")
        val reopened = T1Presenter(app.account?.repository, app.auth, context, presenterScope)
        compose.runOnUiThread { holder.value = reopened }
        compose.waitForIdle()
        comeBack(reopened, draftId)
        awaitTag("call-deal-question")
        assertTrue(textExists("晴禾選品"))
        assertTrue(compose.onAllNodesWithTag("call-brand-question").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("deal-action:PICK:$dealA1").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 品牌與商機已預填時單卡顯示可改且沒有第二張問題() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        account.vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-679"))
        val (stored, draftId) = accept(
            account, "hnd_546_prefilled", phone = "0912-345-679",
            draftBrandId = brandA, draftBrandName = "晴禾選品",
            brandConfirmed = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            draftDealId = dealA1, draftDealShortName = "五店擴點",
        )
        finishProcessing(account, stored.recordingId)
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val presenter = presenter(app)
        comeBack(presenter, draftId)
        awaitTag("call-brand-deal-suggested")
        awaitText("Missy 建議")
        awaitText("五店擴點")
        assertTrue("預填卡可改", compose.onAllNodesWithTag("call-change-brand").fetchSemanticsNodes().isNotEmpty())
        assertTrue("不出現第二張問題卡", compose.onAllNodesWithTag("deal-card").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("deal-unassigned").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun reviewUndoSecondChoice() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_undo", phone = "0900-000-211",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        clickTag("call-pick-brand")
        clickTag("brand-pick-brand:$brandA")
        awaitTag("call-deal-question")
        clickTag("deal-action:PICK:$dealA1")
        awaitText("晴禾選品・五店擴點")
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertFalse("復原商機後不應又問品牌", textExists("這通電話是哪個品牌？"))
        awaitTag("call-deal-question")
        awaitText("晴禾選品")
    }

    @Test
    fun reviewRestartFailedBrand() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_restart", phone = "0900-000-211",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        assertNotNull(account.repository.pickCallBrand(id, brandA))
        cloud(account.workspaceId).reference.fallback.brandAssignFailure = ApiException.network(IOException("offline"))
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val reopened = launchApp().also { appRef = it }
        reopened.awaitAccount(HandoffFixtures.WORKSPACE)
        val reopenedAccount = reopened.currentAccount()
        val firstPresenter = T1Presenter(reopened.account?.repository, reopened.auth, context, presenterScope)
        val holder = mutableStateOf(firstPresenter)
        compose.setContent { MissyTheme { T1AccountHost(reopened.accounts, holder.value) } }
        compose.waitForIdle()
        comeBack(firstPresenter, id)
        awaitTag("call-match-card")
        assertFalse("重開後不應忘掉品牌", textExists("這通電話是哪個品牌？"))
        awaitText("晴禾選品")
        awaitTag("call-deal-question")
        awaitTag("call-brand-retry")
        assertNull("重開不應當成已確認", reopenedAccount.vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        // 重開後不會自動重送，按放棄後再重開也不再出現重試。
        clickTag("call-brand-discard")
        awaitTag("call-brand-question")
        val again = launchApp().also { appRef = it }
        again.awaitAccount(HandoffFixtures.WORKSPACE)
        val againPresenter = T1Presenter(again.account?.repository, again.auth, context, presenterScope)
        compose.runOnUiThread { holder.value = againPresenter }
        compose.waitForIdle()
        comeBack(againPresenter, id)
        awaitTag("call-brand-question")
        assertTrue("放棄後重開不應再出現重試", compose.onAllNodesWithTag("call-brand-retry").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun reviewRestartServerFailure() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_restart_503", phone = "0900-000-211",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        assertNotNull(account.repository.pickCallBrand(id, brandA))
        cloud(account.workspaceId).reference.fallback.brandAssignFailure = ApiException("upstream_unavailable", 503, "暫時連不上")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        val reopened = launchApp().also { appRef = it }
        reopened.awaitAccount(HandoffFixtures.WORKSPACE)
        comeBack(presenter(reopened), id)
        awaitTag("call-match-card")
        assertFalse("重開後不應忘掉品牌", textExists("這通電話是哪個品牌？"))
        awaitText("晴禾選品")
        awaitTag("call-deal-question")
        awaitTag("call-brand-retry")
    }

    @Test
    fun reviewBothSuggested() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_both", phone = "0900-000-211",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            draftDealId = dealA1, draftDealShortName = "五店擴點",
        )
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        awaitText("五店擴點")
        assertFalse("兩欄都已預填仍問品牌", textExists("這通電話是哪個品牌？"))
        awaitText("Missy 填的")
        awaitText("改選")
    }

    @Test
    fun reviewCreate() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_add", phone = "0900-000-211",
            draftBrandId = brandA, draftBrandName = "晴禾選品", brandConfirmed = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        if (textExists("記住這支電話？")) clickTag("call-remember-decline")
        clickTag("call-new-deal")
        awaitTag("deal-new-input")
        compose.onNode(hasSetTextAction()).performTextReplacement("六店擴點")
        clickTag("deal-action:NEW:$id")
        clock.now += 4_000
        runBlocking { account.repository.flushOnlineAssignments() }
        assertEquals("六店擴點", account.vault.draft(id).dealShortName)
    }

    @Test
    fun reviewChangeToNewDeal() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_change", phone = "0900-000-212",
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        clickTag("call-pick-brand")
        clickTag("deal-pick-row:$dealB1")
        clock.now += 4_000
        runBlocking { account.repository.flushCrossBrandAssignments() }
        clickTag("call-remember-decline")
        awaitText("晴禾生活・會員整合")
        clickTag("call-change-brand")
        awaitTag("brand-picker-search")
        assertTrue("改選時要能在晴禾生活新增另一個商機", textExists("新增商機"))
        clickTag("brand-picker-new-deal")
        awaitTag("deal-new-input")
        compose.onNode(hasSetTextAction()).performTextReplacement("會員二期")
        clickTag("deal-action:NEW:$id")
        awaitText("晴禾生活・會員二期")
        clock.now += 4_000
        runBlocking { account.repository.flushOnlineAssignments() }
        assertEquals("會員二期", account.vault.draft(id).dealShortName)
        assertEquals(brandB, account.vault.draft(id).brandId)
    }

    @Test
    fun reviewSuggestedChangeToNewDeal() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_suggestnew", phone = "0900-000-211",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            draftDealId = dealA1, draftDealShortName = "五店擴點",
        )
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        awaitText("Missy 填的")
        clickTag("call-change-brand")
        awaitTag("brand-picker-search")
        assertFalse("品牌尚未確認時改選面板不應顯示新增商機", textExists("新增商機"))
        assertTrue(compose.onAllNodesWithTag("brand-picker-new-deal").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun reviewSuggestedBrandMenu() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_menu", phone = "0900-000-211",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        awaitTag("call-deal-question")
        compose.openTopBarMenu()
        compose.clickCardMenuItem("改歸到別的商機")
        awaitTag("brand-picker-search")
        // 票 #541：品牌已自動填好、進入第 2 步問商機時，改選面板（brand-picker-new-deal）在雲端確認前仍不顯示新增商機。
        assertTrue("只有品牌建議、尚未確認時改選面板不應顯示新增商機", compose.onAllNodesWithTag("brand-picker-new-deal").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun reviewAutoMenu() {
        val app = launchApp().also { appRef = it }
        app.signIn(HandoffFixtures.WORKSPACE)
        val account = app.currentAccount()
        seedBrandsAndDeals(account)
        val (stored, id) = accept(
            account, "hnd_546_automenu", phone = "0900-000-211",
            draftBrandId = brandA, draftBrandName = "晴禾選品", suggested = true,
            dealStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            draftDealId = dealA1, draftDealShortName = "五店擴點",
        )
        val api = cloud(account.workspaceId).reference.fallback
        api.draft = requireNotNull(api.draft).toBuilder()
            .setAutoAssignmentState(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED)
            .build()
        finishProcessing(account, stored.recordingId)
        comeBack(presenter(app), id)
        awaitTag("call-match-card")
        compose.openTopBarMenu()
        compose.clickCardMenuItem("改歸到別的商機")
        awaitTag("brand-picker-search")
        assertFalse("自動歸案且合併卡未出現時不應顯示新增商機", textExists("新增商機"))
        assertTrue(compose.onAllNodesWithTag("brand-picker-new-deal").fetchSemanticsNodes().isEmpty())
    }

    private fun seedBrands(account: com.toptomcruise.missy.v2.data.account.AccountData) {
        val fallback = cloud(account.workspaceId).reference.fallback
        fallback.seedBrand(brandA, "晴禾選品")
        fallback.seedBrand(brandB, "晴禾生活")
        fallback.seedBrand(brandC, "山霧設計")
        account.vault.replaceBrandCache(fallback.brands.values.toList())
    }

    private fun seedBrandsAndDeals(account: com.toptomcruise.missy.v2.data.account.AccountData) {
        seedBrands(account)
        val fallback = cloud(account.workspaceId).reference.fallback
        val seeded = listOf(
            fallback.seedDeal(dealA1, brandA, "五店擴點"),
            fallback.seedDeal(dealA2, brandA, "品牌官網改版"),
            fallback.seedDeal(dealB1, brandB, "會員整合"),
        )
        seeded.forEach { account.vault.saveDeal(it) }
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
        brandConfirmed: Boolean = false,
        dealStatus: DraftAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED,
        draftDealId: String? = null,
        draftDealShortName: String? = null,
        counterpart: com.toptomcruise.missy.v2.SuggestedCounterpart? = null,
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
                when {
                    brandConfirmed -> DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
                    suggested -> DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED
                    else -> DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
                },
            )
            .setAssignmentStatus(dealStatus)
            .apply {
                if (!draftDealId.isNullOrBlank()) setDealId(draftDealId)
                if (!draftDealShortName.isNullOrBlank()) setDealShortName(draftDealShortName)
                if (counterpart != null) setSuggestedCounterpart(counterpart)
            }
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
