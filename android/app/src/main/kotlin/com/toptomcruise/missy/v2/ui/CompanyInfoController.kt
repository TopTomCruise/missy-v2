package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.CompanyInfoDraft
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchItem
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.UpdateCompanyInfoRequest
import com.toptomcruise.missy.v2.UpdateCompanyInfoResult
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.state.MissyRepository
import kotlinx.coroutines.CancellationException

internal sealed interface CompanyInfoBatchWrite {
    data class Saved(val result: SaveCompanyInfoBatchResult) : CompanyInfoBatchWrite
    data class Failed(val message: String) : CompanyInfoBatchWrite
}

internal sealed interface CompanyInfoUpdateWrite {
    data class Saved(val result: UpdateCompanyInfoResult) : CompanyInfoUpdateWrite
    data class Conflict(val message: String) : CompanyInfoUpdateWrite
    data class Failed(val message: String) : CompanyInfoUpdateWrite
}

internal sealed interface CompanyInfoUndoWrite {
    data object Undone : CompanyInfoUndoWrite
    data object Conflict : CompanyInfoUndoWrite
    data class Failed(val message: String) : CompanyInfoUndoWrite
}

/**
 * 票 #463：公司資料的唯一雲端寫入入口（batch save、update、undo）。
 * 讓對話檔案只寫對話紀錄、不直接碰雲端寫入 API（對齊 ProfileController 與 MissyChatBoundary）。
 */
internal class CompanyInfoController {
    suspend fun saveBatch(
        data: MissyRepository,
        mutationId: String,
        items: List<CompanyInfoDraft>,
    ): CompanyInfoBatchWrite {
        val api = data.cloudApi ?: return CompanyInfoBatchWrite.Failed("這個版本還不能連上雲端記公司資料。")
        val req = SaveCompanyInfoBatchRequest.newBuilder()
            .setClientMutationId(mutationId)
            .addAllItems(items)
            .build()
        return try {
            CompanyInfoBatchWrite.Saved(api.saveCompanyInfoBatch(req))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val msg = (error as? ApiException)?.message?.takeIf(String::isNotBlank) ?: "沒有記成，請稍後再試。"
            CompanyInfoBatchWrite.Failed(msg)
        }
    }

    suspend fun update(
        data: MissyRepository,
        mutationId: String,
        infoId: String,
        baseRevision: Long,
        category: String,
        content: String,
    ): CompanyInfoUpdateWrite {
        val api = data.cloudApi ?: return CompanyInfoUpdateWrite.Failed("這個版本還不能連上雲端改公司資料。")
        val req = UpdateCompanyInfoRequest.newBuilder()
            .setClientMutationId(mutationId)
            .setInfoId(infoId)
            .setBaseRevision(baseRevision)
            .setCategory(category)
            .setContent(content)
            .build()
        return try {
            CompanyInfoUpdateWrite.Saved(api.updateCompanyInfo(req))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.status == 409) CompanyInfoUpdateWrite.Conflict(error.message ?: "這則公司資料剛在別處改過，沒有改。")
            else CompanyInfoUpdateWrite.Failed(error.message?.takeIf(String::isNotBlank) ?: "沒改好，請稍後再試。")
        } catch (_: Exception) {
            CompanyInfoUpdateWrite.Failed("沒改好，請稍後再試。")
        }
    }

    suspend fun undoUpdate(
        data: MissyRepository,
        mutationId: String,
        current: CompanyInfoItem,
        originalRevision: Long,
        previousCategory: String,
        previousContent: String,
    ): Pair<CompanyInfoUndoWrite, CompanyInfoItem?> {
        val api = data.cloudApi ?: return CompanyInfoUndoWrite.Failed("沒有復原：連不上雲端。") to null
        val req = UpdateCompanyInfoRequest.newBuilder()
            .setClientMutationId(mutationId)
            .setInfoId(current.infoId)
            .setBaseRevision(originalRevision)
            .setCategory(previousCategory)
            .setContent(previousContent)
            .build()
        return try {
            val restored = api.updateCompanyInfo(req)
            CompanyInfoUndoWrite.Undone to restored.item
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.status == 409) CompanyInfoUndoWrite.Conflict to null
            else CompanyInfoUndoWrite.Failed("沒有復原：${error.message}") to null
        } catch (_: Exception) {
            CompanyInfoUndoWrite.Failed("沒有復原，請稍後再試。") to null
        }
    }

    suspend fun undoBatch(
        data: MissyRepository,
        mutationId: String,
        items: List<CompanyInfoItem>,
        originalRevisions: Map<String, Long>,
    ): CompanyInfoUndoWrite {
        val api = data.cloudApi ?: return CompanyInfoUndoWrite.Failed("沒有復原：連不上雲端。")
        val req = UndoCompanyInfoBatchRequest.newBuilder()
            .setClientMutationId(mutationId)
            .addAllItems(
                items.map {
                    UndoCompanyInfoBatchItem.newBuilder()
                        .setInfoId(it.infoId)
                        .setBaseRevision(originalRevisions[it.infoId] ?: it.revision)
                        .build()
                },
            )
            .build()
        return try {
            api.undoCompanyInfoBatch(req)
            CompanyInfoUndoWrite.Undone
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.status == 409) CompanyInfoUndoWrite.Conflict
            else CompanyInfoUndoWrite.Failed("沒有復原：${error.message}")
        } catch (_: Exception) {
            CompanyInfoUndoWrite.Failed("沒有復原，請稍後再試。")
        }
    }
}
