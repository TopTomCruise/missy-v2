package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.FirstRunStatus
import com.toptomcruise.missy.v2.OnboardingDemo
import com.toptomcruise.missy.v2.OnboardingDemoRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchRequest
import com.toptomcruise.missy.v2.SaveCompanyInfoBatchResult
import com.toptomcruise.missy.v2.UpdateUserProfileRequest
import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileAudioResult
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import kotlinx.coroutines.CompletableDeferred

/** 票 #498：第一次打開的兩個端點；自我介紹、公司資料、品牌照原本的替身。 */
class OnboardingFakeCloud(
    val profiles: ProfileFakeCloud = ProfileFakeCloud(),
    val info: CompanyInfoFakeCloud = CompanyInfoFakeCloud(profiles.base),
) : CloudApi by profiles {
    val core: FakeCloudApi get() = profiles.base.base

    /** null＝舊雲端答不出來。 */
    var hasData: Boolean? = false
    var firstRunDown = false
    /** 還沒有這個端點的雲端。 */
    var firstRunMissing = false
    var firstRunCalls = 0

    val demoRequests = mutableListOf<OnboardingDemoRequest>()
    var demoDown = false
    /** 放了才回：測「生成很慢」。 */
    var demoGate: CompletableDeferred<Unit>? = null

    /** 單題錄音帶上來的欄位。 */
    val heardFields = mutableListOf<String>()
    /** 放了才回：測「還在聽」。 */
    var hearGate: CompletableDeferred<Unit>? = null

    override suspend fun cloudCall(path: String, bodyJson: String?): String? = when {
        path == "/v1/first-run" -> {
            firstRunCalls++
            if (firstRunDown) throw ApiException.network(java.io.IOException("連不上"))
            if (firstRunMissing) throw ApiException("not_found", 404, "找不到")
            hasData?.let { ProtoJson.write(FirstRunStatus.newBuilder().setHasData(it)) }
        }
        path == "/v1/onboarding/demo" -> {
            demoRequests += OnboardingDemoRequest.newBuilder().also { ProtoJson.parseInto(checkNotNull(bodyJson), it) }.build()
            demoGate?.await()
            if (demoDown) throw ApiException("upstream_unavailable", 502, "示範暫時做不出來")
            ProtoJson.write(DEMO)
        }
        path.startsWith("/v1/company-info") -> info.cloudCall(path, bodyJson)
        else -> profiles.cloudCall(path, bodyJson)
    }

    override suspend fun updateProfile(request: UpdateUserProfileRequest): UserProfile = super<CloudApi>.updateProfile(request)

    override suspend fun currentProfile(): UserProfile? = super<CloudApi>.currentProfile()

    override suspend fun saveCompanyInfoBatch(request: SaveCompanyInfoBatchRequest): SaveCompanyInfoBatchResult =
        super<CloudApi>.saveCompanyInfoBatch(request)

    override suspend fun profileAudio(wav: ByteArray): UserProfileAudioResult {
        hearGate?.await()
        return profiles.profileAudio(wav)
    }

    override suspend fun profileAudio(wav: ByteArray, field: String): UserProfileAudioResult {
        heardFields += field
        hearGate?.await()
        return profiles.profileAudio(wav)
    }

    companion object {
        val DEMO: OnboardingDemo = OnboardingDemo.newBuilder()
            .setCustomer("青嵐智造")
            .setContact("陳經理")
            .setNextStep("約下週看測試機需求")
            .setTodo("寄規格表給陳經理")
            .setStage(DealStage.DEAL_STAGE_PROPOSAL)
            .setLastTalk("聊到訓練模型的算力不夠")
            .setNeed("短期要多一批 GPU")
            .addConcerns("交期多久")
            .build()
    }
}
