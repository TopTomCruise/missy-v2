package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.net.ApiException
import kotlinx.coroutines.CancellationException

/** 票 #375：對話裡的商機讀寫。卡片讀的就是品牌頁那一份。 */
fun MissyRepository.localDeal(dealId: String): Deal? = vault.deal(dealId)

fun MissyRepository.localDeals(brandId: String): List<Deal> = vault.dealsForBrand(brandId)

/** 票 #412：這場的逐字稿在不在這台手機上（換手機只有同步草稿）。 */
fun MissyRepository.hasLocalTranscript(draftId: String): Boolean =
    runCatching { vault.session(vault.draft(draftId).recordingId) != null }.getOrDefault(false)

fun MissyRepository.dealSummary(brandId: String, dealId: String, nowMs: Long): DealSummaryUi? =
    DealProjection.summaries(vault, brandId, nowMs, displayTodo = editor::displayTodo).firstOrNull { it.dealId == dealId }

/** 同名檢查、掛待辦前先重讀一次（別處剛開的也算）；回 false＝沒讀到，只能看手機現有的。 */
suspend fun MissyRepository.refreshBrandDeals(brandId: String): Boolean = deals?.refreshBrand(brandId) == true

/** 收回剛建立的商機；雲端說用過了（409）就不收。 */
suspend fun MissyRepository.undoCreateDeal(dealId: String): BrandUndoResult {
    val coordinator = deals
    if (coordinator == null || !connectivity.isOnlineNow()) return BrandUndoResult.Failed(DEAL_UNDO_OFFLINE)
    return try {
        coordinator.undoCreateDeal(dealId)
        BrandUndoResult.Undone
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        when {
            error.status == 409 -> BrandUndoResult.InUse
            error.code == "network_unavailable" -> BrandUndoResult.Failed(DEAL_UNDO_OFFLINE)
            else -> BrandUndoResult.Failed(error.message.ifBlank { BrandUndoResult.UNAVAILABLE })
        }
    } catch (_: Exception) {
        BrandUndoResult.Failed(BrandUndoResult.UNAVAILABLE)
    }
}

const val DEAL_UNDO_OFFLINE = "沒有復原，請連上網路後再按一次。"

/** 推進清單（票 #413）：只走連網。 */
fun MissyRepository.progressWrites() = deals?.takeIf { connectivity.isOnlineNow() }?.progressWrites(workspaceId)
