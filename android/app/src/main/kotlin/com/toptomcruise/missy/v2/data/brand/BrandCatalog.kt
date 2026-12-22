package com.toptomcruise.missy.v2.data.brand

import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 單獨建立品牌的結果：失敗時畫面照實說原因，內容與原名稱都留著重試。 */
sealed interface BrandCreateResult {
    data class Created(val brand: Brand) : BrandCreateResult
    data class Failed(val message: String) : BrandCreateResult

    companion object {
        const val NO_NETWORK = "沒有網路，連上後再試"
        const val UNAVAILABLE = "新增品牌沒有成功，請再試一次"
    }
}

/**
 * 品牌目錄（票 #246）：GET /v1/brands 是這個帳號品牌清單的雲端真相，存進本機 Vault 快取，
 * 離線或重開 App 都還在；建立品牌成功同步寫入快取。只做資料存取，名稱與離線規則在 Repository。
 */
class BrandCatalog(
    private val vault: Vault,
    private val api: CloudApi?,
) {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun cached(): List<Brand> = vault.brandCache()

    suspend fun refresh(): Boolean {
        val client = api ?: return false
        return try {
            val list = client.listBrands()
            vault.replaceBrandCache(list.brandsList)
            bump()
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun create(requestId: String, displayName: String): Brand {
        val client = api ?: throw ApiException("unsupported_action", 400, BrandCreateResult.UNAVAILABLE)
        val brand = client.createBrand(requestId, displayName)
        if (brand.brandId.isNotBlank() && brand.displayName.isNotBlank()) {
            vault.upsertBrandCache(brand)
            bump()
        }
        return brand
    }

    private fun bump() {
        _revision.bumpRevision()
    }
}
