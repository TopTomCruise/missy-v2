package com.toptomcruise.missy.v2.data.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
}
