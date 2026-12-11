package com.toptomcruise.missy.v2.data.auth

import com.toptomcruise.missy.v2.BuildConfig
import com.toptomcruise.missy.v2.data.net.ApiClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AuthState(
    val signedIn: Boolean,
    val workspaceId: String?,
    val missingClientId: Boolean,
)

class AuthRepository(
    private val api: ApiClient,
    private val store: SessionStore,
    private val google: GoogleSignIn,
) {
    private val _state = MutableStateFlow(current())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    /** Google 登入：ID token 只交給 /v1/auth/google，換回 Missy 自己的 session token。 */
    suspend fun signInWithGoogle() {
        val clientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
        if (clientId.isEmpty()) {
            _state.value = AuthState(false, null, missingClientId = true)
            error("尚未設定 Google Web client id")
        }
        val idToken = google.idToken(clientId)
        val token = api.googleSession(idToken)
        store.save(token, workspaceId = null)
        _state.value = current()
    }

    /**
     * 只在 debug build 可用：正式站（ENV !== local）這條路由回 404。
     * workspace 必須是 ws_dev_ 開頭，避免誤用本機登入打正式資料。
     */
    suspend fun signInDev(workspaceId: String) {
        check(BuildConfig.DEBUG) { "dev 登入只在 debug build" }
        val token = api.devSession(workspaceId)
        store.save(token, workspaceId)
        _state.value = current()
    }

    fun signOut() {
        store.clear()
        _state.value = current()
    }

    private fun current(): AuthState = AuthState(
        signedIn = store.token() != null,
        workspaceId = store.workspaceId(),
        missingClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID.isEmpty(),
    )
}
