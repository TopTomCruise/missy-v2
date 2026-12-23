package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.confirm
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.AssignDraft
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentTarget
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.DraftDealUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ui.DealFakeCloud
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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

/**
 * 票 #111：歸案卡的確認、改選、開新案改成連網送出（不進離線佇列）。
 *
 * 從 [MissyRepository]／[DealCoordinator] 的對外介面驗，雲端用 [DealFakeCloud] 替身。
 * 四秒復原窗只在記憶體、到期用 client_mutation_id 送一次；斷線回原狀只留重試，
 * 同一個 id 重送雲端只生效一次；舊佇列的 DRAFT_ASSIGN 列照舊送完。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AssignmentOnlineTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0

    private lateinit var database: MissyDatabase
    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository

    private val brandId = "brand_qinghe"
    private val brandName = "晴禾選品"
    private val dealA = "deal_wudian"
    private val dealB = "deal_web"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        database = testDatabase()
        vault = Vault(database, clock, { taipei })
        api = DealFakeCloud()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        rebuild()
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 確認

    @Test
    fun 確認按下立刻變_四秒後用同一個client_mutation_id送一次() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)

        val id = requireNotNull(repository.confirmDraftDealOnline("draft_a"))
        assertEquals("資料層收下的就是畫面上那一筆", id, deals.onlineAssignment("draft_a")?.clientMutationId)
        val shown = awaitDeal("draft_a")
        assertEquals("按下立刻變", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, shown.status)
        assertEquals(dealA, shown.dealId)

        // 四秒內不送、不寫佇列、本機資料也沒被改過。
        assertTrue("四秒內不送", api.assignCalls.isEmpty())
        assertTrue("不進離線佇列：${vault.legacyWrites()}", vault.legacyWrites().isEmpty())
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )

        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertEquals("到期只送一次", 1, api.assignCalls.size)
        assertEquals(id, api.assignCalls.single().clientMutationId)
        assertEquals(dealA, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals("回執版號換上草稿", 2L, vault.draftRow("draft_a")!!.revision)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertNull("送完就沒有等在路上的那一筆", deals.onlineAssignment("draft_a"))
    }

    // ---------------------------------------------------------------- 改選

    @Test
    fun 改選按下立刻到新案_原案留下一筆可查的原本猜的案子() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)

        val id = requireNotNull(repository.assignDraftToDealOnline("draft_a", dealB))
        val shown = awaitDeal("draft_a")
        assertEquals("按下立刻換到新案", dealB, shown.dealId)
        assertEquals("品牌官網改版", shown.shortName)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, shown.status)

        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertEquals(listOf(id), api.assignCalls.map { it.clientMutationId })
        assertEquals(dealB, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals(dealB, vault.draft("draft_a").dealId)
        assertEquals(
            "原本猜的商機留在本機，畫面上可以回查",
            dealA,
            runBlocking { repository.draft("draft_a").first() }!!.deal!!.previousDeal?.dealId,
        )
    }

    // ---------------------------------------------------------------- 開新案

    @Test
    fun 開新案打的名字斷網與重開都還在_回執後換成雲端的案() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        repository.rememberNewDealName("draft_a", "通路聯名")

        // App 被殺再開：同一個本機資料庫重開一組資料入口。
        rebuild()
        assertEquals("重開後打的名字還在", "通路聯名", repository.newDealName("draft_a"))

        // 打名字途中斷網：按不下去，字也還在。
        network.setOnline(false)
        assertNull("沒網路不能建立", repository.createDealForDraftOnline("draft_a", "通路聯名"))
        assertEquals("沒網路時打的字還在", "通路聯名", repository.newDealName("draft_a"))
        assertTrue(vault.legacyWrites().isEmpty())

        // 連回來按下：立刻顯示打的那個名字（還沒有雲端 id）。
        network.setOnline(true)
        val id = requireNotNull(repository.createDealForDraftOnline("draft_a", "通路聯名"))
        val shown = awaitDeal("draft_a")
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, shown.status)
        assertEquals("通路聯名", shown.shortName)
        assertEquals("", shown.dealId)

        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertEquals(listOf(id), api.assignCalls.map { it.clientMutationId })
        val created = api.serverDeals.values.single { it.shortName == "通路聯名" }
        assertEquals("回執換成雲端建立的案", created.dealId, vault.draft("draft_a").dealId)
        assertEquals(
            "名字已經用在雲端那一案，不再留在輸入框",
            "",
            repository.newDealName("draft_a"),
        )
    }

    // ---------------------------------------------------------------- 沒網路

    @Test
    fun 沒網路時按不下去_不排隊也不改本機() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        network.setOnline(false)

        assertFalse("沒網路時確認不亮", repository.dealActions("draft_a").confirm)
        assertFalse("沒網路時改選不亮", repository.dealActions("draft_a").pick)
        assertFalse("沒網路時新增商機不亮", repository.dealActions("draft_a").allows(DealAssignKind.NEW, "通路聯名"))
        assertNull(repository.confirmDraftDealOnline("draft_a"))
        assertNull(repository.assignDraftToDealOnline("draft_a", dealB))
        assertNull(repository.createDealForDraftOnline("draft_a", "通路聯名"))
        assertTrue("不排任何佇列列：${vault.legacyWrites()}", vault.legacyWrites().isEmpty())
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertNull(deals.onlineAssignment("draft_a"))
    }

    // ---------------------------------------------------------------- 斷線與回應遺失

    @Test
    fun 斷線回到原狀_重試同一個client_mutation_id雲端只生效一次() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)

        val id = requireNotNull(repository.confirmDraftDealOnline("draft_a"))
        api.offline = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }

        assertEquals("失敗等重試", OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)
        assertEquals("回到原本的歸案", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, awaitDeal("draft_a").status)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals("重試圖示要亮著", id, deals.onlineAssignment("draft_a")?.clientMutationId)

        api.offline = false
        assertEquals(
            "重試成功",
            DealAssignmentRetry.APPLIED,
            runBlocking { repository.retryDealAssignmentNow(id) },
        )
        assertEquals("同一個 id 送兩次", listOf(id, id), api.assignCalls.map { it.clientMutationId })
        assertEquals("雲端只生效一次", 1, api.appliedAssignments.size)
        assertEquals("伺服器版號只前進一次", 2L, api.serverDrafts["draft_a"]!!.revision)
        assertEquals(2L, vault.draftRow("draft_a")!!.revision)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
    }

    @Test
    fun 回應遺失等重試的那一筆_不被另一筆送完後的補拉蓋掉() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        seedDraft("draft_b", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)

        // 第一筆：雲端套用了，但回應在網路途中掉了（本機只看到斷線、留重試）。
        val lostId = requireNotNull(repository.confirmDraftDealOnline("draft_a"))
        api.dropNextAssignResponse = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertEquals(OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)
        assertEquals("雲端其實已套用", dealA, api.serverDrafts["draft_a"]!!.dealId)

        // 第二筆：另一份草稿的改選送成功，Worker 會在這一輪結尾補拉。
        val sentId = requireNotNull(repository.assignDraftToDealOnline("draft_b", dealB))
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertTrue("第二筆要送成功", sentId in api.appliedAssignments)
        runBlocking { editor.refreshPendingDrafts() }

        // 使用者按重新整理（整份補拉）：第一筆仍是原狀＋可重試，不能被雲端那一版冒充成已歸到。
        runBlocking { repository.refreshDraft("draft_a") }
        assertEquals(
            "第一筆仍是原狀",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals(lostId, deals.onlineAssignment("draft_a")?.clientMutationId)
        assertEquals(OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)

        // 同一個 id 重送拿回同一張回執：雲端只生效一次，這筆才收尾。
        assertEquals(
            DealAssignmentRetry.APPLIED,
            runBlocking { repository.retryDealAssignmentNow(lostId) },
        )
        assertEquals(dealA, vault.draft("draft_a").dealId)
        assertEquals(dealA, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals(2L, api.serverDrafts["draft_a"]!!.revision)
        assertEquals(dealB, api.serverDrafts["draft_b"]!!.dealId)
    }

    @Test
    fun 送出被取消記成可重試_重送同一個id只生效一次() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        val id = requireNotNull(repository.confirmDraftDealOnline("draft_a"))

        // 雲端已經套用，但回應還沒回來時排程被換掉（WorkManager REPLACE／換帳號收掉 scope）。
        clock.now += 4_000
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        api.returnGate = gate
        val job: Job = scope.launch(Dispatchers.IO) { runCatching { repository.flushOnlineAssignments() } }
        awaitCondition {
            api.assignCalls.size == 1 && deals.onlineAssignment("draft_a")?.phase == OnlineActionPhase.SENDING
        }
        job.cancel()
        runBlocking { job.join() }
        api.returnGate = null

        assertEquals("取消後不能卡在送出中", OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)
        assertEquals(
            "畫面回到原狀",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            awaitDeal("draft_a").status,
        )

        assertEquals(
            DealAssignmentRetry.APPLIED,
            runBlocking { repository.retryDealAssignmentNow(id) },
        )
        assertEquals(listOf(id, id), api.assignCalls.map { it.clientMutationId })
        assertEquals("雲端只生效一次", 1, api.appliedAssignments.size)
        assertEquals(2L, api.serverDrafts["draft_a"]!!.revision)
    }

    // ---------------------------------------------------------------- 退修第 1 輪

    /**
     * 退修第 1 輪（擋合併）：開新案送出失敗後，使用者回卡片另外打了一個名字；
     * 舊那一筆重試成功時，只清「它自己送出去的那一版」，之後新打的字要留下。
     */
    @Test
    fun reviewRetryKeepsLaterName() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        repository.rememberNewDealName("draft_a", "原案")
        val id = requireNotNull(repository.createDealForDraftOnline("draft_a", "原案"))
        api.assignUnavailable = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        api.assignUnavailable = false
        assertEquals(OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)

        // 失敗後使用者把名字改成別的（還沒送出）。
        repository.rememberNewDealName("draft_a", "後打的名字")

        assertEquals(
            DealAssignmentRetry.APPLIED,
            runBlocking { repository.retryDealAssignmentNow(id) },
        )
        assertEquals("雲端收到的是原本那一版", "原案", api.assignCalls.last().bodyJson.let { body ->
            com.toptomcruise.missy.v2.AssignDraft.newBuilder()
                .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(body, it) }
                .build()
                .shortName
        })
        rebuild()
        assertEquals("成功只清自己那一版，之後打的字要留下", "後打的名字", repository.newDealName("draft_a"))
    }

    /**
     * 退修第 3 輪（統一「只清自己擁有的本機稿」）：失敗後使用者把同一段字重新打一次
     * （先清空、再打一樣的），那是新的那一版；舊那一筆重試成功不能把它清掉。
     * 用 owner key 才分得出來，比對內容分不出「同一段字的另一版」。
     */
    @Test
    fun reviewRetryKeepsRetypedSameName() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        repository.rememberNewDealName("draft_a", "原案")
        val id = requireNotNull(repository.createDealForDraftOnline("draft_a", "原案"))
        api.assignUnavailable = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        api.assignUnavailable = false
        assertEquals(OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)

        // 使用者把輸入框清空再打一次一樣的字：內容相同、版本不同。
        repository.rememberNewDealName("draft_a", "")
        repository.rememberNewDealName("draft_a", "原案")

        assertEquals(
            DealAssignmentRetry.APPLIED,
            runBlocking { repository.retryDealAssignmentNow(id) },
        )
        assertEquals("重新打過的同一段字要留下", "原案", repository.newDealName("draft_a"))
    }

    /**
     * 退修第 1 輪（擋合併）：雲端已經套用但回應遺失；補拉把本機留在舊案並留著重試。
     * 重開後記憶體那一筆不見了，補拉記號要還在，啟動補拉才對得到雲端那一版。
     */
    @Test
    fun reviewLostThenRestart() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        requireNotNull(repository.assignDraftToDealOnline("draft_a", dealB))
        api.dropNextAssignResponse = true
        clock.now += 4_000
        runBlocking {
            repository.flushOnlineAssignments()
            // Worker 這一輪結尾的整份補拉：畫面維持舊案，重試還在。
            editor.refreshPendingDrafts()
        }
        assertEquals(dealA, vault.draft("draft_a").dealId)
        assertEquals(dealB, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals(OnlineActionPhase.FAILED, deals.onlineAssignment("draft_a")?.phase)
        assertTrue("重試還在", repository.canRetryRejected(requireNotNull(deals.onlineAssignment("draft_a")).clientMutationId))
        assertTrue("補拉記號要留著，重開才對得到雲端那一版", editor.needsRefresh("draft_a"))

        // 程序被殺再開：記憶體那一筆消失，只剩補拉記號。
        rebuild()
        assertNull("重開後記憶體沒有那一筆", deals.onlineAssignment("draft_a"))
        runBlocking { editor.refreshPendingDrafts() }
        assertEquals(dealB, vault.draft("draft_a").dealId)
        assertFalse("對帳完才清記號", editor.needsRefresh("draft_a"))
    }

    // ---------------------------------------------------------------- 舊佇列

    @Test
    fun 升級前留在佇列的DRAFT_ASSIGN舊列照送不丟() {
        seedTwoDeals()
        seedDraft("draft_a", dealA, DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)

        // 升級前的畫面用的那一條路：舊版把歸案寫進待決佇列。連網入口不再寫這種列，
        // 只剩升級前留下的資料庫才有；這裡直接照舊版的形狀寫進去，驗它還送得出去。
        val queued = "cm_legacy_assign"
        val draft = vault.draft("draft_a")
        val body = AssignDraft.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setClientMutationId(queued)
                    .setEntityId("draft_a")
                    .setBaseRevision(draft.revision)
                    .build(),
            )
            .setTarget(DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL)
            .setDealId(dealA)
            .build()
        database.seedLegacyWrite(
            LegacyWrite(
                clientMutationId = queued,
                entityId = "draft_a",
                route = MutationRoute.DRAFT_ASSIGN,
                field = "deal_id",
                bodyJson = ProtoJson.write(body),
                status = LegacyWriteStatus.PENDING,
                attempts = 0,
                lastError = null,
                preImageJson = ProtoJson.write(draft),
                createdAt = clock.nowMs(),
            ),
        )
        assertEquals(1, vault.legacyWritesForSyncEntity("draft_a").count { it.route == MutationRoute.DRAFT_ASSIGN })
        clock.now += 4_000
        runBlocking { sender.drain() }

        assertEquals(listOf(queued), api.assignCalls.map { it.clientMutationId })
        assertEquals(dealA, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals(dealA, vault.draft("draft_a").dealId)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertTrue("送完就沒有舊列：${vault.legacyWrites()}", vault.legacyWrites().isEmpty())
    }

    // ---------------------------------------------------------------- 亮著 ⇔ 會收下

    @Test
    fun 每一個燈號都跟start同一個答案() {
        seedTwoDeals()
        val kinds = DealAssignKind.entries
        var seq = 0
        for (memory in MemoryPhase.entries) {
            for (online in listOf(true, false)) {
                for (status in listOf(
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                )) {
                    val draftId = "draft_rule_${seq++}"
                    seedDraft(draftId, if (status == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED) "" else dealA, status)
                    when (memory) {
                        MemoryPhase.NONE -> Unit
                        MemoryPhase.WAITING -> {
                            if (api.assignCalls.isEmpty()) {
                                repository.confirmDraftDealOnline(draftId)
                            }
                        }
                        MemoryPhase.FAILED -> {
                            if (api.assignCalls.isEmpty()) {
                                repository.confirmDraftDealOnline(draftId)
                                api.offline = true
                                clock.now += 4_000
                                runBlocking { repository.flushOnlineAssignments() }
                                api.offline = false
                            }
                        }
                    }
                    val availability = repository.dealActions(draftId)
                    com.toptomcruise.missy.v2.data.state.assertAvailabilityMatchesStart(
                        kinds = kinds,
                        allows = { kind -> availability.allows(kind, NEW_NAME) },
                        start = { kind -> start(draftId, kind) },
                        label = { kind -> "draft=$draftId memory=$memory online=$online status=$status kind=$kind" },
                        undo = repository::undo,
                    )
                }
            }
        }
        assertEquals("最後一輪要把記憶體清乾淨", null, deals.onlineAssignment("draft_rule_${seq - 1}"))
    }

    // ---------------------------------------------------------------- 駕駛

    private enum class MemoryPhase { NONE, WAITING, FAILED }

    private fun start(draftId: String, kind: DealAssignKind): String? = when (kind) {
        DealAssignKind.CONFIRM -> repository.confirmDraftDealOnline(draftId)
        DealAssignKind.PICK -> repository.assignDraftToDealOnline(draftId, dealB)
        DealAssignKind.NEW -> repository.createDealForDraftOnline(draftId, NEW_NAME)
    }

    private fun rebuild() {
        deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            zone = { taipei },
            scheduleFlush = { },
            ids = ClientIds { "cm_assign_${++idCounter}" },
            onNotice = { notices.tryEmit(it) },
        )
        editor = DraftEditor(
            vault = vault,
            api = api,
            clock = clock,
            schedule = {},
            assignmentInFlight = { deals.hasAssignmentInFlight(it) },
            assignmentWaitingRetry = { deals.hasAssignmentWaitingRetry(it) },
        )
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onDealReceipt = { mutation, result -> deals.applyReceipt(mutation, result) },
            onDealConflict = { mutation, result -> deals.onConflict(mutation, result) },
            onDealRejected = { mutation, revision -> deals.onRejected(mutation, revision) },
        )
        val temp = TestDatabaseDirs.newDir("assignment-online-")
        cleanup += { temp.deleteRecursively() }
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(SessionPair("tok", "ws_test")),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
    }

    private fun awaitDeal(draftId: String): DraftDealUi = runBlocking {
        withTimeout(10_000) {
            repository.draft(draftId).first { it?.deal != null }!!.deal!!
        }
    }

    private fun seedTwoDeals() {
        seedDeal(dealA, "五店擴點")
        seedDeal(dealB, "品牌官網改版")
    }

    private fun seedDeal(dealId: String, shortName: String) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        api.seedDeal(deal)
    }

    private fun seedDraft(draftId: String, dealId: String, status: DraftAssignmentStatus) {
        val draft: Draft = dealLabelDraft(
            draftId = draftId,
            dealId = dealId,
            dealShortName = if (dealId == dealA) "五店擴點" else "",
            status = status,
            brandId = brandId,
            brandDisplayName = brandName,
        )
        vault.saveDraft(draft)
        api.seedDraft(draft)
    }

    private fun awaitCondition(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }

    private class FakeSession(private var current: SessionPair? = SessionPair("tok", "ws_test")) : SessionAccess {
        override fun session() = current
        override fun deviceId() = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private companion object {
        const val NEW_NAME = "通路聯名"
    }
}
