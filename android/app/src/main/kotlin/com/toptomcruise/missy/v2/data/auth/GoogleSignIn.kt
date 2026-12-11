package com.toptomcruise.missy.v2.data.auth

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.toptomcruise.missy.v2.data.net.ApiException

/** Credential Manager 只做一件事：拿 Google ID token，換 session token 是 ApiClient 的事。 */
class GoogleSignIn(private val context: Context) {
    suspend fun idToken(webClientId: String): String {
        val option = GetGoogleIdOption.Builder()
            // 不限定已授權帳號：第一次登入也要選得到帳號。
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val response: GetCredentialResponse = try {
            CredentialManager.create(context).getCredential(context, request)
        } catch (error: GetCredentialException) {
            // 使用者取消或裝置沒有 Google 帳號：畫面顯示白話原因，不要讓憑證例外穿到上層。
            throw ApiException("credential_unavailable", 0, "無法取得 Google 帳號", null)
        }
        return GoogleIdTokenCredential.createFrom(response.credential.data).idToken
    }
}
