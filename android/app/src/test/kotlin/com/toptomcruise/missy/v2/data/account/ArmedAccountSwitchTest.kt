package com.toptomcruise.missy.v2.data.account

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.armed.ArmedStore
import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 票 #257：換帳號或登出時待錄關閉、排程收回；選擇留在原本帳號的 Vault，不跨帳號。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class ArmedAccountSwitchTest : AccountSwitchTestBase() {
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock
    override val appZone: ZoneId get() = ZoneId.of("Asia/Taipei")

    @Test
    fun `換帳號與登出收回待錄鬧鐘，選擇留在原本帳號的 Vault`() = runBlocking {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val choices = JSONObject().put("date", "2026-12-18").put("map", JSONObject().put("work|ev1|0", true)).toString()
        jia.vault.putSetting(ArmedStore.KEY_UNTIL, (clock.now + 3_600_000).toString())
        jia.vault.putSetting(ArmedStore.KEY_CHOICES, choices)
        ReminderAlarms(context).scheduleArmedAt(clock.now + 60_000)
        assertTrue("先排著待錄鬧鐘", alarms().isNotEmpty())

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertNull("換帳號後甲的待錄要關閉", jia.vault.setting(ArmedStore.KEY_UNTIL))
        assertTrue("換帳號後收回甲的待錄鬧鐘", alarms().isEmpty())
        assertTrue("甲的選擇留在甲的 Vault", jia.vault.setting(ArmedStore.KEY_CHOICES).orEmpty().contains("work|ev1|0"))
        assertNull("乙看不到甲的選擇", yi.vault.setting(ArmedStore.KEY_CHOICES))

        yi.vault.putSetting(ArmedStore.KEY_UNTIL, (clock.now + 3_600_000).toString())
        ReminderAlarms(context).scheduleArmedAt(clock.now + 60_000)
        assertTrue(alarms().isNotEmpty())
        app.signedOut()
        assertNull("登出後待錄關閉", yi.vault.setting(ArmedStore.KEY_UNTIL))
        assertTrue("登出後收回待錄鬧鐘", alarms().isEmpty())
    }
}
