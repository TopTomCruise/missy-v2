package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.MeetingPrepRequest
import com.toptomcruise.missy.v2.MeetingPrepResponse

/** 會前準備 API（票 #435）：無狀態 `POST /v1/meeting-prep`，只送標題與已確認商機編號。 */
interface MeetingPrepApi : CloudCallApi {
    suspend fun meetingPrep(request: MeetingPrepRequest): MeetingPrepResponse {
        val json = cloudCall("/v1/meeting-prep", ProtoJson.write(request))
            ?: throw java.io.IOException("雲端沒有回傳會前準備")
        return MeetingPrepResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
