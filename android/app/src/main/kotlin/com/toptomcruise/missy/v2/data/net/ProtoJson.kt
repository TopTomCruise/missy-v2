package com.toptomcruise.missy.v2.data.net

import com.google.protobuf.Message
import com.google.protobuf.MessageOrBuilder
import com.google.protobuf.util.JsonFormat

/**
 * 契約一律是 proto；HTTP 兩端用 proto JSON 交換，所以 Android 不重寫一份資料類別。
 * `ignoringUnknownFields` 是 Mobile Backward Compatibility 的實作（contract/AGENTS.md §1）：
 * 雲端新增可選欄位時，舊 APK 讀到不認得的欄位要忽略，而不是整包失敗。
 */
object ProtoJson {
    private val parser = JsonFormat.parser().ignoringUnknownFields()
    private val printer = JsonFormat.printer().omittingInsignificantWhitespace()

    fun parseInto(json: String, builder: Message.Builder) {
        parser.merge(json, builder)
    }

    fun write(message: MessageOrBuilder): String = printer.print(message)
}
