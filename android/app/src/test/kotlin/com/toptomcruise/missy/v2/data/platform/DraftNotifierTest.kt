package com.toptomcruise.missy.v2.data.platform

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** D0：通知只帶草稿 id，點下去才由 MainActivity 開那一份；被拒也不影響流程。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DraftNotifierTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Test
    fun notificationCarriesTheDraftIdAndNoContent() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        DraftNotifier(app).notifyDraftReady(draftId = "draft_e2e", recordingId = "rec_e2e")

        val notifications = shadowOf(manager).allNotifications
        assertEquals(1, notifications.size)
        val notification = notifications.single()
        assertEquals("會後草稿好了", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("點這裡查看", notification.extras.getString(Notification.EXTRA_TEXT))
        val intent = shadowOf(notification.contentIntent).savedIntent
        assertEquals("draft_e2e", intent.getStringExtra(DraftNotifier.EXTRA_DRAFT_ID))
        assertEquals("rec_e2e", intent.getStringExtra(DraftNotifier.EXTRA_RECORDING_ID))
        val shown = "${notification.extras.getString(Notification.EXTRA_TITLE)} ${notification.extras.getString(Notification.EXTRA_TEXT)}"
        assertTrue(!shown.contains("客戶") && !shown.contains("林經理"))
    }

    @Test
    fun duplicateDoorbellForSameDraftDoesNotNotifyAgain() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val notifier = DraftNotifier(app)

        notifier.notifyDraftReady(draftId = "draft_e2e", recordingId = "rec_e2e")
        notifier.notifyDraftReady(draftId = "draft_e2e", recordingId = "rec_e2e")
        assertEquals(1, shadowOf(manager).allNotifications.size)

        // 使用者收掉之後，同一場重複的門鈴也不能再貼一次。
        notifier.cancel()
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
        notifier.notifyDraftReady(draftId = "draft_e2e", recordingId = "rec_e2e")
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test
    fun deniedPermissionDoesNotPostAnything() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)

        DraftNotifier(app).notifyDraftReady(draftId = "draft_e2e", recordingId = "rec_e2e")

        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }
}
