package com.toptomcruise.missy.v2.data.auth

import com.toptomcruise.missy.v2.BuildConfig
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

data class AuthState(
    val signedIn: Boolean,
    val workspaceId: String?,
    val missingClientId: Boolean,
)

/** 登入失敗只分使用者看得懂的三類；missingClientId 是設定問題，不呼叫 Google。 */
enum class SignInFailure {
    Cancelled,
    Network,
    Other,
    MissingClientId,
}

/** 測試用最小 session 介面；正式路徑由 SessionStore 實作（EncryptedSharedPreferences）。 */
internal interface SessionAccess {
    fun token(): String?
    fun workspaceId(): String?
    fun save(token: String, workspaceId: String?)
    fun clear()
}

private class StoreSession(private val store: SessionStore) : SessionAccess {
    override fun token(): String? = store.token()
    override fun workspaceId(): String? = store.workspaceId()
    override fun save(token: String, workspaceId: String?) = store.save(token, workspaceId)
    override fun clear() = store.clear()
}

class AuthRepository internal constructor(
    private val api: CloudApi,
    private val session: SessionAccess,
    private val googleToken: suspend (String) -> String,
    private val clientId: String,
) {
    constructor(api: ApiClient, store: SessionStore, google: GoogleSignIn) : this(
        api = api,
        session = StoreSession(store),
        googleToken = google::idToken,
        clientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
    )

    private val _state = MutableStateFlow(current())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    /**
     * Google 登入：ID token 只交給 /v1/auth/google，換回 Missy token 與 workspaceId。
     * workspaceId 必須一起存；startRecording 讀它，漏存會讓登入成功卻永遠顯示未登入。
     */
    suspend fun signInWithGoogle(): SignInFailure? {
        if (clientId.isEmpty()) {
            _state.value = current().copy(missingClientId = true)
            return SignInFailure.MissingClientId
        }
        val idToken = try {
            googleToken(clientId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            return classify(failure)
        }
        val google = try {
            api.googleSession(idToken)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            return classify(failure)
        }
        if (google.workspaceId.isBlank()) return SignInFailure.Other
        session.save(google.token, google.workspaceId)
        _state.value = current()
        return null
    }

    /**
     * 只在 debug build 可用：正式站（ENV !== local）這條路由回 404。
     * workspace 必須是 ws_dev_ 開頭，避免誤用本機登入打正式資料。
     */
    suspend fun signInDev(workspaceId: String) {
        check(BuildConfig.DEBUG) { "dev 登入只在 debug build" }
        val token = api.devSession(workspaceId)
        session.save(token, workspaceId)
        _state.value = current()
    }

    fun signOut() {
        session.clear()
        _state.value = current()
    }

    private fun current(): AuthState {
        val token = session.token()
        val workspace = session.workspaceId()
        return AuthState(
            // 只有 token、沒有 workspace 的舊 session 不能算登入：startRecording 會沒有租戶可用。
            signedIn = token != null && workspace != null,
            workspaceId = workspace,
            missingClientId = clientId.isEmpty(),
        )
    }

    private fun classify(failure: Throwable): SignInFailure = when {
        failure is ApiException && failure.code == "credential_unavailable" -> SignInFailure.Cancelled
        failure is ApiException && failure.code == "network_unavailable" -> SignInFailure.Network
        failure is IOException -> SignInFailure.Network
        else -> SignInFailure.Other
    }
}
