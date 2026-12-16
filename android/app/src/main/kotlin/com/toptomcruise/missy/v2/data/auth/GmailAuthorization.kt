package com.toptomcruise.missy.v2.data.auth

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Google 授權那一步的結果；授權碼只交給呼叫端放記憶體，不進 log、資料庫或例外訊息。 */
sealed interface GmailAuthOutcome {
    data class Authorized(val serverAuthCode: String) : GmailAuthOutcome
    data object Cancelled : GmailAuthOutcome
    data object Failed : GmailAuthOutcome
}

/**
 * 票 #60：用 Google Identity Services 的 Authorization API 在既有的 Google 登入上追加 gmail.readonly。
 * 只在使用者按下「連接 Gmail／重新連接」時呼叫（不在登入時）。需要同意畫面時交給 Google 自己的畫面；
 * 中斷連接只打雲端 DELETE，這裡不呼叫任何撤銷 API（撤銷會連登入授權一起撤掉）。
 */
class GmailAuthorization {
    suspend fun serverAuthCode(
        activity: Activity,
        webClientId: String,
        launchIntentSender: suspend (PendingIntent) -> Intent?,
    ): GmailAuthOutcome {
        val client = Identity.getAuthorizationClient(activity)
        val request = gmailAuthorizationRequest(webClientId)
        return try {
            val result = client.authorize(request).awaitResult()
            val authorized = if (result.hasResolution()) {
                val pendingIntent = result.pendingIntent ?: return GmailAuthOutcome.Cancelled
                val data = launchIntentSender(pendingIntent) ?: return GmailAuthOutcome.Cancelled
                client.getAuthorizationResultFromIntent(data)
            } else {
                result
            }
            val code = authorized.serverAuthCode
            if (code.isNullOrBlank()) GmailAuthOutcome.Cancelled else GmailAuthOutcome.Authorized(code)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.statusCode == CommonStatusCodes.CANCELED || error.statusCode == SIGN_IN_CANCELLED) {
                GmailAuthOutcome.Cancelled
            } else {
                GmailAuthOutcome.Failed
            }
        } catch (_: Exception) {
            GmailAuthOutcome.Failed
        }
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
        addOnSuccessListener { value -> if (continuation.isActive) continuation.resume(value) }
        addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(error) }
        addOnCanceledListener { if (continuation.isActive) continuation.cancel() }
    }

}

internal const val GMAIL_READONLY_SCOPE = "https://www.googleapis.com/auth/gmail.readonly"

/** GoogleSignInStatusCodes.SIGN_IN_CANCELLED：使用者在 Google 畫面按取消時另一個常見的狀態碼。 */
private const val SIGN_IN_CANCELLED = 12501

/** 增量授權只多要 gmail.readonly；離線存取用 Missy 既有的 Google Web client id 換回一次性 server auth code。 */
internal fun gmailAuthorizationRequest(webClientId: String): AuthorizationRequest =
    AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(GMAIL_READONLY_SCOPE)))
        .requestOfflineAccess(webClientId)
        .build()
