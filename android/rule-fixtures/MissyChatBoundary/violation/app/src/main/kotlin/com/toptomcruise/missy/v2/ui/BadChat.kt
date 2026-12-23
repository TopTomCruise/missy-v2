package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.undoCreateBrand

class BadChatController(private val data: MissyRepository, private val api: ApiClient, private val brands: BrandCatalog) {
    fun create() {
        data.createBrand("req", "山霧美業") // expect: MissyChatBoundary
        api.createBrand("req", "山霧美業") // expect: MissyChatBoundary
        brands.create("req", "山霧美業") // expect: MissyChatBoundary
        data.undoCreateBrand("brand_1") // expect: MissyChatBoundary
        val write: (String, String) -> Unit = data::createBrand // expect: MissyChatBoundary
    }

    fun card() = BrandMonogram("山霧美業", 28) // expect: MissyChatBoundary
}
