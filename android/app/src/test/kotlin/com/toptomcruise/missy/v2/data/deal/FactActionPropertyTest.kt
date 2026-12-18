package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSource
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.laterUntilOrNull
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #58：事實動作的參考模型（[ReferenceCloud]）與本機之間的性質。
 *
 * 隨機序列把使用者會做的事都排進去：按改成已確認、按稍後、4 秒內復原、送出、
 * 斷線重試（同一個 client_mutation_id）、放棄、另一支手機先改了同一筆、
 * 舊回執晚到又寫回本機。每一步都驗：
 *
 * 1. 同一筆修改只生效一次：雲端真的套用的 id 不重複（回應遺失後重送也一樣）。
 * 2. 過時的結果不蓋掉新版：雲端版號只往上、已確認不會變回希望；本機版號不倒退、
 *    永遠不領先雲端，晚到的舊回執（版號較小）寫不進本機。
 * 3. 有動作在路上時卡片不亮。
 *
 * 固定 seed，紅燈可重現。雲端語意只寫在 [ReferenceCloud] 一處，測試端不另外複製。
 */
class FactActionPropertyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val vault = testVault(clock, taipei)
    private val cloud = ReferenceCloud()
    private var seq = 0

    private val brandId = "brand_oracle"

    @Property(tries = 60, seed = "20261220")
    fun `事實動作序列_同一個修改只生效一次而且過時的結果不會蓋掉新版`(
        @ForAll @Size(max = 14) steps: List<@IntRange(min = 0, max = 8) Integer>,
    ) {
        val n = seq++
        val factId = "bfact_oracle_$n"
        cloud.resetFacts()
        seedLocalAndCloud(factId)

        val deals = DealCoordinator(
            vault = vault,
            api = cloud,
            clock = clock,
            zone = { taipei },
            scheduleFlush = {},
            ids = ClientIds { "cm_factoracle_${n}_${++seq}" },
            onNotice = {},
        )
        var pendingId: String? = null
        var lastLocalRevision = 0L

        fun local(): BrandFact = deals.localFact(factId) ?: error("本機沒有這一筆事實")
        fun server(): BrandFact = cloud.factProtos[factId] ?: error("雲端沒有這一筆事實")

        for (code in steps) {
            when (code) {
                0 -> pendingId = deals.startOnlineFactAction(factId, FactActionKind.PROMOTE, onlineNow = true)
                1 -> pendingId = deals.startOnlineFactAction(
                    factId = factId,
                    kind = FactActionKind.SNOOZE,
                    laterUntilMs = clock.now + 60 * 60 * 1000L,
                    onlineNow = true,
                )
                2 -> {
                    pendingId?.let { deals.undoOnlineFactAction(it) }
                    pendingId = null
                }
                3 -> {
                    clock.now += UndoWindow.WINDOW_MS + 1
                    runBlocking { deals.flushOnlineFactActions() }
                }
                4 -> pendingId?.let { runBlocking { deals.retryOnlineFactAction(it) } }
                5 -> {
                    pendingId?.let { deals.discardOnlineFactAction(it) }
                    pendingId = null
                }
                // 另一支手機先改了同一筆（或已確認後再按一次，雲端什麼都不改）。
                6 -> cloud.advanceFactExternally(otherDeviceChange(server()))
                // 回應先弄丟：雲端已套用，這一台只看到斷線。
                7 -> cloud.loseNextFactResponse = true
                // 舊回執晚到：把最早那一版事實再寫回本機（版號較小,不能蓋掉新版）。
                8 -> cloud.factTransitions.firstOrNull()?.let { vault.saveBrandFactEverywhere(it) }
            }

            val localFact = local()
            val serverFact = server()

            // 2. 過時的結果不蓋掉新版。
            assertTrue(
                localFact.revision >= lastLocalRevision,
                "本機版號倒退了：${lastLocalRevision} → ${localFact.revision}（步驟 $code）",
            )
            lastLocalRevision = localFact.revision
            assertTrue(
                localFact.revision <= serverFact.revision,
                "本機版號 ${localFact.revision} 領先雲端 ${serverFact.revision}（步驟 $code）",
            )
            if (cloud.effectiveState(localFact) == BrandFactState.BRAND_FACT_STATE_CONFIRMED) {
                assertEquals(
                    BrandFactState.BRAND_FACT_STATE_CONFIRMED,
                    cloud.effectiveState(serverFact),
                    "本機顯示已確認、雲端還是希望（步驟 $code）",
                )
            }
            assertEquals(
                cloud.appliedFactIds.distinct().size,
                cloud.appliedFactIds.size,
                "同一個 client_mutation_id 被套用兩次（步驟 $code）",
            )
            for (index in 1 until cloud.factTransitions.size) {
                val before = cloud.factTransitions[index - 1]
                val after = cloud.factTransitions[index]
                assertTrue(
                    after.revision > before.revision,
                    "雲端版號沒有往上：${before.revision} → ${after.revision}（步驟 $code）",
                )
                if (cloud.effectiveState(before) == BrandFactState.BRAND_FACT_STATE_CONFIRMED) {
                    assertEquals(
                        BrandFactState.BRAND_FACT_STATE_CONFIRMED,
                        cloud.effectiveState(after),
                        "雲端把已確認改回希望（步驟 $code）",
                    )
                }
            }

            // 3. 有動作在路上時卡片不亮。
            if (deals.onlineFactAction(factId) != null) {
                val availability = deals.factAvailability(factId, onlineNow = true)
                assertFalse(availability.promote || availability.snooze, "有動作在路上還亮著（步驟 $code）")
            }
        }

        // 收尾：把到期與等重試的送完、放棄還停住的，再驗一次同一組性質。
        repeat(2) {
            clock.now += UndoWindow.WINDOW_MS + 1
            runBlocking { deals.flushOnlineFactActions() }
        }
        deals.onlineFactAction(factId)?.let { deals.discardOnlineFactAction(it.clientMutationId) }
        assertEquals(
            cloud.appliedFactIds.distinct().size,
            cloud.appliedFactIds.size,
            "收尾後同一個 id 被套用兩次",
        )
        val localFact = local()
        val serverFact = server()
        assertTrue(localFact.revision <= serverFact.revision, "收尾後本機版號領先雲端")
        assertTrue(
            localFact.revision < serverFact.revision ||
                cloud.effectiveState(localFact) == cloud.effectiveState(serverFact),
            "沒有動作在路上，本機與雲端同版卻不同層級",
        )
        // 雲端的最後一版只能有一次：真的改動次數＝每一版各一次。
        assertEquals(
            cloud.factTransitions.map { it.revision }.distinct().size,
            cloud.factTransitions.size,
            "同一版被套用兩次",
        )
    }

    @Property(tries = 40, seed = "20261221")
    fun `重播舊回執不會把已確認的事實改回希望`(
        @ForAll @IntRange(min = 0, max = 3) staleCode: Int,
    ) {
        val n = seq++
        val factId = "bfact_replay_$n"
        cloud.resetFacts()
        seedLocalAndCloud(factId)
        val deals = coordinator(factId, n)

        // 先把這一筆改成已確認（雲端版號 2、本機也寫回 2）。
        deals.startOnlineFactAction(factId, FactActionKind.PROMOTE, onlineNow = true)
        clock.now += UndoWindow.WINDOW_MS + 1
        runBlocking { deals.flushOnlineFactActions() }
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, cloud.effectiveState(server(factId)))
        assertEquals(2L, deals.localFact(factId)!!.revision)

        // 晚到的舊回執：版號 1、還是希望（或稍後時間不同）。
        val stale = listOf(
            seedFact(factId),
            seedFact(factId).toBuilder().setLaterUntil(timestampFromEpochMillis(clock.now + 99_000)).build(),
            seedFact(factId).toBuilder().setText("舊文字").build(),
            seedFact(factId).toBuilder().setState(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE).setRevision(1).build(),
        )[staleCode]
        vault.saveBrandFactEverywhere(stale)

        val local = deals.localFact(factId)!!
        assertEquals(2L, local.revision, "舊回執不能蓋掉新版")
        assertEquals(BrandFactState.BRAND_FACT_STATE_CONFIRMED, cloud.effectiveState(local))
        assertEquals("客戶希望五店", local.text)
        assertNull(local.laterUntilOrNull?.toEpochMs())
    }

    // ---------------------------------------------------------------- 駕駛

    private fun coordinator(factId: String, n: Int) = DealCoordinator(
        vault = vault,
        api = cloud,
        clock = clock,
        zone = { taipei },
        scheduleFlush = {},
        ids = ClientIds { "cm_factreplay_${n}_${++seq}" },
        onNotice = {},
    )

    /** 另一支手機的改動：還是希望就往前推一版（已確認後再按不會改任何東西）。 */
    private fun otherDeviceChange(server: BrandFact): BrandFact {
        if (cloud.effectiveState(server) == BrandFactState.BRAND_FACT_STATE_CONFIRMED) return server
        return if (server.revision % 2 == 0L) {
            server.toBuilder().setRevision(server.revision + 1).build()
        } else {
            server.toBuilder()
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setConfirmedAt(timestampFromEpochMillis(cloud.factConfirmedAtMs))
                .setRevision(server.revision + 1)
                .clearLaterUntil()
                .build()
        }
    }

    private fun server(factId: String): BrandFact = cloud.factProtos[factId] ?: error("雲端沒有這一筆事實")

    private fun seedFact(factId: String): BrandFact =
        BrandFact.newBuilder()
            .setWorkspaceId("ws_test")
            .setBrandId(brandId)
            .setBrandFactId(factId)
            .setDealId(dealIdOf(factId))
            .setText("客戶希望五店")
            .setCreatedAt(timestampFromEpochMillis(1))
            .setState(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE)
            .setRevision(1)
            .setSource(
                BrandFactSource.newBuilder()
                    .setKind(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING)
                    .setDraftId("draft_oracle")
                    .setQuote("先開五店，六月再看第六家")
                    .setStartMs(12_000)
                    .setOccurredAt(timestampFromEpochMillis(1)),
            )
            .build()

    private fun dealIdOf(factId: String): String = "deal_$factId"

    private fun seedLocalAndCloud(factId: String) {
        val fact = seedFact(factId)
        cloud.seedFact(fact)
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealIdOf(factId))
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId("ws_test")
                .setDeal(deal)
                .addFacts(fact)
                .addDraftIds("draft_oracle")
                .build(),
        )
    }
}
