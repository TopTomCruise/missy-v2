package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.notificationMeetingPrepKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
class MeetingPrepSettingsAndNoticeUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun preMeetingBriefSettingsSelectsAndSavesLeadTime() {
        var saved: Int? = null
        var backed = false
        compose.setContent {
            MissyTheme {
                PreMeetingBriefSettingsScreen(
                    savedLeadMinutes = 30,
                    recording = false,
                    onSave = { saved = it },
                    onBack = { backed = true },
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("prep-lead-option:0").assertExists()
        compose.onNodeWithTag("prep-lead-option:10").performClick()
        compose.onNodeWithTag("prep-lead-primary").performClick()
        compose.waitForIdle()
        assertEquals(10, saved)
        assertFalse(backed)
        compose.onNodeWithTag("prep-lead-saved").assertExists()
    }

    @Test
    fun settingsRowOpensPreMeetingBriefSettings() {
        compose.setContent {
            MissyTheme {
                SettingsScreen(ui = T1Ui(), actions = object : T1Actions {}, meetingPrepLeadMinutes = 15)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("settings-meeting-prep").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("prep-lead-option:15").assertExists()
    }

    @Test
    fun notificationHidesSensitiveContentOnLockscreenAndOnlyAcceptsInternalEntry() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val notifier = ReminderNotifier(context)
        notifier.notifyMeetingPrep(
            MeetingPrepNotice.Candidate(
                occurrenceKey = "work|ev_prep|0",
                title = "晴禾選品・五店報價",
                startMs = 1_798_000_000_000L,
                dealLabel = "晴禾選品\u00A0·\u00A0五店 POS",
                openTodoCount = 2,
            ),
        )
        val posted = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertEquals("會前提醒", posted.publicVersion.extras.getString(Notification.EXTRA_TITLE))
        assertFalse(posted.publicVersion.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("晴禾"))
        assertTrue(posted.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("2"))

        // 外部直接開 MainActivity 帶 extra 不生效；只有 exported=false NotificationEntry 有效。
        val external = Intent(context, MainActivity::class.java).putExtra(ReminderNotifier.EXTRA_MEETING_PREP_KEY, "work|ev_prep|0")
        assertNull(notificationMeetingPrepKey(external))

        val internal = Intent().setClassName(context, ReminderNotifier.NOTIFICATION_ENTRY)
            .putExtra(ReminderNotifier.EXTRA_MEETING_PREP_KEY, "work|ev_prep|0")
        assertEquals("work|ev_prep|0", notificationMeetingPrepKey(internal))
    }
}
