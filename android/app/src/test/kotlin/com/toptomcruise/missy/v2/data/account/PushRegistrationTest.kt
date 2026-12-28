package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TranscriptionJobState
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import com.toptomcruise.missy.v2.data.upload.ProcessingWorker
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.pendingTranscript
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import com.toptomcruise.missy.v2.transcriptionPullResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #487：裝置推播權杖依帳號登記／輪替／換帳號與登出立即註銷；
 * FCM 門鈴只喚醒目前帳號看得到的那一場，離線時交給 WorkManager 等連線。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class PushRegistrationTest : AccountSwitchTestBase() {
    @Test
    fun `登入後自動登記目前 FCM 權杖，權杖輪替再登記新權杖`() = runBlocking {
        val app = launchApp()
        app.onPushToken("fcm_token_first_0123456789")
        app.signIn("ws_jia")
        app.accounts.awaitPushRegistration()
        val jiaCloud = cloud("ws_jia").reference.fallback
        assertEquals(listOf("fcm_token_first_0123456789"), jiaCloud.pushRegisterCalls)

        // 同一權杖重複叫（App 重開／FCM 重送）不重複登記。
        app.onPushToken("fcm_token_first_0123456789")
        app.accounts.awaitPushRegistration()
        assertEquals(1, jiaCloud.pushRegisterCalls.size)

        // 權杖輪替：同一個帳號用新權杖再登記一次。
        app.onPushToken("fcm_token_rotated_0123456789")
        app.accounts.awaitPushRegistration()
        assertEquals(
            listOf("fcm_token_first_0123456789", "fcm_token_rotated_0123456789"),
            jiaCloud.pushRegisterCalls,
        )
    }

    @Test
    fun `換帳號與登出立即註銷舊帳號權杖，新帳號用自己的身分重新登記`() = runBlocking {
        val app = launchApp()
        app.onPushToken("fcm_token_shared_0123456789")
        app.signIn("ws_jia")
        app.accounts.awaitPushRegistration()
        assertEquals(listOf("fcm_token_shared_0123456789"), cloud("ws_jia").reference.fallback.pushRegisterCalls)

        app.signIn("ws_yi")
        app.accounts.awaitPushLeave()
        app.accounts.awaitPushRegistration()
        assertEquals(1, cloud("ws_jia").reference.fallback.pushUnregisterCalls)
        assertEquals(listOf("fcm_token_shared_0123456789"), cloud("ws_yi").reference.fallback.pushRegisterCalls)

        app.signedOut()
        app.accounts.awaitPushLeave()
        assertEquals(1, cloud("ws_yi").reference.fallback.pushUnregisterCalls)
    }

    @Test
    fun `第一次拉回還在轉錄，背景工作回重試，稍後就緒拉回草稿清暫存並只通知一次`() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_doorbell_flow", localSegments = listOf(0))
        val cloud = cloud("ws_jia")
        val fallback = cloud.reference.fallback
        fallback.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = "ws_jia"
                    recordingId = call.recordingId
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_UPLOADED
                }
            }
        }
        var pulls = 0
        fallback.pullResponse = {
            pulls += 1
            if (pulls == 1) {
                transcriptionPullResponse { state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_ACTIVE }
            } else {
                transcriptionPullResponse {
                    state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_WAITING_PULL
                    draftId = "draft_ws_jia"
                    transcripts.add(
                        pendingTranscript {
                            index = 0
                            text = "第一段原話"
                            segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 0; endMs = 1_000; text = "第一段原話" })
                        },
                    )
                }
            }
        }
        fallback.draft = cloud.reference.serverDraft().toBuilder().setRecordingId("rec_doorbell_flow").build()

        // 第一次拉回：雲端還在轉錄 -> 背景工作回 retry，不會停在 NothingToDo。
        assertEquals(ListenableWorker.Result.retry(), processingWork(app.accounts, "ws_jia", "rec_doorbell_flow"))
        assertEquals(ProcessingCoordinator.PHASE_UPLOADING, jia.vault.processing("rec_doorbell_flow")!!.phase)
        assertTrue("還沒有草稿不能通知", posted().none { it.channelId == "draft_ready" })

        // 沒重開 App、沒收到推播，背景工作再跑一次（WorkManager retry）就拉回、確認、通知一次。
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_doorbell_flow"))
        assertNotNull(jia.vault.draftForRecording("rec_doorbell_flow"))
        assertEquals(1, fallback.confirmCalls.size)
        assertEquals(listOf("第一段原話"), jia.vault.transcriptLines("rec_doorbell_flow").map { it.text })
        assertEquals(1, posted().count { it.channelId == "draft_ready" })

        // 重複門鈴或重跑工作：不再確認、不再多貼一則通知。
        assertTrue(app.accounts.handleDoorbell(com.toptomcruise.missy.v2.data.push.PushDoorbell("draft_ready", "rec_doorbell_flow")))
        assertEquals(ListenableWorker.Result.success(), processingWork(app.accounts, "ws_jia", "rec_doorbell_flow"))
        assertEquals(1, fallback.confirmCalls.size)
        assertEquals(1, posted().count { it.channelId == "draft_ready" })
    }

    @Test
    fun `門鈴只排目前帳號看得到的場次，別的帳號收到同一個訊號直接丟掉`() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_doorbell", localSegments = listOf(0))
        val signal = com.toptomcruise.missy.v2.data.push.PushDoorbell("draft_ready", "rec_jia_doorbell")

        assertTrue(app.accounts.handleDoorbell(signal))
        assertEquals(1, queuedProcessing("rec_jia_doorbell").size)
        val request = ProcessingScheduler.request("ws_jia", "rec_jia_doorbell")
        assertEquals("ws_jia", request.workSpec.input.getString(ProcessingWorker.KEY_WORKSPACE_ID))
        // 離線時這個工作等連線，不靠前景 App 一直開著。
        assertEquals(NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)

        app.signIn("ws_yi")
        assertFalse("乙的資料庫沒有甲的場次，門鈴不能喚醒或通知", app.accounts.handleDoorbell(signal))
        assertEquals("乙登入後沒有替甲多排工作，也沒有替乙排", 1, queuedProcessing("rec_jia_doorbell").size)
    }
}
