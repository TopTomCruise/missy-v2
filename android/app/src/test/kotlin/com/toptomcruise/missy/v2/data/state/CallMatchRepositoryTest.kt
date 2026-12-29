package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffIntake
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.time.Instant
import java.time.ZoneId

/** 票 #232：通話配對資料層——收件配對、歸品牌、記住、改品牌、離線、到期與隱私。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CallMatchRepositoryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-20T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = MutableStateFlow(true)
    private val cleanup = mutableListOf<() -> Unit>()
    private val temp = TestDatabaseDirs.newDir("call-match-")
    private val brandA = "brand_qinghe"
    private val brandB = "brand_qinghe_life"
    private val brandC = "brand_shanwu"

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var deals: DealCoordinator
    private lateinit var processing: ProcessingCoordinator
    private lateinit var repository: MissyRepository
    private var draftCounter = 0

    @Before
    fun setUp() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            androidx.work.Configuration.Builder()
                .setExecutor(androidx.work.testing.SynchronousExecutor())
                .setTaskExecutor(androidx.work.testing.SynchronousExecutor())
                .build(),
        )
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        seedBrands()
        val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
        deals = DealCoordinator(vault, api, clock, { taipei }, scheduleFlush = {}, onNotice = { notices.tryEmit(it) })
        val editor = DraftEditor(vault, api, clock, schedule = {})
        processing = ProcessingCoordinator(
            vault = vault,
            api = api,
            uploader = SegmentUploader(api) { emptyList() },
            clock = clock,
            timezone = { taipei.id },
            onDraftReady = {},
        )
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(SessionPair("tok", HandoffFixtures.WORKSPACE)),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        cleanup += { temp.deleteRecursively() }
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = processing,
            clock = clock,
            appContext = context,
            connectivity = object : NetworkMonitor {
                override val online = network
                override fun isOnlineNow() = network.value
            },
            workspaceId = HandoffFixtures.WORKSPACE,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
        processing.draftReadyObserver = { draft -> repository.ensureCallMatch(draft.draftId) }
    }

    @After
    fun tearDown() {
        cleanup.forEach { it() }
        cleanup.clear()
        scope.cancel()
    }

    @Test
    fun `已存號碼從小 app 交進來到草稿出現在該品牌底下且號碼不外流`() {
        vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-678"))
        val phone = "0900-000-123"
        vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = phone))
        seedReadyDraft("draft_e2e", recordingIdFor("hnd_232_e2e"))
        ShadowLog.clear()
        val stored = acceptPhone("hnd_232_e2e", phone)
        val match = vault.localCallMatch(stored.recordingId)!!
        assertEquals(listOf(brandA), match.candidateBrandIds)
        assertEquals(brandA, match.chosenBrandId)
        assertEquals("林彥廷", match.matchedContactId?.let { vault.contact(it)?.name })
        assertNull("已配到聯絡人，不暫留號碼", match.phoneNorm)

        runBlocking { processing.process(stored.recordingId) }
        val draftId = vault.draftForRecording(stored.recordingId)!!.draft_id
        repository.ensureCallMatch(draftId)
        assertEquals(brandA, vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        assertEquals(brandA, vault.draft(draftId).brandId)
        assertEquals("晴禾選品", vault.draft(draftId).brandDisplayName)
        val call = api.brandAssignCalls.single()
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(call.bodyJson, it) }.build()
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND, body.target)
        assertEquals(brandA, body.brandId)
        // 電話不進雲端任何請求、草稿或日誌。
        val cloudBodies = (api.draftCalls.map { it.toString() } + api.brandAssignCalls.map { it.bodyJson } +
            api.sentMutations.map { it.bodyJson } + api.uploads.map { it.toString() })
        assertTrue("雲端請求不得含電話：$cloudBodies", cloudBodies.none { it.contains(phone) || it.contains("0900000123") })
        val logs = ShadowLog.getLogs().map { it.tag + " " + it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        assertTrue("日誌不得含電話或姓名：$logs", logs.none { it.contains(phone) || it.contains("林彥廷") })
    }

    @Test
    fun `未存號碼到選品牌記住姓名可空下一通自動配到同品牌`() {
        seedReadyDraft("draft_first", recordingIdFor("hnd_first"))
        val first = acceptPhone("hnd_first", "0900-000-456")
        runBlocking { processing.process(first.recordingId) }
        val firstDraft = vault.draftForRecording(first.recordingId)!!.draft_id
        val action = repository.pickCallBrand(firstDraft, brandB)
        assertNotNull("選品牌要走 AssignDraftBrand", action)
        val pending = vault.localCallMatch(first.recordingId)!!
        assertNull("雲端確認前不先寫 chosenBrandId", pending.chosenBrandId)
        assertEquals("0900000456", pending.phoneNorm)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandB, vault.localCallMatch(first.recordingId)?.chosenBrandId)
        val draftUi = runBlocking { firstNotNullOfDraft(firstDraft) }
        assertTrue(draftUi.callMatch?.awaitingRemember == true)

        // 記住：建立姓名可空的該品牌聯絡人，之後清掉待記住號碼。
        val contact = repository.rememberCallContact(firstDraft)!!
        assertEquals("", contact.name)
        assertEquals(ContactOrigin.PHONE_REMEMBER, contact.origin)
        assertEquals(listOf(brandB), contact.brandIds)
        assertEquals("0900000456", contact.phone)
        assertTrue(repository.rememberCallContact(firstDraft)!!.id == contact.id)
        assertEquals("連按記住只建一位", 1, vault.allContacts().size)
        val remembered = vault.localCallMatch(first.recordingId)!!
        assertTrue(remembered.rememberPrompted)
        assertEquals(contact.id, remembered.rememberedContactId)
        assertNull(remembered.phoneNorm)

        // 下一通同號碼：自動配到同品牌，不問記住。
        seedReadyDraft("draft_next", recordingIdFor("hnd_next"))
        val next = acceptPhone("hnd_next", "+886 900 000 456")
        val nextMatch = vault.localCallMatch(next.recordingId)!!
        assertEquals(listOf(brandB), nextMatch.candidateBrandIds)
        assertNull("已存過不問記住", nextMatch.phoneNorm)
        runBlocking { processing.process(next.recordingId) }
        val nextDraft = vault.draftForRecording(next.recordingId)!!.draft_id
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandB, vault.draft(nextDraft).brandId)
        assertFalse("第二通不顯示記住面板", runBlocking { firstNotNullOfDraft(nextDraft) }.callMatch?.awaitingRemember == true)
    }

    @Test
    fun `先不要不建立聯絡人清掉待記住號碼同一通不再問`() {
        seedReadyDraft("draft_decline", recordingIdFor("hnd_decline"))
        val stored = acceptPhone("hnd_decline", "0900-000-789")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = vault.draftForRecording(stored.recordingId)!!.draft_id
        repository.pickCallBrand(draftId, brandA)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue(runBlocking { firstNotNullOfDraft(draftId) }.callMatch?.awaitingRemember == true)
        assertTrue(repository.declineRememberCall(draftId))
        assertEquals(0, vault.allContacts().size)
        val after = vault.localCallMatch(stored.recordingId)!!
        assertTrue(after.rememberPrompted)
        assertNull(after.phoneNorm)
        val ui = runBlocking { firstNotNullOfDraft(draftId) }
        assertFalse(ui.callMatch?.awaitingRemember == true)
        assertFalse("已拒絕不再問", repository.declineRememberCall(draftId))
        assertNull(repository.rememberCallContact(draftId))
    }

    @Test
    fun `LINE 通話用名稱配對與記住名稱且名稱不外流`() {
        seedReadyDraft("draft_line", recordingIdFor("hnd_line"))
        val secretLine = "小周私賴"
        val payload = HandoffFixtures.payload("hnd_line", segments = 1)
            .replace("\"PHONE_INCOMING\"", "\"LINE_CALL\"")
            .replace("\"callerName\":null", "\"callerName\":null,\"lineName\":\"$secretLine\"")
        val step = HandoffIntake.of(payload) as HandoffIntake.Step.Accept
        val name = VerifiedCallerName.readLineName(payload, step.handoff)
        assertEquals(secretLine, name)
        val stored = repository.acceptCallHandoff(step.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)), null, null, name) as CallHandoffResult.Stored
        assertEquals("小周私賴", vault.localCallMatch(stored.recordingId)?.lineNameNorm)
        runBlocking { processing.process(stored.recordingId) }
        val draftId = vault.draftForRecording(stored.recordingId)!!.draft_id
        repository.pickCallBrand(draftId, brandA)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("歸品牌請求要真的送出", 1, api.brandAssignCalls.size)
        val contact = repository.rememberCallContact(draftId)!!
        assertEquals("", contact.name)
        assertEquals(secretLine, contact.lineName)
        assertEquals(ContactOrigin.LINE_REMEMBER, contact.origin)
        assertEquals(listOf(brandA), contact.brandIds)
        assertNull(vault.localCallMatch(stored.recordingId)?.lineNameNorm)
        assertTrue(api.brandAssignCalls.none { it.bodyJson.contains(secretLine) })
        assertTrue(api.draftCalls.all { it.source == "line_call" && it.counterpartLineName == secretLine })
    }



    @Test
    fun `待記住的號碼在原音七天到期時清掉`() {
        seedReadyDraft("draft_exp", recordingIdFor("hnd_232_exp"))
        val stored = acceptPhone("hnd_232_exp", "0900-000-111")
        assertEquals("0900000111", vault.localCallMatch(stored.recordingId)?.phoneNorm)
        // 直接跑同一條到期清理入口：原音到期後待記住號碼也要清。
        RetentionCleanup.run(vault, context.filesDir, clock.now + 8L * 24 * 3600 * 1000)
        assertNull(vault.localCallMatch(stored.recordingId)?.phoneNorm)
    }


    @Test
    fun `公司電話只用來認品牌不建立或合併成同一位聯絡人`() {
        val company = (vault.createContact(ContactDraft(name = "總機甲", brandIds = listOf(brandA), companyPhone = "02-2345-6789")) as ContactWriteResult.Saved).contact
        seedReadyDraft("draft_company", recordingIdFor("hnd_company"))
        val stored = acceptPhone("hnd_company", "02-2345-6789")
        val match = vault.localCallMatch(stored.recordingId)!!
        assertEquals(listOf(brandA), match.candidateBrandIds)
        assertNull("公司電話不是同一位", match.matchedContactId)
        assertNull("公司電話不問記住", match.phoneNorm)
        runBlocking { processing.process(stored.recordingId) }
        val draftId = vault.draftForRecording(stored.recordingId)!!.draft_id
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandA, vault.draft(draftId).brandId)
        assertEquals(1, vault.allContacts().size)
        assertEquals(company, vault.contact(company.id))
    }


    @Test
    fun `同一通重送不重複配對也不重複問或建聯絡人`() {
        seedReadyDraft("draft_dup", recordingIdFor("hnd_232_dup"))
        val first = acceptPhone("hnd_232_dup", "0900-000-321")
        val before = vault.localCallMatch(first.recordingId)
        val payload = HandoffFixtures.payload(handoffId = "hnd_232_dup", segments = 1)
            .replace("\"callerName\":null", "\"callerName\":null,\"verifiedPhoneNumber\":\"0900-000-321\"")
        val step = HandoffIntake.of(payload) as HandoffIntake.Step.Accept
        val second = repository.acceptCallHandoff(
            step.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            null, "0900-000-321", null,
        ) as CallHandoffResult.Stored
        assertTrue(second.duplicate)
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, vault.allLocalCallMatches().size)
        assertEquals(before, vault.localCallMatch(first.recordingId))

        runBlocking { processing.process(first.recordingId) }
        val draftId = vault.draftForRecording(first.recordingId)!!.draft_id
        repository.pickCallBrand(draftId, brandA)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val contact = repository.rememberCallContact(draftId)!!
        repository.rememberCallContact(draftId)
        assertEquals(1, vault.allContacts().size)
        assertEquals(contact.id, vault.localCallMatch(first.recordingId)?.rememberedContactId)
        // 重送同一份再來一次也不改變任何結果。
        repository.acceptCallHandoff(step.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)), null, "0900-000-321", null)
        assertEquals(1, vault.allLocalCallMatches().size)
        assertEquals(1, vault.allContacts().size)
        assertTrue(vault.localCallMatch(first.recordingId)?.rememberPrompted == true)
    }


    @Test
    fun `找不到時用共用面板建立新品牌_歸好後只問一次記住`() {
        seedReadyDraft("draft_newbrand", recordingIdFor("hnd_232_newbrand"))
        val stored = acceptPhone("hnd_232_newbrand", "0900-000-888")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_newbrand"
        val started = repository.createBrandForDraft(draftId, "新光茶飲")
        assertTrue(started is com.toptomcruise.missy.v2.data.deal.NewBrandStart.Started)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val draft = vault.draft(draftId)
        assertEquals("新光茶飲", draft.brandDisplayName)
        val match = vault.localCallMatch(stored.recordingId)!!
        assertEquals(draft.brandId, match.chosenBrandId)
        assertEquals("0900000888", match.phoneNorm)
        val ui = runBlocking { firstNotNullOfDraft(draftId) }
        assertTrue(ui.callMatch?.awaitingRemember == true)
        val contact = repository.rememberCallContact(draftId)!!
        assertEquals(listOf(draft.brandId), contact.brandIds)
        assertEquals(ContactOrigin.PHONE_REMEMBER, contact.origin)
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(api.brandAssignCalls.last().bodyJson, it) }.build()
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_NEW_BRAND, body.target)
        assertEquals("新光茶飲", body.displayName)
    }


    @Test
    fun `選品牌後四秒內復原應清掉已選品牌且重開不重送也不彈記住`() {
        seedReadyDraft("draft_undo_red", recordingIdFor("hnd_undo_red"))
        val stored = acceptPhone("hnd_undo_red", "0900-000-456")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_undo_red"
        val mutationId = repository.pickCallBrand(draftId, brandB)!!
        clock.now += 1_000
        assertTrue(repository.undo(mutationId))
        assertNull("復原後 local_call_match.chosenBrandId 應清掉", vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        assertFalse("復原後不應進入待記住", firstDraft(draftId).callMatch?.awaitingRemember == true)
        repository.ensureCallMatch(draftId)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("復原後重開草稿不應把已復原的品牌再送去雲端", 0, api.brandAssignCalls.size)
    }

    @Test
    fun `選品牌送出失敗按放棄後應清掉已選品牌且不彈記住`() {
        seedReadyDraft("draft_dismiss_red", recordingIdFor("hnd_dismiss_red"))
        val stored = acceptPhone("hnd_dismiss_red", "0900-000-457")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_dismiss_red"
        val mutationId = repository.pickCallBrand(draftId, brandB)
        assertNotNull(mutationId)
        api.brandAssignFailure = ApiException.network(java.io.IOException("斷網"))
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue(repository.dismissCrossBrand(mutationId!!))
        assertNull("放棄失敗的歸品牌後 chosenBrandId 應清掉", vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        assertFalse("放棄後不應跳出記住面板", firstDraft(draftId).callMatch?.awaitingRemember == true)
    }

    @Test
    fun `選品牌在雲端尚未確認前不應先跳出記住面板`() {
        seedReadyDraft("draft_opt_red", recordingIdFor("hnd_opt_red"))
        val stored = acceptPhone("hnd_opt_red", "0900-000-458")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_opt_red"
        val id = repository.pickCallBrand(draftId, brandB)
        assertNotNull(id)
        assertEquals("尚未過四秒窗，雲端還沒收到請求", 0, api.brandAssignCalls.size)
        assertFalse("雲端尚未確認歸品牌前不應先彈記住", firstDraft(draftId).callMatch?.awaitingRemember == true)
        assertEquals(stored.recordingId, vault.draftRow(draftId)?.recording_id)
    }

    @Test
    fun `標成私人通話後四秒內復原應保留通話配對紀錄與待記住號碼`() {
        seedReadyDraft("draft_priv_red", recordingIdFor("hnd_priv_red"))
        val stored = acceptPhone("hnd_priv_red", "0900-000-459")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_priv_red"
        val before = vault.localCallMatch(stored.recordingId)!!
        val token = repository.markPrivateCall(draftId)!!
        assertTrue(repository.restorePrivateCall(token))
        val after = vault.localCallMatch(stored.recordingId)
        assertNotNull("四秒內復原私人刪除不應遺失 local_call_match", after)
        assertEquals(before, after)
    }

    @Test
    fun `未存號碼打開選品牌面板不得列出未命名品牌`() {
        seedReadyDraft("draft_unnamed_red", recordingIdFor("hnd_unnamed_red"))
        val stored = acceptPhone("hnd_unnamed_red", "0900-000-460")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_unnamed_red"
        val brands = firstDraft(draftId).callMatch?.allBrands.orEmpty()
        assertTrue("未確認的備用「未命名品牌」不得列進選品牌清單：$brands", brands.none { it.displayName == "未命名品牌" })
    }

    @Test
    fun `同一號碼屬多個品牌只列候選不代選`() {
        val lin = (vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA, brandB), phone = "0912-345-678")) as ContactWriteResult.Saved).contact
        seedReadyDraft("draft_multi", recordingIdFor("hnd_232_multi"))
        val stored = acceptPhone("hnd_232_multi", "0912-345-678")
        val match = vault.localCallMatch(stored.recordingId)!!
        assertEquals(listOf(brandA, brandB), match.candidateBrandIds)
        assertNull("不代選", match.chosenBrandId)
        assertEquals(lin.id, match.matchedContactId)
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_multi"
        repository.ensureCallMatch(draftId)
        assertTrue("沒有選品牌前不送 AssignDraftBrand", api.brandAssignCalls.isEmpty())
        val ui = runBlocking { firstNotNullOfDraft(draftId) }
        assertTrue(ui.callMatch?.showCandidates == true)
        assertEquals(listOf(brandA, brandB), ui.callMatch?.candidateBrands?.map { it.brandId })
        repository.pickCallBrand(draftId, brandB)
        assertNull("雲端確認前不先寫 chosenBrandId", vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandB, vault.draft(draftId).brandId)
        assertFalse(runBlocking { firstNotNullOfDraft(draftId) }.callMatch?.awaitingRemember == true)
        assertEquals("", vault.localCallMatch(stored.recordingId)?.phoneNorm ?: "")
    }

    @Test
    fun `改掉配錯的品牌只改這一通不動聯絡人與其他通話`() {
        val contact = (vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-678")) as ContactWriteResult.Saved).contact
        seedReadyDraft("draft_a", recordingIdFor("hnd_232_a"))
        val first = acceptPhone("hnd_232_a", "0912-345-678")
        runBlocking { processing.process(first.recordingId) }
        val draftA = "draft_a"
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandA, vault.draft(draftA).brandId)
        seedReadyDraft("draft_b", recordingIdFor("hnd_232_b"))
        val second = acceptPhone("hnd_232_b", "0912-345-678")
        runBlocking { processing.process(second.recordingId) }
        val draftB = "draft_b"
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandA, vault.draft(draftB).brandId)
        val id = repository.pickCallBrand(draftB, brandB, override = true)
        assertNotNull(id)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandB, vault.draft(draftB).brandId)
        assertEquals(brandA, vault.draft(draftA).brandId)
        assertEquals(listOf(brandA), vault.contact(contact.id)!!.brandIds)
        val matchB = vault.localCallMatch(second.recordingId)!!
        assertEquals(brandB, matchB.chosenBrandId)
        assertEquals(brandA, matchB.brandOverrideFrom)
    }

    @Test
    fun `歸品牌沒網路保留配對結果可重試`() {
        vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-678"))
        seedReadyDraft("draft_offline", recordingIdFor("hnd_232_offline"))
        val stored = acceptPhone("hnd_232_offline", "0912-345-678")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_offline"
        repository.ensureCallMatch(draftId)
        clock.now += 4_000
        api.brandAssignFailure = ApiException.network(java.io.IOException("offline"))
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandA, vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        val id = deals.crossBrandAction(draftId)?.clientMutationId
        assertNotNull(id)
        val retried = runBlocking { repository.retryCrossBrandNow(id!!) }
        assertEquals(com.toptomcruise.missy.v2.data.deal.CrossBrandRetry.APPLIED, retried)
        assertEquals(brandA, vault.draft(draftId).brandId)
    }

    @Test
    fun `內容建議品牌確認後只問一次記住`() {
        api.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE).setDraftId("draft_suggest")
            .setRecordingId(recordingIdFor("hnd_232_suggest")).setRevision(1).setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "由內容認出晴禾選品" })
            .setBrandId(brandA).setBrandDisplayName("晴禾選品")
            .setBrandAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
            .setAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
            .build()
        api.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE; this.recordingId = call.recordingId; index = call.index
                    startMs = call.startMs; endMs = call.endMs; localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "內容"
                segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 0; endMs = 1000; text = "內容" })
            }
        }
        val stored = acceptPhone("hnd_232_suggest", "0900-000-654")
        runBlocking { processing.process(stored.recordingId) }
        val draftId = "draft_suggest"
        // 票 #541：對不到但模型有把握是既有品牌時，自動歸好並標明 Missy 填的，不需使用者按確認。
        val ui = runBlocking { firstNotNullOfDraft(draftId) }
        assertEquals(brandA, ui.callMatch?.chosenBrandId)
        assertTrue(ui.callMatch?.brandAutoPrefilled == true)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val after = runBlocking { firstNotNullOfDraft(draftId) }
        // 票 #541 退修 #1：純自動預填不主動送 AssignDraftBrand 蓋掉雲端 SUGGESTED／#508 自動歸屬狀態，停在「Missy 填的」待檢視。
        assertTrue("未經使用者確認前不應主動送 AssignDraftBrand", api.brandAssignCalls.isEmpty())
        assertTrue(after.callMatch?.awaitingRemember == true)
        assertNotNull(repository.rememberCallContact(draftId))
        assertEquals(1, vault.allContacts().size)
        assertNotNull(repository.confirmSuggestedCallBrand(draftId))
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(api.brandAssignCalls.last().bodyJson, it) }.build()
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND, body.target)
        assertEquals(brandA, body.brandId)
    }


    @Test
    fun `改品牌透過共用面板建立新品牌後應更新配對且重開不該改回舊品牌`() {
        vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-678"))
        val draftId = "draft_override_new"
        seedReadyDraft(draftId, recordingIdFor("hnd_override_new"))
        val stored = acceptPhone("hnd_override_new", "0912-345-678")
        runBlocking { processing.process(stored.recordingId) }
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandA, vault.draft(draftId).brandId)
        val started = repository.createBrandForDraft(draftId, "新光茶飲")
        assertTrue(started is com.toptomcruise.missy.v2.data.deal.NewBrandStart.Started)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val newBrandId = vault.draft(draftId).brandId
        assertEquals("新光茶飲", vault.draft(draftId).brandDisplayName)
        repository.ensureCallMatch(draftId)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("改品牌新建品牌後 chosenBrandId 應更新為新品牌", newBrandId, vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        assertEquals("重開草稿不得把新建的品牌改回舊品牌", newBrandId, vault.draft(draftId).brandId)
        assertEquals(brandA, vault.localCallMatch(stored.recordingId)?.brandOverrideFrom)
    }

    @Test
    fun `已配對通話從歸案卡改選品牌後應同步配對且重開不該改回舊品牌`() {
        vault.createContact(ContactDraft(name = "林彥廷", brandIds = listOf(brandA), phone = "0912-345-678"))
        val draftId = "draft_dealcard_ov"
        seedReadyDraft(draftId, recordingIdFor("hnd_dealcard_ov"))
        val stored = acceptPhone("hnd_dealcard_ov", "0912-345-678")
        runBlocking { processing.process(stored.recordingId) }
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandA, vault.draft(draftId).brandId)
        assertNotNull(repository.assignDraftToDealAcrossBrands(draftId, brandB, ""))
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(brandB, vault.draft(draftId).brandId)
        repository.ensureCallMatch(draftId)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("從歸案卡改品牌後 local_call_match 應同步", brandB, vault.localCallMatch(stored.recordingId)?.chosenBrandId)
        assertEquals("重開草稿不得改回品牌 A", brandB, vault.draft(draftId).brandId)
        assertEquals(brandA, vault.localCallMatch(stored.recordingId)?.brandOverrideFrom)
    }

    @Test
    fun `內容建議品牌同時帶有未快取的建議案子時按確認不應失敗`() {
        val draftId = "draft_sugg_deal"
        api.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE).setDraftId(draftId)
            .setRecordingId(recordingIdFor("hnd_sugg_deal")).setRevision(1).setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "建議品牌與商機" })
            .setBrandId(brandA).setBrandDisplayName("晴禾選品")
            .setBrandAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
            .setDealId("deal_remote_uncached").setDealShortName("五店擴點")
            .setAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
            .build()
        api.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE; this.recordingId = call.recordingId; index = call.index
                    startMs = call.startMs; endMs = call.endMs; localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "內容"
                segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 0; endMs = 1000; text = "內容" })
            }
        }
        val stored = acceptPhone("hnd_sugg_deal", "0900-000-777")
        runBlocking { processing.process(stored.recordingId) }
        val mutationId = repository.confirmSuggestedCallBrand(draftId)
        assertNotNull("雲端已給內容建議品牌與建議商機時，按確認不應因本機未快取該案而失敗", mutationId)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(api.brandAssignCalls.last().bodyJson, it) }.build()
        assertEquals("deal_remote_uncached", body.restoreDealId)
        assertEquals("deal_remote_uncached", vault.draft(draftId).dealId)
        assertEquals("五店擴點", vault.draft(draftId).dealShortName)
        assertTrue(runBlocking { firstNotNullOfDraft(draftId) }.callMatch?.awaitingRemember == true)
    }

    private fun firstDraft(draftId: String): DraftUi = runBlocking { firstNotNullOfDraft(draftId) }

    private fun seedBrands() {
        val brands = listOf(brandA to "晴禾選品", brandB to "晴禾生活", brandC to "山霧設計").map { (id, name) ->
            api.seedBrand(id, name)
            com.toptomcruise.missy.v2.brand {
                brandId = id; displayName = name; revision = 1
                createdAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
                updatedAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
            }
        }
        vault.replaceBrandCache(brands)
    }

    private fun recordingIdFor(handoffId: String) = HandoffProtocol.recordingIdFor(handoffId)

    private fun seedReadyDraft(draftId: String, recordingId: String) {
        api.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE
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
        api.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE)
            .setDraftId(draftId)
            .setRecordingId(recordingId)
            .setRevision(1)
            .setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "五店導入先緩一下，週五的時程先不用寄。" })
            .setBrandId("brand_fallback_${++draftCounter}")
            .setBrandDisplayName("未命名品牌")
            .setBrandAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
            .build()
    }

    private fun acceptPhone(handoffId: String, phone: String): CallHandoffResult.Stored {
        val payload = HandoffFixtures.payload(handoffId = handoffId, segments = 1)
            .replace("\"callerName\":null", "\"callerName\":null,\"verifiedPhoneNumber\":\"$phone\"")
        val step = HandoffIntake.of(payload) as HandoffIntake.Step.Accept
        val verifiedPhone = VerifiedCallerName.readPhone(payload, step.handoff)
        val result = repository.acceptCallHandoff(
            step.handoff,
            HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            VerifiedCallerName.read(payload, step.handoff),
            verifiedPhone,
            VerifiedCallerName.readLineName(payload, step.handoff),
        )
        assertTrue("預期收下：$result", result is CallHandoffResult.Stored)
        return result as CallHandoffResult.Stored
    }

    private suspend fun firstNotNullOfDraft(draftId: String): DraftUi =
        kotlinx.coroutines.withTimeout(5_000) { repository.draft(draftId).first() } ?: error("沒有草稿")

    private class FakeSession(var current: SessionPair?) : SessionAccess {
        override fun session() = current
        override fun deviceId() = "dev_test"
        override fun save(session: SessionPair) { current = session }
        override fun clear() { current = null }
        override fun markExpired() = Unit
        override fun expired() = false
    }
}
