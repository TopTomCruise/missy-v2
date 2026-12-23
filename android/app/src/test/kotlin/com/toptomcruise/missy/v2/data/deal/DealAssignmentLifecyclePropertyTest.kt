package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.undoAssignment
import com.toptomcruise.missy.v2.data.createNew
import com.toptomcruise.missy.v2.data.confirm
import com.toptomcruise.missy.v2.data.assignExisting
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.ui.DealFakeCloud
import com.toptomcruise.missy.v2.ui.dealLabelDraft
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.ZoneId
import java.util.Random

/**
 * 性質測試：兩件草稿、固定 seed、200 個隨機交錯序列。
 * 規則：DRAFT_ASSIGN 走和其他待送修改一樣的生命週期；每一筆樂觀寫入只有一個結局。
 * 跑到佇列清空後斷言：本機歸案等於雲端、沒有送出 local_ id、沒有被復原掉的幽靈案、
 * 沒有留下 REJECTED 列；失敗時在錯誤訊息印出完整序列。
 */
class DealAssignmentLifecyclePropertyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val seed = 570057L
    private val sequenceCount = 200
    private val brandId = "brand_qinghe"
    private val brandName = "晴禾選品"
    private val dealA = "deal_a"
    private val dealB = "deal_b"
    private val dealC = "deal_c"
    private val draftA = "draft_a"
    private val draftB = "draft_b"

    @Test
    fun `隨機交錯歸案操作兩百序列_佇列清空後本機與雲端一致且無 local id 或幽靈案`() {
        val sentPerSequence = mutableListOf<Int>()
        for (sequence in 0 until sequenceCount) {
            val rng = Random(seed * 1_000_003L + sequence)
            sentPerSequence += runSequence(sequence, rng)
        }
        // 守門：這些斷言不能是空的——兩百條序列裡要有一半以上真的把歸案送出去。
        val sending = sentPerSequence.count { it > 0 }
        assertTrue(
            sending * 2 > sequenceCount,
            "兩百條序列要有一半以上真的送出歸案（實際 $sending 條），不然下面的斷言等於沒驗",
        )
    }

    /** 回傳這一條序列真的送出幾筆歸案（呼叫端拿來確認不是空跑）。 */
    private fun runSequence(sequence: Int, rng: Random): Int {
        val clock = FixedClock(1_797_206_400_000L)
        val vault = Vault(testDatabase(), clock, { taipei })
        val base = DealFakeCloud()
        val cloud = FaultyCloud(base)
        val deals = DealCoordinator(
            vault = vault,
            api = cloud,
            clock = clock,
            zone = { taipei },
            scheduleFlush = {},
            ids = ClientIds { "cm_p_${++counter}" },
            onNotice = {},
        )
        val editor = DraftEditor(vault, cloud, clock, schedule = {})

        /** 背景送出：連網歸案動作走自己的 flush，補拉跟 MissyRepository.flushOnlineAssignments 一樣。 */
        suspend fun flush() {
            deals.dueAssignmentDraftIds().forEach(editor::markRefreshNeeded)
            val result = runCatching { deals.flushOnlineAssignments() }.getOrNull() ?: return
            if (result.refreshDraftIds.isNotEmpty()) {
                result.refreshDraftIds.forEach(editor::markRefreshNeeded)
                runCatching { editor.refreshPendingDrafts() }
            }
        }

        val dealShortNames = mapOf(dealA to "五店擴點", dealB to "品牌官網改版", dealC to "第四季回顧")
        for ((id, short) in dealShortNames) {
            val deal = makeDeal(id, short)
            vault.saveDeal(deal)
            base.seedDeal(deal)
        }
        val initialDrafts = listOf(
            dealLabelDraft(
                draftA, dealA, dealShortNames.getValue(dealA), DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
                brandId = brandId, brandDisplayName = brandName,
            ),
            dealLabelDraft(
                draftB, "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                suggestedShortName = "品牌合作", brandId = brandId, brandDisplayName = brandName,
            ),
        )
        initialDrafts.forEach {
            vault.saveDraft(it)
            base.seedDraft(it)
        }
        val draftIds = listOf(draftA, draftB)
        val steps = mutableListOf<String>()

        val activeUndo = mutableMapOf<String, UndoAction>()
        val undoneNewDealNames = mutableListOf<String>()

        fun purgeExpiredUndo() {
            val expired = activeUndo.filterValues { clock.nowMs() - it.createdAt >= UndoWindow.WINDOW_MS }.keys
            activeUndo.keys.removeAll(expired)
        }

        fun recordUndo(draftId: String, id: String?, kind: String, newDealName: String? = null) {
            if (id != null) activeUndo[draftId] = UndoAction(id, clock.nowMs(), kind, newDealName)
        }

        fun pickDealId(): String = listOf(dealA, dealB, dealC)[rng.nextInt(3)]

        fun doConfirm(draftId: String): String? {
            val id = deals.confirm(draftId)
            recordUndo(draftId, id, "confirm")
            return id
        }

        fun doAssign(draftId: String, dealId: String): String? {
            val id = deals.assignExisting(draftId, dealId)
            recordUndo(draftId, id, "assign")
            return id
        }

        fun doCreateNew(draftId: String, name: String): String? {
            val id = deals.createNew(draftId, name)
            recordUndo(draftId, id, "new", name)
            return id
        }

        fun doUndo(): Boolean {
            purgeExpiredUndo()
            val candidates = activeUndo.keys.toList()
            if (candidates.isEmpty()) return false
            val draftId = candidates[rng.nextInt(candidates.size)]
            val action = activeUndo.remove(draftId) ?: return false
            val ok = deals.undoAssignment(action.id)
            if (!ok) throw AssertionError("四秒內、尚未送出的復原竟然失敗：$draftId $action")
            if (action.kind == "new" && action.newDealName != null) {
                undoneNewDealNames += action.newDealName
            }
            return ok
        }

        fun armRandomAssignFault() {
            cloud.nextAssignFault = when (rng.nextInt(7)) {
                0 -> FaultyCloud.AssignFault.NOT_FOUND
                1 -> FaultyCloud.AssignFault.CONFLICT_409
                2 -> FaultyCloud.AssignFault.TIMEOUT_BEFORE
                3 -> FaultyCloud.AssignFault.TIMEOUT_AFTER
                4 -> FaultyCloud.AssignFault.SERVER_500
                5 -> null
                else -> {
                    cloud.nextGetDraftTimeout = true
                    null
                }
            }
        }

        fun doBackgroundRefreshWithHook() {
            val draftId = draftIds[rng.nextInt(draftIds.size)]
            var hookAction: UndoAction? = null
            cloud.onGetDraftBeforeReturn = {
                if (rng.nextBoolean()) {
                    val newName = "補拉中新增商機_${steps.size}_$draftId"
                    hookAction = when (rng.nextInt(3)) {
                        0 -> deals.confirm(draftId)?.let { UndoAction(it, clock.nowMs(), "refresh_hook") }
                        1 -> deals.assignExisting(draftId, pickDealId())?.let { UndoAction(it, clock.nowMs(), "refresh_hook") }
                        else -> deals.createNew(draftId, newName)?.let {
                            UndoAction(it, clock.nowMs(), "refresh_hook", newName)
                        }
                    }
                }
            }
            runBlocking { runCatching { editor.refresh(draftId) } }
            cloud.onGetDraftBeforeReturn = null
            hookAction?.let { activeUndo[draftId] = it }
            steps += "背景補拉 $draftId（在途時使用者操作=${hookAction != null}）"
        }

        try {
            val stepCount = 14 + rng.nextInt(7)
            repeat(stepCount) { step ->
                val draftId = draftIds[rng.nextInt(draftIds.size)]
                when (rng.nextInt(12)) {
                    0, 1 -> {
                        val id = doConfirm(draftId)
                        steps += "確認 $draftId -> $id"
                    }
                    2, 3 -> {
                        val dealId = pickDealId()
                        val id = doAssign(draftId, dealId)
                        steps += "改選 $draftId 到 $dealId -> $id"
                    }
                    4 -> {
                        val name = "新案_${sequence}_${step}_$draftId"
                        val id = doCreateNew(draftId, name)
                        steps += "新增商機 $draftId「$name」-> $id"
                    }
                    5 -> {
                        val ok = doUndo()
                        steps += "復原 -> $ok"
                    }
                    6 -> {
                        base.offline = !base.offline
                        steps += "離線=${base.offline}"
                    }
                    7 -> {
                        val dealId = pickDealId()
                        base.advanceAssignmentExternally(draftId, dealId, dealShortNames.getValue(dealId))
                        steps += "雲端外部改案 $draftId 到 $dealId"
                    }
                    8, 9 -> {
                        val delta = listOf(0L, 500L, 1_000L, 3_000L, 4_000L, 5_000L)[rng.nextInt(6)]
                        clock.now += delta
                        purgeExpiredUndo()
                        if (rng.nextInt(3) == 0) armRandomAssignFault()
                        if (rng.nextBoolean()) base.offline = !base.offline
                        runBlocking { flush() }
                        steps += "時間+$delta 離線=${base.offline} fault=${cloud.nextAssignFault} getDraftTimeout=${cloud.nextGetDraftTimeout} flush"
                    }
                    10 -> doBackgroundRefreshWithHook()
                    11 -> {
                        val delta = 500L + rng.nextInt(4_000)
                        clock.now += delta
                        purgeExpiredUndo()
                        steps += "時間+$delta"
                    }
                }
            }

            // 佇列清空：雲端恢復正常，時間往前推，重送直到沒有待送列。
            base.offline = false
            cloud.nextAssignFault = null
            cloud.nextGetDraftTimeout = false
            cloud.onGetDraftBeforeReturn = null
            var drain = 0
            while (drain < 30) {
                clock.now += 5_000
                runBlocking { flush() }
                // 等復原／等重送的都送過了才收工；被拒絕的那一筆沒有入口（跟使用者要按重試一樣），不擋收尾。
                if (deals.dueAssignmentDraftIds().isEmpty()) break
                drain++
            }
            steps += "最終清空 flush 次數=$drain 還在等送出的草稿=${deals.dueAssignmentDraftIds()}"
            // 最後一次背景補拉把任何「別台在雲端改案」的本機草稿同步到雲端現況（模擬開稿時的 refresh）。
            for (id in draftIds) runBlocking { runCatching { editor.refresh(id) } }

            assertTrue(vault.legacyWrites().isEmpty(), "舊列不該再出現：${vault.legacyWrites()}")
            assertTrue(vault.legacyWrites().none { it.status == LegacyWriteStatus.REJECTED }, "留下 REJECTED 列")
            assertTrue(vault.pendingDealIds().isEmpty(), "本機留下 pending 暫存案：${vault.pendingDealIds()}")
            assertTrue(vault.allDeals().none { it.dealId.startsWith("local_") }, "本機留下 local_ 案")
            assertTrue(vault.settings().none { (key, value) -> key.startsWith("deal_last:") && value.contains("local_") }, "deal_last 留下 local_ id")

            assertTrue(
                cloud.attemptedAssignBodies.none { it.contains("local_") },
                "有送出的請求帶 local_ id：${cloud.attemptedAssignBodies.filter { it.contains("local_") }}",
            )
            assertTrue(base.assignCalls.none { it.bodyJson.contains("local_") }, "假雲端收到 local_ id")
            assertTrue(base.serverDrafts.values.none { it.dealId.startsWith("local_") }, "雲端草稿指向 local_ id")
            assertTrue(base.serverDeals.keys.none { it.startsWith("local_") }, "雲端商機有 local_ id")

            for ((id, cloudDraft) in base.serverDrafts) {
                val local = vault.draft(id)
                assertEquals(cloudDraft.dealId, local.dealId, "$id 本機 dealId 與雲端不一致")
                assertEquals(cloudDraft.assignmentStatus, local.assignmentStatus, "$id 本機 assignmentStatus 與雲端不一致")
                assertEquals(cloudDraft.dealShortName, local.dealShortName, "$id 本機 dealShortName 與雲端不一致")
            }
            assertTrue(
                undoneNewDealNames.none { name -> base.serverDeals.values.any { it.shortName == name } },
                "被復原掉的新增商機在雲端留下幽靈案：${undoneNewDealNames.filter { name -> base.serverDeals.values.any { it.shortName == name } }}",
            )
            return base.assignCalls.size
        } catch (error: Throwable) {
            val message = buildString {
                append("seed=$seed sequence=$sequence 失敗：${error.message}\n")
                append("序列步驟：\n")
                append(steps.joinToString("\n"))
            }
            println(message)
            throw AssertionError(message, error)
        }
    }

    private data class UndoAction(
        val id: String,
        val createdAt: Long,
        val kind: String,
        val newDealName: String? = null,
    )

    private var counter = 0

    private fun makeDeal(dealId: String, shortName: String): Deal = Deal.newBuilder()
        .setWorkspaceId("ws_test")
        .setDealId(dealId)
        .setBrandId(brandId)
        .setBrandDisplayName(brandName)
        .setShortName(shortName)
        .setRevision(1)
        .setCreatedAt(timestampFromEpochMillis(1))
        .setUpdatedAt(timestampFromEpochMillis(1))
        .build()

    private class FaultyCloud(val base: DealFakeCloud) : CloudApi by base {
        enum class AssignFault { NOT_FOUND, CONFLICT_409, TIMEOUT_BEFORE, TIMEOUT_AFTER, SERVER_500 }

        var nextAssignFault: AssignFault? = null
        var nextGetDraftTimeout: Boolean = false
        var onGetDraftBeforeReturn: (() -> Unit)? = null
        val attemptedAssignBodies = mutableListOf<String>()

        override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult {
            attemptedAssignBodies += bodyJson
            if (base.offline) return base.assignDraft(draftId, bodyJson)
            val fault = nextAssignFault
            nextAssignFault = null
            return when (fault) {
                AssignFault.NOT_FOUND -> throw ApiException("not_found", 404, "找不到這個商機")
                AssignFault.CONFLICT_409 -> throw ApiException("conflict", 409, "這個 client_mutation_id 已用於其他操作")
                AssignFault.TIMEOUT_BEFORE -> throw ApiException.network(IOException("timeout before commit"))
                AssignFault.SERVER_500 -> throw ApiException("internal", 500, "internal error")
                AssignFault.TIMEOUT_AFTER -> {
                    base.assignDraft(draftId, bodyJson)
                    throw ApiException.network(IOException("response lost after commit"))
                }
                null -> base.assignDraft(draftId, bodyJson)
            }
        }

        override suspend fun getDraft(draftId: String): Draft {
            if (nextGetDraftTimeout) {
                nextGetDraftTimeout = false
                throw ApiException.network(IOException("getDraft timeout"))
            }
            val snapshot = base.getDraft(draftId)
            val hook = onGetDraftBeforeReturn
            if (hook != null) {
                onGetDraftBeforeReturn = null
                hook()
            }
            return snapshot
        }
    }
}
