package com.toptomcruise.missy.v2

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.auth.SessionStore
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 只用於模擬器 Android 14+ 鎖屏＋Doze 實測；由 adb 分兩次執行先寫入測試 session，再走真的待錄流程。 */
@RunWith(AndroidJUnit4::class)
class ArmedEmulatorTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    @Test
    fun seedFictionalSession() {
        SessionStore(context).save(SessionPair("token_emulator", "ws_emulator"))
    }

    @Test
    fun autoStartUnderLockAndDoze() {
        val calendarId = InstrumentationRegistry.getArguments().getString("calendarId") ?: error("缺少 calendarId")
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        val app = context.applicationContext as MissyApp
        await(30_000) { app.container.account != null && app.container.account!!.repository.calendar.value.catalogLoaded }
        val account = app.container.account!!
        val repo = account.repository
        repo.refreshCalendarPermission()
        await(15_000) { repo.calendar.value.allowed }
        repo.setCalendarSelected(calendarId, true)
        await(15_000) { repo.calendarSnapshot()?.events?.any { it.title == "待錄模擬行程" } == true }
        val event = repo.calendarSnapshot()!!.events.first { it.title == "待錄模擬行程" }
        val key = event.storageString()
        val leadMs = event.startMs - System.currentTimeMillis()
        Log.i(TAG, "event key=$key leadMs=$leadMs")
        assertTrue("假行程應在未來 1～4 分鐘內：leadMs=$leadMs", leadMs in 60_000..240_000)
        assertNull("到點前還沒有錄音場次", account.vault.allSessions().firstOrNull { it.meeting_id == key })

        assertTrue("待錄要啟用", repo.enableArmed())
        assertNotNull("勾選行程", repo.toggleArmedEvent(key, true))
        await(10_000) {
            context.getSystemService(NotificationManager::class.java).activeNotifications.any {
                it.notification.extras.getString("android.title") == "待錄中"
            }
        }
        Log.i(TAG, "ARMED_READY notification=待錄中 startAt=${event.startMs}")
        await(240_000) {
            val session = account.vault.allSessions().firstOrNull { it.meeting_id == key }
            val live = RecordingRuntime.live.value
            if (session != null && live != null) {
                Log.i(TAG, "AUTO_STARTED session=${session.recording_id} live=${live.recordingId} elapsedMs=${live.elapsedMs}")
                true
            } else false
        }
        val session = account.vault.allSessions().firstOrNull { it.meeting_id == key }
        assertNotNull("時間到要真的自動開錄（有場次）", session)
        assertNotNull("時間到要真的自動開錄（麥克風收音中）", RecordingRuntime.live.value)
        Log.i(TAG, "PASS autoStartUnderLockAndDoze session=${session?.recording_id}")
        activity.finish()
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(500)
        }
        assertTrue("等候逾時 ${timeoutMs}ms", condition())
    }

    companion object {
        private const val TAG = "ArmedEmulator"
    }
}
