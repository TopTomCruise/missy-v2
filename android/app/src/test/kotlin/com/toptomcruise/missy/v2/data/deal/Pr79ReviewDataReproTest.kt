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
import com.toptomcruise.missy.v2.data.draft.MutationRoute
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

    // ---------------------------------------------------------------- 回應遺失＋App 被殺再開冪等驗證

    @Test
    fun `開新案回應遺失且 App 被殺再開後用同一 client_mutation_id 重送只建一案`() {
        Class.forName("org.sqlite.JDBC")
        val tempDir = Files.createTempDirectory("pr79-kill-").toFile()
        try {
            val dbFile = File(tempDir, "vault.db")
            val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
            val baseCloud = DealFakeCloud()
            var dropResponseOnce = true
            val flakyCloud = object : CloudApi by baseCloud {
                override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult {
                    val result = baseCloud.assignDraft(draftId, bodyJson)
                    if (dropResponseOnce) {
                        dropResponseOnce = false
                        throw ApiException.network(IOException("connection reset after server commit"))
                    }
                    return result
                }
            }

            // 第一段程序：建立草稿、開新案、送出但回應在路上遺失，接著關閉 DB 模擬 App 被殺。
            val d1 = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
            MissyDatabase.Schema.create(d1).value
            val v1 = Vault(MissyDatabase(d1), clock, { taipei })
            val draftA = dealLabelDraft(
                "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
                brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
            )
            v1.saveDraft(draftA)
            baseCloud.seedDraft(draftA)
            baseCloud.seedDeal(makeDeal("deal_a", "五店擴點"))
            v1.saveDeal(makeDeal("deal_a", "五店擴點"))

            var seq = 0
            val c1 = DealCoordinator(v1, flakyCloud, clock, { taipei }, ids = ClientIds { "cm_${++seq}" })
            val e1 = DraftEditor(v1, flakyCloud, clock, schedule = {})
            val s1 = LegacyWriteDrain(
                v1, flakyCloud, clock,
                onUnknown = { e1.onUnknown(it) },
                onDealReceipt = { m, r -> c1.applyReceipt(m, r) },
                onDealConflict = { m, r -> c1.onConflict(m, r) },
            )
            val id = c1.createNew("draft_a", "門市導入")
            assertNotNull(id)
            clock.now += 4_000
            runBlocking { s1.drain() }
            assertEquals(1, baseCloud.appliedAssignments.size, "雲端其實已套用")
            assertEquals(1, v1.legacyWrites().size, "回應遺失所以本機列還在")
            d1.close()

            // 第二段程序：重開同一個 SQLite 檔，重新 flush。
            val d2 = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
            val v2 = Vault(MissyDatabase(d2), clock, { taipei })
            val c2 = DealCoordinator(v2, flakyCloud, clock, { taipei }, ids = ClientIds { "cm_new_${++seq}" })
            val s2 = LegacyWriteDrain(
                v2, flakyCloud, clock,
                onDealReceipt = { m, r -> c2.applyReceipt(m, r) },
                onDealConflict = { m, r -> c2.onConflict(m, r) },
            )
            runBlocking { s2.drain() }

            assertEquals(2, baseCloud.assignCalls.size)
            assertEquals(baseCloud.assignCalls[0].clientMutationId, baseCloud.assignCalls[1].clientMutationId)
            assertEquals(1, baseCloud.appliedAssignments.size, "同一冪等鍵重送只生效一次")
            assertEquals(1, baseCloud.serverDeals.values.count { it.shortName == "門市導入" }, "不可建出兩筆同名新案")
            val serverNew = baseCloud.serverDeals.values.single { it.shortName == "門市導入" }
            assertEquals(serverNew.dealId, v2.draft("draft_a").dealId)
            assertTrue(v2.legacyWrites().isEmpty())
            assertTrue(v2.pendingDealIds().isEmpty())
            d2.close()
        } finally {
            tempDir.deleteRecursively()
        }
    }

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
        vault.saveDeal(makeDeal("deal_deleted", "已不存在的案子"))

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
        val sender = LegacyWriteDrain(
            vault = vault,
            api = flakyGetDraftCloud,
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
        baseCloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        vault.saveDeal(makeDeal("deal_c", "第四季回顧"))
        baseCloud.seedDeal(makeDeal("deal_c", "第四季回顧"))

        // 另一台先改到 deal_c
        baseCloud.advanceAssignmentExternally("draft_a", "deal_c", "第四季回顧")
        assertNotNull(deals.confirm("draft_a"))

        clock.now += 4_000
        // 第一次 flush：收到 200 CONFLICT，但 getDraft 暫時逾時。
        runBlocking { sender.drain() }
        // 網路恢復後再 flush：應能恢復到雲端 deal_c，不應永久被標成 REJECTED(conflict) 卡死！
        runBlocking { sender.drain() }

        assertEquals(
            "deal_c",
            vault.draft("draft_a").dealId,
            "網路恢復後草稿仍卡在舊樂觀值 ${vault.draft("draft_a").dealId}，mutations=${vault.legacyWrites()}",
        )
        assertTrue(vault.legacyWrites().isEmpty(), "衝突佇列永久卡死：${vault.legacyWrites()}")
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

        // 網路在途期間，使用者把 draft_a 改選到 deal_b
        assertNotNull(deals.assignExisting("draft_a", "deal_b"))
        assertEquals("deal_b", vault.draft("draft_a").dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED, vault.draft("draft_a").assignmentStatus)

        // 放行舊的 GET 回應
        releaseGet.complete(Unit)
        refreshJob.await()

        // 使用者剛做的樂觀歸案不可被舊的雲端回應蓋回 SUGGESTED / deal_a！
        assertEquals("deal_b", vault.draft("draft_a").dealId, "背景 refresh 覆蓋了使用者剛做的改選")
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            vault.draft("draft_a").assignmentStatus,
            "背景 refresh 把已歸到覆蓋回 SUGGESTED",
        )
    }

    @Test
    fun `REPRO_4_兩件草稿交錯_甲離線開新案後乙選到該暫存案上線不可送出 local id 造成 404`() {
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
            onDealRejected = { m, r -> deals.onRejected(m, r) },
        )

        vault.saveDeal(makeDeal("deal_a", "五店擴點"))
        cloud.seedDeal(makeDeal("deal_a", "五店擴點"))
        val draftA = dealLabelDraft(
            "draft_a", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        val draftB = dealLabelDraft(
            "draft_b", "deal_a", "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            brandId = "brand_qinghe", brandDisplayName = "晴禾選品",
        )
        vault.saveDraft(draftA)
        vault.saveDraft(draftB)
        cloud.seedDraft(draftA)
        cloud.seedDraft(draftB)

        // 離線：甲草稿開新案「新案X」
        cloud.offline = true
        assertNotNull(deals.createNew("draft_a", "新案X"))

        // 乙草稿打開改選清單：不可看到尚未拿到雲端 id 的 local_ 暫存案，直接點也必須被擋下。
        val localId = vault.pendingDealIds().single()
        val uiB = DealProjection.draftDealUi(vault, "draft_b", clock.nowMs(), taipei)!!
        assertTrue(
            uiB.choices.none { it.dealId == localId || it.dealId.startsWith("local_") },
            "改選清單露出了本機暫存案：${uiB.choices.map { it.dealId }}",
        )
        assertNull(deals.assignExisting("draft_b", localId), "local_ 暫存案不可被別的草稿選入")

        // 上線 flush：甲的新案拿到雲端 id；乙沒有送出任何 local_ id，維持原本的猜測。
        cloud.offline = false
        clock.now += 4_000
        runBlocking { sender.drain() }

        val serverNew = cloud.serverDeals.values.single { it.shortName == "新案X" }
        assertTrue(cloud.assignCalls.none { it.bodyJson.contains("local_") }, "有送出的請求帶 local_ id")
        assertEquals(serverNew.dealId, vault.draft("draft_a").dealId)
        assertEquals("deal_a", cloud.serverDrafts["draft_b"]!!.dealId)
        assertEquals("deal_a", vault.draft("draft_b").dealId)
        assertTrue(vault.legacyWrites().isEmpty(), "留下失敗列：${vault.legacyWrites()}")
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
            "四秒內復原尚未送出的開新案，上線後竟然在雲端建出幽靈案：${cloud.serverDeals.values.map { it.shortName }}",
        )
        assertEquals("deal_a", vault.draft("draft_a").dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, vault.draft("draft_a").assignmentStatus)
        assertTrue(vault.pendingDealIds().isEmpty(), "復原後仍留下 local_ 暫存案")
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `REPRO_7_雲端 400 拒絕且補拉失敗時回滾 preimage 並清掉 local 暫存案與 deal_last`() {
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
        val sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onDealReceipt = { m, r -> deals.applyReceipt(m, r) },
            onDealConflict = { m, r -> deals.onConflict(m, r) },
            onDealRejected = { m, r -> deals.onRejected(m, r) },
        )
        val unassigned = dealLabelDraft(
            "draft_u", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            suggestedShortName = "通路聯名",
            brandId = "brand_shanwu",
            brandDisplayName = "未命名品牌",
        )
        vault.saveDraft(unassigned)
        baseCloud.seedDraft(unassigned)

        assertNotNull(deals.createNew("draft_u", "通路聯名"))
        assertNotNull(vault.setting("deal_last:draft_u"))
        assertTrue(vault.pendingDealIds().isNotEmpty())
        clock.now += 4_000
        runBlocking { sender.drain() }

        val after = vault.draft("draft_u")
        assertEquals("", after.dealId)
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, after.assignmentStatus)
        assertEquals("", after.dealShortName)
        assertTrue(vault.pendingDealIds().isEmpty(), "回滾後仍留下 local_ 暫存案：${vault.pendingDealIds()}")
        assertTrue(vault.allDeals().none { it.dealId.startsWith("local_") || it.shortName == "通路聯名" })
        assertNull(vault.setting("deal_last:draft_u"), "回滾後仍留下 deal_last")
        assertTrue(vault.legacyWrites().isEmpty(), "拒絕後留下卡死列：${vault.legacyWrites()}")
        assertTrue(vault.settings().keys.none { it.startsWith("deal_undo:") || it.startsWith("deal_after_status:") })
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
