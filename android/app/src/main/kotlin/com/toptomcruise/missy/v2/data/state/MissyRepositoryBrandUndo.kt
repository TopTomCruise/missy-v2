package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.net.ApiException
import kotlinx.coroutines.CancellationException

/** 票 #374：收回剛建立的品牌；雲端說用過了（409）就不收。 */
suspend fun MissyRepository.undoCreateBrand(brandId: String): BrandUndoResult {
    if (!connectivity.isOnlineNow()) return BrandUndoResult.Failed(BrandCreateResult.NO_NETWORK)
    return try {
        brandCatalog.undoCreate(brandId)
        BrandUndoResult.Undone
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        if (error.status == 409) BrandUndoResult.InUse else BrandUndoResult.Failed(error.message.ifBlank { BrandUndoResult.UNAVAILABLE })
    } catch (_: Exception) {
        BrandUndoResult.Failed(BrandUndoResult.UNAVAILABLE)
    }
}
