package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import java.time.ZoneId
import java.util.UUID

/**
 * 歸案與案子快取的唯一資料入口。
 *
 * 確認、改選、開新案與復原都走同一個 AssignDraft 佇列列（MutationKind.DRAFT_ASSIGN）：
 * 先在同一個本機交易寫歸屬、草稿版號與佇列，立刻可看；送出、重試、離線與冪等沿用 MutationSender。
 * 4 秒復原送反向的 AssignDraft（contract/deal.proto），不是把已送出的列從雲端抽掉。
 */
class DealCoordinator(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val scheduleFlush: (Long) -> Unit = {},
    private val ids: ClientIds = ClientIds.Uuid,
    private val onNotice: (String) -> Unit = {},
) {
    // ---------------------------------------------------------------- 讀取

    fun snoozeUntilMs(draftId: String): Long? =
        vault.setting(snoozeKey(draftId))?.toLongOrNull()?.takeIf { it > clock.nowMs() }

    fun snooze(draftId: String) {
        vault.setSetting(snoozeKey(draftId), HomeDraftRules.snoozeUntilMs(clock.nowMs(), zone()).toString())
    }

    fun unsnooze(draftId: String) {
        vault.clearSetting(snoozeKey(draftId))
    }

    fun latestBrandId(): String? {
        val latestDraft = vault.latestDraft()?.draft_id
        if (latestDraft != null) {
            vault.draftDeal(latestDraft)?.brand_id?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return vault.allDealRows().firstOrNull()?.brand_id?.takeIf { it.isNotBlank() }
    }

    // ---------------------------------------------------------------- 寫入：確認／改選／開新案

    fun confirm(draftId: String): String? {
        val current = vault.draftDeal(draftId) ?: return null
        if (current.assignment_status != DealAssignmentStatus.SUGGESTED.name) return null
        if (current.deal_id.isBlank()) return null
        return assignExisting(draftId, current.deal_id)
    }

    fun assignExisting(draftId: String, dealId: String): String? {
        if (dealId.isBlank()) return null
        val deal = vault.dealRow(dealId) ?: return null
        val current = vault.draftDeal(draftId)
        val brandId = current?.brand_id?.takeIf { it.isNotBlank() } ?: vault.brandIdOfDraft(draftId)
        if (brandId.isNotEmpty() && deal.brand_id.isNotBlank() && deal.brand_id != brandId) return null
        val id = enqueue(
            draftId = draftId,
            body = AssignDraftBody(AssignDraftBody.TARGET_EXISTING, dealId = dealId),
            targetDealId = deal.deal_id,
            targetShortName = deal.short_name,
            targetBrandId = deal.brand_id.ifBlank { brandId },
            resultStatus = DealAssignmentStatus.CONFIRMED,
            savePendingDeal = false,
        )
        if (id != null) scheduleFlush(0)
        return id
    }

    fun createNew(draftId: String, rawShortName: String): String? {
        val shortName = rawShortName.trim()
        if (shortName.isEmpty()) return null
        if (shortName.codePointCount(0, shortName.length) > MAX_SHORT_NAME_CHARS) return null
        if (shortName.any { it.code < 0x20 || it.code == 0x7f }) return null
        val draft = vault.draftRow(draftId) ?: return null
        val current = vault.draftDeal(draftId)
        val brandId = current?.brand_id?.takeIf { it.isNotBlank() } ?: vault.brandIdOfDraft(draftId)
        val localId = "local_" + UUID.randomUUID().toString().replace("-", "")
        val id = enqueue(
            draftId = draftId,
            body = AssignDraftBody(AssignDraftBody.TARGET_NEW, brandId = brandId, shortName = shortName),
            targetDealId = localId,
            targetShortName = shortName,
            targetBrandId = brandId,
            resultStatus = DealAssignmentStatus.CONFIRMED,
            savePendingDeal = true,
            workspaceIdFallback = draft.workspace_id,
        )
        if (id != null) scheduleFlush(0)
        return id
    }

    private fun enqueue(
        draftId: String,
        body: AssignDraftBody,
        targetDealId: String,
        targetShortName: String,
        targetBrandId: String,
        resultStatus: DealAssignmentStatus,
        savePendingDeal: Boolean,
        workspaceIdFallback: String = "",
    ): String? {
        return vault.transactionResult {
            val draft = vault.draftRow(draftId) ?: return@transactionResult null
            val current = vault.draftDeal(draftId)
            val workspaceId = current?.workspace_id?.takeIf { it.isNotBlank() }
                ?: draft.workspace_id.ifBlank { workspaceIdFallback }
            val brandId = current?.brand_id?.takeIf { it.isNotBlank() } ?: vault.brandIdOfDraft(draftId)
            val statusBefore = statusOf(current?.assignment_status)
            val dealIdBefore = current?.deal_id.orEmpty()
            val pendingRows = vault.mutationsForSyncEntity(draftId).filter {
                it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            // 連點防護：同一目標已經在佇列等待，或已經就是目前這一案，就不再排第二筆。
            val lastBody = pendingRows.lastOrNull()?.let { AssignDraftBody.parse(it.bodyJson) }
            val samePending = lastBody != null && when {
                body.isExisting -> lastBody.isExisting && lastBody.dealId == body.dealId
                else -> lastBody.isNew && lastBody.brandId == body.brandId && lastBody.shortName == body.shortName
            }
            if (samePending) return@transactionResult null
            if (pendingRows.isEmpty()) {
                if (body.isExisting && statusBefore == DealAssignmentStatus.CONFIRMED && dealIdBefore == targetDealId) {
                    return@transactionResult null
                }
                if (body.isNew && statusBefore == DealAssignmentStatus.CONFIRMED &&
                    current?.deal_short_name == targetShortName && targetShortName.isNotBlank()
                ) {
                    return@transactionResult null
                }
            }
            val now = clock.nowMs()
            val clientId = ids.nextClientMutationId()
            val before = AssignmentState(
                dealId = dealIdBefore,
                brandId = brandId,
                shortName = current?.deal_short_name.orEmpty(),
                status = statusBefore,
                revision = draft.revision,
            )
            if (savePendingDeal) {
                vault.saveDealRow(
                    dealId = targetDealId,
                    workspaceId = workspaceId,
                    brandId = targetBrandId.ifBlank { brandId },
                    shortName = targetShortName,
                    revision = 0,
                    createdAtMs = now,
                    updatedAtMs = now,
                    pending = true,
                )
            }
            vault.insertMutation(
                PendingMutation(
                    clientMutationId = clientId,
                    entityId = draftId,
                    kind = MutationKind.DRAFT_ASSIGN,
                    field = "deal_id",
                    baseRevision = before.revision,
                    bodyJson = AssignDraftBody.write(workspaceId, clientId, draftId, before.revision, body),
                    notBefore = now,
                    status = MutationStatus.PENDING,
                    attempts = 0,
                    lastError = null,
                    preImageJson = before.toJson(),
                    createdAt = now,
                ),
            )
            val source = current?.assignment_source?.let { raw ->
                runCatching { DealAssignmentSource.valueOf(raw) }.getOrDefault(DealAssignmentSource.UNSPECIFIED)
            } ?: DealAssignmentSource.UNSPECIFIED
            vault.saveDraftDealFields(
                draftId = draftId,
                workspaceId = workspaceId,
                brandId = brandId,
                fields = DraftDealFields(
                    dealId = targetDealId,
                    assignmentStatus = resultStatus,
                    assignmentSource = source,
                    suggestedDealShortName = current?.suggested_short_name.orEmpty(),
                    dealShortName = targetShortName,
                ),
            )
            vault.updateDraftRevision(draftId, draft.revision + 1)
            vault.setSetting("deal_after_status:$clientId", resultStatus.name)
            val event = DealLastEvent(
                clientMutationId = clientId,
                fromDealId = before.dealId,
                fromShortName = before.shortName,
                fromStatus = before.status,
                toDealId = targetDealId,
                toShortName = targetShortName,
                createdAtMs = now,
                draftId = draftId,
            )
            vault.setSetting("deal_last:$draftId", event.toJson())
            vault.setSetting("deal_undo:$clientId", event.toJson())
            clientId
        }
    }

    // ---------------------------------------------------------------- 4 秒復原

    fun undoAssignment(clientMutationId: String): Boolean {
        val row = vault.mutation(clientMutationId)
        if (row != null && row.kind != MutationKind.DRAFT_ASSIGN) return false
        val event = DealLastEvent.parse(vault.setting("deal_undo:$clientMutationId")) ?: return false
        if (clock.nowMs() - event.createdAtMs > UndoWindow.WINDOW_MS) return false
        if (event.fromDealId.isBlank()) return false
        val draftId = event.draftId.ifBlank { row?.entityId.orEmpty() }
        if (draftId.isBlank()) return false
        val target = vault.dealRow(event.fromDealId) ?: return false
        val current = vault.draftDeal(draftId) ?: return false
        val pending = vault.mutationsForSyncEntity(draftId).filter {
            it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
        }
        if (current.deal_id == event.fromDealId && pending.isEmpty() && row == null) return false
        val id = enqueue(
            draftId = draftId,
            body = AssignDraftBody(AssignDraftBody.TARGET_EXISTING, dealId = event.fromDealId),
            targetDealId = event.fromDealId,
            targetShortName = event.fromShortName.ifBlank { target.short_name },
            targetBrandId = target.brand_id,
            resultStatus = event.fromStatus,
            savePendingDeal = false,
        )
        if (id != null) {
            // 復原回到原案：不顯示「原本猜的案子」那張卡。
            vault.clearSetting("deal_last:$draftId")
            scheduleFlush(0)
        }
        return id != null
    }

    // ---------------------------------------------------------------- 回執與衝突

    /** 送出成功：刪列、更新案子快取與草稿版號；後面的歸案列 preimage 一起前進。 */
    fun applyReceipt(mutation: PendingMutation, result: DealMutationResultWire) {
        val draftId = mutation.entityId
        vault.transaction {
            val receipt = result.receipt
            val body = AssignDraftBody.parse(mutation.bodyJson)
            val remaining = vault.mutationsForSyncEntity(draftId).filter {
                it.clientMutationId != mutation.clientMutationId &&
                    it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            val current = vault.draftDeal(draftId)
            val workspaceId = current?.workspace_id?.takeIf { it.isNotBlank() }
                ?: vault.draftRow(draftId)?.workspace_id.orEmpty()
            val desired = vault.setting("deal_after_status:${mutation.clientMutationId}")
                ?.let { raw -> runCatching { DealAssignmentStatus.valueOf(raw) }.getOrNull() }
                ?: DealAssignmentStatus.CONFIRMED
            vault.clearSetting("deal_after_status:${mutation.clientMutationId}")
            val returned = result.deal
            if (returned != null) {
                vault.saveDealRow(
                    dealId = returned.dealId,
                    workspaceId = returned.workspaceId.ifBlank { workspaceId },
                    brandId = returned.brandId.ifBlank { current?.brand_id.orEmpty() },
                    shortName = returned.shortName,
                    revision = returned.revision,
                    createdAtMs = returned.createdAtMs,
                    updatedAtMs = returned.updatedAtMs,
                    pending = false,
                )
                if (body?.isNew == true) {
                    // 新案回執換掉本機暫存案：同品牌同短名稱的等待中暫存列不再留著。
                    for (row in vault.dealsForBrand(returned.brandId.ifBlank { current?.brand_id.orEmpty() })) {
                        if (row.pending == 1L && row.deal_id != returned.dealId && row.short_name == returned.shortName) {
                            vault.deleteDealRow(row.deal_id)
                        }
                    }
                    if (current != null && current.deal_id.startsWith("local_") && current.deal_id != returned.dealId) {
                        vault.deleteDealRow(current.deal_id)
                    }
                }
            }
            val targetDealId = returned?.dealId ?: current?.deal_id.orEmpty()
            val targetShort = returned?.shortName ?: current?.deal_short_name.orEmpty()
            val brandId = returned?.brandId?.takeIf { it.isNotBlank() } ?: current?.brand_id.orEmpty()
            if (remaining.isEmpty() && current != null) {
                val source = runCatching { DealAssignmentSource.valueOf(current.assignment_source) }
                    .getOrDefault(DealAssignmentSource.UNSPECIFIED)
                vault.saveDraftDealFields(
                    draftId = draftId,
                    workspaceId = workspaceId,
                    brandId = brandId,
                    fields = DraftDealFields(
                        dealId = targetDealId,
                        assignmentStatus = desired,
                        assignmentSource = source,
                        suggestedDealShortName = current.suggested_short_name,
                        dealShortName = targetShort,
                    ),
                )
                // 最近一次改選的目標若是本地暫存案，換成伺服器回的新案 id。
                DealLastEvent.parse(vault.setting("deal_last:$draftId"))?.let { event ->
                    if (event.clientMutationId == mutation.clientMutationId && event.toDealId != targetDealId) {
                        vault.setSetting("deal_last:$draftId", event.copy(toDealId = targetDealId).toJson())
                    }
                }
                DealLastEvent.parse(vault.setting("deal_undo:${mutation.clientMutationId}"))?.let { event ->
                    if (event.toDealId != targetDealId) {
                        vault.setSetting("deal_undo:${mutation.clientMutationId}", event.copy(toDealId = targetDealId).toJson())
                    }
                }
            }
            vault.deleteMutation(mutation.clientMutationId)
            vault.updateDraftRevision(draftId, receipt.revision + remaining.size)
            val serverState = AssignmentState(
                dealId = targetDealId,
                brandId = brandId,
                shortName = targetShort,
                status = DealAssignmentStatus.CONFIRMED,
                revision = receipt.revision,
            ).toJson()
            for (row in remaining) vault.updateMutationPreImage(row.clientMutationId, serverState)
        }
    }

    /**
     * 雲端回衝突（另一台先改了）：以雲端為準。補拉最新草稿與歸屬，覆蓋本機，刪掉這個草稿
     * 所有等待中的歸案列，並告訴業務；補拉失敗才留在被拒狀態等下一次。
     */
    suspend fun onConflict(mutation: PendingMutation, result: DealMutationResultWire) {
        val draftId = mutation.entityId
        val draft: com.toptomcruise.missy.v2.Draft
        val fields: DraftDealFields?
        try {
            draft = api.getDraft(draftId)
            fields = api.getDraftDealFields(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        val label: String
        vault.transaction {
            val current = vault.draftDeal(draftId)
            val workspaceId = current?.workspace_id?.takeIf { it.isNotBlank() }
                ?: vault.draftRow(draftId)?.workspace_id ?: draft.workspaceId
            val brandId = current?.brand_id?.takeIf { it.isNotBlank() } ?: vault.brandIdOfDraft(draftId)
            for (row in vault.mutationsForSyncEntity(draftId)) {
                if (row.kind == MutationKind.DRAFT_ASSIGN) {
                    vault.clearSetting("deal_after_status:${row.clientMutationId}")
                    vault.deleteMutation(row.clientMutationId)
                }
            }
            if (fields != null) {
                vault.saveDraftDealFields(draftId, workspaceId, brandId, fields)
            }
            result.deal?.let { deal ->
                vault.saveDealRow(
                    dealId = deal.dealId,
                    workspaceId = deal.workspaceId.ifBlank { workspaceId },
                    brandId = deal.brandId.ifBlank { brandId },
                    shortName = deal.shortName,
                    revision = deal.revision,
                    createdAtMs = deal.createdAtMs,
                    updatedAtMs = deal.updatedAtMs,
                    pending = false,
                )
            }
            vault.updateDraftRevision(draftId, draft.revision)
            vault.clearSetting("deal_last:$draftId")
        }
        label = (fields?.dealShortName ?: result.deal?.shortName.orEmpty()).takeIf { it.isNotBlank() } ?: ""
        onNotice(
            if (label.isBlank()) {
                "這份草稿已在別台改過，已用雲端的最新內容"
            } else {
                "這份草稿已在別台改過，已用雲端最新的〈$label〉"
            },
        )
    }

    // ---------------------------------------------------------------- 案子清單與快照

    suspend fun refreshDeals(brandId: String): Boolean {
        if (brandId.isBlank()) return false
        return try {
            val deals = api.listDeals(brandId)
            vault.transaction {
                for (deal in deals) {
                    vault.saveDealRow(
                        dealId = deal.dealId,
                        workspaceId = deal.workspaceId.ifBlank { vault.draftDealOfBrand(brandId) },
                        brandId = deal.brandId.ifBlank { brandId },
                        shortName = deal.shortName,
                        revision = deal.revision,
                        createdAtMs = deal.createdAtMs,
                        updatedAtMs = deal.updatedAtMs,
                        pending = false,
                    )
                }
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ApiException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    suspend fun refreshBrand(brandId: String): Boolean {
        if (!refreshDeals(brandId)) return false
        for (deal in vault.dealsForBrand(brandId)) {
            if (deal.pending == 1L) continue
            try {
                val snapshot = api.dealSnapshot(deal.deal_id)
                vault.saveDealSnapshot(
                    dealId = deal.deal_id,
                    workspaceId = snapshot.workspaceId.ifBlank { deal.workspace_id },
                    payloadJson = snapshot.toJson().toString(),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 單一案子的快照讀不到不影響其他案子；下次進品牌頁再補。
            }
        }
        return true
    }

    private fun Vault.draftDealOfBrand(brandId: String): String =
        allDraftDeals().firstOrNull { it.brand_id == brandId }?.workspace_id.orEmpty()

    private fun statusOf(raw: String?): DealAssignmentStatus =
        raw?.let { value -> runCatching { DealAssignmentStatus.valueOf(value) }.getOrNull() }
            ?: DealAssignmentStatus.UNSPECIFIED

    private fun snoozeKey(draftId: String) = "deal_snooze:$draftId"

    companion object {
        const val MAX_SHORT_NAME_CHARS = 24
    }
}
