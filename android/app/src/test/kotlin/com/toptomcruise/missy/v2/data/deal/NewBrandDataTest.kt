package com.toptomcruise.missy.v2.data.deal

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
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
import com.toptomcruise.missy.v2.ui.dealFact
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import com.toptomcruise.missy.v2.ui.dealTodo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #245：草稿建立新品牌。從 MissyRepository／DealCoordinator 的對外介面驗，
 * 雲端用 [DealFakeCloud]（跟真雲端一樣：NEW_BRAND 由伺服器發 id、同一個 client_mutation_id 冪等、同名照建）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class NewBrandDataTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var repository: MissyRepository

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = DealFakeCloud()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            zone = { taipei },
            scheduleFlush = {},
            ids = ClientIds { "cm_new_${++idCounter}" },
            onNotice = { notices.tryEmit(it) },
        )
        editor = DraftEditor(vault, api, clock, schedule = {})
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(SessionPair("tok", "ws_test")),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val temp = TestDatabaseDirs.newDir("new-brand-")
        cleanup += { temp.deleteRecursively() }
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

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 建立、歸檔與開新案

    @Test
    fun 新增品牌只送名稱_四秒後草稿待辦與案情一起歸到新品牌_接著可以開新案() {
        seedOldBrandWithDraft()

        val started = repository.createBrandForDraft("draft_u", "  山霧設計  ")
        assertTrue("要開始建立新品牌：$started", started is NewBrandStart.Started)
        started as NewBrandStart.Started
        assertEquals("山霧設計", started.name)

        // 4 秒窗還沒到：雲端什麼都沒收到。
        clock.now += 3_999
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue("4 秒內不送：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertTrue("雲端還沒有新品牌", api.brands.values.none { it.displayName == "山霧設計" })

        clock.now += 1
        runBlocking { repository.flushCrossBrandAssignments() }

        val call = api.brandAssignCalls.singleOrNull() ?: error("要送出一筆新品牌：${api.brandAssignCalls}")
        assertEquals(started.clientMutationId, call.clientMutationId)
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(call.bodyJson, it) }.build()
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_NEW_BRAND, body.target)
        assertEquals("只送名稱", "山霧設計", body.displayName)
        assertEquals("", body.brandId)
        assertEquals("", body.restoreDealId)
        assertEquals("draft_u", body.mutation.entityId)
        assertEquals(1L, body.mutation.baseRevision)

        val server = api.serverDrafts["draft_u"]!!
        val newBrandId = server.brandId
        assertNotEquals("新品牌由雲端給新 id", "brand_old", newBrandId)
        assertEquals("山霧設計", server.brandDisplayName)
        assertEquals("", server.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, server.assignmentStatus)
        assertEquals(listOf("山霧設計"), api.brands.values.filter { it.displayName == "山霧設計" }.map { it.displayName })
        assertTrue("雲端案情一起到新品牌", server.brandFactsList.all { it.brandId == newBrandId })

        val local = vault.draft("draft_u")
        assertEquals(newBrandId, local.brandId)
        assertEquals("山霧設計", local.brandDisplayName)
        assertEquals("", local.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, local.assignmentStatus)
        assertEquals(2L, local.revision)
        assertTrue("本機待辦留著", vault.todos("draft_u").any { it.text == "整理 POS 欄位對照表" })
        assertTrue("本機案情留著", local.brandFactsList.any { it.text == "預算由總部核准" })

        // 接著沿用現有歸案流程開新案：新案要落在新品牌底下，草稿、待辦與案情跟著出現。
        val startedDeal = repository.createDealForDraftOnline("draft_u", "開店專案")
        assertNotNull("新品牌下可以新增商機", startedDeal)
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }

        val newDealId = vault.draft("draft_u").dealId
        assertTrue("歸案回執要拿到新案 id（實際 '$newDealId'）", newDealId.isNotBlank())
        val cloudDeal = api.serverDeals[newDealId] ?: error("雲端沒有新案")
        assertEquals(newBrandId, cloudDeal.brandId)
        assertEquals("開店專案", cloudDeal.shortName)
        assertEquals("山霧設計", cloudDeal.brandDisplayName)
        assertEquals(newDealId, api.serverDrafts["draft_u"]!!.dealId)
        assertTrue(api.snapshot(newDealId).todosList.any { it.text == "整理 POS 欄位對照表" })
        assertTrue(api.snapshot(newDealId).factsList.any { it.text == "預算由總部核准" })

        val localDeal = vault.draft("draft_u")
        assertEquals(newDealId, localDeal.dealId)
        val page = DealProjection.brandPage(vault, newBrandId, clock.nowMs(), taipei)
        assertEquals("山霧設計", page.brandDisplayName)
        val card = page.deals.firstOrNull { it.dealId == newDealId } ?: error("品牌頁沒有新案：${page.deals.map { it.dealId }}")
        assertTrue("新案底下看得到待辦", card.todos.any { it.text == "整理 POS 欄位對照表" })
        assertTrue("新案底下看得到案情", card.facts.any { it.text == "預算由總部核准" })
    }

    @Test
    fun 選既有品牌本身不帶案子_歸到那個品牌並退回未歸案() {
        seedOldBrandWithDraft()
        seedDeal("deal_brand_coop", "品牌合作", brandId = "brand_shanwu", displayName = "山霧設計")

        val id = repository.assignDraftToDealAcrossBrands("draft_u", "brand_shanwu", "")
        assertNotNull("既有品牌本身可以選", id)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val call = api.brandAssignCalls.single()
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(call.bodyJson, it) }.build()
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND, body.target)
        assertEquals("brand_shanwu", body.brandId)
        assertEquals("", body.restoreDealId)
        val draft = vault.draft("draft_u")
        assertEquals("brand_shanwu", draft.brandId)
        assertEquals("山霧設計", draft.brandDisplayName)
        assertEquals("", draft.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, draft.assignmentStatus)
    }

    // ---------------------------------------------------------------- 4 秒復原

    @Test
    fun 四秒內復原_不建立品牌_草稿回到原本的品牌與案子() {
        seedOldBrandWithDraft()
        val started = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started

        clock.now += 3_000
        assertTrue("4 秒內按復原要收下", repository.undo(started.clientMutationId))
        val back = awaitDeal()
        assertEquals("brand_old", back.brandId)
        assertEquals("deal_old", back.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, back.status)

        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue("復原後雲端完全沒收到：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertTrue("雲端不能留下空的新品牌", api.brands.values.none { it.displayName == "山霧設計" })
        val local = vault.draft("draft_u")
        assertEquals("brand_old", local.brandId)
        assertEquals("deal_old", local.dealId)
        assertEquals(1L, local.revision)
    }

    @Test
    fun 四秒內復原原本未歸案_回到未歸案且不建立空品牌() {
        seedOldBrandWithDraft(dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        val started = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        assertTrue(repository.undo(started.clientMutationId))
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }

        assertTrue(api.brandAssignCalls.isEmpty())
        assertTrue(api.brands.values.none { it.displayName == "山霧設計" })
        val local = vault.draft("draft_u")
        assertEquals("brand_old", local.brandId)
        assertEquals("", local.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, local.assignmentStatus)
    }

    @Test
    fun 送出後才按復原_不能留下空品牌也不送反向指令() {
        seedOldBrandWithDraft()
        val started = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        val cloudBrandId = api.serverDrafts["draft_u"]!!.brandId
        assertEquals("山霧設計", api.serverDrafts["draft_u"]!!.brandDisplayName)

        assertFalse("超過 4 秒不能復原成空品牌", repository.undo(started.clientMutationId))
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }

        assertEquals("只送過一次，沒有反向指令", 1, api.brandAssignCalls.size)
        assertEquals("草稿仍在新品牌，不是空品牌", cloudBrandId, api.serverDrafts["draft_u"]!!.brandId)
        assertEquals(1, api.brands.values.count { it.displayName == "山霧設計" })
    }

    // ---------------------------------------------------------------- 連按、慢網路與重試

    @Test
    fun 連按新增兩次_同一個請求編號只建立一個品牌() {
        seedOldBrandWithDraft()
        val first = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        val second = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        assertEquals("同一次新增用同一個請求編號", first.clientMutationId, second.clientMutationId)

        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(1, api.brandAssignCalls.size)
        assertEquals(1, api.appliedBrandAssignments.size)
        assertEquals(1, api.brands.values.count { it.displayName == "山霧設計" })
    }

    @Test
    fun 網路慢時又按一次_同一個請求編號只送出一次() {
        seedOldBrandWithDraft()
        val first = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        val gate = CompletableDeferred<Unit>()
        api.brandAssignGate = gate
        clock.now += 4_000
        val flushScope = CoroutineScope(Dispatchers.Default)
        val flushJob = flushScope.launch { repository.flushCrossBrandAssignments() }
        try {
            val deadline = System.currentTimeMillis() + 5_000
            while (api.brandAssignCalls.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals("前提：第一筆已在路上", 1, api.brandAssignCalls.size)

            val whileSending = repository.createBrandForDraft("draft_u", "山霧設計")
            assertTrue("慢網路重按不能另開一筆：$whileSending", whileSending is NewBrandStart.Started)
            assertEquals(first.clientMutationId, (whileSending as NewBrandStart.Started).clientMutationId)
        } finally {
            gate.complete(Unit)
            runBlocking { flushJob.join() }
            flushScope.cancel()
        }

        assertEquals("只送出一次", 1, api.brandAssignCalls.size)
        assertEquals(1, api.appliedBrandAssignments.size)
        assertEquals(1, api.brands.values.count { it.displayName == "山霧設計" })
    }

    @Test
    fun 回應遺失後重試_同一個請求編號只建立一個品牌() {
        seedOldBrandWithDraft()
        val started = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        api.dropNextBrandAssignmentResponse = true
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        assertEquals("雲端已經建立", 1, api.brands.values.count { it.displayName == "山霧設計" })
        assertEquals("本機還不知道、留重試", started.clientMutationId, awaitDeal().crossBrandRetryId)
        assertEquals("山霧設計", repository.newBrandDraftName("draft_u"))

        assertEquals(CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(started.clientMutationId) })
        assertEquals(2, api.brandAssignCalls.size)
        assertTrue(api.brandAssignCalls.all { it.clientMutationId == started.clientMutationId })
        assertEquals("重送回同一張回執，只建一個品牌", 1, api.appliedBrandAssignments.size)
        assertEquals(1, api.brands.values.count { it.displayName == "山霧設計" })
        assertEquals("山霧設計", vault.draft("draft_u").brandDisplayName)
    }

    // ---------------------------------------------------------------- 錯誤與離線

    @Test
    fun 雲端回錯誤_照實說並保留打的字_可重試或放棄() {
        seedOldBrandWithDraft()
        val started = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        api.brandAssignFailures += ApiException("bad_request", 400, "品牌名稱不可用")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        assertTrue("雲端沒有建立品牌", api.brands.values.none { it.displayName == "山霧設計" })
        assertEquals("本機維持原狀", "brand_old", vault.draft("draft_u").brandId)
        val deal = awaitDeal()
        assertEquals("留重試", started.clientMutationId, deal.crossBrandRetryId)
        assertEquals("打的字留著", "山霧設計", repository.newBrandDraftName("draft_u"))
        assertEquals("錯誤照實說", "品牌名稱不可用", repository.newBrandDraftError("draft_u"))
        val shown = awaitDeal()
        assertTrue("畫面看得到錯誤：${shown.crossBrandError}", shown.crossBrandError?.contains("品牌名稱不可用") == true)

        assertTrue("可以放棄這一筆", repository.dismissCrossBrand(started.clientMutationId))
        assertNull("放棄後不再亮重試", awaitDeal().crossBrandRetryId)
        assertEquals("brand_old", vault.draft("draft_u").brandId)
    }

    @Test
    fun 同名品牌仍可堅持新增_雲端照建第二個同名品牌() {
        seedOldBrandWithDraft()
        val started = repository.createBrandForDraft("draft_u", "晴禾選品") as NewBrandStart.Started
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val created = api.brands.values.filter { it.displayName == "晴禾選品" }
        assertEquals("同名不合併，新品牌照建", 2, created.size)
        val newId = vault.draft("draft_u").brandId
        assertNotNull(api.serverDrafts["draft_u"]!!.brandId)
        assertNotEquals("不是挑到舊的同名品牌", "brand_old", newId)
        assertEquals("晴禾選品", api.serverDrafts["draft_u"]!!.brandDisplayName)
    }

    @Test
    fun 沒網路_說沒有網路連上後再試_不排隊也不自動送() {
        seedOldBrandWithDraft()
        network.setOnline(false)

        val result = repository.createBrandForDraft("draft_u", "山霧設計")
        assertTrue("沒網路不收這一筆：$result", result is NewBrandStart.Unavailable)
        assertEquals("沒有網路，連上後再試", (result as NewBrandStart.Unavailable).message)
        assertTrue("不排隊", vault.legacyWrites().isEmpty())
        assertNull("沒有在路上的新品牌", deals.crossBrandAction("draft_u"))

        network.setOnline(true)
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue("連回來也不能自動送：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertTrue(api.brands.values.none { it.displayName == "山霧設計" })
        assertEquals("brand_old", vault.draft("draft_u").brandId)
    }

    @Test
    fun 名稱不合格_不送雲端也不留任何東西() {
        seedOldBrandWithDraft()
        listOf(
            "   " to "品牌名稱不可空白",
            "一".repeat(41) to "品牌名稱最多 40 字",
            "山霧\n設計" to "品牌名稱不可含換行或其他控制字元",
        ).forEach { (raw, reason) ->
            val result = repository.createBrandForDraft("draft_u", raw)
            assertTrue("$raw 不能送：$result", result is NewBrandStart.Invalid)
            assertEquals(reason, (result as NewBrandStart.Invalid).message)
        }
        assertNull(deals.crossBrandAction("draft_u"))
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue(api.brandAssignCalls.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    // ---------------------------------------------------------------- 只送名稱、日誌不記名稱

    @Test
    fun 別台先改了_新品牌不建立也不蓋掉雲端新內容且保留打的字() {
        seedOldBrandWithDraft()
        val started = repository.createBrandForDraft("draft_u", "山霧設計") as NewBrandStart.Started
        // 另一台先把這一場搬到別的品牌的案子（版號 2），這一台還拿著版號 1。
        api.advanceBrandExternally("draft_u", "brand_other", "晴禾生活", "deal_other", "新案", revision = 2)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        assertTrue("衝突不能建立新品牌", api.brands.values.none { it.displayName == "山霧設計" })
        val server = api.serverDrafts["draft_u"]!!
        assertEquals("brand_other", server.brandId)
        assertEquals("deal_other", server.dealId)
        assertEquals("雲端新內容不被蓋掉", 2L, server.revision)
        val local = vault.draft("draft_u")
        assertEquals("brand_other", local.brandId)
        assertEquals("deal_other", local.dealId)
        assertEquals(2L, local.revision)
        assertEquals("打的字留著", "山霧設計", repository.newBrandDraftName("draft_u"))
        val deal = awaitDeal()
        assertNull("衝突不留在可重送但一定失敗的重試", deal.crossBrandRetryId)
        assertNull("衝突後卡片不永久掛無鈕錯誤", deal.crossBrandError)
        assertEquals("打的字留給重開面板", "山霧設計", deal.newBrandName)
        assertTrue("面板重開可看到原因：${deal.newBrandError}", deal.newBrandError?.contains("別處改過") == true)
        assertNotNull(started.clientMutationId)
    }

    @Test
    fun 未歸檔草稿的未命名備用品牌不列進選品牌清單() {
        seedOldBrandWithDraft()
        val blank = dealLabelDraft(
            draftId = "draft_blank",
            dealId = "",
            dealShortName = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            brandId = "brand_rec_blank",
            brandDisplayName = "未命名品牌",
        ).toBuilder()
            .setBrandAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
            .build()
        vault.saveDraft(blank)

        val deal = awaitDeal()
        assertTrue("真實品牌要留著：${deal.brandGroups.map { it.brandDisplayName }}", deal.brandGroups.any { it.brandId == "brand_old" })
        assertTrue("未命名備用品牌不能列出來", deal.brandGroups.none { it.brandDisplayName == "未命名品牌" })
        assertTrue("也不能用備用 brandId 偷列", deal.brandGroups.none { it.brandId == "brand_rec_blank" })
    }

    @Test
    fun 只送名稱且日誌不記品牌名稱() {
        seedOldBrandWithDraft()
        ShadowLog.clear()
        val started = repository.createBrandForDraft("draft_u", "秘密品牌代號") as NewBrandStart.Started
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val call = api.brandAssignCalls.single()
        val json = JSONObject(call.bodyJson)
        assertEquals(
            "只送名稱（不含 id、商機或其他欄位）",
            setOf("mutation", "target", "displayname"),
            json.keys().asSequence().map { it.replace("_", "").lowercase() }.toSet(),
        )
        val displayKey = if (json.has("displayName")) "displayName" else "display_name"
        assertEquals("秘密品牌代號", json.getString(displayKey))
        assertFalse("不能送 brand_id", call.bodyJson.contains("brandId") || call.bodyJson.contains("brand_id"))
        assertFalse("不能送 restore_deal_id", call.bodyJson.contains("restoreDealId") || call.bodyJson.contains("restore_deal_id"))
        assertEquals(started.clientMutationId, api.appliedBrandAssignments.single())
        val logged = ShadowLog.getLogs().joinToString("\n") { "${it.tag} ${it.msg}" }
        assertFalse("日誌不能記品牌名稱：$logged", logged.contains("秘密品牌代號"))
    }

    // ---------------------------------------------------------------- 種子與工具

    private fun seedOldBrandWithDraft(
        dealId: String = "deal_old",
        status: DraftAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
    ) {
        seedDeal("deal_old", "五店擴點", brandId = "brand_old", displayName = "晴禾選品")
        var draft = dealLabelDraft(
            draftId = "draft_u",
            dealId = dealId,
            dealShortName = if (dealId.isBlank()) "" else "五店擴點",
            status = status,
            brandId = "brand_old",
            brandDisplayName = "晴禾選品",
        )
        draft = draft.toBuilder()
            .addTodos(dealTodo("todo_moved", "draft_u", "整理 POS 欄位對照表"))
            .addBrandFacts(dealFact("fact_moved", "brand_old", "預算由總部核准", pendingId = "pending_draft_u"))
            .build()
        vault.saveDraft(draft)
        api.seedDraft(draft)
    }

    private fun seedDeal(
        dealId: String,
        shortName: String,
        brandId: String,
        displayName: String,
        sortOrder: Long = 1,
    ) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(displayName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal, sortOrder = sortOrder)
        api.seedDeal(deal)
    }

    private fun awaitDeal(): DraftDealUi = runBlocking {
        withTimeout(10_000) {
            repository.draft("draft_u").first { it?.deal != null }!!.deal!!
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

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
