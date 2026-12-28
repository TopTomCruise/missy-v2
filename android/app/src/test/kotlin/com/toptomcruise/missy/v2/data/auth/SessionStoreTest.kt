package com.toptomcruise.missy.v2.data.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 真的 [SessionStore]：Tom 手機上就是舊版把 token 與 workspace 分開存的那種資料。
 * 更新後第一次讀要自己搬成一對，登入還在、帳號沒配錯；搬完只留一個 key。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SessionStoreTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val prefs by lazy { context.getSharedPreferences("missy_session_test", android.content.Context.MODE_PRIVATE) }
    private lateinit var store: SessionStore

    @Before
    fun freshStore() {
        prefs.edit().clear().commit()
        store = SessionStore(prefs)
    }

    @Test
    fun 舊版分開存的兩個key第一次讀就搬成一對而且登入還在() {
        prefs.edit().putString("session_token", "token_old").putString("workspace_id", "ws_old").commit()

        assertEquals(SessionPair("token_old", "ws_old"), store.session())
        assertEquals(SessionPair("token_old", "ws_old"), store.session())
        assertNull("舊的兩個 key 搬完就不在了", prefs.getString("session_token", null))
        assertNull(prefs.getString("workspace_id", null))
        assertNotNull("搬成一個成對的 key", prefs.getString("session_pair", null))
    }

    @Test
    fun 只有token沒有workspace不算登入() {
        prefs.edit().putString("session_token", "token_old").commit()
        assertNull(store.session())
    }

    @Test
    fun 新的寫法換帳號後讀到的就是新的一對() {
        store.save(SessionPair("token_jia", "ws_jia"))
        store.save(SessionPair("token_yi", "ws_yi"))
        assertEquals(SessionPair("token_yi", "ws_yi"), store.session())
    }

    @Test
    fun 登出只清帳號保留裝置id() {
        val device = store.deviceId()
        store.save(SessionPair("token_jia", "ws_jia"))
        store.clear()

        assertNull(store.session())
        assertEquals("裝置 id 不跟著帳號清掉", device, store.deviceId())
    }

    @Test
    fun 過期記號存下來重開App還在() {
        store.save(SessionPair("token_jia", "ws_jia"))
        store.markExpired()

        assertEquals("重開後還是同一組登入", SessionPair("token_jia", "ws_jia"), SessionStore(prefs).session())
        assertTrue("重開後看得到過期", SessionStore(prefs).expired())
    }

    @Test
    fun 換了登入過期記號就清掉() {
        store.save(SessionPair("token_jia", "ws_jia"))
        store.markExpired()
        // 延長（同一個帳號、新 token）也算換了登入：舊的記號不再成立。
        store.save(SessionPair("token_jia_renewed", "ws_jia"))

        assertFalse(store.expired())
        assertFalse(SessionStore(prefs).expired())
    }

    @Test
    fun 登出就沒有過期記號() {
        store.save(SessionPair("token_jia", "ws_jia"))
        store.markExpired()
        store.clear()

        assertFalse(store.expired())
        assertFalse("登出後再登入不該還掛著上一個人的過期記號", SessionStore(prefs).apply {
            save(SessionPair("token_yi", "ws_yi"))
        }.expired())
    }

    @Test
    fun 離線登出待重試的推播註銷會跨clear保留且可清除() {
        store.save(SessionPair("token_jia", "ws_jia"))
        store.savePendingPushRevocation("ws_jia", "token_jia")
        store.savePushRevokeCredential("ws_jia", "prv_ws_jia.cred")
        store.savePendingPushRevokeCredential("ws_jia", "prv_ws_jia.pending")
        store.clear()

        assertEquals(mapOf("ws_jia" to "token_jia"), store.pendingPushRevocations())
        assertEquals(mapOf("ws_jia" to "prv_ws_jia.pending"), store.pendingPushRevokeCredentials())
        assertEquals(mapOf("ws_jia" to "prv_ws_jia.cred"), store.pushRevokeCredentials())
        store.clearPendingPushRevocation("ws_jia", "token_other")
        assertEquals(mapOf("ws_jia" to "token_jia"), store.pendingPushRevocations())
        store.clearPendingPushRevocation("ws_jia", "token_jia")
        store.clearPendingPushRevokeCredential("ws_jia", "prv_ws_jia.pending")
        store.clearPushRevokeCredential("ws_jia", "prv_ws_jia.cred")
        assertTrue(store.pendingPushRevocations().isEmpty())
        assertTrue(store.pendingPushRevokeCredentials().isEmpty())
        assertTrue(store.pushRevokeCredentials().isEmpty())
    }

    @Test
    fun 延長的登入一次寫成一對重開還完整() {
        store.save(SessionPair("token_jia", "ws_jia"))
        store.save(SessionPair("token_jia_renewed", "ws_jia"))

        assertEquals(SessionPair("token_jia_renewed", "ws_jia"), SessionStore(prefs).session())
        assertNull("舊的兩個 key 不再存在", prefs.getString("session_token", null))
    }
}
