package com.toptomcruise.missy.v2.data.state

import android.net.ConnectivityManager
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.brandFactSource
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.draft.mutationWork
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.upload.processingWork
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.transcriptSegment
import java.io.IOException
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

private const val WORKSPACE = HandoffFixtures.WORKSPACE
private const val OTHER = "ws_other_account"
private const val UNDO_MS = 4_001L

/**
 * 票 #415：通話標成私人後，雲端那份也要刪掉。
 * 從兩邊驗：使用者按的 Repository 動作與背景工作；雲端實際收到的請求。
 */
class PrivateCloudDeletionTest : AccountSwitchTestBase() {
    override val appClock get() = clock

    private data class Call(val recordingId: String, val draftId: String)

    private fun AccountData.draftFor(recordingId: String, draftId: String, dealId: String = ""): Draft =
        Draft.newBuilder()
            .setBrandId("brand_1")
            .setDealId(dealId)
            .setWorkspaceId(workspaceId)
            .setDraftId(draftId)
            .setRecordingId(recordingId)
            .setRevision(1)
            .setState(DraftState.DRAFT_STATE_READY)
            .setSummary(summary { conclusion = "私事。" })
            .addTodos(
                todoCard {
                    this.workspaceId = this@draftFor.workspaceId
                    todoId = "todo_${draftId.removePrefix("draft_")}_0"
                    this.draftId = draftId
                    text = "私事待辦"
                    state = TodoState.TODO_STATE_ADDED
                    revision = 1
                },
            )
            .build()

