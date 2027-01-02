package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.UpdateUserProfileRequest
import com.toptomcruise.missy.v2.UpdateUserProfileResult
import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileAudioResult

private const val TOO_OLD = "這個版本的雲端還不能記自我介紹"

/** 自我介紹的雲端端點（票 #495）。 */
interface ProfileApi : CloudCallApi {
    /** `POST /v1/profile`：同一個編號重送只生效一次；被別處改過回 409。 */
    suspend fun updateProfile(request: UpdateUserProfileRequest): UserProfile {
        val json = cloudCall("/v1/profile", ProtoJson.write(request)) ?: throw ApiException("unsupported_action", 400, TOO_OLD)
        return UpdateUserProfileResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build().profile
    }

    /** `GET /v1/profile`：現在記得的那一份；沒有接雲端的實作回 null。 */
    suspend fun currentProfile(): UserProfile? {
        val json = cloudCall("/v1/profile", null) ?: return null
        return UserProfile.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/profile/audio`：整段 WAV 交給雲端聽；雲端不寫資料、不保存錄音。 */
    suspend fun profileAudio(wav: ByteArray): UserProfileAudioResult = throw ApiException("unsupported_action", 400, TOO_OLD)

    /** 票 #498：問卷裡按單一題的麥克風，[field] 是 company／sells／target。 */
    suspend fun profileAudio(wav: ByteArray, field: String): UserProfileAudioResult = profileAudio(wav)
}
