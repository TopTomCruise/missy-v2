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
}
