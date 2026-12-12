package com.toptomcruise.missy.v2.data.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/**
 * 畫面說「有網路」時，上傳工作也要真的跑得動：只認 INTERNET＋VALIDATED。
 * callback 裡不能同步讀 active network（會拿到舊值），所以 onLost 直接送 false。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class ConnectivityTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager: ConnectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val shadow = shadowOf(manager).also { org.robolectric.shadows.ShadowConnectivityManager.reset() }
    private lateinit var network: android.net.Network
    private val info = ShadowNetworkInfo.newInstance(
        NetworkInfo.DetailedState.CONNECTED,
        ConnectivityManager.TYPE_WIFI,
        0,
        true,
        true,
    )

    @Before
    fun setUp() {
        shadow.setActiveNetworkInfo(info)
        network = requireNotNull(manager.activeNetwork) { "Robolectric 沒有預設網路" }
    }

    private fun capabilities(validated: Boolean): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (validated) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return capabilities
    }

    @Test
    fun lostReportsOfflineEvenWhenActiveNetworkStillLooksValid() = runBlocking {
        shadow.setNetworkCapabilities(network, capabilities(validated = true))
        val connectivity = Connectivity(context)
        val emitted = async(Dispatchers.Unconfined) { connectivity.online.take(2).toList() }
        yield()

        assertTrue("default network callback 沒有註冊", shadow.networkCallbacks.isNotEmpty())
        shadow.networkCallbacks.forEach { it.onLost(network) }

        assertEquals(listOf(true, false), withTimeout(2_000) { emitted.await() })
    }

    @Test
    fun capabilitiesCallbackUsesItsArgumentInsteadOfActiveNetwork() = runBlocking {
        shadow.setNetworkCapabilities(network, capabilities(validated = true))
        val connectivity = Connectivity(context)
        val emitted = async(Dispatchers.Unconfined) { connectivity.online.take(3).toList() }
        yield()

        val callback = shadow.networkCallbacks.first()
        callback.onCapabilitiesChanged(network, capabilities(validated = false))
        callback.onCapabilitiesChanged(network, capabilities(validated = true))

        assertEquals(listOf(true, false, true), withTimeout(2_000) { emitted.await() })
    }

    @Test
    fun internetWithoutValidationIsNotOnline() {
        shadow.setNetworkCapabilities(network, capabilities(validated = false))
        val connectivity = Connectivity(context)
        assertFalse(connectivity.isOnlineNow())

        shadow.setNetworkCapabilities(network, capabilities(validated = true))
        assertTrue(connectivity.isOnlineNow())
    }
}
