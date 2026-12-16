package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.BrandAssignmentResult
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.brand
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.receipt
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 通則（票 #94 退修第二條）：畫面上亮著的跨品牌「重試」按下去一定要有事做、
 * 亮著的「放棄」一定收得下；不亮就不能按了才發現沒反應。
 *
 * 隨機產生「這一筆走到哪裡」（沒按過、等復原、失敗、已送出）× 「之後有沒有更新的版號」，
 * 逐一對照投影出來的畫面（[DealProjection] 的重試圖示）與 [DealCoordinator.retryCrossBrand]、
 * [DealCoordinator.dismissCrossBrand] 的答案。固定 seed，紅燈可重現。
 */
class CrossBrandRulePropertyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val vault: Vault = testVault(clock, taipei)
    private val cloud = RuleCloud()
    private var seq = 0
    private val deals = DealCoordinator(
        vault = vault,
        api = cloud,
        clock = clock,
        zone = { taipei },
        scheduleFlush = { },
        ids = ClientIds { "cm_rule_${++seq}" },
    )

    private val brandA = "brand_rule_a"
    private val brandB = "brand_rule_b"
    private val dealB = "deal_rule_b"

    init {
        vault.saveDeal(deal("deal_rule_a", brandA, "這個品牌的案子"))
        vault.saveDeal(deal(dealB, brandB, "別的品牌的案子"))
    }

    @Property(tries = 60, seed = "20261217")
    fun `重試亮著就要收下_放棄亮著也要收得下`(
        @ForAll @IntRange(min = 0, max = 3) phaseCode: Int,
        @ForAll @IntRange(min = 0, max = 2) revisionCode: Int,
    ) {
        val draftId = "draft_rule_${seq}"
        vault.saveDraft(draft(draftId))
        cloud.reset()
        val clientMutationId = pick(draftId, phaseCode)
        // 之後有較新的改動（使用者或別台）：本機已確認版號往前。
        if (revisionCode > 0) vault.updateDraftRevision(draftId, 1L + revisionCode)

        val shown = DealProjection.draftDealUi(vault, draftId, clock.nowMs(), taipei, deals.crossBrandAction(draftId))
            ?.crossBrandRetryId
        val retry = if (clientMutationId == null) CrossBrandRetry.GONE else runBlocking {
            deals.retryCrossBrand(clientMutationId)
        }
        val discardAfterRetry = clientMutationId != null && deals.dismissCrossBrand(clientMutationId)

        assertEquals(
            (shown != null),
            retry != CrossBrandRetry.GONE,
            "畫面上的重試圖示=${shown != null}，按下去的結果=$retry" +
                "（階段=$phaseCode 版號=$revisionCode online=${cloud.fail}）",
        )
        assertEquals(
            false,
            discardAfterRetry,
            "按過重試之後不該還留著放棄：階段=$phaseCode 版號=$revisionCode 結果=$retry",
        )
        if (retry == CrossBrandRetry.STILL_FAILED) {
            assertTrue(
                shown != null,
                "重試還失敗時畫面上的重試與放棄都要留著（階段=$phaseCode 版號=$revisionCode）",
            )
        }
    }

    /** 第二個入口：失敗之後（沒按過重試）放棄一定收得下，收下之後畫面就不再亮著。 */
    @Property(tries = 40, seed = "20261218")
    fun `失敗後的放棄一定收得下且收完不再亮著`(@ForAll @IntRange(min = 0, max = 1) revisionCode: Int) {
        val draftId = "draft_discard_${seq}"
        vault.saveDraft(draft(draftId))
        cloud.reset()
        val clientMutationId = pick(draftId, phaseCode = 2)!!
        if (revisionCode > 0) vault.updateDraftRevision(draftId, 2)

        val shown = DealProjection.draftDealUi(vault, draftId, clock.nowMs(), taipei, deals.crossBrandAction(draftId))
            ?.crossBrandRetryId != null
        val dropped = deals.dismissCrossBrand(clientMutationId)
        val stillShown = DealProjection.draftDealUi(vault, draftId, clock.nowMs(), taipei, deals.crossBrandAction(draftId))
            ?.crossBrandRetryId
        assertEquals(shown, dropped, "放棄亮著卻收不下（版號=$revisionCode）")
        assertNull(stillShown, "放棄之後不能再亮著")
        assertEquals(
            CrossBrandRetry.GONE,
            runBlocking { deals.retryCrossBrand(clientMutationId) },
            "放棄之後也不能再送",
        )
    }

    /** 把這一筆帶到指定階段：0 沒按過、1 等復原、2 失敗、3 已送出。回傳它的 client_mutation_id。 */
    private fun pick(draftId: String, phaseCode: Int): String? {
        if (phaseCode == 0) return null
        val id = deals.startCrossBrand(draftId, brandB, dealB) ?: return null
        when (phaseCode) {
            1 -> clock.now += 1_000
            2 -> {
                clock.now += UndoWindow.WINDOW_MS
                cloud.fail = true
                runBlocking { deals.flushCrossBrandAssignments() }
                cloud.fail = false
                assertEquals(CrossBrandPhase.FAILED, deals.crossBrandAction(draftId)?.phase)
            }
            else -> {
                clock.now += UndoWindow.WINDOW_MS
                runBlocking { deals.flushCrossBrandAssignments() }
                assertEquals(CrossBrandPhase.APPLIED, deals.crossBrandAction(draftId)?.phase)
            }
        }
        return id
    }

    private fun deal(dealId: String, brandId: String, shortName: String): Deal = Deal.newBuilder()
        .setWorkspaceId("ws_rule")
        .setDealId(dealId)
        .setBrandId(brandId)
        .setBrandDisplayName(brandId)
        .setShortName(shortName)
        .setRevision(1)
        .setCreatedAt(timestampFromEpochMillis(1))
        .setUpdatedAt(timestampFromEpochMillis(1))
        .build()

    private fun draft(draftId: String): Draft = draft {
        workspaceId = "ws_rule"
        this.draftId = draftId
        recordingId = "rec_$draftId"
        revision = 1
        brandId = brandA
        brandDisplayName = brandA
        dealId = "deal_rule_a"
        dealShortName = "這個品牌的案子"
        assignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
    }

    /** 只有改選品牌端點有行為：失敗時回斷線，成功時版號前進；版號對不上回 CONFLICT。 */
    private inner class RuleCloud : CloudApi by FakeCloudApi() {
        var fail = false
        private val revisions = mutableMapOf<String, Long>()

        fun reset() {
            fail = false
        }

        override suspend fun assignDraftBrand(draftId: String, bodyJson: String): BrandAssignmentResult {
            if (fail) throw ApiException.network(IOException("offline"))
            val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
            val current = revisions[draftId] ?: vault.draft(draftId).revision
            if (body.mutation.baseRevision != current) {
                return BrandAssignmentResult.newBuilder()
                    .setReceipt(
                        receipt {
                            workspaceId = "ws_rule"
                            mutation = MutationRef.newBuilder()
                                .setWorkspaceId("ws_rule")
                                .setClientMutationId(body.mutation.clientMutationId)
                                .setEntityId(draftId)
                                .setBaseRevision(body.mutation.baseRevision)
                                .build()
                            status = ReceiptStatus.RECEIPT_STATUS_CONFLICT
                            revision = current
                        },
                    )
                    .build()
            }
            val next = current + 1
            revisions[draftId] = next
            return BrandAssignmentResult.newBuilder()
                .setReceipt(
                    Receipt.newBuilder()
                        .setWorkspaceId("ws_rule")
                        .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
                        .setRevision(next)
                        .build(),
                )
                .setBrand(
                    brand {
                        brandId = body.brandId
                        displayName = body.brandId
                        revision = 1
                    },
                )
                .setPreviousBrandId(brandA)
                .build()
        }
    }
}
