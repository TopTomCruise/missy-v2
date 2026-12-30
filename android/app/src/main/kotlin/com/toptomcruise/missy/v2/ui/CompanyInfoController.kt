package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChangeCompanyInfoStateRequest
import com.toptomcruise.missy.v2.CompanyInfoAction
import com.toptomcruise.missy.v2.CompanyInfoDraft
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.ListCompanyInfoResponse
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
import com.toptomcruise.missy.v2.SearchCompanyInfoRequest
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

internal sealed interface CompanyInfoStateWrite {
    data class Saved(val item: CompanyInfoItem) : CompanyInfoStateWrite
    data class Conflict(val message: String) : CompanyInfoStateWrite
    data class Failed(val message: String) : CompanyInfoStateWrite
}

/**
 * 票 #463／#526：公司資料的唯一雲端寫入入口（batch save、update、undo、停用／刪除／救回）。
 * 寫成功後手機副本也在這裡更新；對話檔案只寫對話紀錄（MissyChatBoundary）。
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
            val result = api.saveCompanyInfoBatch(req)
            result.savedList.forEach { data.companyInfoCache.put(it, restorable = false) }
            CompanyInfoBatchWrite.Saved(result)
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
            val result = api.updateCompanyInfo(req)
            data.companyInfoCache.put(result.item, restorable = false)
            CompanyInfoUpdateWrite.Saved(result)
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
            data.companyInfoCache.put(restored.item, restorable = false)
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
            items.forEach { data.companyInfoCache.drop(it.infoId) }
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

    /** 手機副本裡每一則的最新版（含最近刪除）。 */
    fun known(data: MissyRepository): Map<String, CompanyInfoItem> {
        val library = data.companyInfoCache.library() ?: return emptyMap()
        return (library.itemsList + library.deletedList).associateBy { it.infoId }
    }

    /** 讀整份清單；讀不到回 null，畫面照手機副本顯示。 */
    suspend fun load(data: MissyRepository): ListCompanyInfoResponse? = quietly { data.cloudApi?.companyInfoLibrary() }

    /** 雲端搜尋（含停用與待確認）；讀不到回 null，畫面照手機裡的字面比對。 */
    suspend fun search(data: MissyRepository, query: String): List<String>? = quietly {
        data.cloudApi
            ?.searchCompanyInfo(SearchCompanyInfoRequest.newBuilder().setQuery(query).setIncludeDisabled(true).build())
            ?.itemsList
            ?.map { it.infoId }
    }

    /** 編號由「哪一則、哪一版、做什麼」決定：回覆掉了再按一次，雲端回同一份收據，只生效一次。 */
    suspend fun changeState(data: MissyRepository, item: CompanyInfoItem, action: CompanyInfoAction): CompanyInfoStateWrite {
        val api = data.cloudApi ?: return CompanyInfoStateWrite.Failed("這個版本還不能連上雲端改公司資料。")
        val request = ChangeCompanyInfoStateRequest.newBuilder()
            .setClientMutationId("ci_state_${item.infoId}_r${item.revision}_${action.number}")
            .setInfoId(item.infoId)
            .setBaseRevision(item.revision)
            .setAction(action)
            .build()
        return try {
            CompanyInfoStateWrite.Saved(api.changeCompanyInfoState(request).item)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.status == 409 || error.status == 404) CompanyInfoStateWrite.Conflict("這則公司資料剛在別處改過，沒有改。")
            else CompanyInfoStateWrite.Failed("沒有改成，請稍後再試。")
        } catch (_: Exception) {
            CompanyInfoStateWrite.Failed("沒有改成，請稍後再試。")
        }
    }

    private suspend fun <T> quietly(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}
