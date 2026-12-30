package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.TodoAskList

/** 票 #543：Missy 要拿出來問（或替你收掉）的待辦。回答走既有的待辦動作，沒有另外的端點。 */
interface TodoAskApi : CloudCallApi {
    /** `GET /v1/todos/asks`；沒有接雲端的實作回空清單。 */
    suspend fun listTodoAsks(): TodoAskList {
        val json = cloudCall("/v1/todos/asks", null) ?: return TodoAskList.getDefaultInstance()
        return TodoAskList.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
