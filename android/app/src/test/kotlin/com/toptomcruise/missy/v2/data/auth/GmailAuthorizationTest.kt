package com.toptomcruise.missy.v2.data.auth

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 票 #60：送給 Google Authorization API 的請求只多要 gmail.readonly，並沿用既有的 Web client id。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class GmailAuthorizationTest {
    @Test
    fun `授權請求只要求 gmail readonly 與離線存取，伺服器 client id 用既有的 Web client id`() {
        val request = gmailAuthorizationRequest("842293394255-example.apps.googleusercontent.com")
        assertEquals("https://www.googleapis.com/auth/gmail.readonly", GMAIL_READONLY_SCOPE)
        assertEquals(1, request.requestedScopes.size)
        assertEquals(GMAIL_READONLY_SCOPE, request.requestedScopes.single().scopeUri)
        assertTrue("要 server auth code 才能交雲端換 refresh token", request.isOfflineAccessRequested)
        assertEquals(
            "842293394255-example.apps.googleusercontent.com",
            request.serverClientId,
        )
    }
}
