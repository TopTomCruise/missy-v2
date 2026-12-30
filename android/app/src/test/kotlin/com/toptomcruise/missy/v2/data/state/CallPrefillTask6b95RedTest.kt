package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CounterpartConfidence
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAutoAssignmentState
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.SuggestedCounterpart
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.contact.CallPrefillState
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffIntake
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.deal
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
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
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CallPrefillTask6b95RedTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-29T06:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = MutableStateFlow(true)
    private val temp = TestDatabaseDirs.newDir("call-prefill-6b95-")
    private val brandA = "brand_qinghe"
    private val brandB = "brand_shanwu"
    private val brandC = "brand_extra"
    private val dealB1 = "deal_b1"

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
        val brands = listOf(brandA to "晴禾選品", brandB to "山霧美業", brandC to "海風設計").map { (id, name) ->
            api.seedBrand(id, name)
            com.toptomcruise.missy.v2.brand {
                brandId = id; displayName = name; revision = 1
                createdAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
                updatedAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
            }
        }
        vault.replaceBrandCache(brands)
        vault.saveDeal(
            deal {
                workspaceId = HandoffFixtures.WORKSPACE; dealId = dealB1; brandId = brandB
                brandDisplayName = "山霧美業"; shortName = "秋季檔期"; revision = 1
            },
        )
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
        brandId: String = brandA,
        brandName: String = "晴禾選品",
        brandStatus: DraftAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
        counterpartName: String? = "陳怡君",
        autoAssignmentState: DraftAutoAssignmentState = DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED,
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
            .setAutoAssignmentState(autoAssignmentState)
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

    private suspend fun awaitUploaded() {
        repeat(50) {
            if (vault.allContacts().singleOrNull()?.cloudContactId != null) return
            delay(20)
        }
    }

    // --- 項目 1：改正品牌後，Missy 建的聯絡人跟著換品牌（保留使用者另外加的品牌），下一通歸到新品牌 ---

    @Test
    fun `項目1a_草稿頁改品牌後_聯絡人改掛B且保留使用者另外加的品牌C_下一通歸B`() {
        val draftId = "draft_1a"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_1a"))
        val stored = acceptPhone("hnd_task6b95_1a", "0900-200-001")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        val created = vault.allContacts().single()
        // 模擬使用者另外加了 brandC。
        vault.updateContact(
            created.id,
            ContactDraft(
                name = created.name, brandIds = listOf(brandA, brandC), phone = created.phone,
                origin = created.origin, cloudContactId = created.cloudContactId, cloudRevision = created.cloudRevision,
            ),
        )
        assertNotNull(repository.pickCallBrand(draftId, brandB, override = true))
        clock.now += 4_000
        runBlocking {
            repository.flushCrossBrandAssignments()
            delay(100)
        }
        val moved = vault.allContacts().single()
        assertEquals("聯絡人應改掛 B 且保留使用者另外加的 C", setOf(brandB, brandC), moved.brandIds.toSet())
        val next = acceptPhone("hnd_task6b95_1an", "0900-200-001")
        val nextMatch = vault.localCallMatch(next.recordingId)!!
        assertEquals("下一通應歸到 B", listOf(brandB, brandC).sorted(), nextMatch.candidateBrandIds.sorted())
    }

    @Test
    fun `項目1b_合併卡直接跨品牌選商機後_聯絡人改掛B`() {
        val draftId = "draft_1b"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_1b"))
        val stored = acceptPhone("hnd_task6b95_1b", "0900-200-002")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        assertNotNull(repository.assignDraftToDealAcrossBrands(draftId, brandB, dealB1))
        clock.now += 4_000
        runBlocking {
            repository.flushCrossBrandAssignments()
            delay(100)
        }
        assertEquals(listOf(brandB), vault.allContacts().single().brandIds)
    }

    @Test
    fun `項目1c_新建品牌後_聯絡人改掛新品牌`() {
        val draftId = "draft_1c"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_1c"))
        val stored = acceptPhone("hnd_task6b95_1c", "0900-200-003")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        val started = repository.createBrandForDraft(draftId, "新光茶飲")
        assertTrue(started is com.toptomcruise.missy.v2.data.deal.NewBrandStart.Started)
        clock.now += 4_000
        runBlocking {
            repository.flushCrossBrandAssignments()
            delay(100)
        }
        val newBrandId = vault.draft(draftId).brandId
        assertTrue(newBrandId.isNotBlank() && newBrandId != brandA)
        assertEquals(listOf(newBrandId), vault.allContacts().single().brandIds)
    }

    @Test
    fun `項目1d_別台手機改品牌後_reconcile讓聯絡人改掛B`() {
        val draftId = "draft_1d"
        val recId = HandoffProtocol.recordingIdFor("hnd_task6b95_1d")
        seedDraft(draftId, recId)
        val stored = acceptPhone("hnd_task6b95_1d", "0900-200-004")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        val remoteUpdated = vault.draft(draftId).toBuilder()
            .setBrandId(brandB).setBrandDisplayName("山霧美業")
            .setBrandAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setRevision(vault.draft(draftId).revision + 1)
            .build()
        vault.saveDraft(remoteUpdated)
        repository.ensureCallMatch(draftId)
        runBlocking { delay(100) }
        assertEquals(listOf(brandB), vault.allContacts().single().brandIds)
    }

    // --- 項目 2：沒聽出姓名時改品牌，照問「記住這支電話？」；4 秒內反悔改品牌回到改前狀態 ---

    @Test
    fun `項目2_沒聽出姓名改品牌仍照問記住_四秒內反悔回到改前狀態`() {
        val draftId = "draft_2"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_02"), counterpartName = null)
        val stored = acceptPhone("hnd_task6b95_02", "0900-200-005")
        runBlocking { processing.process(stored.recordingId) }

        val before = vault.localCallMatch(stored.recordingId)!!
        assertEquals(brandA, before.chosenBrandId)
        assertTrue(before.brandAutoPrefilled)
        assertEquals(CallPrefillState.NONE, before.prefillState)

        val mutId = repository.pickCallBrand(draftId, brandB, override = true)!!
        val uiAfterChange = runBlocking { repository.draft(draftId).first()!! }
        assertTrue("改品牌沒有拒絕記住電話，應繼續問記住", uiAfterChange.callMatch?.awaitingRemember == true)

        assertTrue(repository.undo(mutId))
        val restored = vault.localCallMatch(stored.recordingId)!!
        assertEquals(brandA, restored.chosenBrandId)
        assertTrue("四秒內反悔改品牌應恢復 brandAutoPrefilled", restored.brandAutoPrefilled)
        assertEquals(CallPrefillState.NONE, restored.prefillState)
    }

    // --- 項目 3：復原沒做到要照實說、東西留著、可以再按一次 ---

    @Test
    fun `項目3a_已上雲聯絡人斷網按復原_不得清狀態或回報已刪_連網後可再復原`() {
        val draftId = "draft_3a"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_3a"))
        val stored = acceptPhone("hnd_task6b95_3a", "0900-200-006")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        assertNotNull(vault.allContacts().single().cloudContactId)

        network.value = false
        val failed = runBlocking { repository.undoCallPrefillOnline(draftId) }
        assertFalse("斷網刪不掉已上雲聯絡人，不得回 undone=true", failed.undone)
        assertFalse(failed.deletedContact)
        assertNotNull("失敗時聯絡人仍留在本機", vault.allContacts().singleOrNull())
        assertNotNull("失敗時 rememberedContactId 仍留著以便重試", vault.localCallMatch(stored.recordingId)?.rememberedContactId)
        assertEquals(CallPrefillState.AUTO_CREATED, vault.localCallMatch(stored.recordingId)?.prefillState)

        // 恢復連線再按一次，這次真的刪掉。
        network.value = true
        val retried = runBlocking { repository.undoCallPrefillOnline(draftId) }
        assertTrue(retried.undone)
        assertTrue(retried.deletedContact)
        assertTrue(vault.allContacts().isEmpty())
    }

    @Test
    fun `項目3b_已上雲聯絡人雲端刪失敗按復原_東西留著可重試`() {
        val draftId = "draft_3b"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_3b"))
        val stored = acceptPhone("hnd_task6b95_3b", "0900-200-007")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        api.contactDeleteFailure = ApiException("INTERNAL", 500, "cloud fail")
        val failed = runBlocking { repository.undoCallPrefillOnline(draftId) }
        assertFalse("雲端刪失敗時不得回 undone=true", failed.undone)
        assertNotNull(vault.allContacts().singleOrNull())
        assertNotNull(vault.localCallMatch(stored.recordingId)?.rememberedContactId)
        assertEquals(CallPrefillState.AUTO_CREATED, vault.localCallMatch(stored.recordingId)?.prefillState)

        val ok = runBlocking { repository.undoCallPrefillOnline(draftId) }
        assertTrue(ok.undone)
        assertTrue(ok.deletedContact)
        assertTrue(vault.allContacts().isEmpty())
    }

    // --- 項目 5：第一次沒傳上雲（斷線、逾時），之後連網補傳，雲端最後只有一位 ---

    @Test
    fun `項目5a_首次自動建立時斷網_連網同步後補傳且雲端只有一位`() {
        val draftId = "draft_5a"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_5a"))
        network.value = false
        val stored = acceptPhone("hnd_task6b95_5a", "0900-200-008")
        runBlocking { processing.process(stored.recordingId) }
        assertNull("斷網時尚未上雲", vault.allContacts().single().cloudContactId)

        network.value = true
        runBlocking {
            repository.syncContacts()
            awaitUploaded()
        }
        assertNotNull("連網同步後應補傳上雲", vault.allContacts().single().cloudContactId)
        assertEquals("雲端最後只有一位", 1, api.contacts.values.count { it.state == com.toptomcruise.missy.v2.ContactState.CONTACT_STATE_ACTIVE })
    }

    @Test
    fun `項目5b_首次自動建立回應遺失逾時_連網同步補傳後雲端仍只有一位`() {
        val draftId = "draft_5b"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_5b"))
        api.loseNextContactResponse = true
        val stored = acceptPhone("hnd_task6b95_5b", "0900-200-010")
        runBlocking {
            processing.process(stored.recordingId)
            delay(100)
        }
        assertNull("回應遺失時本機尚未拿到 cloudContactId", vault.allContacts().single().cloudContactId)

        runBlocking {
            repository.syncContacts()
            awaitUploaded()
        }
        assertNotNull("補傳後本機拿到 cloudContactId", vault.allContacts().single().cloudContactId)
        assertEquals("雲端最後只有一位", 1, api.contacts.values.count { it.state == com.toptomcruise.missy.v2.ContactState.CONTACT_STATE_ACTIVE })
        assertEquals("本機最後只有一位", 1, vault.allContacts().size)
    }

    // --- 項目 6：傳到一半按復原，雲端同步後不能冒出一位沒有電話的同名聯絡人 ---

    @Test
    fun `項目6_聯絡人傳到一半按復原_同步後不能冒出沒有電話的同名聯絡人`() {
        val draftId = "draft_6"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_06"))
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.beforeContactWrite = { started.complete(Unit) }
        api.contactCreateGate = release
        val stored = acceptPhone("hnd_task6b95_06", "0900-200-009")
        runBlocking {
            processing.process(stored.recordingId)
            started.await()
            val undo = repository.undoCallPrefill(draftId)
            assertTrue(undo.undone)
            assertTrue(vault.allContacts().isEmpty())
            release.complete(Unit)
            delay(150)
            repository.syncContacts()
        }
        assertTrue("同步後不得冒出沒有電話的同名聯絡人，實際=${vault.allContacts()}", vault.allContacts().isEmpty())
    }

    // --- 第三輪退修：審查附的重現 ---

    @Test
    fun correctedBrandSurvivesSync() = runBlocking {
        val draftId = "draft_r3"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_r3"))
        val stored = acceptPhone("hnd_task6b95_r3", "0900-200-015")
        processing.process(stored.recordingId)
        awaitUploaded()
        val id = requireNotNull(vault.allContacts().single().cloudContactId)
        assertNotNull(repository.pickCallBrand(draftId, brandB, override = true))
        clock.now += 4_000
        repository.flushCrossBrandAssignments()
        delay(100)
        assertEquals(listOf(brandB), vault.allContacts().single().brandIds)
        assertTrue(repository.syncContacts())
        val next = acceptPhone("hnd_task6b95_r3n", "0900-200-015")
        assertEquals(listOf(brandB, brandB, brandB), listOf(api.contacts.getValue(id).brandIdsList.single(),
            vault.allContacts().single().brandIds.single(), vault.localCallMatch(next.recordingId)!!.chosenBrandId))
    }

    @Test
    fun assignmentFailureKeepsContact() = runBlocking {
        val draftId = "draft_r4"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_r4"),
            brandStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            autoAssignmentState = DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED)
        val stored = acceptPhone("hnd_task6b95_r4", "0900-200-016")
        processing.process(stored.recordingId)
        awaitUploaded()
        val contact = vault.allContacts().single()
        assertNotNull(contact.cloudContactId)
        val result = repository.undoCallPrefillOnline(draftId)
        assertFalse(result.undone)
        assertEquals(contact, vault.contact(contact.id))
        assertFalse(result.deletedContact)
    }
    @Test
    fun undoOnlyBrandKeepsLaterRememberChoice() {
        val draftId = "draft_r5"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_r5"), counterpartName = null)
        val stored = acceptPhone("hnd_task6b95_r5", "0900-200-017")
        runBlocking { processing.process(stored.recordingId) }
        val id = requireNotNull(repository.pickCallBrand(draftId, brandB, override = true))
        assertTrue(repository.declineRememberCall(draftId))
        assertTrue(repository.undo(id))
        val after = runBlocking { repository.draft(draftId).first()!! }
        assertFalse(after.callMatch!!.awaitingRemember)
    }

    @Test
    fun lostCreateResponseThenUndoDoesNotResurrect() = runBlocking {
        val draftId = "draft_r6"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_r6"))
        api.loseNextContactResponse = true
        val stored = acceptPhone("hnd_task6b95_r6", "0900-200-018")
        processing.process(stored.recordingId)
        delay(100)
        assertNull(vault.allContacts().single().cloudContactId)
        assertEquals(1, api.contacts.size)
        assertTrue(repository.undoCallPrefillOnline(draftId).undone)
        assertTrue(repository.syncContacts())
        assertTrue("復原後同步不應復活同名者", vault.allContacts().isEmpty())
    }
    @Test
    fun nextCallChoosesCorrectedBrand() {
        val draftId = "draft_1a"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_1a"))
        val stored = acceptPhone("hnd_task6b95_1a", "0900-200-001")
        runBlocking {
            processing.process(stored.recordingId)
            awaitUploaded()
        }
        val created = vault.allContacts().single()
        // 模擬使用者另外加了 brandC。
        vault.updateContact(
            created.id,
            ContactDraft(
                name = created.name, brandIds = listOf(brandA, brandC), phone = created.phone,
                origin = created.origin, cloudContactId = created.cloudContactId, cloudRevision = created.cloudRevision,
            ),
        )
        assertNotNull(repository.pickCallBrand(draftId, brandB, override = true))
        clock.now += 4_000
        runBlocking {
            repository.flushCrossBrandAssignments()
            delay(100)
        }
        val moved = vault.allContacts().single()
        assertEquals("聯絡人應改掛 B 且保留使用者另外加的 C", setOf(brandB, brandC), moved.brandIds.toSet())
        val next = acceptPhone("hnd_task6b95_1an", "0900-200-001")
        val nextMatch = vault.localCallMatch(next.recordingId)!!
        assertEquals("下一通應歸到 B", listOf(brandB, brandC).sorted(), nextMatch.candidateBrandIds.sorted())
        assertEquals(brandB, nextMatch.chosenBrandId)
    }

    // --- 第三輪退修的相鄰情境：改正還沒送到雲端之前，同步不能蓋回去；補傳要接得上原本那一次 ---

    /** 建好、上雲、把品牌從 A 改到 B，4 秒窗已過。 */
    private suspend fun correctToB(tag: String, phone: String): String {
        val draftId = "draft_$tag"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_$tag"))
        val stored = acceptPhone("hnd_task6b95_$tag", phone)
        processing.process(stored.recordingId)
        awaitUploaded()
        assertNotNull(repository.pickCallBrand(draftId, brandB, override = true))
        clock.now += 4_000
        repository.flushCrossBrandAssignments()
        delay(100)
        return requireNotNull(vault.allContacts().single().cloudContactId)
    }

    @Test
    fun correctionLostOnTheWayIsKeptAndResent() = runBlocking {
        // 改品牌那一次的聯絡人更新沒有回應：手機照樣是 B，下一次同步補到兩邊一致。
        api.beforeContactWrite = { if (api.contactUpdateCalls.size == 1) throw com.toptomcruise.missy.v2.data.net.ApiException.network(java.io.IOException("斷線")) }
        val id = correctToB("r7", "0900-200-019")
        assertEquals(listOf(brandA), api.contacts.getValue(id).brandIdsList.toList())
        assertEquals(listOf(brandB), vault.allContacts().single().brandIds)
        // 就算補送又失敗、清單卻拉得到，也不能把 A 蓋回來。
        api.beforeContactWrite = { throw com.toptomcruise.missy.v2.data.net.ApiException.network(java.io.IOException("斷線")) }
        assertTrue(repository.syncContacts())
        assertEquals("還沒送到之前，拉回來的舊資料不能蓋掉改正", listOf(brandB), vault.allContacts().single().brandIds)
        api.beforeContactWrite = {}
        assertTrue(repository.syncContacts())
        assertEquals(listOf(brandB), api.contacts.getValue(id).brandIdsList.toList())
        assertEquals(listOf(brandB), vault.allContacts().single().brandIds)
        assertEquals("0900200019", com.toptomcruise.missy.v2.data.contact.ContactMatcher.normalizePhone(vault.allContacts().single().phone)?.takeLast(10))
    }

    @Test
    fun correctionMergesWithEditFromAnotherPhone() = runBlocking {
        val edited = java.util.concurrent.atomic.AtomicBoolean(false)
        api.beforeContactWrite = {
            if (api.contactUpdateCalls.size == 1 && edited.compareAndSet(false, true)) {
                api.editContactElsewhere(api.contacts.keys.single()) { title = "店長"; addBrandIds(brandC) }
            }
        }
        val id = correctToB("r8", "0900-200-020")
        assertTrue(repository.syncContacts())
        assertEquals("別台改的職稱留著", "店長", api.contacts.getValue(id).title)
        assertEquals("別台加的品牌留著，錯的 A 換成 B", setOf(brandB, brandC), api.contacts.getValue(id).brandIdsList.toSet())
        assertEquals(setOf(brandB, brandC), vault.allContacts().single().brandIds.toSet())
        assertEquals("店長", vault.allContacts().single().title)
    }

    @Test
    fun lostCreateResponseThenCorrectionKeepsOneContact() = runBlocking {
        api.loseNextContactResponse = true
        val draftId = "draft_r9"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_r9"))
        val stored = acceptPhone("hnd_task6b95_r9", "0900-200-021")
        processing.process(stored.recordingId)
        delay(100)
        assertNull(vault.allContacts().single().cloudContactId)
        assertNotNull(repository.pickCallBrand(draftId, brandB, override = true))
        clock.now += 4_000
        repository.flushCrossBrandAssignments()
        delay(100)
        assertTrue(repository.syncContacts())
        assertEquals("雲端只有一位，而且掛在 B", listOf(listOf(brandB)), api.contacts.values.map { it.brandIdsList.toList() })
        assertEquals(listOf(brandB), vault.allContacts().single().brandIds)
        assertNotNull(vault.allContacts().single().phone)
    }

    @Test
    fun undoContinuesAfterPartialSuccess() = runBlocking {
        val draftId = "draft_r10"
        seedDraft(draftId, HandoffProtocol.recordingIdFor("hnd_task6b95_r10"),
            brandStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            autoAssignmentState = DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED)
        val stored = acceptPhone("hnd_task6b95_r10", "0900-200-022")
        processing.process(stored.recordingId)
        awaitUploaded()
        api.autoUndoApplies = true
        api.contactDeleteFailure = com.toptomcruise.missy.v2.data.net.ApiException("INTERNAL", 500, "cloud fail")
        val partial = repository.undoCallPrefillOnline(draftId)
        assertFalse(partial.undone)
        assertFalse(partial.deletedContact)
        assertNotNull("聯絡人沒刪成就還在", vault.allContacts().singleOrNull())
        val again = repository.undoCallPrefillOnline(draftId)
        assertTrue("歸屬已撤回，再按一次只要刪聯絡人", again.undone)
        assertTrue(vault.allContacts().isEmpty())
        assertEquals("歸屬只撤回一次", 1, api.autoUndoCalls)
    }
}
