package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.ChatFileState
import com.toptomcruise.missy.v2.ChatTurnEvent
import com.toptomcruise.missy.v2.ChatTurnResponse
import java.io.IOException
import okio.BufferedSource

internal const val EVENT_STREAM = "text/event-stream"

internal fun readChatEvents(source: BufferedSource, onProgress: (String) -> Unit): ChatTurnResponse =
    readChatEvents(source, onProgress) {}

/**
 * 票 #419：讀對話的串流回應（每個事件一行 `data: <ChatTurnEvent>`）。
 * 沒收到最後那一則就斷了，當這句沒送成功。
 */
internal fun readChatEvents(source: BufferedSource, onProgress: (String) -> Unit, onFileState: (ChatFileState) -> Unit): ChatTurnResponse {
    while (true) {
        val line = source.readUtf8Line() ?: break
        if (!line.startsWith("data: ")) continue
        val event = ChatTurnEvent.newBuilder().also { ProtoJson.parseInto(line.removePrefix("data: "), it) }.build()
        when (event.eventCase) {
            ChatTurnEvent.EventCase.PROGRESS -> onProgress(event.progress)
            ChatTurnEvent.EventCase.FILE_STATE -> onFileState(event.fileState)
            ChatTurnEvent.EventCase.RESPONSE -> return event.response
            ChatTurnEvent.EventCase.FAILURE ->
                throw ApiException(event.failure.code, event.failure.status, event.failure.message)
            else -> Unit
        }
    }
    throw ApiException.network(IOException("串流沒收完"))
}
