package com.toptomcruise.missy.v2.data.handoff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 票 #453 第 2 段：門鈴協定、名單格式、與小 app 狀態向後相容解析。 */
class GmailDoorbellTest {
    @Test
    fun `parseGmailHint reads name, email, and stacked hints and ignores LINE_MESSAGE`() {
        val byName = HandoffProtocol.parseGmailHint(
            """{"protocol":1,"schemaVersion":1,"kind":"GMAIL_HINT","hintId":"g-1-7","fromEmail":null,"senderName":"林經理","subject":"Re: 報價","postedAt":"2026-12-25T02:00:00Z"}""",
        )
        assertEquals(HandoffProtocol.GmailDoorbellHint("g-1-7", "", "林經理", false), byName)

        val byEmail = HandoffProtocol.parseGmailHint(
            """{"protocol":1,"schemaVersion":1,"kind":"GMAIL_HINT","hintId":"g-2-7","fromEmail":"LIN@Mist.Example","subject":"Hi"}""",
        )
        assertEquals(HandoffProtocol.GmailDoorbellHint("g-2-7", "lin@mist.example", "", false), byEmail)

        val stacked = HandoffProtocol.parseGmailHint(
            """{"protocol":1,"schemaVersion":1,"kind":"GMAIL_HINT","hintId":"g-3-7","fromEmail":null,"subject":null,"stacked":true}""",
        )
        assertEquals(HandoffProtocol.GmailDoorbellHint("g-3-7", "", "", true), stacked)

        assertNull(
            HandoffProtocol.parseGmailHint(
                """{"protocol":1,"schemaVersion":1,"kind":"LINE_MESSAGE","hintId":"l-1","senderName":"王小明"}""",
            ),
        )
        assertNull(HandoffProtocol.parseGmailHint("""{"protocol":1,"schemaVersion":1,"kind":"GMAIL_HINT","hintId":"g-4-7"}"""))
        assertNull(HandoffProtocol.parseGmailHint("not json"))
    }

    @Test
    fun `intakeScopePayload matches missy-app 174 format, filters invalid emails, and empties on disconnect`() {
        val payload = HandoffProtocol.intakeScopePayload(
            revision = 1_798_164_000_000L,
            contactEmails = listOf("LIN@Mist.Example", "not-an-email", "lin@mist.example", "amy@shop.example"),
            contactNames = listOf("林經理", "  ", "Amy", "林經理"),
        )
        assertTrue(payload.contains(""""protocol":1"""))
        assertTrue(payload.contains(""""revision":1798164000000"""))
        assertTrue(payload.contains(""""contactEmails":["amy@shop.example","lin@mist.example"]"""))
        assertTrue(payload.contains(""""contactNames":["Amy","林經理"]"""))
        assertFalse(payload.contains("not-an-email"))

        val cleared = HandoffProtocol.intakeScopePayload(1_798_164_000_001L, emptyList(), emptyList())
        assertTrue(cleared.contains(""""contactEmails":[]"""))
        assertTrue(cleared.contains(""""contactNames":[]"""))
    }

    @Test
    fun `RecorderHelperStatus parses notificationAccessGranted and stays compatible with old helpers`() {
        // 格式對齊 missy-app recorder-helper HandoffService.statusJson() 實際輸出（含/不含 notificationAccessGranted）。
        val head = """"schemaVersion":1,"protocol":1,"state":"READY","problem":null,"pendingHandoffs":0,"oldestPendingAt":null"""
        val sources = """"sources":[{"kind":"PHONE_INCOMING","enabled":true},{"kind":"CLOUD_PBX","enabled":false},{"kind":"LINE_CALL","enabled":false},{"kind":"GOOGLE_MEET","enabled":false}]"""
        val granted = RecorderHelperStatus.parse("""{$head,"notificationAccessGranted":true,$sources}""")
        val denied = RecorderHelperStatus.parse("""{$head,"notificationAccessGranted":false,$sources}""")
        val oldHelper = RecorderHelperStatus.parse("""{$head,$sources}""")

        assertNotNull(granted)
        assertEquals(true, granted?.notificationAccessGranted)
        assertEquals(false, denied?.notificationAccessGranted)
        assertNotNull(oldHelper)
        assertNull(oldHelper?.notificationAccessGranted)
    }

    @Test
    fun `nextRevision is strictly monotonic even if clock stalls or rolls back`() {
        assertEquals(1_001L, GmailDoorbellScope.nextRevision(1_000L, 500L))
        assertEquals(2_000L, GmailDoorbellScope.nextRevision(1_000L, 2_000L))
        assertEquals(1L, GmailDoorbellScope.nextRevision(0L, 0L))
    }
}
