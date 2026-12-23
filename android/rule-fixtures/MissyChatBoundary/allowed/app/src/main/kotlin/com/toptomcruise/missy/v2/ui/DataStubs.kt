package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.chat.ChatCloud

class MissyRepository {
    val chat = ChatCloud()

    fun createBrand(requestId: String, name: String) = Unit
}
