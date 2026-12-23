package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 不是對話檔案：其他畫面照舊。 */
class BrandPage(private val data: MissyRepository) {
    fun create() = data.createBrand("req", "山霧美業")

    fun card() = BrandMonogram("山霧美業", 28)
}
