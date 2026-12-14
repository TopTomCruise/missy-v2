package com.toptomcruise.missy.v2.data.auth

import androidx.credentials.exceptions.GetCredentialCancellationException
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.GoogleSession
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Google 登入必須把雲端回傳的 workspaceId 一起存下來，否則 startRecording 會一直當成未登入。 */
class GoogleAuthTest {
    private class FakeSession : SessionAccess {
        var saved: SessionPair? = null

        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
        }

        override fun clear() {
            saved = null
        }
    }

    @Test
    fun googleSessionParsesTokenAndWorkspace() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"token":"t","workspaceId":"ws_gabc"}"""),
        )
        server.start()
        try {
            val api = ApiClient(server.url("/").toString(), { null }, { "device_record_test" })
            val session = api.googleSession("google-id-token")
            assertEquals("t", session.token)
            assertEquals("ws_gabc", session.workspaceId)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun googleLoginStoresWorkspaceThatStartRecordingReads() = runBlocking {
        val api = FakeCloudApi().apply { googleSessionResult = GoogleSession("t", "ws_gabc") }
        val store = FakeSession()
        val auth = AuthRepository(
            api = api,
            session = store,
            googleToken = { _, _ -> "google-id-token" },
            clientId = "client-id",
        )

        val failure = auth.signInWithGoogle { "google-id-token" }

        assertNull(failure)
        assertEquals("t", store.saved?.token)
        assertEquals("ws_gabc", store.saved?.workspaceId)
        assertEquals("ws_gabc", auth.state.value.workspaceId)
        assertTrue(auth.state.value.signedIn)
        // MissyRepository.startRecording 讀 auth.state.value.workspaceId；非 null 才不會回「先登入才能錄音」。
        assertNotNull(auth.state.value.workspaceId)
    }

    @Test
    fun tokenWithoutWorkspaceIsNotTreatedAsSignedIn() {
        // 只有 token、沒有 workspace 的舊 session 不能算登入：startRecording 會沒有租戶可用。
        val store = FakeSession().apply { saved = SessionPair(token = "old-token", workspaceId = "") }
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = store,
            googleToken = { _, _ -> "google-id-token" },
            clientId = "client-id",
        )

        assertFalse(auth.state.value.signedIn)
        assertNull(auth.state.value.workspaceId)
    }

    @Test
    fun cancelledGoogleLoginLeavesSessionSignedOut() = runBlocking {
        val store = FakeSession()
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = store,
            googleToken = { _, _ -> throw GetCredentialCancellationException() },
            clientId = "client-id",
        )

        assertEquals(SignInFailure.Cancelled, auth.signInWithGoogle { throw GetCredentialCancellationException() })
        assertNull(store.saved)
        assertFalse(auth.state.value.signedIn)
    }

    @Test
    fun missingClientIdIsReportedWithoutCallingGoogle() = runBlocking {
        val store = FakeSession()
        var called = false
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = store,
            googleToken = { _, _ ->
                called = true
                "google-id-token"
            },
            clientId = "",
        )

        assertEquals(SignInFailure.MissingClientId, auth.signInWithGoogle { called = true; "google-id-token" })
        assertFalse(called)
        assertTrue(auth.state.value.missingClientId)
    }

    @Test
    fun networkAndOtherFailuresStayOutOfTheSession() = runBlocking {
        val store = FakeSession()
        val network = AuthRepository(
            api = FakeCloudApi(),
            session = store,
            googleToken = { _, _ -> throw ApiException.network(IOException("offline")) },
            clientId = "client-id",
        )
        assertEquals(SignInFailure.Network, network.signInWithGoogle { throw ApiException.network(IOException("offline")) })
        assertNull(store.saved)

        val other = AuthRepository(
            api = FakeCloudApi(),
            session = store,
            googleToken = { _, _ -> throw IllegalStateException("boom") },
            clientId = "client-id",
        )
        assertEquals(SignInFailure.Other, other.signInWithGoogle { throw IllegalStateException("boom") })
        assertNull(store.saved)
        assertFalse(other.state.value.signedIn)
    }
}
