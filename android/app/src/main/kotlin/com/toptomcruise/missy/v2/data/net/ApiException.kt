package com.toptomcruise.missy.v2.data.net

/** 雲端只回契約裡的錯誤碼；手機對照白話文案，不把上游訊息直接給使用者。 */
class ApiException(
    val code: String,
    val status: Int,
    override val message: String,
    val resetsAt: String? = null,
) : Exception(message) {
    /** 5xx、上游暫時不可用與斷網才重試；4xx 重送一百次也不會成功。 */
    val retryable: Boolean
        get() = status >= 500 || code == "upstream_unavailable" || code == "internal" || code == "network_unavailable"

    val isQuota: Boolean get() = code == "quota_exceeded" || status == 429
    val isUnauthorized: Boolean get() = status == 401 || code == "unauthorized"

    companion object {
        /** 斷網是整台手機的事：佇列要整批停下來，不是只停某個實體。 */
        const val CODE_NETWORK = "network_unavailable"

        /** 目前登入的不是這個帳號：不送，佇列原封不動留給它回來。 */
        const val CODE_UNAUTHORIZED = "unauthorized"

        fun network(cause: Throwable): ApiException =
            ApiException(CODE_NETWORK, 0, cause.message ?: "沒有網路", null)
    }
}

fun interface TokenProvider {
    fun sessionToken(): String?
}

fun interface DeviceIdProvider {
    fun deviceId(): String
}
