package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.draftRefreshKey
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MissyRepository
import kotlinx.coroutines.CancellationException

/** 改歸品牌的回執寫回本機：草稿頁改歸與對話歸品牌共用。 */
internal fun Vault.writeBrandReceipt(
    draftId: String,
    placement: CrossBrandPlacement,
    brandId: String,
    brandDisplayName: String,
    revision: Long,
    brandStatus: DraftAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
) = transaction {
    updateDraftDeal(
        draftId = draftId,
        dealId = placement.dealId,
        dealShortName = placement.dealShortName,
        assignmentStatus = placement.status,
        assignmentSource = placement.source,
        revision = revision,
        suggestedShortName = "",
        brandId = brandId,
        brandDisplayName = brandDisplayName,
        brandAssignmentStatus = brandStatus,
        brandAssignmentSource = if (brandStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED) {
            DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN
        } else {
            DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED
        },
    )
    // 雲端同時重算了信稿收件人（票 #314）：整份重抓，手機不能還寄給原品牌的人。
    setSetting(draftRefreshKey(draftId), "1")
}

internal sealed interface ChatBrandMove {
    data class Moved(val previousBrandId: String, val revision: Long) : ChatBrandMove
    /** 那一場之後在別處改過：不蓋掉。 */
    data object Conflict : ChatBrandMove
    data class Failed(val offline: Boolean, val message: String) : ChatBrandMove
}

/**
 * 票 #577：對話裡歸品牌與它的復原。和草稿頁改歸品牌同一支 API、同一份回執寫回；只在連網時做、等雲端回覆，
 * 沒有 4 秒窗。同一個 [mutationId] 重送只生效一次。[unassigned]＝復原，歸回備用品牌、那一場回到未歸。
 */
internal suspend fun MissyRepository.moveDraftBrand(
    draftId: String,
    brandId: String,
    baseRevision: Long,
    mutationId: String,
    unassigned: Boolean,
): ChatBrandMove {
    val api = cloudApi ?: return ChatBrandMove.Failed(offline = false, "現在不能歸品牌")
    val body = AssignDraftBrand.newBuilder()
        .setMutation(
            MutationRef.newBuilder().setWorkspaceId(workspaceId).setClientMutationId(mutationId)
                .setEntityId(draftId).setBaseRevision(baseRevision),
        )
        .setTarget(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND)
        .setBrandId(brandId)
        .build()
    val result = try {
        api.assignDraftBrand(draftId, ProtoJson.write(body))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        return ChatBrandMove.Failed(error.code == ApiException.CODE_NETWORK, error.message)
    } catch (_: Exception) {
        return ChatBrandMove.Failed(offline = false, "沒有成功")
    }
    val move = if (result.receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
        vault.setSetting(draftRefreshKey(draftId), "1")
        ChatBrandMove.Conflict
    } else {
        vault.writeBrandReceipt(
            draftId = draftId,
            placement = CrossBrandPlacement(brandId, result.brand.displayName, "", ""),
            brandId = brandId,
            brandDisplayName = result.brand.displayName,
            revision = result.receipt.revision,
            brandStatus = if (unassigned) {
                DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
            } else {
                DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            },
        )
        CallBrandFailedStore.clear(vault, draftId)
        ChatBrandMove.Moved(result.previousBrandId, result.receipt.revision)
    }
    // 補拉整份草稿；拉不到記號留著，下次開稿再補。
    runCatching { editor.refreshPendingDrafts() }
    return move
}
