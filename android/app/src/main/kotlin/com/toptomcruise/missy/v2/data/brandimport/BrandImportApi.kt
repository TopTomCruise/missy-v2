package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.CreateBrandRequest
import com.toptomcruise.missy.v2.GenerateImportOpportunitiesRequest
import com.toptomcruise.missy.v2.ImportOpportunityList
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudCallApi
import com.toptomcruise.missy.v2.data.net.ProtoJson

private const val OLD_CLOUD = "這個版本的雲端還不能匯入名單"

/** 匯入名單用到的兩個端點（票 #442）。聯絡人與備註走各自既有的路由。 */
interface BrandImportApi : CloudCallApi {
    /** `POST /v1/brand-imports/analyze`：只整理，不寫資料。名單要先換過電話代號。 */
    suspend fun analyzeBrandList(request: BrandImportRequest): BrandImportResponse {
        val json = try {
            cloudCall("/v1/brand-imports/analyze", ProtoJson.write(request))
        } catch (failure: ApiException) {
            if (failure.status == 404 && failure.code != "not_found") null else throw failure
        } ?: throw ApiException("unsupported_action", 400, OLD_CLOUD)
        return BrandImportResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/brands` 帶備註：同一個 request_id 重送回同一個品牌。 */
    suspend fun createImportedBrand(requestId: String, displayName: String, note: String): Brand {
        val body = CreateBrandRequest.newBuilder().setRequestId(requestId).setDisplayName(displayName).setNote(note).build()
        val json = cloudCall("/v1/brands", ProtoJson.write(body)) ?: throw ApiException("unsupported_action", 400, OLD_CLOUD)
        return Brand.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/brand-imports/opportunities`：票 #444，同一個 batch_id 重送不重複產生。 */
    suspend fun generateImportOpportunities(request: GenerateImportOpportunitiesRequest): ImportOpportunityList {
        val json = try {
            cloudCall("/v1/brand-imports/opportunities", ProtoJson.write(request))
        } catch (failure: ApiException) {
            if (failure.status == 404 && failure.code != "not_found") null else throw failure
        } ?: throw ApiException("unsupported_action", 400, OLD_CLOUD)
        return ImportOpportunityList.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `GET /v1/brand-imports/opportunities`：還沒處理、沒過期的「近期有機會」。 */
    suspend fun importOpportunities(): ImportOpportunityList {
        val json = cloudCall("/v1/brand-imports/opportunities", null) ?: return ImportOpportunityList.getDefaultInstance()
        return ImportOpportunityList.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/brand-imports/opportunities/:opportunityId/actions`：採用、稍後、移除。 */
    suspend fun importOpportunityAction(opportunityId: String, bodyJson: String): Receipt {
        val json = cloudCall("/v1/brand-imports/opportunities/$opportunityId/actions", bodyJson)
            ?: throw ApiException("unsupported_action", 400, OLD_CLOUD)
        return Receipt.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
