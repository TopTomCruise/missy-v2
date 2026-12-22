package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.assignDraftToDeal
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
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
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #94：歸案清單可以挑別的品牌的案子，這一場跟著搬到那個品牌。
 * 從 MissyRepository／DealCoordinator 的對外介面驗，雲端用 [DealFakeCloud] 替身
 * （同品牌的歸案照原路走 DRAFT_ASSIGN，這幾條只看跨品牌那一條指令）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CrossBrandDealDataTest {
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
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository

    private val brandId = "brand_qinghe"
    private val brandName = "晴禾選品"
    private val dealA = "deal_wudian"
    private val otherBrand = "brand_shanwu"
    private val otherBrandName = "山霧設計"
    private val otherDeal = "deal_brand_coop"
    private val thirdBrand = "brand_qinghe_life"
    private val thirdBrandName = "晴禾生活"
    private val thirdDeal = "deal_anniv"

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
            scheduleFlush = { },
            ids = ClientIds { "cm_cross_${++idCounter}" },
            onNotice = { notices.tryEmit(it) },
        )
        editor = DraftEditor(vault, api, clock, schedule = {})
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
        auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(SessionPair("tok", "ws_test")),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        repository = buildRepository()
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 清單分組

    @Test
    fun 清單依品牌分組_猜到的品牌排第一組() {
        seedDeal(dealA, "五店擴點", brandId = brandId, displayName = brandName)
        // 另外兩個品牌的案子只在雲端：清單要從雲端補拉，不是只看本機快取。
        seedCloudOnlyDeal(otherDeal, "品牌合作", brandId = otherBrand, displayName = otherBrandName)
        seedCloudOnlyDeal(thirdDeal, "週年活動", brandId = thirdBrand, displayName = thirdBrandName)
        // 雲端的品牌建立順序：別的品牌的案子先建，這一場的品牌最後才建。
        api.dealOrder = listOf(otherDeal, thirdDeal, dealA)
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        assertTrue("補拉所有品牌的案子要成功", runBlocking { repository.refreshAllDeals() })

        val groups = awaitDeal().brandGroups
        assertEquals(
            "猜到的品牌要排第一組，其餘照品牌建立順序",
            listOf(brandName, otherBrandName, thirdBrandName),
            groups.map { it.brandDisplayName },
        )
        assertEquals(listOf("五店擴點"), groups[0].deals.map { it.shortName })
        assertEquals(listOf("品牌合作"), groups[1].deals.map { it.shortName })
        assertEquals(otherBrand, groups[1].brandId)
    }

    // ---------------------------------------------------------------- 4 秒復原

    @Test
    fun 四秒內按復原_雲端什麼都沒收到且回到原狀() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)
        assertNotNull("別的品牌的案子要能選", id)
        // 立刻看到搬到新品牌新案（本機資料還沒改，只是畫面跟著使用者的動作）。
        val moved = awaitDeal()
        assertEquals(otherBrand, moved.brandId)
        assertEquals(otherBrandName, moved.brandDisplayName)
        assertEquals(otherDeal, moved.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, moved.status)

        clock.now += 3_000
        assertTrue("4 秒內按復原要把這一筆收掉", repository.undo(id!!))
        val back = awaitDeal()
        assertEquals(brandId, back.brandId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, back.status)

        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue("4 秒內復原，雲端完全沒收到：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        // 本機資料從頭到尾沒被改過：重開 App 看到的就是原本的狀態。
        assertEquals(brandId, vault.draft("draft_u").brandId)
        assertEquals("", vault.draft("draft_u").dealId)
        assertEquals(1L, vault.draft("draft_u").revision)
    }

    @Test
    fun 四秒窗還沒到就有人來催_不提早送出() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)
        // 別的動作（待辦、歸案佇列）把 Worker 叫醒：4 秒窗還沒到就不能順手送出去。
        clock.now += 1_000
        val next = runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue("4 秒窗還沒到，雲端不能先收到：${api.brandAssignCalls}", api.brandAssignCalls.isEmpty())
        assertEquals("還要再等 3 秒", 3_000L, next)
        assertEquals("畫面仍顯示要搬過去（等復原）", otherDeal, awaitDeal().dealId)

        clock.now += 3_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("時間到才送出", 1, api.brandAssignCalls.size)
        assertEquals(otherDeal, vault.draft("draft_u").dealId)
    }

    // ---------------------------------------------------------------- 4 秒後送出

    @Test
    fun 四秒後送出_品牌案子待辦與事實一起搬過去() {
        seedTwoBrands(movedTodo = "整理 POS 欄位對照表", movedFact = "預算由總部核准")
        seedDraft(
            "draft_u",
            dealId = "",
            status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            movedTodo = "整理 POS 欄位對照表",
            movedFact = "預算由總部核准",
        )

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val call = api.brandAssignCalls.singleOrNull() ?: error("要送出一筆跨品牌歸案：${api.brandAssignCalls}")
        assertEquals(id, call.clientMutationId)
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(call.bodyJson, it) }.build()
        assertEquals(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND, body.target)
        assertEquals(otherBrand, body.brandId)
        assertEquals("選定的案子帶在 restore_deal_id（這次一併歸到的案子）", otherDeal, body.restoreDealId)

        val draft = vault.draft("draft_u")
        assertEquals(otherBrand, draft.brandId)
        assertEquals(otherBrandName, draft.brandDisplayName)
        assertEquals(otherDeal, draft.dealId)
        assertEquals("品牌合作", draft.dealShortName)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, draft.assignmentStatus)
        assertEquals(2L, draft.revision)
        // 雲端真的搬了整場：新案看得到草稿、待辦與事實，原案一件都不留。
        assertTrue(api.snapshot(otherDeal).draftIdsList.contains("draft_u"))
        assertTrue(api.snapshot(otherDeal).todosList.any { it.text == "整理 POS 欄位對照表" })
        assertFalse(api.snapshot(dealA).draftIdsList.contains("draft_u"))
        // 本機投影也不再在原案留下殘影。
        val page = DealProjection.brandPage(vault, brandId, clock.nowMs(), taipei)
        assertFalse(page.deals.first { it.dealId == dealA }.todos.any { it.text == "整理 POS 欄位對照表" })
        val newPage = DealProjection.brandPage(vault, otherBrand, clock.nowMs(), taipei)
        assertTrue(newPage.deals.first { it.dealId == otherDeal }.todos.any { it.text == "整理 POS 欄位對照表" })
    }

    @Test
    fun 送出斷線_回原狀並留重試_重試用同一個id且雲端只生效一次() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        api.offline = true
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val failed = awaitDeal()
        assertEquals("斷線要回原狀（不是停在送出中）", brandId, failed.brandId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, failed.status)
        assertEquals("留重試入口", id, failed.crossBrandRetryId)
        assertEquals("本機資料沒被改", "", vault.draft("draft_u").dealId)

        api.offline = false
        assertEquals("重試要成功", CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(id) })
        assertEquals("重試仍用選案當時的 base", 1L, api.brandAssignCalls.last().baseRevision)
        assertEquals(1, api.appliedBrandAssignments.size)
        assertEquals("重試用同一個 client_mutation_id", id, api.brandAssignCalls.last().clientMutationId)
        assertEquals(otherDeal, vault.draft("draft_u").dealId)

        // 重試成功後那一筆就收掉了：同一個 id 不會再送第二次。
        assertEquals(CrossBrandRetry.GONE, runBlocking { repository.retryCrossBrandNow(id) })
        assertEquals(1, api.appliedBrandAssignments.size)
        assertEquals("雲端只生效一次：版號只前進一次", 2L, vault.draft("draft_u").revision)
    }

    // ---------------------------------------------------------------- 退修：重試不能蓋掉較新的歸案

    @Test
    fun 送出失敗後改選同品牌案子_按留下的重試不能把新選擇蓋掉() {
        seedTwoBrands()
        val web = "deal_web"
        seedDeal(web, "品牌官網改版", brandId = brandId, displayName = brandName)
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        // 全程有網路，只是雲端這一次回 500。
        api.brandAssignFailures += ApiException("internal", 500, "boom")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("前提：送出失敗，留重試", id, awaitDeal().crossBrandRetryId)

        // 舊的那一筆還亮著重試：同一份草稿先不排第二筆歸案（兩條都會改同一份歸屬）。
        assertNull("舊的還沒收尾，新的歸案先不排", repository.assignDraftToDeal("draft_u", web))
        assertEquals("放棄舊的那一筆之後才可以改選", true, repository.dismissCrossBrand(id))
        assertEquals(CrossBrandRetry.GONE, runBlocking { repository.retryCrossBrandNow(id) })

        // 使用者改點同品牌的〈品牌官網改版〉：照原本的歸案路徑送出去，雲端停在新選的那一案。
        assertNotNull(repository.assignDraftToDeal("draft_u", web))
        clock.now += 5_000
        runBlocking { repository.flushOnlineAssignments() }
        assertEquals("較新的選擇已在雲端生效", web, api.serverDrafts["draft_u"]!!.dealId)
        assertEquals(2L, api.serverDrafts["draft_u"]!!.revision)
        assertNull("舊的那一筆已經不在路上", awaitDeal().crossBrandRetryId)
        val server = api.serverDrafts["draft_u"]!!
        assertEquals(
            "舊的跨品牌選案蓋掉了較新的選擇：brand=${server.brandId} deal=${server.dealId} revision=${server.revision}",
            "$brandId/$web",
            "${server.brandId}/${server.dealId}",
        )
    }

    @Test
    fun 送出失敗後別台改過且本機已補拉_重試也要被擋下() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        api.brandAssignFailures += ApiException("internal", 500, "boom")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        // 另一台把這一場搬到〈五店擴點〉，這一台補拉到版號 2。
        api.advanceBrandExternally("draft_u", brandId, brandName, dealA, "五店擴點", revision = 2)
        vault.saveDraft(api.serverDrafts["draft_u"]!!)

        val retry = runBlocking { repository.retryCrossBrandNow(id) }
        assertTrue(
            "舊的那一筆要被擋下或當作已經沒有了（實際 $retry）",
            retry == CrossBrandRetry.STALE || retry == CrossBrandRetry.GONE,
        )
        assertEquals("一次都沒再送出去", 1, api.brandAssignCalls.size)
        assertNull("也不能還亮著重試", awaitDeal().crossBrandRetryId)
        val server = api.serverDrafts["draft_u"]!!
        assertEquals(
            "別台的歸案被舊的跨品牌選案蓋掉：brand=${server.brandId} deal=${server.dealId} revision=${server.revision}",
            "$brandId/$dealA",
            "${server.brandId}/${server.dealId}",
        )
    }

    @Test
    fun 重試不拿當下版號_本機版號前進後舊的那一筆就不送() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        api.brandAssignFailures += ApiException("internal", 500, "boom")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("選案當時的版號是 1", 1L, api.brandAssignCalls.single().baseRevision)

        // 本機補拉到更新的版號（別台改過）：舊的那一筆不能改拿新版號硬送。
        vault.saveDraft(api.serverDrafts["draft_u"]!!.toBuilder().setRevision(2).build())
        assertNotEquals(CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(id) })
        assertEquals(
            "本機版號前進後還送出舊的選擇：多送了 ${api.brandAssignCalls.size - 1} 次、最後一次 base=${api.brandAssignCalls.last().baseRevision}",
            1,
            api.brandAssignCalls.size,
        )
        assertNull("也不該還亮著重試", awaitDeal().crossBrandRetryId)
    }

    @Test
    fun 回應遺失後重試_雲端只生效一次且本機只搬一次() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        // 雲端套用了，但回應在網路途中掉了。
        api.dropNextBrandAssignmentResponse = true
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("雲端已經套用", otherDeal, api.serverDrafts["draft_u"]!!.dealId)
        assertEquals("畫面回到原狀、留重試", id, awaitDeal().crossBrandRetryId)

        assertEquals(CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(id) })
        assertEquals("同一個 id 重送回同一張回執，只生效一次", 1, api.appliedBrandAssignments.size)
        val draft = vault.draft("draft_u")
        assertEquals(otherDeal, draft.dealId)
        assertEquals(2L, draft.revision)
    }

    @Test
    fun 兩台手機同時改_較晚的被擋下並以雲端最新為準() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        // 另一台先把這一場搬到第三個品牌的那一案，這一台還拿著版本 1。
        api.advanceBrandExternally("draft_u", thirdBrand, thirdBrandName, thirdDeal, "週年活動", revision = 2)

        repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }

        val shown = awaitDeal()
        assertEquals("以雲端最新為準", thirdBrand, shown.brandId)
        assertEquals(thirdDeal, shown.dealId)
        assertNull("別台的新內容為準，不留在重試", shown.crossBrandRetryId)
        assertEquals(thirdBrand, vault.draft("draft_u").brandId)
        assertEquals(2L, vault.draft("draft_u").revision)
    }

    @Test
    fun 四秒後按復原_送反向指令回到原品牌原案() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = dealA, status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(otherDeal, vault.draft("draft_u").dealId)

        // 4 秒之後才按復原：雲端已經套用，送反向的同一種指令。
        assertTrue("送出後按復原要能回到原品牌原案", repository.undo(id))
        clock.now += 10
        runBlocking { repository.flushCrossBrandAssignments() }

        val last = api.brandAssignCalls.last()
        assertNotEquals("反向指令是新的 client_mutation_id", id, last.clientMutationId)
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(last.bodyJson, it) }.build()
        assertEquals(brandId, body.brandId)
        assertEquals(dealA, body.restoreDealId)
        val draft = vault.draft("draft_u")
        assertEquals(brandId, draft.brandId)
        assertEquals(brandName, draft.brandDisplayName)
        assertEquals(dealA, draft.dealId)
        assertEquals(3L, draft.revision)
        assertTrue(api.snapshot(dealA).draftIdsList.contains("draft_u"))
    }

    /**
     * 退修：原本未歸案 → 選別的品牌 → 送出 500 → 按重試成功 → 按復原。
     * 反向指令的 restore_deal_id 空白，雲端把這一場退回未歸；本機也要照回執的狀態寫，
     * 不能寫成「已歸到一個空案子」（草稿頁會走已歸到分支，「選品牌或案子」入口就消失）。
     */
    @Test
    fun 重試成功後復原到原本未歸案_本機也要回到未歸案() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        api.brandAssignFailures += ApiException("internal", 500, "boom")
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals(CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(id) })

        // 送出成功之後按復原：反向指令送回原品牌，原本就沒有案子，雲端退回未歸案。
        assertTrue("送出後按復原要能送反向指令", repository.undo(id))
        clock.now += 10
        runBlocking { repository.flushCrossBrandAssignments() }

        val server = api.serverDrafts["draft_u"]!!
        val local = vault.draft("draft_u")
        assertEquals(
            "前提：雲端真的退回未歸案（實際 ${server.assignmentStatus}）",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            server.assignmentStatus,
        )
        assertEquals("本機要等於雲端回執的狀態", server.assignmentStatus, local.assignmentStatus)
        assertEquals("未歸案就沒有案子", "", local.dealId)
        assertEquals("", local.dealShortName)
        assertEquals(brandId, local.brandId)
        assertEquals(brandName, local.brandDisplayName)
        assertEquals(3L, local.revision)
        // 草稿頁回到「這場是哪個案子？」：未歸案分支才看得到「選品牌或案子」。
        val deal = awaitDeal()
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, deal.status)
        assertEquals("", deal.dealId)
        assertTrue("清單要留著才能再選", deal.brandGroups.isNotEmpty())
    }

    @Test
    fun 四秒內連點兩個案子_只送最後一個() {
        seedTwoBrands()
        seedCloudOnlyDeal(thirdDeal, "週年活動", brandId = thirdBrand, displayName = thirdBrandName)
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        runBlocking { repository.refreshAllDeals() }

        repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)
        val second = repository.assignDraftToDealAcrossBrands("draft_u", thirdBrand, thirdDeal)!!
        assertEquals(thirdBrand, awaitDeal().brandId)

        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("改主意只送最後一次", 1, api.brandAssignCalls.size)
        assertEquals(second, api.brandAssignCalls.single().clientMutationId)
        assertEquals(thirdDeal, vault.draft("draft_u").dealId)
    }

    @Test
    fun 沒網路時不能開始跨品牌選案() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        network.setOnline(false)

        assertNull(
            "沒網路時點別的品牌的案子不排隊、不假裝成功",
            repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal),
        )
        assertEquals(brandId, awaitDeal().brandId)
        network.setOnline(true)
        clock.now += 10_000
        runBlocking { repository.flushCrossBrandAssignments() }
        assertTrue("沒開始就不會有東西送出", api.brandAssignCalls.isEmpty())
    }

    @Test
    fun 同一品牌的案子照原本的歸案路徑_不進跨品牌這一條() {
        seedTwoBrands()
        val secondDeal = "deal_web"
        seedDeal(secondDeal, "品牌官網改版", brandId = brandId, displayName = brandName)
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)

        assertNull(
            "同品牌不是跨品牌選案",
            repository.assignDraftToDealAcrossBrands("draft_u", brandId, secondDeal),
        )
        val id = repository.assignDraftToDeal("draft_u", secondDeal)
        assertNotNull("同品牌照原本的歸案路徑收下", id)
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertEquals(secondDeal, api.serverDrafts["draft_u"]!!.dealId)
        assertEquals(listOf(id), api.assignCalls.map { it.clientMutationId })
        assertTrue("跨品牌那條指令完全沒被用到", api.brandAssignCalls.isEmpty())
    }

    // ---------------------------------------------------------------- 斷網與取消（票 #105、#106）

    @Test
    fun 四秒內斷網_App內到點自己試送_回原狀留重試_連回網路不補送() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        api.offline = true
        network.setOnline(false)
        clock.now += 4_000
        // 這裡不呼叫任何 flush。
        val failed = runBlocking {
            withTimeout(15_000) { repository.draft("draft_u").first { it?.deal?.crossBrandRetryId == id }!!.deal!! }
        }
        assertEquals("沒送出就回原本的品牌", brandId, failed.brandId)

        api.offline = false
        network.setOnline(true)
        runBlocking { repository.flushCrossBrandAssignments() }
        assertEquals("連回網路不自己補送", 1, api.brandAssignCalls.size)
        assertEquals(CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(id) })
        assertEquals(listOf(id, id), api.brandAssignCalls.map { it.clientMutationId })
    }

    @Test
    fun 送出途中被取消_回原狀可以重試同一筆() {
        seedTwoBrands()
        seedDraft("draft_u", dealId = "", status = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
        val id = repository.assignDraftToDealAcrossBrands("draft_u", otherBrand, otherDeal)!!
        api.brandAssignFailures += kotlinx.coroutines.CancellationException("工作被換掉")
        clock.now += 4_000
        runCatching { runBlocking { repository.flushCrossBrandAssignments() } }

        val deal = awaitDeal()
        assertEquals("不能停在送出中：要留重試", id, deal.crossBrandRetryId)
        assertEquals(brandId, deal.brandId)
        assertEquals(CrossBrandRetry.APPLIED, runBlocking { repository.retryCrossBrandNow(id) })
        assertEquals(listOf(id, id), api.brandAssignCalls.map { it.clientMutationId })
    }

    // ---------------------------------------------------------------- 駕駛

    private fun buildRepository(): MissyRepository {
        val temp = TestDatabaseDirs.newDir("cross-brand-")
        cleanup += { temp.deleteRecursively() }
        return MissyRepository(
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

    private fun awaitDeal(draftId: String = "draft_u"): DraftDealUi = runBlocking {
        withTimeout(10_000) {
            repository.draft(draftId).first { it?.deal != null }!!.deal!!
        }
    }

    private fun seedTwoBrands(movedTodo: String? = null, movedFact: String? = null) {
        seedDeal(dealA, "五店擴點", brandId = brandId, displayName = brandName, facts = listOfNotNull(movedFact), todos = listOfNotNull(movedTodo))
        seedDeal(otherDeal, "品牌合作", brandId = otherBrand, displayName = otherBrandName)
        seedDealOrder(dealA, otherDeal)
    }

    private fun seedDeal(
        dealId: String,
        shortName: String,
        brandId: String,
        displayName: String,
        facts: List<String> = emptyList(),
        todos: List<String> = emptyList(),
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
        vault.saveDeal(deal)
        api.seedDeal(
            deal,
            facts.mapIndexed { index, text -> dealFact("${dealId}_fact_$index", brandId, text) },
            todos.mapIndexed { index, text -> dealTodo("${dealId}_todo_$index", "draft_u", text) },
        )
    }

    private fun seedCloudOnlyDeal(dealId: String, shortName: String, brandId: String, displayName: String) {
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
        api.seedDeal(deal)
    }

    /** 雲端回來的順序：品牌建立順序，不是本機插入順序。 */
    private fun seedDealOrder(vararg dealIds: String) {
        api.dealOrder = dealIds.toList()
    }

    private fun seedDraft(
        draftId: String,
        dealId: String,
        status: DraftAssignmentStatus,
        movedTodo: String? = null,
        movedFact: String? = null,
    ) {
        var draft = dealLabelDraft(
            draftId = draftId,
            dealId = dealId,
            dealShortName = if (dealId == dealA) "五店擴點" else "",
            status = status,
            brandId = brandId,
            brandDisplayName = brandName,
        )
        if (movedTodo != null) {
            draft = draft.toBuilder().addTodos(dealTodo("todo_moved_$draftId", draftId, movedTodo)).build()
        }
        if (movedFact != null) {
            draft = draft.toBuilder()
                .addBrandFacts(dealFact("fact_moved_$draftId", brandId, movedFact, pendingId = "pending_$draftId"))
                .build()
        }
        vault.saveDraft(draft)
        api.seedDraft(draft)
    }

    private fun dealTodo(id: String, draftId: String, text: String) = com.toptomcruise.missy.v2.todoCard {
        workspaceId = "ws_test"
        todoId = id
        this.draftId = draftId
        this.text = text
        state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_SUGGESTED
        revision = 1
        due = com.toptomcruise.missy.v2.todoDue {
            state = com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_FIXED
            source = com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate = "2026-12-21"
        }
    }

    private fun dealFact(id: String, brandId: String, text: String, pendingId: String = "") = com.toptomcruise.missy.v2.brandFact {
        workspaceId = "ws_test"
        brandFactId = id
        this.brandId = brandId
        this.pendingId = pendingId
        this.text = text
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
