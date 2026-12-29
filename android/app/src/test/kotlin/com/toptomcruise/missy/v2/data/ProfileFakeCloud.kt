package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.UpdateUserProfileRequest
import com.toptomcruise.missy.v2.UpdateUserProfileResult
import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileAudioResult
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson

/**
 * 票 #495：自我介紹的雲端照規則留著——同一個編號重送拿回同一份回覆；有一欄被別處改過整批 409。
 * 走正式的 [CloudApi.updateProfile]（真的組 JSON、解 JSON），其他端點交給 [base]。
 */
class ProfileFakeCloud(val base: DealFakeCloud = DealFakeCloud()) : CloudApi by base {
    var profile: UserProfile = UserProfile.getDefaultInstance()
    val writes = mutableListOf<UpdateUserProfileRequest>()
    private val receipts = mutableMapOf<String, String>()

    /** 下一次寫入：雲端記下了，回應在路上掉了。 */
    var loseReplyOnce = false

    /** 送進來的錄音，和「聽到什麼」。 */
    val audio = mutableListOf<ByteArray>()
    var hear: (ByteArray) -> UserProfileAudioResult = { UserProfileAudioResult.getDefaultInstance() }

    override suspend fun updateProfile(request: UpdateUserProfileRequest): UserProfile = super<CloudApi>.updateProfile(request)

    override suspend fun currentProfile(): UserProfile? = super<CloudApi>.currentProfile()

    override suspend fun profileAudio(wav: ByteArray): UserProfileAudioResult {
        audio += wav
        return hear(wav)
    }

    override suspend fun cloudCall(path: String, bodyJson: String?): String? {
        if (path != "/v1/profile") return base.cloudCall(path, bodyJson)
        if (bodyJson == null) return ProtoJson.write(profile)
        val request = UpdateUserProfileRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        writes += request
        val saved = receipts.getOrPut(request.clientMutationId) {
            apply(request.changesList)
            ProtoJson.write(UpdateUserProfileResult.newBuilder().setProfile(profile))
        }
        if (loseReplyOnce) {
            loseReplyOnce = false
            throw ApiException.network(java.io.IOException("回應在網路途中遺失"))
        }
        return saved
    }

    private fun apply(changes: List<UserProfileChange>) {
        if (changes.any { value(it.field) != it.previous && value(it.field) != it.value }) {
            throw ApiException("conflict", 409, "這份自我介紹剛在別處改過，沒有改。")
        }
        val next = profile.toBuilder()
        changes.forEach {
            when (it.field) {
                UserProfileField.USER_PROFILE_FIELD_COMPANY -> next.company = it.value
                UserProfileField.USER_PROFILE_FIELD_SELLS -> next.sells = it.value
                UserProfileField.USER_PROFILE_FIELD_TARGET -> next.target = it.value
                else -> next.other = it.value
            }
        }
        profile = next.build()
    }

    private fun value(field: UserProfileField) = when (field) {
        UserProfileField.USER_PROFILE_FIELD_COMPANY -> profile.company
        UserProfileField.USER_PROFILE_FIELD_SELLS -> profile.sells
        UserProfileField.USER_PROFILE_FIELD_TARGET -> profile.target
        else -> profile.other
    }
}
