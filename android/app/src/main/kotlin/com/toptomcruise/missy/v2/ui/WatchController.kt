package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.CreateWatchRequest
import com.toptomcruise.missy.v2.CreateWatchResponse
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.data.state.MissyRepository

/** 票 #434：對話與商機頁共用的「幫我盯著」控制器，統一走同一個 [WatchCoordinator]。 */
internal class WatchController(private val repository: () -> MissyRepository?) {
    fun find(watchId: String): WatchRule? =
        repository()?.watches?.watches?.value?.firstOrNull { it.watchId == watchId }

    suspend fun create(request: CreateWatchRequest): Result<CreateWatchResponse> =
        repository()?.watches?.create(request) ?: Result.failure(IllegalStateException("尚未登入"))

    suspend fun update(watchId: String, request: UpdateWatchRequest): Result<WatchRule> =
        repository()?.watches?.update(watchId, request) ?: Result.failure(IllegalStateException("尚未登入"))

    suspend fun stop(watchId: String): Result<WatchRule> =
        repository()?.watches?.stop(watchId) ?: Result.failure(IllegalStateException("尚未登入"))

    suspend fun resume(watchId: String): Result<WatchRule> =
        repository()?.watches?.resume(watchId) ?: Result.failure(IllegalStateException("尚未登入"))

    suspend fun undoCreate(watchId: String): Result<WatchRule> =
        repository()?.watches?.undoCreate(watchId) ?: Result.failure(IllegalStateException("尚未登入"))
}
