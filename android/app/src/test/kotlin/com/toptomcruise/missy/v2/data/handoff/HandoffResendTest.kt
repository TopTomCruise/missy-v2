package com.toptomcruise.missy.v2.data.handoff

import android.app.Application
import android.content.ComponentName
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 重開 App 叫小 app 補送（票 #181）。
 *
 * 小 app 與 V2 的 targetSdk 都是 36，沒有 [android.content.pm.PackageManager] 的
 * `<queries>` 宣告時，查安裝會得到「查無」——即使它就在手機上。補送因此不看安裝狀態，
 * 直接把顯式廣播送給小 app 的接收器；沒裝或不是同一把簽章時，系統自己會丟棄。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class HandoffResendTest {
    @Test
    fun `reopenWithInvisibleHelper 查不到小 app 時仍直接發顯式補送廣播`() {
        val app = ApplicationProvider.getApplicationContext<Application>()

        HandoffResend.requestPending(app)

        val resend = shadowOf(app).broadcastIntents.singleOrNull { it.action == HandoffProtocol.ACTION_RESEND }
        assertNotNull("no explicit RESEND when package lookup filtered", resend)
        assertEquals(
            ComponentName(HandoffProtocol.HELPER_PACKAGE, HandoffProtocol.HELPER_RECEIVER),
            resend!!.component,
        )
    }
}
