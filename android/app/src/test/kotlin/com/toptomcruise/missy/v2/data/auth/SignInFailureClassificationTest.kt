package com.toptomcruise.missy.v2.data.auth

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import com.toptomcruise.missy.v2.data.net.ApiException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException

/** Google 登入錯誤必須照實分類；不能把所有 Credential 錯誤都說成「使用者取消」。 */
class SignInFailureClassificationTest {
    @Test
    fun nonCancellationCredentialFailureIsNotReportedAsCancelled() {
        assertEquals(
            SignInFailure.Other,
            classifySignInFailure(ApiException("credential_unavailable", 0, "provider misconfigured")),
        )
    }

    @Test
    fun cancellationExceptionIsCancelled() {
        assertEquals(SignInFailure.Cancelled, classifySignInFailure(GetCredentialCancellationException()))
    }

    @Test
    fun missingGoogleAccountIsItsOwnFailure() {
        assertEquals(SignInFailure.NoGoogleAccount, classifySignInFailure(NoCredentialException()))
    }

    @Test
    fun otherCredentialExceptionIsOther() {
        assertEquals(SignInFailure.Other, classifySignInFailure(GetCredentialUnknownException()))
    }

    @Test
    fun tokenParseFailureIsOther() {
        assertEquals(SignInFailure.Other, classifySignInFailure(IllegalStateException("bad id token")))
    }

    @Test
    fun networkFailureIsNetwork() {
        assertEquals(SignInFailure.Network, classifySignInFailure(ApiException.network(IOException("offline"))))
    }
}
