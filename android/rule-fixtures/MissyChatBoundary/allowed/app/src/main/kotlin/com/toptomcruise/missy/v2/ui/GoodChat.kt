package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.MissyRepository

class GoodChatController(private val data: MissyRepository, private val brands: BrandNames) {
    fun create() {
        data.chat.turn("新增山霧美業")
        brands.createFromChat("req", "山霧美業")
        data.chat.log.add("加好了。")
        data.chat.brandUnused("brand_1")
    }
}

class BrandNames {
    fun createFromChat(requestId: String, name: String) = Unit
}
