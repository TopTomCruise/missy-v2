package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.data.AppContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 隨機序列屬性測試：甲登入、乙登入、改一筆、送出、重開 App 任意排列（jqwik 產生器取樣）。
 * 不變式：每個帳號看到的等於自己那份；雲端收到的每一筆身分都是寫那筆的人；
 * 同一個 clientMutationId 最多生效一次。
 *
 * jqwik 的引擎與 Robolectric 不能同一個類別共存：取樣用 jqwik，斷言跑在 Robolectric 的真物件上。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class AccountSwitchSequenceTest : AccountSwitchTestBase() {
    @Test
    fun 隨機換帳號序列下每個帳號只看得到自己的資料且雲端只收到本人的請求() = runBlocking {
        var app = launchApp()
        val createdBy = mutableMapOf<String, MutableSet<String>>()
        // 背景工作手上握著的那一組（換帳號後它還是會醒來）。
        val held = mutableMapOf<String, AccountData>()
        val arbitrary = Arbitraries.integers().between(0, 6).list().ofSize(16)
        val samples = List(12) { arbitrary.sample() }

        for ((sampleIndex, ops) in samples.withIndex()) {
            for ((step, op) in ops.withIndex()) {
                val where = "sample=$sampleIndex step=$step ops=$ops"
                when (op) {
                    0 -> {
                        app.signIn("ws_jia")
                        held["ws_jia"] = app.currentAccount()
                    }
                    1 -> {
                        app.signIn("ws_yi")
                        held["ws_yi"] = app.currentAccount()
                    }
                    // 改一筆：只有目前在線那一組能改，改完留在自己那一組的佇列。
                    2, 3 -> {
                        val account = app.account ?: continue
                        val draft = cloud(account.workspaceId).reference.serverDraft()
                        if (account.vault.draftRow(draft.draftId) == null) account.vault.saveDraft(draft)
                        val id = account.repository.answerPending(
                            draft.pendingList.first().pendingId,
                            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                            "第 $sampleIndex-$step 筆",
                        )
                        if (id != null) createdBy.getOrPut(account.workspaceId) { mutableSetOf() } += id
                    }
                    // 送出：模擬背景被叫醒，兩組的佇列都試一次。
                    // 送出：先讓那一組手上真的有一筆沒送出的修改，再叫醒它的佇列。
                    4, 5 -> for (workspace in listOf("ws_jia", "ws_yi")) {
                        val group = held[workspace] ?: continue
                        val draft = cloud(workspace).reference.serverDraft()
                        if (group.vault.draftRow(draft.draftId) == null) group.vault.saveDraft(draft)
                        group.repository.answerPending(
                            draft.pendingList.first().pendingId,
                            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                            "離線時寫的 $sampleIndex-$step",
                        )?.let { createdBy.getOrPut(workspace) { mutableSetOf() } += it }
                        // 不是目前登入的那一組就 401（worker 也把它當「現在不該送」），佇列留著。
                        runCatching { group.mutationSender.flush() }
                    }
                    // 重開 App：session 與資料庫檔留著，記憶體裡的組全部丟掉。
                    6 -> {
                        val workspace = app.account?.workspaceId
                        app = launchApp()
                        app.awaitAccount(workspace)
                        held.clear()
                        app.account?.let { held[it.workspaceId] = it }
                    }
                }
                assertInvariants(app, createdBy, where)
            }
        }
    }

    private suspend fun assertInvariants(app: AppContainer, createdBy: Map<String, Set<String>>, where: String) {
        for (workspace in listOf("ws_jia", "ws_yi")) {
            val cloud = cloud(workspace)
            val foreign = cloud.received.filter { it.token != "token_$workspace" }
            assertTrue("$workspace 的雲端收到別人的身分：$foreign（$where）", foreign.isEmpty())
            val own = createdBy[workspace].orEmpty()
            val strangers = cloud.received.map { it.clientMutationId }.filter { it !in own }
            assertTrue("$workspace 的雲端收到不是它寫的 id：$strangers（$where）", strangers.isEmpty())
            assertTrue("$workspace 一題長出多筆事實（$where）", cloud.reference.facts.size <= 1)
            assertTrue("$workspace 的回執比送出的 id 多（$where）", cloud.reference.receipts.size <= own.size)
        }
        val current = app.account ?: return
        val other = if (current.workspaceId == "ws_jia") "ws_yi" else "ws_jia"
        val home = current.repository.home().first()
        assertTrue(
            "${current.workspaceId} 的首頁出現 $other 的草稿（$where）",
            home.drafts.none { it.draftId == "draft_$other" },
        )
        assertEquals("目前帳號只能有一個（$where）", current.workspaceId, app.account?.workspaceId)
    }
}
