package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.answerPending
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.GoogleSession
import com.toptomcruise.missy.v2.ui.DraftTab
import com.toptomcruise.missy.v2.ui.T1Presenter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 為某個帳號開始、還在半路的畫面工作，換帳號就結束：不得用新帳號的身分送出舊帳號的東西，
 * 也不得把舊帳號的結果或提示畫在新帳號的畫面上。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountPresenterScopeTest : AccountSwitchTestBase() {
    private fun appWith(calls: MutableList<Triple<String, String?, String>>, gate: CompletableDeferred<Unit>? = null): AppContainer {
        val login = object : CloudApi by ReferenceCloud() {
            override suspend fun googleSession(idToken: String): GoogleSession {
                val workspace = idToken.removePrefix("sign:")
                return GoogleSession(token = "token_$workspace", workspaceId = workspace)
            }
        }
        return AppContainer(
            context = context,
            session = session,
            authApi = login,
            apiFor = { workspace, tokens, _ ->
                val base = ReferenceCloud()
                object : CloudApi by base {
                    override suspend fun rewrite(
                        letterId: String,
                        field: String,
                        paragraphIndex: Int,
                        ask: RewriteAsk,
                        askName: String,
                        clientMutationId: String,
                    ): Suggestion {
                        calls += Triple(workspace, tokens.sessionToken(), letterId)
                        return Suggestion.newBuilder()
                            .setSuggestionId("sug_from_$workspace")
                            .setLetterId(letterId)
                            .setField(LetterField.LETTER_FIELD_SUBJECT)
                            .setProposedText("改寫後")
                            .build()
                    }

                    override suspend fun getDraft(draftId: String): com.toptomcruise.missy.v2.Draft {
                        gate?.await()
                        // 補拉跟著這一組的身分走：換帳號之後這一組拿不到 token，跟真的後端一樣 401。
                        tokens.sessionToken()
                            ?: throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "目前不是這個帳號")
                        return base.getDraft(draftId)
                    }
                }
            },
            openDatabase = ::openedDatabase,
            accountFiles = AccountDatabases(accountPrefs, databaseDir, ::legacyWorkspaceOf),
            scheduleFlush = { delayMs -> flushRequests += delayMs },
            wakeSync = { reason -> wakeRequests += reason },
            googleToken = { _, idToken -> idToken },
            surfaceOwnership = com.toptomcruise.missy.v2.data.platform.SurfaceOwnership(surfacePrefs),
        )
    }

    @Test
    fun 甲按下改寫之後換成乙不得用乙的身分送出也不得把結果寫進乙的資料() = runBlocking {
        val calls = mutableListOf<Triple<String, String?, String>>()
        val app = appWith(calls)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = cloud("ws_jia").reference.serverDraft()
        jia.vault.saveDraft(draft)
        val letterId = draft.lettersList.first().letterId

        val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val presenter = T1Presenter(jia.repository, app.auth, context, presenterScope)
            presenter.rewrite(letterId, LetterField.LETTER_FIELD_SUBJECT, 0, "shorter")

            app.signIn("ws_yi")
            val yi = app.currentAccount()
            presenter.bind(yi.repository)

            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            main.idleFor(java.time.Duration.ofMillis(600))
            repeat(60) {
                main.idle()
                if (calls.isNotEmpty()) return@repeat
                Thread.sleep(10)
            }

            assertTrue("換成乙後不得用乙的身分呼叫改寫：$calls", calls.none { it.first == "ws_yi" })
            assertNull("乙的資料庫不得被寫進甲的建議", yi.vault.suggestion("sug_from_ws_yi"))
            assertNull("乙的畫面不得跳出甲的改寫失敗", presenter.ui.value.notice)
        } finally {
            presenterScope.cancel()
        }
    }

    @Test
    fun 甲的重試補拉在換成乙之後失敗不得在乙的畫面跳提示() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val calls = mutableListOf<Triple<String, String?, String>>()
        val app = appWith(calls, gate)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draft = cloud("ws_jia").reference.serverDraft()
        jia.vault.saveDraft(draft)
        val mutationId = jia.repository.answerPending(
            draft.pendingList.first().pendingId,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "甲的答案",
        )!!
        jia.vault.rejectLegacyWrite(mutationId, MutationRejection.CODE_CONFLICT)

        val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        try {
            val presenter = T1Presenter(jia.repository, app.auth, context, presenterScope)
            presenter.openDraftById(draft.draftId, DraftTab.Summary)
            repeat(200) {
                main.idle()
                if (presenter.ui.value.draft != null) return@repeat
                Thread.sleep(10)
            }
            assertNotNull(presenter.ui.value.draft)

            presenter.retryRejected(mutationId)
            repeat(200) {
                main.idle()
                if (presenter.ui.value.draft?.letterSync != null) return@repeat
                Thread.sleep(10)
            }

            app.signIn("ws_yi")
            presenter.bind(app.currentAccount().repository)
            assertNull("剛換到乙時畫面應該沒有提示", presenter.ui.value.notice)

            // 放行甲的補拉：這一組已經拿不到 token，跟真的後端一樣 401，重試失敗。
            gate.complete(Unit)
            repeat(200) {
                main.idle()
                if (presenter.ui.value.notice != null) return@repeat
                Thread.sleep(10)
            }

            assertNull("甲的補拉失敗不得在乙的畫面跳提示", presenter.ui.value.notice)
        } finally {
            presenterScope.cancel()
        }
    }
}
