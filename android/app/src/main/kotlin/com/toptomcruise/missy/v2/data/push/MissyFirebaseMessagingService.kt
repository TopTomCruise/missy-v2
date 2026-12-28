package com.toptomcruise.missy.v2.data.push

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.toptomcruise.missy.v2.ContainerOwner

/**
 * 票 #487：FCM 無內容門鈴接收器。收到訊號只在目前帳號看得到那一場時排背景拉回，
 * 不在這裡解析任何內容、不發系統通知（本機通知由 ProcessingCoordinator 落地草稿後才發）。
 */
class MissyFirebaseMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val signal = PushDoorbell.parse(message.data) ?: return
        val container = (application as? ContainerOwner)?.container ?: return
        container.accounts.handleDoorbell(signal)
    }

    override fun onNewToken(token: String) {
        if (token.isBlank()) return
        val container = (application as? ContainerOwner)?.container ?: return
        container.onPushToken(token)
    }
}
