package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.chat.ChatLog

class MissyRepository {
    val chatLog = ChatLog()

    fun createBrand(requestId: String, name: String) = Unit

    fun chatTurn(text: String) = Unit

    fun brandUnused(brandId: String) = true
}
