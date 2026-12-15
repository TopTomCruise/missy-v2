package com.toptomcruise.missy.v2.data.auth

/**
 * 一次登入的結果：token 配它的 workspace。兩者只能一起讀、一起寫，
 * 分兩次讀會拿到半新半舊的一對，把甲的 token 配乙的 workspace 送出去。
 */
data class SessionPair(
    val token: String,
    val workspaceId: String,
)

/**
 * 這台手機記得的身分。帳號那一組只透過 [session] 拿自己的 token：
 * 目前登入的不是自己就回 null，當作沒登入；[deviceId] 跟帳號無關，換帳號不變。
 */
interface SessionSource {
    fun session(): SessionPair?
    fun deviceId(): String
}

/** 讀一對、寫一對；正式的實作只有 [SessionStore]（EncryptedSharedPreferences）。 */
interface SessionAccess : SessionSource {
    fun save(session: SessionPair)
    fun clear()

    /**
     * 雲端說目前這個登入過期了。只是記號，不動登入本身：資料、錄音與背景工作都留著，
     * 用同一個帳號登回來就清掉，[save]／[clear] 也會清（換帳號、延長、登出都算）。
     * 沒實作的替身就是「不會過期」，只有真的存得下手機的才需要覆寫。
     */
    fun markExpired() = Unit

    /** 現在這個登入被雲端回過 401；重開 App 仍在，換了登入就沒有。 */
    fun expired(): Boolean = false
}

/** `x-missy-session`：同一個帳號、重新算 30 天的新登入。 */
const val SESSION_HEADER = "x-missy-session"

/**
 * 回應帶回來的登入 token。空白、超過長度、含空白或控制字元（例如被截成兩行的）都不算：
 * 不覆蓋現在這一個，也不能讓手機壞在存檔上。
 */
internal fun renewedToken(raw: String?): String? {
    val token = raw?.trim().orEmpty()
    if (token.isEmpty() || token.length > MAX_TOKEN_LENGTH) return null
    if (token.any { it <= ' ' || it == '\u007F' }) return null
    return token
}

private const val MAX_TOKEN_LENGTH = 4096

/**
 * 每個帶登入的請求回來時的回報口：回應帶新登入就存起來，401 就記成過期。
 * 真正的呼叫端是 [com.toptomcruise.missy.v2.data.net.ApiClient]（見 [AuthRepository.watch]）；
 * [sentToken] 是這次請求帶出去的那一個，不是「現在存的那一個」。
 */
fun interface SessionWatch {
    fun observed(sentToken: String, status: Int, freshToken: String?)
}
