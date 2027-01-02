package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.FirstRunStatus
import com.toptomcruise.missy.v2.OnboardingDemo
import com.toptomcruise.missy.v2.OnboardingDemoRequest

/** 票 #498：這個帳號已經有資料了嗎。null＝這個雲端答不出來（還沒有這個端點）。 */
suspend fun CloudCallApi.firstRunHasData(): Boolean? {
    val json = try {
        cloudCall("/v1/first-run", null) ?: return null
    } catch (error: ApiException) {
        // 雲端比手機舊時不能把新帳號擋在外面。
        if (error.status == 404) return null
        throw error
    }
    return FirstRunStatus.newBuilder().also { ProtoJson.parseInto(json, it) }.hasData
}

/** `POST /v1/onboarding/demo`：照填的內容產生示範客戶。null＝這個雲端做不出來。 */
suspend fun CloudCallApi.onboardingDemo(company: String, sells: String, target: String): OnboardingDemo? {
    val request = OnboardingDemoRequest.newBuilder().setCompany(company).setSells(sells).setTarget(target).build()
    val json = cloudCall("/v1/onboarding/demo", ProtoJson.write(request)) ?: return null
    return OnboardingDemo.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
}
