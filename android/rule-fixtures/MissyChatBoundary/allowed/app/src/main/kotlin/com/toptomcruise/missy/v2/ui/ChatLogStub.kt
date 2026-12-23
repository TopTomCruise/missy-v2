package com.toptomcruise.missy.v2.data.chat

class ChatLog {
    fun add(text: String) = Unit
}

class ChatCloud {
    val log = ChatLog()

    fun turn(text: String) = Unit

    fun brandUnused(brandId: String) = true
}
