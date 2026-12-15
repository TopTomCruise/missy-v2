package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.AssignDraft
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAssignmentTarget
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import java.time.ZoneId
import java.util.UUID

/**
 * 歸案與案子快取的唯一資料入口。契約型別全部用 contract/gen/kotlin 的生成碼
 * （Deal／DealList／DealSnapshot／AssignDraft／DealMutationResult／Draft）。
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
            currentDraft(latestDraft)?.brandId?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return vault.allDeals().firstOrNull()?.brandId?.takeIf { it.isNotBlank() }
    }

    private fun currentDraft(draftId: String): Draft? = runCatching { vault.draft(draftId) }.getOrNull()

    private fun parseAssign(json: String): AssignDraft? = runCatching {
        AssignDraft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }.getOrNull()

    // ---------------------------------------------------------------- 寫入：確認／改選／開新案

    fun confirm(draftId: String): String? {
        val draft = currentDraft(draftId) ?: return null
        if (draft.assignmentStatus != DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED) return null
        if (draft.dealId.isBlank()) return null
        return assignExisting(draftId, draft.dealId)
    }

    fun assignExisting(draftId: String, dealId: String): String? {
        if (dealId.isBlank()) return null
        if (dealId.startsWith("local_")) return null
        val row = vault.dealRow(dealId) ?: return null
        if (row.pending == 1L) return null
        val deal = vault.deal(dealId) ?: return null
        val draft = currentDraft(draftId) ?: return null
        val brandId = draft.brandId
        if (brandId.isNotEmpty() && deal.brandId.isNotBlank() && deal.brandId != brandId) return null
        val id = enqueue(
            draftId = draftId,
            target = DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL,
            bodyDealId = deal.dealId,
            bodyBrandId = "",
            bodyShortName = "",
            targetDealId = deal.dealId,
            targetShortName = deal.shortName,
            targetBrandId = deal.brandId.ifBlank { brandId },
            resultStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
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
        val draft = currentDraft(draftId) ?: return null
        val brandId = draft.brandId.takeIf { it.isNotBlank() } ?: return null
        val localId = "local_" + UUID.randomUUID().toString().replace("-", "")
        val id = enqueue(
            draftId = draftId,
            target = DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL,
            bodyDealId = "",
            bodyBrandId = brandId,
            bodyShortName = shortName,
            targetDealId = localId,
            targetShortName = shortName,
            targetBrandId = brandId,
            resultStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            savePendingDeal = true,
        )
        if (id != null) scheduleFlush(0)
        return id
    }

    private fun enqueue(
        draftId: String,
        target: DraftAssignmentTarget,
        bodyDealId: String,
        bodyBrandId: String,
        bodyShortName: String,
        targetDealId: String,
        targetShortName: String,
        targetBrandId: String,
        resultStatus: DraftAssignmentStatus,
        savePendingDeal: Boolean,
    ): String? {
        return vault.transactionResult {
            val draftRow = vault.draftRow(draftId) ?: return@transactionResult null
            val draft = currentDraft(draftId) ?: return@transactionResult null
            val isNew = target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL
            val brandId = draft.brandId
            val pendingRows = vault.mutationsForSyncEntity(draftId).filter {
                it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            // 連點防護：同一目標已經在佇列等待，或已經就是目前這一案，就不再排第二筆。
            val lastBody = pendingRows.lastOrNull()?.let { parseAssign(it.bodyJson) }
            val samePending = lastBody != null && when {
                isNew -> lastBody.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL &&
                    lastBody.brandId == bodyBrandId && lastBody.shortName == bodyShortName
                else -> lastBody.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL &&
                    lastBody.dealId == bodyDealId
            }
            if (samePending) return@transactionResult null
            if (pendingRows.isEmpty()) {
                if (!isNew && draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED &&
                    draft.dealId == targetDealId
                ) {
                    return@transactionResult null
                }
                if (isNew && draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED &&
                    draft.dealShortName == targetShortName && targetShortName.isNotBlank()
                ) {
                    return@transactionResult null
                }
            }
            val now = clock.nowMs()
            val afterQueued = pendingRows.maxOfOrNull { it.notBefore } ?: 0L
            val clientId = ids.nextClientMutationId()
            val before = AssignmentState(
                dealId = draft.dealId,
                brandId = brandId,
                shortName = draft.dealShortName,
                status = draft.assignmentStatus,
                revision = draft.revision,
            )
            if (savePendingDeal) {
                val pendingDeal = Deal.newBuilder()
                    .setWorkspaceId(draft.workspaceId)
                    .setDealId(targetDealId)
                    .setBrandId(targetBrandId.ifBlank { brandId })
                    .setBrandDisplayName(draft.brandDisplayName)
                    .setShortName(targetShortName)
                    .setRevision(0)
                    .setCreatedAt(timestampFromEpochMillis(now))
                    .setUpdatedAt(timestampFromEpochMillis(now))
                    .build()
                vault.saveDeal(pendingDeal, pending = true)
            }
            val ref = MutationRef.newBuilder()
                .setWorkspaceId(draft.workspaceId.ifBlank { draftRow.workspace_id })
                .setClientMutationId(clientId)
                .setEntityId(draftId)
                .setBaseRevision(before.revision)
                .build()
            val assignment = AssignDraft.newBuilder()
                .setMutation(ref)
                .setTarget(target)
                .setDealId(bodyDealId)
                .setBrandId(bodyBrandId)
                .setShortName(bodyShortName)
                .build()
            vault.insertMutation(
                PendingMutation(
                    clientMutationId = clientId,
                    entityId = draftId,
                    kind = MutationKind.DRAFT_ASSIGN,
                    field = "deal_id",
                    baseRevision = before.revision,
                    bodyJson = ProtoJson.write(assignment),
                    notBefore = maxOf(now + UndoWindow.WINDOW_MS, afterQueued),
                    status = MutationStatus.PENDING,
                    attempts = 0,
                    lastError = null,
                    preImageJson = before.toJson(),
                    createdAt = now,
                ),
            )
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = targetDealId,
                dealShortName = targetShortName,
                assignmentStatus = resultStatus,
                assignmentSource = draft.assignmentSource,
                revision = draft.revision + 1,
            )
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
        val event = DealLastEvent.parse(vault.setting("deal_undo:$clientMutationId")) ?: return false
        val now = clock.nowMs()
        if (now - event.createdAtMs >= UndoWindow.WINDOW_MS) return false
        val row = vault.mutation(clientMutationId) ?: return false
        if (row.kind != MutationKind.DRAFT_ASSIGN) return false
        // 四秒窗內、還沒送出的那筆：同一個本機交易直接撤銷，不往雲端送。
        if (row.status != MutationStatus.PENDING || row.attempts != 0 || row.notBefore <= now) return false
        val draftId = event.draftId.ifBlank { row.entityId }
        if (draftId.isBlank()) return false
        return vault.transactionResult {
            val pending = vault.mutationsForSyncEntity(draftId).filter {
                it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            // 只有最後一筆待送歸案可以撤銷；前面那筆的成功／失敗會由後面這筆接續。
            if (pending.lastOrNull()?.clientMutationId != clientMutationId) return@transactionResult false
            val pre = AssignmentState.parse(row.preImageJson) ?: return@transactionResult false
            val draft = currentDraft(draftId) ?: return@transactionResult false
            val body = parseAssign(row.bodyJson)
            if (body?.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL) {
                val localId = event.toDealId.ifBlank { draft.dealId }
                if (localId.startsWith("local_") || vault.dealRow(localId)?.pending == 1L) {
                    vault.deleteDeal(localId)
                }
            }
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = pre.dealId,
                dealShortName = pre.shortName,
                assignmentStatus = pre.status,
                assignmentSource = draft.assignmentSource,
                revision = pre.revision,
            )
            vault.clearSetting("deal_after_status:$clientMutationId")
            vault.clearSetting("deal_undo:$clientMutationId")
            DealLastEvent.parse(vault.setting("deal_last:$draftId"))?.let { last ->
                if (last.clientMutationId == clientMutationId) vault.clearSetting("deal_last:$draftId")
            }
            vault.deleteMutation(clientMutationId)
            true
        }
    }

    // ---------------------------------------------------------------- 回執與衝突

    /** 送出成功：刪列、更新案子快取與草稿版號；後面的歸案列 preimage 一起前進。 */
    fun applyReceipt(mutation: PendingMutation, result: DealMutationResult) {
        val draftId = mutation.entityId
        vault.transaction {
            val receipt = result.receipt
            val body = parseAssign(mutation.bodyJson)
            val remaining = vault.mutationsForSyncEntity(draftId).filter {
                it.clientMutationId != mutation.clientMutationId &&
                    it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            val draft = currentDraft(draftId)
            val localEvent = DealLastEvent.parse(vault.setting("deal_undo:${mutation.clientMutationId}"))
            val desired = vault.setting("deal_after_status:${mutation.clientMutationId}")
                ?.let { raw -> runCatching { DraftAssignmentStatus.valueOf(raw) }.getOrNull() }
                ?: DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            vault.clearSetting("deal_after_status:${mutation.clientMutationId}")
            val returned = if (result.hasDeal()) result.deal else null
            if (returned != null) {
                val saved = if (returned.workspaceId.isBlank()) {
                    returned.toBuilder().setWorkspaceId(draft?.workspaceId.orEmpty()).build()
                } else {
                    returned
                }
                vault.saveDeal(saved, pending = false)
                if (body?.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL) {
                    val returnedBrand = returned.brandId.ifBlank { draft?.brandId.orEmpty() }
                    // 新案回執換掉本機暫存案：同品牌同短名稱的等待中暫存列不再留著。
                    val replacedLocalId = localEvent?.toDealId?.takeIf { it.startsWith("local_") }
                        ?: draft?.dealId?.takeIf { it.startsWith("local_") }
                    for (pendingId in vault.pendingDealIds()) {
                        val pendingDeal = vault.deal(pendingId) ?: continue
                        if (pendingId != returned.dealId && (pendingId == replacedLocalId ||
                                (pendingDeal.brandId == returnedBrand && pendingDeal.shortName == returned.shortName))
                        ) {
                            vault.deleteDeal(pendingId)
                        }
                    }
                    if (replacedLocalId != null && replacedLocalId != returned.dealId) {
                        vault.deleteDeal(replacedLocalId)
                        replaceLocalDealReferences(draftId, replacedLocalId, returned.dealId)
                    }
                }
            }
            val targetDealId = returned?.dealId ?: draft?.dealId.orEmpty()
            val targetShort = returned?.shortName ?: draft?.dealShortName.orEmpty()
            val brandId = returned?.brandId?.takeIf { it.isNotBlank() }
                ?: draft?.brandId.orEmpty()
            if (remaining.isEmpty() && draft != null) {
                vault.updateDraftDeal(
                    draftId = draftId,
                    dealId = targetDealId,
                    dealShortName = targetShort,
                    assignmentStatus = desired,
                    assignmentSource = draft.assignmentSource,
                    revision = receipt.revision,
                    brandId = returned?.brandId?.takeIf { it.isNotBlank() },
                    brandDisplayName = returned?.brandDisplayName?.takeIf { it.isNotBlank() },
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
            } else {
                vault.updateDraftRevision(draftId, receipt.revision + remaining.size)
            }
            vault.deleteMutation(mutation.clientMutationId)
            vault.clearSetting("deal_undo:${mutation.clientMutationId}")
            val serverState = AssignmentState(
                dealId = targetDealId,
                brandId = brandId,
                shortName = targetShort,
                status = desired,
                revision = receipt.revision,
            ).toJson()
            for (row in remaining) vault.updateMutationPreImage(row.clientMutationId, serverState)
        }
    }

    /**
     * 雲端回衝突（另一台先改了）：以雲端為準補拉最新草稿與歸屬，覆蓋本機、清掉所有等待中的歸案列。
     * 補拉遇到暫時網路失敗時保留 PENDING 讓 MutationSender 退避重試；永久失敗才回滾到 preimage。
     */
    suspend fun onConflict(mutation: PendingMutation, result: DealMutationResult) {
        val draftId = mutation.entityId
        val serverDraft: Draft = try {
            api.getDraft(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (!error.retryable) {
                vault.transaction { rollbackPendingAssignmentsLocked(draftId, mutation.clientMutationId) }
                onNotice("這次歸案沒有成功，請再試一次")
            }
            return
        } catch (_: Exception) {
            return
        }
        vault.transaction {
            val current = currentDraft(draftId)
            val workspaceId = current?.workspaceId?.takeIf { it.isNotBlank() }
                ?: vault.draftRow(draftId)?.workspace_id ?: serverDraft.workspaceId
            clearPendingAssignmentsLocked(draftId)
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = serverDraft.dealId,
                dealShortName = serverDraft.dealShortName,
                assignmentStatus = serverDraft.assignmentStatus,
                assignmentSource = serverDraft.assignmentSource,
                revision = serverDraft.revision,
                suggestedShortName = serverDraft.suggestedDealShortName,
                brandId = serverDraft.brandId,
                brandDisplayName = serverDraft.brandDisplayName,
            )
            if (result.hasDeal()) {
                val deal = result.deal
                val saved = if (deal.workspaceId.isBlank()) deal.toBuilder().setWorkspaceId(workspaceId).build() else deal
                vault.saveDeal(saved, pending = false)
            }
            vault.clearSetting("deal_last:$draftId")
        }
        val label = serverDraft.dealShortName
        onNotice(
            if (label.isBlank()) {
                "這份草稿已在別台改過，已用雲端的最新內容"
            } else {
                "這份草稿已在別台改過，已用雲端最新的〈$label〉"
            },
        )
    }

    /**
     * 雲端明確拒絕（404／409／400）：先補拉雲端草稿還原正確歸屬；補拉失敗就回滾這批 pending
     * 歸案列的 preimage、清掉本機暫存案與 deal_last，且不留下無人能處理的 REJECTED 列。
     */
    suspend fun onRejected(mutation: PendingMutation, serverRevision: Long) {
        val draftId = mutation.entityId
        val serverDraft: Draft? = try {
            api.getDraft(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (serverDraft != null) {
            vault.transaction {
                clearPendingAssignmentsLocked(draftId)
                vault.updateDraftDeal(
                    draftId = draftId,
                    dealId = serverDraft.dealId,
                    dealShortName = serverDraft.dealShortName,
                    assignmentStatus = serverDraft.assignmentStatus,
                    assignmentSource = serverDraft.assignmentSource,
                    revision = serverDraft.revision,
                    suggestedShortName = serverDraft.suggestedDealShortName,
                    brandId = serverDraft.brandId,
                    brandDisplayName = serverDraft.brandDisplayName,
                )
                vault.clearSetting("deal_last:$draftId")
            }
        } else {
            vault.transaction { rollbackPendingAssignmentsLocked(draftId, mutation.clientMutationId) }
        }
        onNotice("這次歸案沒有成功，請再試一次")
    }

    /** 新案回執把本機 local_ id 換成雲端 deal id 時，所有事件裡的舊 id 一起換掉，不留 local_ 殘影。 */
    private fun replaceLocalDealReferences(draftId: String, localId: String, serverId: String) {
        fun replace(event: DealLastEvent): DealLastEvent = event.copy(
            fromDealId = if (event.fromDealId == localId) serverId else event.fromDealId,
            toDealId = if (event.toDealId == localId) serverId else event.toDealId,
        )
        DealLastEvent.parse(vault.setting("deal_last:$draftId"))?.let { event ->
            val next = replace(event)
            if (next != event) vault.setSetting("deal_last:$draftId", next.toJson())
        }
        for (row in vault.mutationsForSyncEntity(draftId)) {
            val key = "deal_undo:${row.clientMutationId}"
            val event = DealLastEvent.parse(vault.setting(key)) ?: continue
            val next = replace(event)
            if (next != event) vault.setSetting(key, next.toJson())
        }
    }

    /**
     * 清掉該草稿所有 DRAFT_ASSIGN 列與它們的暫時狀態；本機 pending／local_ 案一起刪除。
     * 必須在 transaction 內呼叫。
     */
    private fun clearPendingAssignmentsLocked(draftId: String) {
        val rows = vault.mutationsForSyncEntity(draftId).filter { it.kind == MutationKind.DRAFT_ASSIGN }
        val localCandidates = mutableSetOf<String>()
        val current = currentDraft(draftId)
        if (current != null && (current.dealId.startsWith("local_") || vault.dealRow(current.dealId)?.pending == 1L)) {
            localCandidates += current.dealId
        }
        for (row in rows) {
            vault.clearSetting("deal_after_status:${row.clientMutationId}")
            val event = DealLastEvent.parse(vault.setting("deal_undo:${row.clientMutationId}"))
            vault.clearSetting("deal_undo:${row.clientMutationId}")
            val body = parseAssign(row.bodyJson)
            if (body?.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL) {
                event?.toDealId?.let { if (it.isNotBlank()) localCandidates += it }
            }
            event?.toDealId?.takeIf { it.startsWith("local_") }?.let { localCandidates += it }
            vault.deleteMutation(row.clientMutationId)
        }
        for (id in localCandidates) {
            if (id.isNotBlank() && (id.startsWith("local_") || vault.dealRow(id)?.pending == 1L)) {
                vault.deleteDeal(id)
            }
        }
    }

    /** 補拉失敗：回滾到這批 pending 歸案列最早的 preimage，清掉暫存案與 deal_last。必須在 transaction 內呼叫。 */
    private fun rollbackPendingAssignmentsLocked(draftId: String, clientMutationId: String) {
        val rows = vault.mutationsForSyncEntity(draftId).filter { it.kind == MutationKind.DRAFT_ASSIGN }
        val target = rows.firstOrNull { it.status == MutationStatus.PENDING }
            ?: rows.firstOrNull { it.clientMutationId == clientMutationId }
        val pre = target?.let { AssignmentState.parse(it.preImageJson) }
        val draft = currentDraft(draftId)
        clearPendingAssignmentsLocked(draftId)
        if (pre != null && draft != null) {
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = pre.dealId,
                dealShortName = pre.shortName,
                assignmentStatus = pre.status,
                assignmentSource = draft.assignmentSource,
                revision = pre.revision,
            )
        }
        vault.clearSetting("deal_last:$draftId")
    }

    // ---------------------------------------------------------------- 案子清單與快照

    suspend fun refreshDeals(brandId: String): Boolean {
        if (brandId.isBlank()) return false
        return try {
            val list = api.listDeals(brandId)
            vault.transaction {
                val fallbackWorkspace = vault.allDrafts().firstOrNull()?.workspace_id.orEmpty()
                for (deal in list.dealsList) {
                    val saved = if (deal.workspaceId.isBlank()) {
                        deal.toBuilder().setWorkspaceId(fallbackWorkspace).build()
                    } else {
                        deal
                    }
                    vault.saveDeal(saved, pending = false)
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
        val pending = vault.pendingDealIds()
        for (deal in vault.dealsForBrand(brandId)) {
            if (deal.dealId in pending) continue
            try {
                val snapshot = api.dealSnapshot(deal.dealId)
                vault.saveDealSnapshot(snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 單一案子的快照讀不到不影響其他案子；下次進品牌頁再補。
            }
        }
        return true
    }

    private fun snoozeKey(draftId: String) = "deal_snooze:$draftId"

    companion object {
        const val MAX_SHORT_NAME_CHARS = 24
    }
}
