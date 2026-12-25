package com.toptomcruise.missy.v2.data.brand

import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandMutationResult
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.data.deal.BrandStanding
import com.toptomcruise.missy.v2.data.deal.brandStandings
import com.toptomcruise.missy.v2.data.deal.toPhase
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

/** 雲端給沒名字品牌的顯示名稱；清單寫「點進去取名」，改名時不預填它。 */
const val UNNAMED_BRAND_NAME = "未命名品牌"

/** 收回剛建立的品牌（票 #374）。[InUse]＝雲端說已經用過。 */
sealed interface BrandUndoResult {
    data object Undone : BrandUndoResult
    data object InUse : BrandUndoResult
    data class Failed(val message: String) : BrandUndoResult

    companion object {
        const val UNAVAILABLE = "復原沒有成功，請再試一次"
        const val IN_USE = "這個品牌已經用過，不能復原"
    }
}

/** 改名的結果。[Conflict]＝別處剛改過，帶目前的品牌讓使用者再決定。 */
sealed interface BrandRenameResult {
    data object Renamed : BrandRenameResult
    data class Conflict(val latest: Brand) : BrandRenameResult
    data class Failed(val message: String) : BrandRenameResult

    companion object {
        const val UNAVAILABLE = "改名沒有成功，請再試一次"
    }
}

/** 票 #366：品牌清單一列需要的本機資料。 */
data class BrandListEntry(
    val brandId: String,
    val name: String,
    val dealCount: Int,
    val updatedAtMs: Long,
    /** 分在哪一區、長條與列尾寫哪一階（票 #395）。 */
    val standing: BrandStanding,
    /** 最後一次聯絡是哪一天（票 #396）；沒有往來是 null。 */
    val lastContact: java.time.LocalDate? = null,
)

/** 清單的每一列：商機數、分區與階段；最近有更新的在前，同時間依名稱。 */
fun brandListEntries(
    brands: Map<String, String>,
    deals: List<Deal>,
    updated: Map<String, Long>,
    lastContact: Map<String, java.time.LocalDate> = emptyMap(),
): List<BrandListEntry> {
    val counts = deals.groupingBy { it.brandId }.eachCount()
    val standings = brandStandings(brands.keys.toList(), deals.map { it.brandId to it.stage.toPhase() })
    return brands
        .map { (id, name) -> BrandListEntry(id, name, counts[id] ?: 0, updated[id] ?: 0L, standings.getValue(id), lastContact[id]) }
        .sortedWith(compareByDescending<BrandListEntry> { it.updatedAtMs }.thenBy { it.name })
}

/** 票 #366：清單讀到過沒有（跨重開保留）、是不是正在讀；沒讀到就不寫「還沒有」。 */
data class BrandListRead(val brandsReady: Boolean, val dealsReady: Boolean, val loading: Int = 0)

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

    /** 匯入名單建立的品牌（票 #442）：備註跟著建立一起寫。 */
    suspend fun createImported(requestId: String, displayName: String, note: String): Brand {
        val client = api ?: throw ApiException("unsupported_action", 400, BrandCreateResult.UNAVAILABLE)
        val brand = client.createImportedBrand(requestId, displayName, note)
        if (brand.brandId.isNotBlank() && brand.displayName.isNotBlank()) {
            vault.upsertBrandCache(brand)
            bump()
        }
        return brand
    }

    /** 雲端收回建立之後，本機清單跟著拿掉。 */
    suspend fun undoCreate(brandId: String) {
        val client = api ?: throw ApiException("unsupported_action", 400, BrandUndoResult.UNAVAILABLE)
        client.undoCreateBrand(brandId)
        vault.deleteBrandCache(brandId)
        bump()
    }

    /** 改名：雲端回的品牌（套用或衝突都是目前版本）寫回案子、草稿與目錄快取。 */
    suspend fun rename(brandId: String, bodyJson: String): BrandMutationResult {
        val client = api ?: throw ApiException("unsupported_action", 400, BrandRenameResult.UNAVAILABLE)
        val result = client.renameBrand(brandId, bodyJson)
        val brand = result.brand
        if (brand.brandId == brandId && brand.displayName.isNotBlank()) {
            vault.applyBrandRenameLocally(brandId, brand.displayName)
            // 本機改名會自己加一版；版本以雲端回的為準。
            vault.upsertBrandCache(brand)
            bump()
        }
        return result
    }

    /** 寫品牌備註（票 #396）：雲端回的品牌（套用或衝突都是目前版本）寫回目錄快取。 */
    suspend fun setNote(brandId: String, bodyJson: String): BrandMutationResult {
        val client = api ?: throw ApiException("unsupported_action", 400, "這個版本還不能寫備註")
        val result = client.setBrandNote(brandId, bodyJson)
        if (result.brand.brandId == brandId && result.brand.displayName.isNotBlank()) {
            vault.upsertBrandCache(result.brand)
            bump()
        }
        return result
    }

    private fun bump() {
        _revision.bumpRevision()
    }
}
