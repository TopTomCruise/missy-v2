package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.ChangeCompanyInfoStateRequest
import com.toptomcruise.missy.v2.ChangeCompanyInfoStateResult
import com.toptomcruise.missy.v2.ListCompanyInfoResponse
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
import com.toptomcruise.missy.v2.SearchCompanyInfoRequest
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.UndoCompanyInfoBatchResult
import com.toptomcruise.missy.v2.UpdateCompanyInfoRequest
import com.toptomcruise.missy.v2.UpdateCompanyInfoResult

private const val TOO_OLD_COMPANY_INFO = "這個版本的雲端還不能記公司資料"

/** 公司與產品資料的雲端端點（票 #463）。所有寫入皆為線上動作，帶 client_mutation_id 冪等。 */
interface CompanyInfoApi : CloudCallApi {
    /** `GET /v1/company-info`：目前啟用中的公司資料清單。 */
    suspend fun listCompanyInfo(): ListCompanyInfoResponse? {
        val json = cloudCall("/v1/company-info", null) ?: return null
        return ListCompanyInfoResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/company-info/batch`：整批新增（略過重複與改過／停用的舊內容）。 */
    suspend fun saveCompanyInfoBatch(request: SaveCompanyInfoBatchRequest): SaveCompanyInfoBatchResult {
        val json = cloudCall("/v1/company-info/batch", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, TOO_OLD_COMPANY_INFO)
        return SaveCompanyInfoBatchResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/company-info/update`：修改單則內容或類別，revision 不符回 409。 */
    suspend fun updateCompanyInfo(request: UpdateCompanyInfoRequest): UpdateCompanyInfoResult {
        val json = cloudCall("/v1/company-info/update", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, TOO_OLD_COMPANY_INFO)
        return UpdateCompanyInfoResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/company-info/undo`：復原整批新增，有任何一則改過回 409。 */
    suspend fun undoCompanyInfoBatch(request: UndoCompanyInfoBatchRequest): UndoCompanyInfoBatchResult {
        val json = cloudCall("/v1/company-info/undo", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, TOO_OLD_COMPANY_INFO)
        return UndoCompanyInfoBatchResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `GET /v1/company-info/library`：管理頁要的全部（使用中、待確認、已停用，加最近刪除）。 */
    suspend fun companyInfoLibrary(): ListCompanyInfoResponse {
        val json = cloudCall("/v1/company-info/library", null)
            ?: throw ApiException("unsupported_action", 400, TOO_OLD_COMPANY_INFO)
        return ListCompanyInfoResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/company-info/search`：查詢詞放本文。 */
    suspend fun searchCompanyInfo(request: SearchCompanyInfoRequest): ListCompanyInfoResponse {
        val json = cloudCall("/v1/company-info/search", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, TOO_OLD_COMPANY_INFO)
        return ListCompanyInfoResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/company-info/state`：停用、開回、刪除、救回，revision 不符回 409。 */
    suspend fun changeCompanyInfoState(request: ChangeCompanyInfoStateRequest): ChangeCompanyInfoStateResult {
        val json = cloudCall("/v1/company-info/state", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, TOO_OLD_COMPANY_INFO)
        return ChangeCompanyInfoStateResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
