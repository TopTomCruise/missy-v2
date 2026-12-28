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
    /** 雲端回過 401。只是記號：一樣算登入，資料、錄音與背景工作都留著；登回來就清掉。 */
    val expired: Boolean = false,
    /**
     * 登入序號：真的換了一個登入才 +1（登入、登出、登出所有裝置清掉登入）；同一個登入換發 token 不變。
     * 它是「這是哪一次登入」的唯一來源：登出後用同一個帳號登回來，signedIn 與 workspaceId 跟登出前
     * 一模一樣，只看那兩個值分不出「重新登入」與「同一份狀態再送一次」（票 #128）。
     */
    val loginEpoch: Long = 0,
)

/** 登出所有裝置的結果：已清掉本機登入 / 失敗可重試 / 途中換了新登入不再作用 / 錄音中先擋下。 */
enum class LogoutAllResult { SignedOut, Failed, Superseded, RecordingActive }

/** 登入失敗分成使用者看得懂的幾類；missingClientId 是設定問題，不呼叫 Google。 */
enum class SignInFailure {
    Cancelled,
    NoGoogleAccount,
    Network,
    Other,
    MissingClientId,

    /** 錄音中不能換成另一個帳號：停在原帳號，先停止錄音。 */
    RecordingActive,
}

class AuthRepository internal constructor(
    private val api: CloudApi,
    private val session: SessionAccess,
    private val googleToken: suspend (Activity, String) -> String,
    private val clientId: String,
    private val logoutAllRemote: suspend (String) -> Unit = { api.logoutAll() },
    /** 換帳號或登出前通知（票 #487：立刻註銷舊帳號的推播權杖）；失敗不擋切換。 */
    private val onSessionLeaving: (SessionPair) -> Unit = {},
    /** 登出所有裝置成功、雲端已清掉權杖：只清本機「已登記」記號，讓下次登入重登記。 */
    private val onSessionRevoked: (String) -> Unit = {},
) {
    constructor(api: ApiClient, store: SessionStore, google: GoogleSignIn) : this(
        api = api,
        session = store,
        googleToken = google::idToken,
        clientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
    )

    /**
     * 由「目前是哪一個帳號」的擁有者接上；沒接就沒有限制（單帳號測試與本機登入）。
     * 回 false 代表這次不能換過去，session 原封不動：登入傳目標帳號，登出傳 null，
     * 錄音中兩者都擋（先停止錄音，再換帳號）。
     */
    var canSwitchTo: (workspaceId: String?) -> Boolean = { true }

    private val _state = MutableStateFlow(current())
    val state: StateFlow<AuthState> = _state.asStateFlow()

    /**
     * 登入序號：只在真的換了一個登入（Google/dev 登入、登出、登出所有裝置清掉登入）時 +1，
     * 由 [session] 鎖保護；[observed] 的同登入換發 token 不遞增，所以換發後仍是同一個序號。
     */
    private var loginEpoch = 0L

    private data class LogoutAllStart(val workspaceId: String, val epoch: Long)

    /**
     * 帶登入的請求回來時的回報口（[com.toptomcruise.missy.v2.data.net.ApiClient] 接這一個）：
     * 成功的回應帶新登入就存，401 就記成過期。兩件事都只認「現在存的還是這次帶出去的那一個」，
     * 所以舊登入晚到的 401（換帳號、登出、已經存了更新的）不算。
     */
    fun observed(sentToken: String, status: Int, freshToken: String?) {
        val changed = synchronized(session) {
            val current = session.session() ?: return@synchronized false
            if (current.token != sentToken) return@synchronized false
            var changed = false
            when {
                // 401：只記過期。這個回應不算驗證成功，絕不從它收新登入（不然記號會立刻被清掉）。
                status == 401 -> {
                    session.markExpired()
                    changed = true
                }
                // 只有成功的回應才看換發：其他狀態碼一律不換登入、也不清過期記號。
                status in 200..299 -> {
                    val fresh = renewedToken(freshToken)
                    if (fresh != null && fresh != current.token) {
                        // 同一個帳號換一個登入：只換 token，workspace 不變，還是一次寫一對。
                        session.save(SessionPair(token = fresh, workspaceId = current.workspaceId))
                        changed = true
                    }
                }
            }
            changed
        }
        if (changed) _state.value = current()
    }

    /** 給建立雲端連線的人搓：每一組連線都回報到同一份登入。 */
    val watch: SessionWatch = SessionWatch { sent, status, fresh -> observed(sent, status, fresh) }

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
        if (!canSwitchTo(google.workspaceId)) {
            // 錄音中：停在原帳號，連 token 都不換，否則停止錄音後會用錯的身分寫回。
            _state.value = current()
            return SignInFailure.RecordingActive
        }
        synchronized(session) {
            val previous = session.session()
            if (previous != null && previous.workspaceId != google.workspaceId) onSessionLeaving(previous)
            session.save(SessionPair(token = google.token, workspaceId = google.workspaceId))
            loginEpoch++
        }
        _state.value = current()
        return null
    }

    /**
     * 只在 debug build 可用：正式站（ENV !== local）這條路由回 404。
     * workspace 必須是 ws_dev_ 開頭，避免誤用本機登入打正式資料。
     */
    suspend fun signInDev(workspaceId: String): SignInFailure? {
        check(BuildConfig.DEBUG) { "dev 登入只在 debug build" }
        if (!canSwitchTo(workspaceId)) return SignInFailure.RecordingActive
        val token = api.devSession(workspaceId)
        synchronized(session) {
            val previous = session.session()
            if (previous != null && previous.workspaceId != workspaceId) onSessionLeaving(previous)
            session.save(SessionPair(token = token, workspaceId = workspaceId))
            loginEpoch++
        }
        _state.value = current()
        return null
    }

    /** 錄音中不能登出；擋下來時 session 原封不動，回 [SignInFailure.RecordingActive]。 */
    fun signOut(): SignInFailure? {
        if (!canSwitchTo(null)) {
            _state.value = current()
            return SignInFailure.RecordingActive
        }
        synchronized(session) {
            val previous = session.session()
            if (previous != null) onSessionLeaving(previous)
            session.clear()
            loginEpoch++
        }
        _state.value = current()
        return null
    }

    /**
     * 登出所有裝置：呼叫雲端撤銷這個帳號先前發出的所有登入（含按的這台）。
     * 204 或 401 時，只要還是發起時的同一個登入（序號沒變；同登入換發的 token 一起算），就一律清掉本機登入；
     * 序號已變（途中換了新登入或新帳號）不清新登入、回報 Superseded，不讓結果作用到新帳號。
     * 網路失敗、5xx 或其他錯誤都不清登入；只清登入，不動任何本機資料。錄音中沿用既有規則先擋下。
     */
    suspend fun logoutAll(): LogoutAllResult {
        if (!canSwitchTo(null)) {
            _state.value = current()
            return LogoutAllResult.RecordingActive
        }
        val start = synchronized(session) {
            val current = session.session()?.takeIf { it.workspaceId.isNotBlank() } ?: return@synchronized null
            LogoutAllStart(current.workspaceId, loginEpoch)
        } ?: return LogoutAllResult.SignedOut
        var revoked = true
        try {
            logoutAllRemote(start.workspaceId)
        } catch (failure: ApiException) {
            // 401：這個登入已經被撤銷（例如上一次送達但回應遺失後重送），也一樣算登出。
            if (!failure.isUnauthorized) revoked = false
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            revoked = false
        }
        val applied = synchronized(session) {
            if (loginEpoch != start.epoch) return@synchronized false
            if (revoked) {
                // 同一個登入的換發 token 也是舊世代，雲端已撤銷，一起清掉。
                onSessionRevoked(start.workspaceId)
                session.clear()
                loginEpoch++
            }
            true
        }
        _state.value = current()
        return when {
            !applied -> LogoutAllResult.Superseded
            revoked -> LogoutAllResult.SignedOut
            else -> LogoutAllResult.Failed
        }
    }

    private fun current(): AuthState = synchronized(session) {
        // 一對一起讀：只有 token 或只有 workspace 的舊 session 不算登入。
        val current = session.session()?.takeIf { it.workspaceId.isNotBlank() }
        AuthState(
            signedIn = current != null,
            workspaceId = current?.workspaceId,
            missingClientId = clientId.isEmpty(),
            // 過期只是一個記號，signedIn 的意思不變：畫面照樣讀得到資料、改得了東西。
            expired = current != null && session.expired(),
            loginEpoch = loginEpoch,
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
