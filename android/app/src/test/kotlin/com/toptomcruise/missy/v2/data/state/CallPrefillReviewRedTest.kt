package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CounterpartConfidence
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.SuggestedCounterpart
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffIntake
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CallPrefillReviewRedTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-29T06:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = MutableStateFlow(true)
    private val temp = TestDatabaseDirs.newDir("call-prefill-red-")
    private val brandA = "brand_qinghe"
    private val brandB = "brand_shanwu"

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var processing: ProcessingCoordinator
    private lateinit var repository: MissyRepository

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
        val brands = listOf(brandA to "晴禾選品", brandB to "山霧美業").map { (id, name) ->
            api.seedBrand(id, name)
            com.toptomcruise.missy.v2.brand {
                brandId = id; displayName = name; revision = 1
                createdAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
                updatedAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
            }
        }
        vault.replaceBrandCache(brands)
        val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val deals = DealCoordinator(vault, api, clock, { taipei }, scheduleFlush = {}, onNotice = { notices.tryEmit(it) })
        val editor = DraftEditor(vault, api, clock, schedule = {})
        processing = ProcessingCoordinator(
            vault = vault, api = api, uploader = SegmentUploader(api) { emptyList() },
            clock = clock, timezone = { taipei.id }, onDraftReady = {},
        )
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = object : SessionAccess {
                var current: SessionPair? = SessionPair("tok", HandoffFixtures.WORKSPACE)
                override fun session() = current
                override fun deviceId() = "dev_test"
                override fun save(session: SessionPair) { current = session }
                override fun clear() { current = null }
                override fun markExpired() = Unit
                override fun expired() = false
            },
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        repository = MissyRepository(
            vault = vault, editor = editor, processor = processing, clock = clock, appContext = context,
            connectivity = object : NetworkMonitor {
                override val online = network
                override fun isOnlineNow() = network.value
            },
            workspaceId = HandoffFixtures.WORKSPACE, deviceId = { "dev_test" }, auth = auth,
            recovery = RecordingRecovery(temp, vault), scope = scope, zone = { taipei },
            deals = deals, dealNoticesFlow = notices, cloudApi = api,
        )
        processing.draftReadyObserver = { draft -> repository.ensureCallMatch(draft.draftId) }
    }

    @After
    fun tearDown() {
        temp.deleteRecursively()
        scope.cancel()
    }

    private fun seedDraft(
        draftId: String,
        recordingId: String,
        brandId: String,
        brandName: String,
        brandStatus: DraftAssignmentStatus,
        counterpartName: String?,
    ) {
        api.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE; this.recordingId = call.recordingId; index = call.index
                    startMs = call.startMs; endMs = call.endMs; localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "你好"
                segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 0; endMs = 1_000; text = "你好" })
            }
        }
        api.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE).setDraftId(draftId).setRecordingId(recordingId)
            .setRevision(1).setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "測試結論" })
            .setBrandId(brandId).setBrandDisplayName(brandName).setBrandAssignmentStatus(brandStatus)
            .apply {
                if (counterpartName != null) {
                    setSuggestedCounterpart(
                        SuggestedCounterpart.newBuilder()
                            .setName(counterpartName)
                            .setConfidence(CounterpartConfidence.COUNTERPART_CONFIDENCE_HIGH)
                            .build(),
                    )
                }
            }
            .build()
    }

    private fun acceptPhone(handoffId: String, phone: String): CallHandoffResult.Stored {
        val payload = HandoffFixtures.payload(handoffId = handoffId, segments = 1)
            .replace("\"callerName\":null", "\"callerName\":null,\"verifiedPhoneNumber\":\"$phone\"")
        val step = HandoffIntake.of(payload) as HandoffIntake.Step.Accept
        return repository.acceptCallHandoff(
            step.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            VerifiedCallerName.read(payload, step.handoff), VerifiedCallerName.readPhone(payload, step.handoff),
            VerifiedCallerName.readLineName(payload, step.handoff),
        ) as CallHandoffResult.Stored
    }

    @Test
    fun `自動預填品牌送出後按復原_重開草稿不應再把品牌填回原錯誤品牌`() {
        val draftId = "draft_undo_brand_after_flush"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_undo_after_flush"), brandA, "晴禾選品", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, "陳怡君")
        val stored = acceptPhone("hnd_undo_after_flush", "0900-111-222")
        runBlocking { processing.process(stored.recordingId) }
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val undo = runBlocking { repository.undoCallPrefillOnline(draftId) }
        assertTrue(undo.undone)
        assertTrue(undo.clearedBrand)
        assertNull(vault.localCallMatch(stored.recordingId)?.chosenBrandId)

        repository.ensureCallMatch(draftId)
        assertNull("復原後重開草稿不應把已復原的品牌填回 brandA", vault.localCallMatch(stored.recordingId)?.chosenBrandId)
    }

    @Test
    fun `自動預填品牌後四秒內按復原_不應把原自動歸品牌送往雲端並覆寫回來`() {
        val draftId = "draft_undo_brand_before_flush"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_undo_before_flush"), brandA, "晴禾選品", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, "陳怡君")
        val stored = acceptPhone("hnd_undo_before_flush", "0900-111-333")
        runBlocking { processing.process(stored.recordingId) }

        val undo = runBlocking { repository.undoCallPrefillOnline(draftId) }
        assertTrue(undo.undone)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("四秒內復原不應再送出 AssignDraftBrand", 0, api.brandAssignCalls.size)
        assertNull("flush 後 chosenBrandId 仍應為空", vault.localCallMatch(stored.recordingId)?.chosenBrandId)
    }

    @Test
    fun `連網自動建立聯絡人後應真的補傳上雲取得cloudContactId`() {
        val draftId = "draft_auto_contact_cloud"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_auto_ct_cloud"), brandA, "晴禾選品", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, "陳怡君")
        val stored = acceptPhone("hnd_auto_ct_cloud", "0900-111-444")
        runBlocking {
            processing.process(stored.recordingId)
            repeat(50) {
                if (vault.allContacts().singleOrNull()?.cloudContactId != null) return@repeat
                delay(20)
            }
        }
        assertNotNull("自動建立的聯絡人必須真的補傳上雲取得 cloudContactId", vault.allContacts().single().cloudContactId)
    }

    @Test
    fun `知道人不知道品牌選錯品牌後四秒內復原_不應先建出錯品牌的聯絡人並吃掉暫存姓名`() {
        val draftId = "draft_pick_brand_undo_4s"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_pick_brand_undo"), "brand_fallback_1", "未命名品牌", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, "周明德")
        val stored = acceptPhone("hnd_pick_brand_undo", "0900-111-555")
        runBlocking { processing.process(stored.recordingId) }

        val mutationId = repository.pickCallBrand(draftId, brandB)!!
        clock.now += 1_000
        assertTrue(repository.undo(mutationId))

        assertTrue("四秒內復原選品牌後，不應已把聯絡人建在錯誤品牌 brandB 底下", vault.allContacts().isEmpty())
        assertEquals("四秒內復原後，暫存姓名應留著等改選正確品牌", "周明德", vault.localCallMatch(stored.recordingId)?.suggestedName)
        assertEquals("四秒內復原後，待記住號碼應留著", "0900111555", vault.localCallMatch(stored.recordingId)?.phoneNorm)
    }

    @Test
    fun `知道人不知道品牌選好品牌過四秒雲端確認後_自動建立聯絡人並補傳上雲`() {
        val draftId = "draft_pick_brand_confirmed"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_pick_brand_ok"), "brand_fallback_1", "未命名品牌", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, "周明德")
        val stored = acceptPhone("hnd_pick_brand_ok", "0900-111-666")
        runBlocking { processing.process(stored.recordingId) }

        assertNotNull(repository.pickCallBrand(draftId, brandA))
        assertTrue("四秒窗內尚未建聯絡人", vault.allContacts().isEmpty())
        clock.now += 4_000
        runBlocking {
            repository.flushCrossBrandAssignments()
            repeat(50) {
                if (vault.allContacts().singleOrNull()?.cloudContactId != null) return@repeat
                delay(20)
            }
        }
        val contact = vault.allContacts().single()
        assertEquals("周明德", contact.name)
        assertEquals(listOf(brandA), contact.brandIds)
        assertNotNull("確認品牌後自動建立的聯絡人必須補傳上雲", contact.cloudContactId)
    }
}
