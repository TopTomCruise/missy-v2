package com.toptomcruise.missy.v2.data.push

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.toptomcruise.missy.v2.BuildConfig
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * 票 #487：Firebase 只用無內容資料訊息。憑據從 BuildConfig（local.properties）讀，
 * 未設定時不初始化也不打任何 Firebase 服務；測試與未設定的建置都能編譯、啟動。
 */
object FirebasePushClient {
    fun initialize(context: Context): Boolean {
        val appId = BuildConfig.FIREBASE_APPLICATION_ID
        val apiKey = BuildConfig.FIREBASE_API_KEY
        val projectId = BuildConfig.FIREBASE_PROJECT_ID
        val senderId = BuildConfig.FIREBASE_SENDER_ID
        if (appId.isBlank() || apiKey.isBlank() || projectId.isBlank() || senderId.isBlank()) return false
        if (FirebaseApp.getApps(context).isEmpty()) {
            val options = FirebaseOptions.Builder()
                .setApplicationId(appId)
                .setApiKey(apiKey)
                .setProjectId(projectId)
                .setGcmSenderId(senderId)
                .build()
            FirebaseApp.initializeApp(context, options)
        }
        return true
    }

    suspend fun currentToken(context: Context): String? {
        if (FirebaseApp.getApps(context).isEmpty()) return null
        return suspendCancellableCoroutine { continuation ->
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                if (!continuation.isActive) return@addOnCompleteListener
                val token = if (task.isSuccessful) task.result?.takeIf { it.isNotBlank() } else null
                continuation.resume(token)
            }
        }
    }
}
