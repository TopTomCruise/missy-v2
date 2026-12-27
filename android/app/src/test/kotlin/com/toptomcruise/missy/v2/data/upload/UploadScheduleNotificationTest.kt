package com.toptomcruise.missy.v2.data.upload

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 票 #486：Android 上傳排程用加急工作＋進度通知，不要求改電池設定。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class UploadScheduleNotificationTest {
    @Test
    fun `上傳排程是加急工作、需要網路、線性有限退避，且帶帳號與場次`() {
        val request = ProcessingScheduler.request("ws_test", "rec_upload")
        assertTrue("上傳工作要標成加急", request.workSpec.expedited)
        assertEquals(NetworkType.CONNECTED, request.workSpec.constraints.requiredNetworkType)
        assertEquals(BackoffPolicy.LINEAR, request.workSpec.backoffPolicy)
        assertEquals("rec_upload", request.workSpec.input.getString(ProcessingWorker.KEY_RECORDING_ID))
        assertEquals("ws_test", request.workSpec.input.getString(ProcessingWorker.KEY_WORKSPACE_ID))
    }

    @Test
    fun `上傳進度通知只顯示段數，並宣告資料同步前景服務類型`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = UploadProgress.foregroundInfo(context, 2, 5)
        assertEquals(UploadProgress.NOTIFICATION_ID, info.notificationId)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, info.foregroundServiceType)
        assertEquals(UploadProgress.CHANNEL_ID, info.notification.channelId)
        assertNotNull(info.notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertEquals("第 2／5 段", info.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(info.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString().contains("上傳"))
    }
}
