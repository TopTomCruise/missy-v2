package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 手機系統那一側跟帳號走：通知列、鬧鐘。資料庫才是真相——
 * 切換先收掉全部，再從新的一組重算；重算幾次結果一樣。
 * 時間固定在 Asia/Taipei 2025-12-18（提醒是當天 07:30）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountSurfacesTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")

    override val appClock: com.toptomcruise.missy.v2.data.time.Clock get() = clock
    override val appZone: ZoneId get() = taipei

    /** 甲有草稿通知和到期提醒，換成乙：甲的全部立刻收掉，甲的鬧鐘取消；乙自己的照排。 */
    @Test
    fun 甲有草稿通知和到期提醒換成乙通知立刻收掉甲的鬧鐘取消乙的照排() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        // 甲處理完一場：草稿通知在通知列（先做，後面的 seedDraft 會整份換掉草稿的子清單）。
        seedDraftReady(jia, "rec_jia_1")
        assertEquals("甲有草稿通知一則", setOf("draft_ws_jia"), posted().flatMap { it.notificationOwners() }.toSet())
        seedDueTodo(jia, "todo_jia_today", "2025-12-18")
        seedDueTodo(jia, "todo_jia_tomorrow", "2025-12-19")

        setClock(9)
        jia.rescheduleNow()
        assertEquals("甲今天到期的補響一則", setOf("draft_ws_jia", "todo_jia_today"), posted().flatMap { it.notificationOwners() }.toSet())
        assertEquals("下一個鬧鐘是明天 07:30", listOf(at(7, 30, "2025-12-19")), alarms().map { it.triggerAtTime })

        // 重算跑兩次結果一樣：不會多一則、鬧鐘也還是同一個時刻。
        jia.rescheduleNow()
        jia.rescheduleNow()
        assertEquals(2, posted().size)
        assertEquals(1, alarms().size)

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertTrue("甲的通知不能留在乙的通知列：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
        assertTrue("甲排的鬧鐘不能在乙登入後還留著", alarms().isEmpty())

        seedDraft(yi)
        seedDueTodo(yi, "todo_yi_tomorrow", "2025-12-19")
        yi.rescheduleNow()
        assertEquals("乙有待辦就排乙的", listOf(at(7, 30, "2025-12-19")), alarms().map { it.triggerAtTime })
        assertTrue("乙的待辦明天才到期，現在不響", posted().isEmpty())
    }

    /** 甲的草稿在乙登入後才處理好：只寫進甲的資料，不跳通知；甲回來在首頁看到那張卡。 */
    @Test
    fun 甲的草稿在乙登入後才處理好只寫進甲的資料不跳通知() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_1", localSegments = listOf(0))
        val jiaCloud = cloud("ws_jia")
        jiaCloud.reference.fallback.uploadResponse = { call -> transcribed("ws_jia", call.recordingId, call.index, call.startMs, call.endMs, call.digest) }
        jiaCloud.reference.fallback.draft = jiaCloud.reference.serverDraft().toBuilder().setRecordingId("rec_jia_1").build()
        jiaCloud.draftGate = CompletableDeferred()

        val inFlight = launch(Dispatchers.IO) { jia.processing.process("rec_jia_1") }
        jiaCloud.awaitDraftRequest("rec_jia_1")

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        jiaCloud.draftGate?.complete(Unit)
        inFlight.join()
        assertTrue("甲那一場要處理完", inFlight.isCompleted)

        assertNotNull("甲處理好的草稿要存進甲的資料", jia.vault.draftRow("draft_ws_jia"))
        assertTrue("甲的通知不能貼在乙的通知列：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
        assertNull("乙的資料庫不能出現甲的草稿", yi.vault.draftRow("draft_ws_jia"))

        app.signIn("ws_jia")
        assertEquals(
            "甲登回來在首頁看到那張卡",
            listOf("draft_ws_jia"),
            app.currentAccount().repository.home().first().drafts.map { it.draftId },
        )
        assertTrue("回來不補通知", posted().isEmpty())
    }

    /** 甲 07:30 之後才登回來：跟手機關機過了 07:30 再開一樣補響；已經響過的不再響。 */
    @Test
    fun 甲在0730之後登回來照關機過了0730再開的規則已響過的不再響() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDueTodo(jia, "todo_jia_today", "2025-12-18")
        jia.rescheduleNow()
        assertTrue("還沒到 07:30 不響", posted().isEmpty())
        assertEquals("先排 07:30 那個鬧鐘", listOf(at(7, 30, "2025-12-18")), alarms().map { it.triggerAtTime })

        app.signedOut()
        assertTrue("登出後通知列是空的", posted().isEmpty())
        assertTrue("登出後鬧鐘也取消了", alarms().isEmpty())

        setClock(9)
        app.signIn("ws_jia")
        val back = app.currentAccount()
        back.rescheduleNow()
        assertEquals("過了 07:30 才登回來，照規則補響", setOf("todo_jia_today"), posted().flatMap { it.notificationOwners() }.toSet())
        assertTrue("響過的就沒有下一個鬧鐘", alarms().isEmpty())

        val first = posted().single()
        back.rescheduleNow()
        back.rescheduleNow()
        assertEquals(1, posted().size)
        assertSame("已經響過的不再貼一次", first, posted().single())
        assertEquals(DueReminderState.SHOWN, back.vault.dueReminders().single().state)
    }

    /** 切換到一半 App 被關掉：重開後只剩目前帳號的通知與鬧鐘。 */
    @Test
    fun 切換到一半App被關掉重開後只剩目前帳號的通知與鬧鐘() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDraftReady(jia, "rec_jia_1")
        seedDueTodo(jia, "todo_jia_tomorrow", "2025-12-19")
        jia.rescheduleNow()
        assertEquals("甲的草稿通知在通知列", 1, posted().size)
        assertEquals("甲的鬧鐘排著", 1, alarms().size)

        // 換到一半被殺：session 已經是乙，手機上的通知與鬧鐘還是甲的。
        session.saved = SessionPair("token_ws_yi", "ws_yi")
        val restarted = launchApp()
        restarted.awaitAccount("ws_yi")
        assertTrue("重開後甲的通知不能留著：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
        assertTrue("重開後甲的鬧鐘不能留著", alarms().isEmpty())
    }

    /**
     * 甲的提醒和草稿通知都在，系統在背景把程序殺掉再叫起來（上傳、每日清理、鬧鐘都會）：
     * 還是甲，通知一則都不能動，也不能再響一次。
     */
    @Test
    fun 同一個帳號重開App通知一則都不動也不會再響一次() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDraftReady(jia, "rec_jia_1")
        seedDueTodo(jia, "todo_jia_today", "2025-12-18")
        setClock(9)
        jia.rescheduleNow()
        assertEquals(
            "甲的草稿通知與今天的提醒各一則",
            setOf("draft_ws_jia", "todo_jia_today"),
            posted().flatMap { it.notificationOwners() }.toSet(),
        )
        val before = posted().toSet()

        // 程序被關掉，背景工作把它叫起來：session 還是甲。
        val restarted = launchApp()
        restarted.awaitAccount("ws_jia")
        assertEquals(
            "同一個帳號重開，兩則都還在",
            setOf("draft_ws_jia", "todo_jia_today"),
            posted().flatMap { it.notificationOwners() }.toSet(),
        )
        assertEquals("已經貼出去的不重貼一次", before, posted().toSet())
        assertTrue("已經響過的沒有下一個鬧鐘", alarms().isEmpty())
    }

    /** 切換到乙的每一步之間被關掉：重開後沒有甲的通知、沒有甲的鬧鐘。 */
    @Test
    fun 切換到一半被關掉重開後沒有甲的通知也沒有甲的鬧鐘() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDraftReady(jia, "rec_jia_1")
        seedDueTodo(jia, "todo_jia_tomorrow", "2025-12-19")
        jia.rescheduleNow()
        assertEquals(1, posted().size)
        assertEquals(1, alarms().size)

        // 換到乙，收完之前被系統殺掉：session 已經是乙，紀錄停在「切換中」，甲的通知與鬧鐘還在手機上。
        simulateKilledMidSwitch()
        session.saved = SessionPair("token_ws_yi", "ws_yi")
        val restarted = launchApp()
        restarted.awaitAccount("ws_yi")
        assertTrue("甲的通知不能留著：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
        assertTrue("甲的鬧鐘不能留著", alarms().isEmpty())
    }

    /** 紀錄停在「切換中」，重開後登入的還是甲：也一樣要收乾淨（分不出那幾則是不是切換前留下的）。 */
    @Test
    fun 紀錄停在切換中時登入的還是甲也要收乾淨() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDraftReady(jia, "rec_jia_1")
        seedDueTodo(jia, "todo_jia_tomorrow", "2025-12-19")
        jia.rescheduleNow()
        assertEquals(1, posted().size)

        simulateKilledMidSwitch()
        val restarted = launchApp()
        restarted.awaitAccount("ws_jia")
        assertTrue("切換中留下的通知不能留著：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
    }

    /** 甲登出後程序重啟，沒人登入：沒有通知、沒有鬧鐘。 */
    @Test
    fun 甲登出後程序重啟沒人登入時沒有通知也沒有鬧鐘() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDraftReady(jia, "rec_jia_1")
        seedDueTodo(jia, "todo_jia_tomorrow", "2025-12-19")
        jia.rescheduleNow()
        assertEquals(1, posted().size)
        assertEquals(1, alarms().size)

        // session 已經清掉，但程序是在登出的收尾之前被殺掉的。
        session.saved = null
        val restarted = launchApp()
        assertNull("重開後沒人登入", restarted.account)
        assertTrue("沒人登入時通知列要是空的：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
        assertTrue("沒人登入時不能有鬧鐘", alarms().isEmpty())
    }

    /** 更新到這一版第一次啟動：還沒有紀錄，分不出那幾則是不是上一個人留下的，收一次。 */
    @Test
    fun 更新到這版第一次啟動沒有紀錄就收一次() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDraftReady(jia, "rec_jia_1")
        assertEquals(1, posted().size)

        // 上一版沒有這份紀錄：清掉它，等於更新後第一次啟動。
        surfacePrefs.edit().clear().commit()
        val restarted = launchApp()
        restarted.awaitAccount("ws_jia")
        assertTrue("沒有紀錄就收一次：${posted().flatMap { it.notificationOwners() }}", posted().isEmpty())
    }

    // ---------------------------------------------------------------- 測試資料

    /** 同一天兩件併成一則（票 #432）；做完一件只把它拿掉，另一件照常留著。 */
    @Test
    fun 按完成把那一件從早上那一則拿掉其他待辦照常留著() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDueTodo(jia, "todo_jia_today", "2025-12-18")
        seedDueTodo(jia, "todo_jia_today_2", "2025-12-18")
        setClock(9)
        jia.rescheduleNow()
        assertEquals("兩件併在同一則", "今天到期 2\u00A0件", posted().single().extras.getString("android.title"))

        // 完成已由雲端收下：提醒看的是收下後的卡片（送出時的失敗與重試由 TodoOnlineActionTest 守）。
        jia.vault.saveTodo(
            jia.vault.todo("todo_jia_today")!!.toBuilder()
                .setState(TodoState.TODO_STATE_DONE)
                .setRevision(2)
                .build(),
        )
        jia.awaitReminder()

        assertEquals(TodoState.TODO_STATE_DONE, jia.vault.todo("todo_jia_today")!!.state)
        assertEquals(
            "只拿掉完成的那一件",
            setOf("todo_jia_today_2"),
            posted().flatMap { it.notificationOwners() }.toSet(),
        )
    }

    /** App 被強制停止：手機上的鬧鐘被系統清掉，重開後照 Vault 現況重新排好。 */
    @Test
    fun 強制停止後再開還沒到的提醒重新排好() = runBlocking {
        val app = launchApp()
        setClock(6)
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedDraft(jia)
        seedDueTodo(jia, "todo_jia_tomorrow", "2025-12-19")
        jia.rescheduleNow()
        assertEquals(listOf(at(7, 30, "2025-12-19")), alarms().map { it.triggerAtTime })

        // 程序被殺、系統把鬧鐘清掉：App 沒跑，手機上不留任何提醒。
        com.toptomcruise.missy.v2.data.reminder.ReminderAlarms(context).cancel()
        assertTrue("被關掉後沒有鬧鐘", alarms().isEmpty())

        val restarted = launchApp()
        restarted.awaitAccount("ws_jia")
        var waited = 0
        while (alarms().isEmpty() && waited < 1_000) {
            Thread.sleep(10)
            waited++
        }
        // 重開後會跑完整 reschedule()：取今天 12:15 白天讀信檢查與明天 07:30 到期待辦兩者中較早的單一鬧鐘。
        assertEquals("重開後要排回最早的鬧鐘", listOf(at(12, 15, "2025-12-18")), alarms().map { it.triggerAtTime })
    }

    /** 把整支手機的時間搬到這個時刻（測試的固定時鐘）。 */
    private fun setClock(hour: Int, minute: Int = 0, date: String = "2025-12-18") {
        clock.now = at(hour, minute, date)
    }

    private fun at(hour: Int, minute: Int = 0, date: String = "2025-12-18"): Long =
        ZonedDateTime.of(
            java.time.LocalDate.parse(date),
            java.time.LocalTime.of(hour, minute),
            taipei,
        ).toInstant().toEpochMilli()

    private fun seedDraft(account: AccountData): Draft {
        val draft = cloud(account.workspaceId).reference.serverDraft()
        account.vault.saveDraft(draft)
        return draft
    }

    private fun seedDueTodo(account: AccountData, todoId: String, dueDate: String) {
        account.vault.saveTodo(
            todoCard {
                workspaceId = account.workspaceId
                draftId = "draft_${account.workspaceId}"
                this.todoId = todoId
                text = "整理欄位對照表"
                state = TodoState.TODO_STATE_ADDED
                revision = 1
                due = todoDue {
                    state = TodoDueState.TODO_DUE_STATE_FIXED
                    source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                    this.dueDate = dueDate
                }
            },
        )
    }

    /** 甲真的處理完一場：段落上傳、建草稿，草稿通知從真的路徑貼出來。 */
    private fun seedDraftReady(account: AccountData, recordingId: String) {
        account.seedRecording(recordingId, localSegments = emptyList(), transcribedSegments = listOf(0))
        val cloud = cloud(account.workspaceId)
        cloud.reference.fallback.draft = cloud.reference.serverDraft().toBuilder().setRecordingId(recordingId).build()
        val outcome = runBlocking { account.processing.process(recordingId) }
        assertTrue("處理要成功：$outcome", outcome is ProcessOutcome.Ready)
    }

    private fun transcribed(
        workspaceId: String,
        recordingId: String,
        index: Int,
        startMs: Long,
        endMs: Long,
        localDigest: String,
    ) = segmentUploadResponse {
        segment = recordingSegment {
            this.workspaceId = workspaceId
            this.recordingId = recordingId
            this.index = index
            this.startMs = startMs
            this.endMs = endMs
            this.localDigest = localDigest
            state = SegmentState.SEGMENT_STATE_TRANSCRIBED
        }
        text = "第 $index 段"
        segments.add(
            transcriptSegment {
                speakerLabel = "講者 1"
                this.startMs = startMs
                this.endMs = endMs
                this.text = "第 $index 段"
            },
        )
    }
}
