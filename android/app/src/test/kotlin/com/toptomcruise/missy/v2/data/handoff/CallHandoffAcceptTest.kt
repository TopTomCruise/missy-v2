package com.toptomcruise.missy.v2.data.handoff

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 接收器收到交接之後，只用 Repository 對外的方法檢查（票 #181）：
 * 本機有一場錄音、各段都排進上傳、首頁的「正在處理」看得到、重送不會多出第二場、
 * 而且這條路不會長出麥克風錄音畫面。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class CallHandoffAcceptTest : AccountSwitchTestBase() {
    @Test
    fun `交接進來後本機多一場錄音且各段排進上傳`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()

        val stored = stored(account.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES))))

        assertNotNull("本機要有一場錄音", account.vault.session(stored.recordingId))
        val processing = runBlocking {
            withTimeout(10_000) { account.repository.processing(stored.recordingId).first() }
        }
        assertEquals(2, processing.segmentsTotal)
        assertTrue(
            "各段都要排進上傳：${processing.segmentStates}",
            processing.segmentStates.all { it == ProcessingCoordinator.PHASE_LOCAL },
        )
        assertTrue(
            "收下就排進既有 WorkManager 佇列",
            queuedProcessing(stored.recordingId).any { it.state == WorkInfo.State.ENQUEUED },
        )
        val home = runBlocking {
            withTimeout(10_000) { account.repository.home().first { it.processings.isNotEmpty() } }
        }
        assertEquals(
            "首頁的「正在處理」要有這一場",
            stored.recordingId,
            home.processings.single { it.recordingId == stored.recordingId }.recordingId,
        )
    }

    @Test
    fun `同一份交接重送只多一場錄音也不會多排一次工作`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()

        val first = stored(account.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES))))
        val second = stored(account.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES))))

        assertTrue(second.duplicate)
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, account.vault.allSessions().count { it.recording_id == first.recordingId })
        assertEquals(
            "同一場只有一個處理工作",
            1,
            queuedProcessing(first.recordingId).count { it.state == WorkInfo.State.ENQUEUED },
        )
    }

    @Test
    fun `曾同意過說明的舊帳號，小 app 傳來的通話照常收下且新場次寫 0`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        account.vault.putSetting("consent_version", "3")

        val stored = stored(account.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES))))

        val session = account.vault.session(stored.recordingId)
        assertNotNull("舊帳號照常收下通話", session)
        assertEquals("新錄音沒有顯示過說明，固定寫 0", 0L, session!!.consent_version)
        assertEquals(2, account.vault.segments(stored.recordingId).size)
    }

    @Test
    fun `交接不會長出麥克風錄音畫面`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()

        account.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES)))

        assertFalse("V2 沒有在錄音", RecorderState.capturing)
        assertNull("畫面上的錄音狀態仍是空的", account.repository.recording.value)
    }

    @Test
    fun `換成另一個帳號看不到上一場交接`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val mine = stored(app.currentAccount().repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES))))

        app.signIn(HandoffFixtures.OTHER_WORKSPACE)
        val theirs = app.currentAccount()

        assertNull(theirs.vault.session(mine.recordingId))
        val home = runBlocking {
            withTimeout(10_000) { theirs.repository.home().first() }
        }
        assertTrue(
            "乙的首頁不該出現甲的交接",
            home.processings.none { it.recordingId == mine.recordingId },
        )
    }

    @Test
    fun `replayAfterAccountSwitch 切到乙後重送同一份不替乙建場也不動甲的音檔`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val accountA = app.currentAccount()
        val mine = stored(accountA.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES))))
        val files = accountA.vault.segments(mine.recordingId).associate {
            it.file_path to File(it.file_path).readBytes().toList()
        }
        assertTrue(files.isNotEmpty())

        app.signIn(HandoffFixtures.OTHER_WORKSPACE)
        val accountB = app.currentAccount()
        val result = accountB.repository.acceptCallHandoff(handoff(), open(wavBytes(HandoffFixtures.LONG_CALL_BYTES)))

        assertEquals("同一份交接只屬於第一次收下它的帳號", CallHandoffResult.OtherAccount, result)
        assertTrue("乙不能因為重送多一場", accountB.vault.allSessions().isEmpty())
        assertEquals(
            "甲的音檔不能被乙覆寫或刪掉",
            files,
            accountA.vault.segments(mine.recordingId).associate {
                it.file_path to File(it.file_path).readBytes().toList()
            },
        )
    }


    @Test
    fun `長通話交接進來本機自動切成多段並只排一次處理`() {
        val app = launchApp()
        app.signIn(WORKSPACE)
        val account = app.currentAccount()
        val duration = 15 * 60_000L
        val longHandoff = handoff(
            handoffId = "hnd_accept_long",
            source = HandoffSource.LINE_CALL,
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )

        val first = stored(
            account.repository.acceptCallHandoff(longHandoff) { _: String -> HandoffFixtures.SyntheticWavStream(duration) },
        )

        val session = account.vault.session(first.recordingId)
        assertNotNull("長通話要建立一場錄音", session)
        assertEquals(duration, session!!.duration_ms)
        assertEquals(2L, session.segment_count)
        val processing = runBlocking {
            withTimeout(10_000) { account.repository.processing(first.recordingId).first() }
        }
        assertEquals(2, processing.segmentsTotal)
        assertTrue(processing.segmentStates.all { it == ProcessingCoordinator.PHASE_LOCAL })
        assertEquals(1, queuedProcessing(first.recordingId).count { it.state == WorkInfo.State.ENQUEUED })

        val again = stored(
            account.repository.acceptCallHandoff(longHandoff) { _: String -> throw AssertionError("重送不應再讀原檔") },
        )
        assertTrue(again.duplicate)
        assertEquals(first.recordingId, again.recordingId)
        assertEquals(2, account.vault.segments(first.recordingId).size)
        assertEquals(1, queuedProcessing(first.recordingId).count { it.state == WorkInfo.State.ENQUEUED })
    }

    private fun stored(result: CallHandoffResult): CallHandoffResult.Stored {
        assertTrue("預期收下：$result", result is CallHandoffResult.Stored)
        return result as CallHandoffResult.Stored
    }
}
