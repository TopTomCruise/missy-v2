package com.toptomcruise.missy.v2.data.auth

import android.app.Activity
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential

/**
 * 使用者主動按「用 Google 登入」時，Credential Manager 必須拿到 Activity context 才開得了選帳號視窗；
 * 這裡不保存 Activity，只在呼叫當下傳入，避免任何比 Activity 活得久的物件夾住它。
 */
class GoogleSignIn {
    suspend fun idToken(activity: Activity, webClientId: String): String {
        // 使用者主動登入用 GetSignInWithGoogleOption（不是靜默的 GoogleIdOption）。
        val option = GetSignInWithGoogleOption.Builder(webClientId).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val response = CredentialManager.create(activity).getCredential(activity, request)
        // 解析失敗（憑證資料不是 GoogleIdTokenCredential）由 AuthRepository 歸為 Other。
        return GoogleIdTokenCredential.createFrom(response.credential.data).idToken
    }
}
