package com.toptomcruise.missy.v2.data.auth

import android.app.Activity
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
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

/** 登入失敗分成使用者看得懂的幾類；missingClientId 是設定問題，不呼叫 Google。 */
enum class SignInFailure {
    Cancelled,
    NoGoogleAccount,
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
    private val googleToken: suspend (Activity, String) -> String,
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
     * Activity 只在這次呼叫中傳給 Credential Manager，不會被存進這個 Repository。
     */
    suspend fun signInWithGoogle(activity: Activity): SignInFailure? =
        signIn { googleToken(activity, clientId) }

    /** JVM 測試用：直接注入取 token 的步驟，不必真的開 Credential Manager 或 Activity。 */
    internal suspend fun signInWithGoogle(fetchToken: suspend () -> String): SignInFailure? =
        signIn(fetchToken)

    private suspend fun signIn(fetchToken: suspend () -> String): SignInFailure? {
        if (clientId.isEmpty()) {
            _state.value = current().copy(missingClientId = true)
            return SignInFailure.MissingClientId
        }
        val idToken = try {
            fetchToken()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            return classifySignInFailure(failure)
        }
        val google = try {
            api.googleSession(idToken)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            return classifySignInFailure(failure)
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
}

/**
 * 登入失敗分類：Credential Manager 的取消、沒有帳號、其他錯誤要分開。
 * 舊版把全部 GetCredentialException 包成 credential_unavailable 再當成取消；
 * 現在 credential_unavailable 若真的從舊路徑出現，只能算 Other，不能冒充使用者取消。
 */
internal fun classifySignInFailure(failure: Throwable): SignInFailure = when (failure) {
    is GetCredentialCancellationException -> SignInFailure.Cancelled
    is NoCredentialException -> SignInFailure.NoGoogleAccount
    is GetCredentialException -> SignInFailure.Other
    is ApiException -> if (failure.code == "network_unavailable") SignInFailure.Network else SignInFailure.Other
    is IOException -> SignInFailure.Network
    else -> SignInFailure.Other
}
