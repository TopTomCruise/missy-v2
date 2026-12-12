package com.toptomcruise.missy.v2.data.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** C2／D8／D18 只分「有／沒有」網路；行動網路也算有（示意稿已定：任何網路都自動送出）。 */
class Connectivity(private val context: Context) : NetworkMonitor {
    override val online: Flow<Boolean> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val callback = object : ConnectivityManager.NetworkCallback() {
            /**
             * 這是 registerDefaultNetworkCallback，所以 onLost 就是預設網路沒了。
             * callback 裡不要再同步讀 getActiveNetwork／getNetworkCapabilities：Android 文件明說會讀到舊狀態。
             */
            override fun onLost(network: Network) {
                trySend(false)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                trySend(isOnline(capabilities))
            }
        }
        manager?.registerDefaultNetworkCallback(callback)
        // 初始值才需要同步讀一次；之後只信 callback 帶進來的 capabilities。
        trySend(current(manager))
        awaitClose { manager?.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    override fun isOnlineNow(): Boolean = current(context.getSystemService(ConnectivityManager::class.java))

    private fun current(manager: ConnectivityManager?): Boolean {
        val network = manager?.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)?.let(::isOnline) ?: false
    }

    /**
     * 上傳工作的 NetworkType.CONNECTED 要求 VALIDATED；畫面說有網路時，才真的會開始送。
     * 只有 INTERNET 但還沒驗證（例如連上 Wi-Fi 但出不去）不算可用。
     */
    private fun isOnline(capabilities: NetworkCapabilities): Boolean =
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
