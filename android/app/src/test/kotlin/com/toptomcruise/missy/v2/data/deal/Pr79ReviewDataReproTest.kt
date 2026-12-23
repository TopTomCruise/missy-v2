package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.undoAssignment
import com.toptomcruise.missy.v2.data.createNew
import com.toptomcruise.missy.v2.data.confirm
import com.toptomcruise.missy.v2.data.assignExisting
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.ui.DealFakeCloud
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId

/**
 * PR #79 歸案生命週期回歸測試（由審查重現測試搬入正式測試）。
 * 規則：DRAFT_ASSIGN 走和其他待送修改一樣的生命週期；每一筆樂觀寫入只有一個結局。
 */
class Pr79ReviewDataReproTest {
    private val taipei = ZoneId.of("Asia/Taipei")

    private fun makeDeal(
        dealId: String,
        shortName: String,
        brandId: String = "brand_qinghe",
        brandDisplayName: String = "晴禾選品",
    ): Deal = Deal.newBuilder()
        .setWorkspaceId("ws_test")
        .setDealId(dealId)
        .setBrandId(brandId)
        .setBrandDisplayName(brandDisplayName)
        .setShortName(shortName)
        .setRevision(1)
        .setCreatedAt(timestampFromEpochMillis(1))
        .setUpdatedAt(timestampFromEpochMillis(1))
        .build()

    // ---------------------------------------------------------------- 3. RED REPROS (預期紅燈)

    @Test
    fun `REPRO_1_雲端回 404 找不到案子時本機不該停在已歸到且無法改選`() {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val cloud = DealFakeCloud()
        val notices = mutableListOf<String>()
        val deals = DealCoordinator(vault, cloud, clock, { taipei }, onNotice = { notices += it })
        val sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onDealReceipt = { m, r -> deals.applyReceipt(m, r) },
            onDealConflict = { m, r -> deals.onConflict(m, r) },
            onDealRejected = { m, r -> deals.onRejected(m, r) },
        )

        val draftA = dealLabelDraft(
            "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draftA)
        cloud.seedDraft(draftA)
        vault.saveDeal(makeDeal("deal_a", "五店擴點"))
        cloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        // 本機快取有 deal_deleted，但雲端沒有（模擬 404）
        vault.saveDeal(makeDeal("deal_deleted", "已不存在的商機"))

        assertNotNull(deals.assignExisting("draft_a", "deal_deleted"))
        clock.now += 4_000
        runBlocking { sender.drain() }

        // 雲端回 404 後，本機應該回到正確狀態（非 CONFIRMED 指向不存在的 deal_deleted），且不留卡死的 REJECTED 列。
        val after = vault.draft("draft_a")
        assertNotEquals(
            "deal_deleted",
            after.dealId,
            "雲端已回 404 拒絕，本機草稿仍停在已歸到 deal_deleted（status=${after.assignmentStatus}, mutations=${vault.legacyWrites()}）",
        )
        assertTrue(vault.legacyWrites().isEmpty(), "不應留下無人能清的 REJECTED 列：${vault.legacyWrites()}")
    }