    /** 一場整理好的通話：走真的背景整理工作。 */
    private suspend fun AppContainer.privateCall(key: String, dealId: String = ""): Call {
        val account = currentAccount()
        val call = Call("rec_private_$key", "draft_private_$key")
        account.seedRecording(call.recordingId, localSegments = emptyList(), transcribedSegments = listOf(0))
        cloud(account.workspaceId).reference.fallback.draft = account.draftFor(call.recordingId, call.draftId, dealId)
        // 救回後段落改回待傳，重新整理會再上傳一次。
        cloud(account.workspaceId).reference.fallback.uploadResponse = { upload ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = account.workspaceId
                    recordingId = upload.recordingId
                    index = upload.index
                    startMs = upload.startMs
                    endMs = upload.endMs
                    localDigest = upload.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "再聊一次"
                segments.add(
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = upload.startMs
                        endMs = upload.endMs
                        text = "再聊一次"
                    },
                )
            }
        }
        processingWork(accounts, account.workspaceId, call.recordingId)
        assertNotNull("要先整理出草稿", account.vault.draftForRecording(call.recordingId))
        return call
    }

    private fun AppContainer.signedInApp(): AppContainer = also { it.signIn(WORKSPACE) }

    /** 標成私人並讓 4 秒復原窗過去（不等 App 內的計時器）。 */
    private fun AccountData.markAndExpire(call: Call): String {
        val token = requireNotNull(repository.markPrivateCall(call.draftId))
        vault.forceExpirePrivateDeletion(token)
        clock.now += UNDO_MS
        return token
    }

    private suspend fun AppContainer.wake(): ListenableWorker.Result = mutationWork(context, currentAccount())

    /** 手機自己知道沒網路（[offline] 是另一回事：手機以為有網路、雲端打不到）。 */
    private fun deviceOffline() {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, ShadowNetworkCapabilities.newInstance())
    }

    private fun deletions(workspace: String = WORKSPACE) = cloud(workspace).deletions

    @Test
    fun `標成私人過了四秒：雲端收到這場的刪除，只送一次`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("basic")
        val other = app.privateCall("untouched")

        account.markAndExpire(call)
        app.wake()
        app.wake()

        val sent = deletions().single()
        assertEquals(call.recordingId, sent.recordingId)
        assertEquals(call.recordingId, sent.entityId)
        assertEquals(WORKSPACE, sent.workspaceId)
        assertEquals("token_$WORKSPACE", sent.token)
        assertEquals(com.toptomcruise.missy.v2.DraftDeletionScope.DRAFT_DELETION_SCOPE_UNSPECIFIED, sent.scope)
        assertEquals("/v1/recordings/${call.recordingId}/private-deletion", sent.path)
        assertTrue(sent.deletionId, sent.deletionId.startsWith("privdel_"))
        assertNotNull("別場不動", account.vault.draftRow(other.draftId))
    }

    @Test
    fun `四秒內復原：雲端什麼都不刪`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("undo")

        val token = requireNotNull(account.repository.markPrivateCall(call.draftId))
        assertTrue(account.repository.restorePrivateCall(token))
        clock.now += UNDO_MS
        app.wake()

        assertTrue(deletions().isEmpty())
        assertNotNull(account.vault.draftRow(call.draftId))
    }

    @Test
    fun `還在四秒內背景工作醒來：不送，排到窗過了再來`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("window")
        flushRequests.clear()

        requireNotNull(account.repository.markPrivateCall(call.draftId))
        assertTrue("按下就排一次背景工作，App 被關掉也送得到：$flushRequests", 4_000L in flushRequests)
        app.wake()

        assertTrue(deletions().isEmpty())
        val queued = WorkManager.getInstance(context).getWorkInfosForUniqueWork("mutation-sync").get(10, TimeUnit.SECONDS)
        assertTrue("要排下一次：$queued", queued.any { !it.state.isFinished })
    }

    @Test
    fun `App 開著：四秒一到自己送，不等背景工作`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("timer")

        requireNotNull(account.repository.markPrivateCall(call.draftId))
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline && deletions().isEmpty()) Thread.sleep(50)

        assertEquals(call.recordingId, deletions().single().recordingId)
    }

    @Test
    fun `沒網路時標成私人：手機立刻刪，連上網後自動送出；沒收到回應就用同一個編號重送`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("offline")

        deviceOffline()
        account.markAndExpire(call)
        assertNull("手機立刻刪", account.vault.draftRow(call.draftId))
        assertEquals(ListenableWorker.Result.retry(), app.wake())
        assertTrue(deletions().isEmpty())

        networkOnline()
        cloud(WORKSPACE).deletionFailure = ApiException.network(IOException("回應不見了"))
        assertEquals(ListenableWorker.Result.retry(), app.wake())
        cloud(WORKSPACE).deletionFailure = null
        app.wake()
        app.wake()

        assertEquals(2, deletions().size)
        assertEquals(1, deletions().map { it.deletionId }.distinct().size)
    }

    @Test
    fun `四秒還沒到就把 App 關掉：重開後背景工作照樣刪`() = runBlocking {
        val first = launchApp().signedInApp()
        val call = first.privateCall("killed")
        requireNotNull(first.currentAccount().repository.markPrivateCall(call.draftId))

        val again = launchApp()
        again.awaitAccount(WORKSPACE)
        again.wake()

        assertEquals(call.recordingId, deletions().single().recordingId)
    }

    @Test
    fun `雲端還沒部署：記號留著，下次醒來再刪，不一直重打`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("old_cloud")
        cloud(WORKSPACE).deletionFailure = ApiException("unsupported_action", 400, "這個版本的雲端還不能刪私人通話")

        account.markAndExpire(call)
        assertEquals("不退避重打", ListenableWorker.Result.success(), app.wake())
        assertNull(account.vault.draftRow(call.draftId))

        cloud(WORKSPACE).deletionFailure = null
        app.wake()
        app.wake()

        assertEquals(2, deletions().size)
        assertEquals(deletions()[0].deletionId, deletions()[1].deletionId)
    }

    @Test
    fun `換帳號後才連網：只刪原帳號的，不送到新帳號`() = runBlocking {
        val app = launchApp().signedInApp()
        val call = app.privateCall("switch")
        offline = true
        app.currentAccount().markAndExpire(call)
        app.wake()

        app.signedOut()
        app.signIn(OTHER)
        offline = false
        app.wake()
        assertTrue("不送到新帳號：${deletions(OTHER)}", deletions(OTHER).isEmpty())
        assertTrue(deletions().isEmpty())

        app.signedOut()
        app.signIn(WORKSPACE)
        app.wake()
        assertEquals("token_$WORKSPACE", deletions().single().token)
        assertTrue(deletions(OTHER).isEmpty())
    }

    @Test
    fun `刪除還沒送出就按其實是工作：不送刪除，沿用雲端原草稿`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("rescue_unsent")
        deviceOffline()
        account.markAndExpire(call)
        app.wake()
        networkOnline()

        assertTrue(account.repository.rescueCall(call.recordingId))
        app.wake()
        cloud(WORKSPACE).reference.fallback.draft = account.draftFor(call.recordingId, call.draftId)
        processingWork(app.accounts, WORKSPACE, call.recordingId)

        assertTrue(deletions().isEmpty())
        assertEquals("", cloud(WORKSPACE).revocations.last())
        assertNotNull(account.vault.draftRow(call.draftId))
    }

    @Test
    fun `刪除送出但結果不明就按其實是工作：帶那次的編號重新整理；再標一次私人會再刪`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val call = app.privateCall("rescue_unknown")
        cloud(WORKSPACE).deletionFailure = ApiException.network(IOException("回應不見了"))
        account.markAndExpire(call)
        app.wake()
        val firstId = deletions().single().deletionId
        cloud(WORKSPACE).deletionFailure = null

        assertTrue(account.repository.rescueCall(call.recordingId))
        app.wake()
        assertEquals("救回後不再送舊的刪除", 1, deletions().size)
        cloud(WORKSPACE).reference.fallback.draft = account.draftFor(call.recordingId, call.draftId)
        processingWork(app.accounts, WORKSPACE, call.recordingId)
        assertEquals(firstId, cloud(WORKSPACE).revocations.last())
        assertNotNull(account.vault.draftRow(call.draftId))

        clock.now += 1_000
        account.markAndExpire(call)
        app.wake()
        assertEquals(2, deletions().size)
        assertNotEquals(firstId, deletions().last().deletionId)
    }

    @Test
    fun `標成私人後商機頁立刻看不到那一場：另一場講過的同一件事留著，復原全部回來`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val vault = account.vault
        val call = app.privateCall("page", dealId = "deal_page")
        // 另一場（別支手機整理的，本機沒有草稿）講過同一件事。
        val elsewhere = "draft_elsewhere"
        val deal = Deal.newBuilder()
            .setWorkspaceId(WORKSPACE).setDealId("deal_page").setBrandId("brand_1").setShortName("五店擴點").setRevision(1)
            .build()
        vault.saveDeal(deal)
        fun fact(id: String, fromDraft: String) = brandFact {
            workspaceId = WORKSPACE
            brandFactId = id
            brandId = "brand_1"
            dealId = "deal_page"
            text = "目前三店"
            source = brandFactSource { draftId = fromDraft }
        }
        fun todo(id: String, fromDraft: String, content: String) = todoCard {
            workspaceId = WORKSPACE
            todoId = id
            draftId = fromDraft
            dealId = "deal_page"
            text = content
            state = TodoState.TODO_STATE_ADDED
            revision = 1
        }
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(WORKSPACE)
                .setDeal(deal)
                .addFacts(fact("bfact_private", call.draftId))
                .addFacts(fact("bfact_work", elsewhere))
                .addTodos(todo("todo_private_page_1", call.draftId, "只在快照裡的私事"))
                .addTodos(todo("todo_sugg1_update_0", call.draftId, "更新狀況加的待辦"))
                .addDraftIds(call.draftId)
                .addDraftIds(elsewhere)
                .build(),
        )
        fun page() = DealProjection.brandPage(vault, "brand_1", clock.nowMs(), ZoneId.of("Asia/Taipei"))
            .deals.single { it.dealId == "deal_page" }

        val token = requireNotNull(account.repository.markPrivateCall(call.draftId))

        assertEquals(listOf("bfact_work"), page().facts.map { it.factId })
        assertEquals(listOf("更新狀況加的待辦"), page().todos.map { it.text })

        assertTrue(account.repository.restorePrivateCall(token))
        assertEquals(listOf("bfact_private", "bfact_work"), page().facts.map { it.factId })
        assertTrue(page().todos.any { it.text == "私事待辦" })
    }

    @Test
    fun `標成私人後手機快取的商機快照讀不到那一場的 MEDDIC 依據，復原回得來`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val vault = account.vault
        val call = app.privateCall("meddic", dealId = "deal_meddic")
        fun meddic(fromDraft: String) = com.toptomcruise.missy.v2.DealMeddicEvidence.newBuilder()
            .setEvidence(com.toptomcruise.missy.v2.FacetEvidence.newBuilder().setDraftId(fromDraft).setFacetKey("E").setPoint("總部決定"))
            .build()
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(WORKSPACE)
                .setDeal(Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId("deal_meddic").setBrandId("brand_1").setRevision(1))
                .addMeddic(meddic(call.draftId))
                .addMeddic(meddic("draft_elsewhere"))
                .build(),
        )
        fun readable() = vault.dealSnapshot("deal_meddic")!!.meddicList.map { it.evidence.draftId }

        val token = requireNotNull(account.repository.markPrivateCall(call.draftId))

        assertEquals(listOf("draft_elsewhere"), readable())

        assertTrue(account.repository.restorePrivateCall(token))
        assertEquals(listOf(call.draftId, "draft_elsewhere"), readable())
    }

    @Test
    fun `標成私人後手機快取的成交日收掉那一場估的與建議，你定的日期留著，復原回得來`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val vault = account.vault
        val call = app.privateCall("close", dealId = "deal_close")
        val basis = com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder().setDraftId(call.draftId).setQuote("一月底簽約")
        fun save(dealId: String, close: com.toptomcruise.missy.v2.ExpectedClose.Builder) = vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(WORKSPACE)
                .setDeal(Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId(dealId).setBrandId("brand_1").setRevision(1))
                .setExpectedClose(close.setRevision(1))
                .build(),
        )
        fun close(dealId: String) = vault.dealSnapshot(dealId)!!.expectedClose
        save(
            "deal_close",
            com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
                .setDate("2027-01-31")
                .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY)
                .setBasis(basis),
        )
        save(
            "deal_human",
            com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
                .setDate("2027-01-15")
                .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN)
                .setBasis(basis)
                .setSuggestion(
                    com.toptomcruise.missy.v2.ExpectedCloseSuggestion.newBuilder().setDate("2027-01-31").setBasis(basis),
                ),
        )

        val token = requireNotNull(account.repository.markPrivateCall(call.draftId))

        assertEquals("", close("deal_close").date)
        assertEquals("", close("deal_close").basis.quote)
        assertEquals("2027-01-15", close("deal_human").date)
        assertEquals("", close("deal_human").basis.quote)
        assertEquals(false, close("deal_human").hasSuggestion())

        assertTrue(account.repository.restorePrivateCall(token))
        assertEquals("2027-01-31", close("deal_close").date)
        assertEquals("一月底簽約", close("deal_human").suggestion.basis.quote)
    }

    @Test
    fun `標成私人後手機快取的推進建議收掉那一場的，別場的留著，復原回得來`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val vault = account.vault
        val call = app.privateCall("progress", dealId = "deal_progress")
        fun candidate(draftId: String) = com.toptomcruise.missy.v2.DealProgressCandidate.newBuilder()
            .setDraftId(draftId)
            .setItemId("contract_signed_back")
            .setQuote("合約寄回來了")
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(WORKSPACE)
                .setDeal(Deal.newBuilder().setWorkspaceId(WORKSPACE).setDealId("deal_progress").setBrandId("brand_1").setRevision(1))
                .setProgress(
                    com.toptomcruise.missy.v2.DealProgress.newBuilder()
                        .setRevision(1)
                        .addCandidates(candidate(call.draftId))
                        .addCandidates(candidate("draft_other")),
                )
                .build(),
        )
        fun drafts() = vault.dealSnapshot("deal_progress")!!.progress.candidatesList.map { it.draftId }

        val token = requireNotNull(account.repository.markPrivateCall(call.draftId))

        assertEquals(listOf("draft_other"), drafts())
        assertTrue(account.repository.restorePrivateCall(token))
        assertEquals(listOf(call.draftId, "draft_other"), drafts())
    }

    @Test
    fun `更新狀況新增、掛在這場草稿下的待辦不跟著刪`() = runBlocking {
        val app = launchApp().signedInApp()
        val account = app.currentAccount()
        val vault = account.vault
        val call = app.privateCall("added_todo")
        val added = todoCard {
            workspaceId = WORKSPACE
            todoId = "todo_sugg2_update_0"
            draftId = call.draftId
            text = "寄台中門市清單"
            state = TodoState.TODO_STATE_ADDED
            revision = 1
        }
        vault.saveTodo(added)

        val token = requireNotNull(account.repository.markPrivateCall(call.draftId))
        assertEquals("寄台中門市清單", vault.todo("todo_sugg2_update_0")?.text)
        assertEquals("", vault.todo("todo_sugg2_update_0")?.draftId)
        assertNull(vault.todo("todo_private_added_todo_0"))

        assertTrue(account.repository.restorePrivateCall(token))
        assertEquals(call.draftId, vault.todo("todo_sugg2_update_0")?.draftId)

        account.markAndExpire(call)
        vault.saveTodo(vault.todo("todo_sugg2_update_0")!!.toBuilder().setText("改過的清單").setRevision(2).build())
        assertEquals("改過的清單", vault.todo("todo_sugg2_update_0")?.text)
    }
}
