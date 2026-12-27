package com.toptomcruise.missy.v2.data.handoff

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OTHER_WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.ui.LeaveTestApp
import java.io.File
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 票 #485：Android 交接入口（簽章廣播進來的 payload）到本機收件回執。
 * 長通話單檔在本機切成標準多段；未登入退回等待、重送去重、切帳號不混寫。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = LeaveTestApp::class)
class LongCallHandoffReceiverTest : AccountSwitchTestBase() {
    override val appClock get() = clock
    override val appZone: ZoneId get() = ZoneId.of("Asia/Taipei")

    @Test
    fun `接收器收長通話自動分段_未登入退回等待_重送去重_換帳號不混寫`() {
        val app = launchApp()
        (ApplicationProvider.getApplicationContext<LeaveTestApp>()).container = app
        val handoffId = "hnd_receiver_long"
        val duration = 15 * 60_000L
        val payload = HandoffFixtures.longPayload(handoffId, duration)
        val uri = Uri.parse(HandoffFixtures.segmentUri(handoffId, 1))
        val recordingId = HandoffProtocol.recordingIdFor(handoffId)
        val receiver = RecorderHandoffReceiver()

        // 未登入：不讀檔、不寫任何東西，回 NOT_SIGNED_IN 讓助手留著重送。
        receiver.handleHandoff(context, payload)
        val waiting = lastAck()
        assertTrue(waiting, waiting.contains(""""handoffId":"$handoffId""""))
        assertTrue(waiting, waiting.contains(""""status":"REJECTED""""))
        assertTrue(waiting, waiting.contains(""""problem":"${HandoffAck.NOT_SIGNED_IN}""""))
        assertFalse(File(context.filesDir, "recordings/$WORKSPACE/$recordingId").exists())

        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        shadowOf(context.contentResolver).registerInputStream(uri, HandoffFixtures.SyntheticWavStream(duration))
        receiver.handleHandoff(context, payload)
        val storedAck = lastAck()
        assertTrue(storedAck, storedAck.contains(""""status":"${HandoffProtocol.STATUS_STORED}""""))
        val session = account.vault.session(recordingId)
        assertNotNull("長通話要收成一場", session)
        assertEquals(2L, session!!.segment_count)
        assertEquals(2, account.vault.segments(recordingId).size)
        assertEquals(CallHandoffStore.STATUS_STORED, account.vault.handoffReceipt(handoffId)!!.status)
        assertEquals(1, queuedProcessing(recordingId).count { it.state == WorkInfo.State.ENQUEUED })

        // 助手重送同一份：仍回 STORED，不多一場、不多片段、不多排一次處理。
        shadowOf(context.contentResolver).registerInputStream(uri, HandoffFixtures.SyntheticWavStream(duration))
        receiver.handleHandoff(context, payload)
        assertTrue(lastAck().contains(""""status":"${HandoffProtocol.STATUS_STORED}""""))
        assertEquals(1, account.vault.allSessions().count { it.recording_id == recordingId })
        assertEquals(2, account.vault.segments(recordingId).size)
        assertEquals(1, queuedProcessing(recordingId).count { it.state == WorkInfo.State.ENQUEUED })

        // 換到另一個帳號重送：不替乙建場、不寫乙的檔、甲的音檔仍在。
        app.signIn(OTHER_WORKSPACE)
        val other = app.currentAccount()
        receiver.handleHandoff(context, payload)
        val otherAck = lastAck()
        assertTrue(otherAck, otherAck.contains(""""problem":"${HandoffAck.OTHER_ACCOUNT}""""))
        assertTrue(other.vault.allSessions().isEmpty())
        assertFalse(File(context.filesDir, "recordings/$OTHER_WORKSPACE/$recordingId").exists())
        account.vault.segments(recordingId).forEach { segment ->
            assertTrue("甲的分段檔不能被乙的重送弄丟：${segment.file_path}", File(segment.file_path).isFile)
        }
    }

    private fun lastAck(): String =
        shadowOf(context).broadcastIntents.last { it.action == HandoffProtocol.ACTION_HANDOFF_ACK }
            .getStringExtra(HandoffProtocol.EXTRA_PAYLOAD).orEmpty()
}
