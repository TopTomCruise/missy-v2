package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.auth.LogoutAllResult
import com.toptomcruise.missy.v2.data.draft.MutationScheduler
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * 票 #152／#128：什麼時候該叫醒背景同步，由「這次是哪一種登入」決定。
 *
 * 背景換組只看得到最新的那一份狀態（中間的登出、切到別人可能被合併掉），所以不能用
 * 「有沒有看到某一步」來決定；要看登入序號有沒有變。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountSyncWakeTest : AccountSwitchTestBase() {
    /** 4 秒復原窗要能用手上的固定時鐘走過去（連網動作只在窗過了才送）。 */
    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock

    /**
     * 登出所有裝置後用同一個帳號登入：中間「登出」那一步沒被背景收到，介面值跟登出前一模一樣。
     * 重新登入就是一次新的登入，背景同步照樣要排一次（#128 的偶發紅）。
     */
    @Test
    fun 登出所有裝置後用同一個帳號登入仍然排一次同步() {
        val app = launchApp()
        app.signIn("ws_jia")
        val since = wakeRequests.size
        // 換組的那一段被卡住（手機忙）：這兩步之間背景收不到「登出」那一份狀態。
        synchronized(app.accounts) {
            assertEquals(LogoutAllResult.SignedOut, runBlocking { app.auth.logoutAll() })
            assertNull(runBlocking { app.auth.signInWithGoogle { "sign:ws_jia" } })
        }
        assertTrue("重新登入甲後應排程自動同步", awaitWake(since))
        assertEquals("是「切回同一個帳號」，不是「換帳號」", SyncWake.SwitchBack, wakeRequests.drop(since).first())
        assertEquals("ws_jia", app.account?.workspaceId)
    }

    /** 登出（背景有收到）後再登入同一個帳號：叫醒的原因是「切回」，不是「換帳號」。 */
    @Test
    fun 登出後再登入同一個帳號叫醒的原因是切回() {
        val app = launchApp()
        app.signIn("ws_jia")
        app.signedOut()
        val since = wakeRequests.size
        app.signIn("ws_jia")
        assertEquals(SyncWake.SwitchBack, wakeRequests.drop(since).first())
    }

    private fun awaitWake(since: Int): Boolean {
        repeat(400) {
            if (wakeRequests.size > since) return true
            Thread.sleep(5)
        }
        return false
    }

    /**
     * 可控交錯（票 #152）：A 送出 → 切 B → A 晚回 → 重啟 → 回 A。
     * B 看不到 A 的資料，也不會借 B 的身分送出 A 的請求；回 A 之後才自己接著送。
     */
    @Test
    fun 交錯序列下乙看不到甲的資料也不借乙的身分送甲的請求() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val draftA = seedServerDraft(jia)
        val pendingId = draftA.pendingList.first().pendingId
        val id = jia.draftEditor.startOnlinePendingAnswer(
            pendingId,
            com.toptomcruise.missy.v2.PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            "甲晚回的字",
            onlineNow = true,
        )!!

        // 甲的那一筆進去了，回應卡在雲端：這一段就是「已送出、還沒回來」。
        val jiaCloud = cloud("ws_jia")
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        jiaCloud.gate = gate
        advanceWindow()
        val senderScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
        val inFlight = senderScope.async { jia.flushEdits() }
        jiaCloud.awaitReceived(id)

        // 使用者這時切到乙。
        app.signIn("ws_yi")
        val yi = app.currentAccount()
        val draftB = seedServerDraft(yi)

        // 乙的身分送不出甲的東西：甲那一組現在拿不到 token，也不會寫進乙的資料。
        runCatching { runBlocking { jia.flushEdits() } }
        assertTrue("乙的雲端不能收到甲的修改", cloud("ws_yi").received.isEmpty())
        assertNull("乙看不到甲的草稿", yi.vault.draftRow(draftA.draftId))
        assertNull("乙看不到甲還在路上的修改", yi.draftEditor.onlinePendingAnswer(id))
        assertEquals("乙的自己那一份還在", draftB.draftId, yi.vault.draftRow(draftB.draftId)?.draft_id)

        // 甲的回應現在才回來：只寫回甲那一組。
        gate.complete(Unit)
        runBlocking { inFlight.await() }
        assertEquals(listOf(id), jiaCloud.applied)
        assertEquals("甲晚回的字", jia.vault.pendingCard(pendingId)?.answer)
        assertTrue("乙的雲端始終沒收到甲的修改", cloud("ws_yi").received.isEmpty())

        // 重啟（重開時是乙）：啟動那一輪只叫醒乙，不碰甲的東西。
        val cold = launchApp()
        cold.awaitAccount("ws_yi")
        assertEquals("重開時叫醒的是重開", SyncWake.Startup, wakeRequests.last())
        assertNull("重開後乙仍看不到甲的草稿", cold.currentAccount().vault.draftRow(draftA.draftId))
        assertEquals("甲的雲端只有甲自己那一筆", 1, jiaCloud.received.size)
        assertEquals("帶的是甲的身分", "token_ws_jia", jiaCloud.received.single().token)

        // 回甲：資料還在，叫醒的原因是「換帳號」，接著送的是甲的身分。
        cold.signIn("ws_jia")
        val back = cold.currentAccount()
        assertEquals("回甲是換帳號", SyncWake.AccountSwitched, wakeRequests.last())
        assertEquals(draftA.draftId, back.vault.draftRow(draftA.draftId)?.draft_id)
        assertEquals("甲晚回的字還在", "甲晚回的字", back.vault.pendingCard(pendingId)?.answer)
        assertOnlyOwnIdentity(back)
        assertTrue("乙的雲端始終沒收到甲的修改", cloud("ws_yi").received.isEmpty())
        assertTrue("乙的雲端沒收到甲的請求", cloud("ws_yi").uploads.isEmpty())
    }

    /**
     * 重開不重複排：前一次程序排著的同步（例如 4 秒復原窗還沒過）重開後還是同一個，
     * 不被啟動那一輪換掉（換掉等於重置退避、也多跑一次）。
     */
    @Test
    fun 重啟不會把已經排著的同步換掉() {
        val setup = launchApp()
        setup.signIn("ws_jia")
        MutationScheduler.schedule(context, 4_000)
        val before = awaitOnlySync()

        launchAppWithRealSync().awaitAccount("ws_jia")

        val after = syncWorkInfos()
        assertEquals("重啟不重複排：排著的還是同一個工作", listOf(before.id), after.map { it.id })
        assertEquals(WorkInfo.State.ENQUEUED, after.single().state)
    }

    /** 重開時本來沒有排著的工作：啟動那一輪照樣要自己排一個（不重排不能變成不同步）。 */
    @Test
    fun 重開時沒有排著的工作就自己排一個() {
        val setup = launchApp()
        setup.signIn("ws_jia")
        assertTrue("這條測試要先從沒有排程開始", awaitNoSync())

        launchAppWithRealSync().awaitAccount("ws_jia")

        assertEquals("啟動那一輪排一個", 1, syncWorkInfos().count { it.state == WorkInfo.State.ENQUEUED })
    }

    private fun syncWorkInfos(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork("mutation-sync").get(10, TimeUnit.SECONDS)

    private fun awaitOnlySync(): WorkInfo {
        repeat(1000) {
            val infos = syncWorkInfos()
            if (infos.size == 1) return infos.single()
            Thread.sleep(10)
        }
        error("同步排程沒有落地：${syncWorkInfos().map { it.id to it.state }}")
    }

    private fun awaitNoSync(): Boolean {
        repeat(1000) {
            if (syncWorkInfos().isEmpty()) return true
            Thread.sleep(10)
        }
        return false
    }
}
