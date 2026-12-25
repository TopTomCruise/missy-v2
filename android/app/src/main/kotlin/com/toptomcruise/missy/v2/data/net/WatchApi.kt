package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.CreateWatchRequest
import com.toptomcruise.missy.v2.CreateWatchResponse
import com.toptomcruise.missy.v2.TriggerMeetingWatchRequest
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchListResponse
import com.toptomcruise.missy.v2.WatchMutationRequest
import com.toptomcruise.missy.v2.WatchRule

/** 幫我盯著的雲端端點（票 #434）。 */
interface WatchApi : CloudCallApi {
    suspend fun listWatches(): WatchListResponse {
        val json = cloudCall("/v1/watches", null) ?: return WatchListResponse.getDefaultInstance()
        return WatchListResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun createWatch(request: CreateWatchRequest): CreateWatchResponse {
        val json = cloudCall("/v1/watches", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有幫我盯著")
        return CreateWatchResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun updateWatch(watchId: String, request: UpdateWatchRequest): WatchRule {
        val json = cloudCall("/v1/watches/$watchId/update", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有幫我盯著")
        return WatchRule.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun stopWatch(watchId: String, request: WatchMutationRequest): WatchRule {
        val json = cloudCall("/v1/watches/$watchId/stop", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有幫我盯著")
        return WatchRule.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun resumeWatch(watchId: String, request: WatchMutationRequest): WatchRule {
        val json = cloudCall("/v1/watches/$watchId/resume", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有幫我盯著")
        return WatchRule.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun undoCreateWatch(watchId: String, request: WatchMutationRequest): WatchRule {
        val json = cloudCall("/v1/watches/$watchId/undo-create", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有幫我盯著")
        return WatchRule.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun triggerMeetingWatch(watchId: String, request: TriggerMeetingWatchRequest): WatchRule {
        val json = cloudCall("/v1/watches/$watchId/trigger-meeting", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有幫我盯著")
        return WatchRule.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