    @Test
    fun `REPRO_2_雲端回 HTTP 409 或衝突補拉暫時失敗時草稿不該永久卡死`() {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val baseCloud = DealFakeCloud()
        var failGetDraftOnce = true
        val flakyGetDraftCloud = object : CloudApi by baseCloud {
            override suspend fun getDraft(draftId: String): Draft {
                if (failGetDraftOnce) {
                    failGetDraftOnce = false
                    throw ApiException.network(IOException("transient timeout on getDraft"))
                }
                return baseCloud.getDraft(draftId)
            }
        }
        val deals = DealCoordinator(vault, flakyGetDraftCloud, clock, { taipei })
        val editor = DraftEditor(vault, flakyGetDraftCloud, clock, schedule = {})

        val draftA = dealLabelDraft(
            "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draftA)
        baseCloud.seedDraft(draftA)
        vault.saveDeal(makeDeal("deal_a", "五店擴點"))
        baseCloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        vault.saveDeal(makeDeal("deal_c", "第四季回顧"))
        baseCloud.seedDeal(makeDeal("deal_c", "第四季回顧"))

        // 另一台先改到 deal_c
        baseCloud.advanceAssignmentExternally("draft_a", "deal_c", "第四季回顧")
        val id = requireNotNull(deals.confirm("draft_a")) { "確認要收下" }

        // 四秒後送出：雲端回衝突，衝突當下那一次補拉又剛好逾時。
        clock.now += 4_000
        val flush = runBlocking { deals.flushOnlineAssignments() }
        assertEquals(setOf("draft_a"), flush.refreshDraftIds, "衝突要回去對一次雲端")
        assertEquals(
            MutationRejection.VERSION_CONFLICT,
            deals.onlineAssignmentById(id)?.rejection,
            "停在原地等重試，不是安靜換一張卡",
        )
        assertTrue(vault.legacyWrites().isEmpty(), "連網動作不進佇列：${vault.legacyWrites()}")

        // 網路恢復後再補拉一次：換到雲端那一版；放棄這一筆之後卡片回到可以再按。
        runBlocking { editor.refresh("draft_a") }
        assertEquals("deal_c", vault.draft("draft_a").dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, vault.draft("draft_a").assignmentStatus)
        assertNotNull(deals.dismissOnlineAssignment(id), "補拉過後這一筆還收得掉")
        assertTrue(deals.assignmentAvailability("draft_a", onlineNow = true).pick, "不會被永久擋住")
    }

    @Test
    fun `REPRO_2b_雲端回 HTTP 409 conflict 時草稿永久被阻擋且停在錯誤的已歸到狀態`() {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val baseCloud = DealFakeCloud()
        var return409Once = true
        val conflict409Cloud = object : CloudApi by baseCloud {
            override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult {
                if (return409Once) {
                    return409Once = false
                    throw ApiException("conflict", 409, "這個 client_mutation_id 已用於其他操作")
                }
                return baseCloud.assignDraft(draftId, bodyJson)
            }
        }
        val deals = DealCoordinator(vault, conflict409Cloud, clock, { taipei })
        val sender = LegacyWriteDrain(
            vault = vault,
            api = conflict409Cloud,
            clock = clock,
            onDealReceipt = { m, r -> deals.applyReceipt(m, r) },
            onDealConflict = { m, r -> deals.onConflict(m, r) },
            onDealRejected = { m, r -> deals.onRejected(m, r) },
        )

        val draftA = dealLabelDraft(
            "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draftA)
        baseCloud.seedDraft(draftA)
        vault.saveDeal(makeDeal("deal_a", "五店擴點"))
        vault.saveDeal(makeDeal("deal_b", "品牌官網改版"))
        baseCloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        baseCloud.seedDeal(makeDeal("deal_b", "品牌官網改版"))

        assertNotNull(deals.assignExisting("draft_a", "deal_b"))
        clock.now += 4_000
        runBlocking { sender.drain() }

        // 雲端回 409 拒絕後，本機不應停在 CONFIRMED(deal_b)，更不應留下永久阻擋整份草稿的 REJECTED(conflict) 列。
        assertNotEquals("deal_b", vault.draft("draft_a").dealId, "HTTP 409 後仍停在錯誤樂觀案 deal_b")
        assertTrue(vault.legacyWrites().isEmpty(), "HTTP 409 留下永久阻擋的 REJECTED(conflict) 列：${vault.legacyWrites()}")
    }

    @Test
    fun `REPRO_3_背景 DraftEditor refresh 在途時使用者歸案不可被舊雲端回應覆蓋`() = runBlocking {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val baseCloud = DealFakeCloud()
        val getStarted = CompletableDeferred<Unit>()
        val releaseGet = CompletableDeferred<Unit>()
        val slowCloud = object : CloudApi by baseCloud {
            override suspend fun getDraft(draftId: String): Draft {
                val snapshot = baseCloud.getDraft(draftId)
                getStarted.complete(Unit)
                releaseGet.await()
                return snapshot
            }
        }
        val deals = DealCoordinator(vault, slowCloud, clock, { taipei })
        val editor = DraftEditor(vault, slowCloud, clock, schedule = {})

        val draftA = dealLabelDraft(
            "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draftA)
        baseCloud.seedDraft(draftA)
        vault.saveDeal(makeDeal("deal_a", "五店擴點"))
        vault.saveDeal(makeDeal("deal_b", "品牌官網改版"))
        baseCloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        baseCloud.seedDeal(makeDeal("deal_b", "品牌官網改版"))

        // 背景 refresh 開始打 GET /v1/drafts/draft_a
        val refreshJob = async { editor.refresh("draft_a") }
        getStarted.await()

        // 網路在途期間，使用者把 draft_a 改選到 deal_b（連網入口：本機資料還沒動，動作已經排好了）
        val id = requireNotNull(deals.assignExisting("draft_a", "deal_b")) { "改選要收下" }
        assertEquals(id, deals.onlineAssignment("draft_a")?.clientMutationId, "使用者按的就是這一筆")
        assertEquals("deal_b", deals.onlineAssignment("draft_a")?.targetDealId, "動作指向使用者選的那一案")
        assertEquals("deal_a", vault.draft("draft_a").dealId, "連網模型不先寫本機草稿")

        // 放行舊的 GET 回應
        releaseGet.complete(Unit)
        refreshJob.await()

        // 舊的雲端回應不可以把使用者剛做的改選收掉，也不可以蓋掉它的目標。
        assertEquals(id, deals.onlineAssignment("draft_a")?.clientMutationId, "背景 refresh 收掉了使用者的改選")
        assertEquals("deal_b", deals.onlineAssignment("draft_a")?.targetDealId)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            vault.draft("draft_a").assignmentStatus,
            "舊回應只換已確認內容，不動使用者剛按的那一筆",
        )

        // 四秒後送出：使用者最後做的選擇才是結果。
        clock.now += 4_000
        val flush = runBlocking { deals.flushOnlineAssignments() }
        assertEquals(1, flush.applied.size)
        assertEquals("deal_b", baseCloud.serverDrafts["draft_a"]!!.dealId)
        assertEquals("deal_b", vault.draft("draft_a").dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, vault.draft("draft_a").assignmentStatus)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `REPRO_5_離線開新案四秒內復原上線不該在雲端建出幽靈新案`() {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val cloud = DealFakeCloud()
        val deals = DealCoordinator(vault, cloud, clock, { taipei })
        val sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onDealReceipt = { m, r -> deals.applyReceipt(m, r) },
            onDealConflict = { m, r -> deals.onConflict(m, r) },
        )

        vault.saveDeal(makeDeal("deal_a", "五店擴點"))
        cloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        val draftA = dealLabelDraft(
            "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draftA)
        cloud.seedDraft(draftA)

        // 離線開新案，1 秒內按復原
        cloud.offline = true
        val cm1 = deals.createNew("draft_a", "誤開的新案")!!
        clock.now += 1_000
        assertTrue(deals.undoAssignment(cm1))

        // 上線送出
        cloud.offline = false
        runBlocking { sender.drain() }

        assertTrue(
            cloud.serverDeals.values.none { it.shortName == "誤開的新案" },
            "四秒內復原尚未送出的新增商機，上線後竟然在雲端建出幽靈案：${cloud.serverDeals.values.map { it.shortName }}",
        )
        assertEquals("deal_a", vault.draft("draft_a").dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, vault.draft("draft_a").assignmentStatus)
        assertTrue(vault.pendingDealIds().isEmpty(), "復原後仍留下 local_ 暫存案")
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `REPRO_7_雲端 400 拒絕後草稿回到未歸案，本機不留暫存案與挑選記號`() {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val baseCloud = DealFakeCloud()
        var rejectOnce = true
        val cloud = object : CloudApi by baseCloud {
            override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult {
                if (rejectOnce) {
                    rejectOnce = false
                    throw ApiException("bad_request", 400, "名稱不符合規則")
                }
                return baseCloud.assignDraft(draftId, bodyJson)
            }

            override suspend fun getDraft(draftId: String): Draft {
                throw ApiException.network(IOException("getDraft offline"))
            }
        }
        val deals = DealCoordinator(vault, cloud, clock, { taipei })
        val unassigned = dealLabelDraft(
            "draft_u", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            suggestedShortName = "通路聯名",
            brandId = "brand_shanwu",
            brandDisplayName = "未命名品牌",
        )
        vault.saveDraft(unassigned)
        baseCloud.seedDraft(unassigned)

        val id = requireNotNull(deals.createNew("draft_u", "通路聯名")) { "新增商機要收下" }
        // 連網入口不先建本機暫存案，也不留「挑選過的案子」記號：送的當下才問雲端要 id。
        assertTrue(vault.pendingDealIds().isEmpty(), "連網模型不建 local_ 暫存案：${vault.pendingDealIds()}")
        assertTrue(vault.allDeals().none { it.shortName == "通路聯名" })
        assertTrue(
            vault.settings().keys.none { it.startsWith("deal_undo:") || it.startsWith("deal_after_status:") },
        )
        clock.now += 4_000
        runBlocking { deals.flushOnlineAssignments() }

        val after = vault.draft("draft_u")
        assertEquals("", after.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, after.assignmentStatus)
        assertEquals("", after.dealShortName)
        assertEquals(OnlineActionPhase.FAILED, deals.onlineAssignmentById(id)?.phase, "停在原地等使用者決定")
        assertTrue(vault.pendingDealIds().isEmpty(), "拒絕後仍留下 local_ 暫存案：${vault.pendingDealIds()}")
        assertTrue(vault.allDeals().none { it.dealId.startsWith("local_") || it.shortName == "通路聯名" })
        assertNull(vault.setting("deal_last:draft_u"), "拒絕後仍留下挑選記號")
        assertTrue(vault.legacyWrites().isEmpty(), "拒絕後留下卡死列：${vault.legacyWrites()}")
        assertTrue(vault.settings().keys.none { it.startsWith("deal_undo:") || it.startsWith("deal_after_status:") })

        // 放棄這一筆之後，這張卡回到可以再開一次新案。
        assertNotNull(deals.dismissOnlineAssignment(id))
        assertTrue(deals.assignmentAvailability("draft_u", onlineNow = true).create, "不會被永久擋住")
    }

    @Test
    fun `REPRO_6_Vault_saveDeal 不可丟失雲端回傳的 brandDisplayName`() {
        val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
        val vault = Vault(testDatabase(), clock, { taipei })
        val cloud = DealFakeCloud()
        cloud.seedDeal(makeDeal("deal_sw_1", "通路聯名", brandId = "brand_shanwu", brandDisplayName = "山霧設計"))

        val deals = DealCoordinator(vault, cloud, clock, { taipei })
        runBlocking { assertTrue(deals.refreshDeals("brand_shanwu")) }

        assertEquals(
            "山霧設計",
            vault.deal("deal_sw_1")?.brandDisplayName,
            "Vault.saveDeal 丟棄了 Deal.brandDisplayName",
        )
        val page = DealProjection.brandPage(vault, "brand_shanwu", clock.nowMs(), taipei)
        assertEquals("山霧設計", page.brandDisplayName, "快照還沒回來時品牌頁遺失了雲端品牌名稱")
    }
}
