package com.toptomcruise.missy.v2.data.net

/** 雲端只回契約裡的錯誤碼；手機對照白話文案，不把上游訊息直接給使用者。 */
class ApiException(
    val code: String,
    val status: Int,
    override val message: String,
    val resetsAt: String? = null,
    /** `mutation_in_progress` 時雲端說多久之後可以重送；其他情形沒意義。 */
    val retryAfterMs: Long = DEFAULT_PROCESSING_RETRY_MS,
    /** 用戶端等不到回應（讀取／呼叫逾時）：判斷要記成逾時，不是一般斷網。 */
    val timedOut: Boolean = false,
) : Exception(message) {
    /** 5xx、上游暫時不可用、斷網與「還在處理」才重試；4xx 重送一百次也不會成功。 */
    val retryable: Boolean
        get() = status >= 500 || code == "upstream_unavailable" || code == "internal" ||
            code == "network_unavailable" || isProcessing

    /**
     * 同一個 `client_mutation_id` 已經有一筆在雲端處理中（票 #164）：
     * 這不是被拒絕，換 id 重送會白白多做一次，等一下用同一個 id 再送就好。
     */
    val isProcessing: Boolean get() = code == CODE_IN_PROGRESS

    val isQuota: Boolean get() = code == "quota_exceeded" || status == 429
    val isUnauthorized: Boolean get() = status == 401 || code == "unauthorized"
    val isTimeout: Boolean get() = timedOut || code == "timeout" || status == 504

    companion object {
        /** 斷網是整台手機的事：佇列要整批停下來，不是只停某個實體。 */
        const val CODE_NETWORK = "network_unavailable"

        /** 讀檔供應商這陣子讀不了（票 #527）：不是沒送到。 */
        const val CODE_READER_UNAVAILABLE = "reader_unavailable"

        /** 目前登入的不是這個帳號：不送，佇列原封不動留給它回來。 */
        const val CODE_UNAUTHORIZED = "unauthorized"

        /** 雲端說「這個動作還在處理」（票 #164；`errors.ts` 的 `mutation_in_progress`）。 */
        const val CODE_IN_PROGRESS = "mutation_in_progress"

        /** 雲端沒說多久就等這麼久：太短會一直打，太長使用者以為卡住。 */
        const val DEFAULT_PROCESSING_RETRY_MS = 2_000L

        fun network(cause: Throwable): ApiException =
            ApiException(CODE_NETWORK, 0, cause.message ?: "沒有網路", null)

        fun timeout(cause: Throwable): ApiException =
            ApiException(CODE_NETWORK, 0, cause.message ?: "回應逾時", null, timedOut = true)
    }
}

fun interface TokenProvider {
    fun sessionToken(): String?
}

fun interface DeviceIdProvider {
    fun deviceId(): String
}
