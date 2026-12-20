package com.toptomcruise.missy.v2.data.recording

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.CalendarSourceIdentity
import com.toptomcruise.missy.v2.data.calendar.CalendarStore
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 票 #186 第二半：錄音開始時把 OccurrenceKey 字串寫進既有 meeting_id，並從同帳號的
 * 行事曆快照查標題與起訖，和場次同交易寫進本機 meeting_label；標題不進 intent、不進雲端。
 */
class MeetingLabelStoreTest {
    private val clock = FixedClock(1_700_000_000_000L)
    private val vault = Vault(testDatabase(), clock)
    private val selected = mapOf("work" to CalendarSourceIdentity("tom@toptom.example", "com.google", null))
    private val event = CalendarEvent(
        calendarId = "work",
        eventId = "ev1",
        instanceStartMs = 0,
        title = "晴禾選品・五店擴點討論",
        startMs = 1_700_000_100_000L,
        endMs = 1_700_000_200_000L,
        allDay = false,
    )

    @Test
    fun `從下一場開始新場次：meeting_id 是固定行程字串，標題與起訖時間跟場次同交易寫入`() {
        seedSnapshot(listOf(event))

        val session = RecordingStart.begin(
            vault = vault,
            recordingId = "rec_1",
            workspaceId = "ws_a",
            deviceId = "dev_test",
            meetingId = "work|ev1|0",
            brandId = "brand_1",
            consentVersion = 0,
            nowMs = clock.now,
        )

        assertEquals("rec_1", session.recording_id)
        assertEquals("ws_a", session.workspace_id)
        assertEquals("work|ev1|0", vault.session("rec_1")?.meeting_id)
        assertEquals("work|ev1|0", session.meeting_id)
        val label = vault.meetingLabel("rec_1")
        assertNotNull(label)
        assertEquals("晴禾選品・五店擴點討論", label?.title)
        assertEquals(1_700_000_100_000L, label?.start_ms)
        assertEquals(1_700_000_200_000L, label?.end_ms)
    }

    @Test
    fun `行程改名、刪除、取消勾選或收回權限後，舊錄音仍顯示當時的標題`() {
        seedSnapshot(listOf(event))
        RecordingStart.begin(vault, "rec_1", "ws_a", "dev_test", "work|ev1|0", "brand_1", 0, clock.now)
        val before = vault.meetingLabel("rec_1")

        // 改名後重讀
        seedSnapshot(listOf(event.copy(title = "改名後的會議")))
        assertEquals(before, vault.meetingLabel("rec_1"))

        // 刪除／取消勾選後快照只剩其他行程或空的
        seedSnapshot(emptyList())
        assertEquals(before, vault.meetingLabel("rec_1"))

        // 收回行事曆權限：快照清空
        CalendarStore(vault).saveSuccess(selected, emptyList(), listOf(event), clock.now + 10)
        CalendarStore(vault).clearForDenied()
        assertEquals(before, vault.meetingLabel("rec_1"))
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel("rec_1")?.title)
    }

    @Test
    fun `查不到行程快照或標題空白時照常開始錄音，只是沒有標題`() {
        val noSnapshot = RecordingStart.begin(vault, "rec_no_snapshot", "ws_a", "dev", "work|ev1|0", "", 0, clock.now)
        assertEquals("work|ev1|0", noSnapshot.meeting_id)
        assertNull(vault.meetingLabel("rec_no_snapshot"))

        seedSnapshot(listOf(event.copy(title = "   \t\n ")))
        val blankTitle = RecordingStart.begin(vault, "rec_blank_title", "ws_a", "dev", "work|ev1|0", "", 0, clock.now)
        assertEquals("work|ev1|0", blankTitle.meeting_id)
        assertNull(vault.meetingLabel("rec_blank_title"), "空白標題當成沒有標題")

        seedSnapshot(listOf(event))
        val unknownKey = RecordingStart.begin(vault, "rec_unknown_key", "ws_a", "dev", "work|ev_other|0", "", 0, clock.now)
        assertEquals("work|ev_other|0", unknownKey.meeting_id)
        assertNull(vault.meetingLabel("rec_unknown_key"))
    }

    @Test
    fun `同一行程錄兩次兩場都認得，刪除其中一場不影響另一場`() {
        seedSnapshot(listOf(event))
        RecordingStart.begin(vault, "rec_a", "ws_a", "dev", "work|ev1|0", "", 0, clock.now)
        RecordingStart.begin(vault, "rec_b", "ws_a", "dev", "work|ev1|0", "", 0, clock.now + 1000)

        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel("rec_a")?.title)
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel("rec_b")?.title)
        assertEquals(2, vault.allMeetingLabels().size)

        vault.deleteTranscript("rec_a")
        assertNull(vault.meetingLabel("rec_a"))
        assertNotNull(vault.meetingLabel("rec_b"))
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel("rec_b")?.title)
        assertNotNull(vault.session("rec_b"))
    }

    @Test
    fun `接著錄沿用原本場次與標題，不依新快照重寫`() {
        seedSnapshot(listOf(event))
        val first = RecordingStart.begin(vault, "rec_resume", "ws_a", "dev", "work|ev1|0", "", 0, clock.now)
        seedSnapshot(listOf(event.copy(title = "後來改的名字", startMs = 1_700_000_900_000L)))

        val resumed = RecordingStart.begin(
            vault,
            "rec_resume",
            "ws_a",
            "dev",
            "work|ev1|0",
            "",
            0,
            clock.now + 60_000,
        )

        assertEquals(first.started_at, resumed.started_at, "接著錄沿用原本場次的開始時間")
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel("rec_resume")?.title)
        assertEquals(1_700_000_100_000L, vault.meetingLabel("rec_resume")?.start_ms)
        assertEquals(1, vault.allMeetingLabels().count { it.recording_id == "rec_resume" })
    }

    @Test
    fun `刪除與逐字稿到期清理跟著場次走，不留孤兒`() {
        seedSnapshot(listOf(event))
        val oldAt = clock.now - 31L * 24 * 60 * 60 * 1000
        RecordingStart.begin(vault, "rec_expire", "ws_a", "dev", "work|ev1|0", "", 0, oldAt)
        RecordingStart.begin(vault, "rec_keep", "ws_a", "dev", "work|ev1|0", "", 0, clock.now)

        RetentionCleanup.run(vault, tempDir(), clock.now)

        assertNull(vault.meetingLabel("rec_expire"), "場次清理後不能留下行程標籤")
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel("rec_keep")?.title, "其他場次的標籤照常")
        vault.deleteTranscript("rec_keep")
        assertNull(vault.meetingLabel("rec_keep"), "刪除場次也要刪掉標籤")
    }

    @Test
    fun `按下後換帳號或登出：不寫進另一個帳號`() {
        val otherVault = Vault(testDatabase(), clock)
        // 另一個帳號也有自己的行事曆快照，不能拿它來替甲的錄音補標題或寫場次。
        CalendarStore(otherVault).saveSuccess(selected, emptyList(), listOf(event.copy(title = "乙的行事曆")), clock.now)

        val switched = RecordingStart.beginAuthorized(
            accountWorkspaceId = "ws_b",
            accountVault = otherVault,
            startWorkspaceId = "ws_a",
            recordingId = "rec_a",
            deviceId = "dev_test",
            meetingId = "work|ev1|0",
            brandId = "brand_1",
            consentVersion = 0,
            nowMs = clock.now,
        )
        val loggedOut = RecordingStart.beginAuthorized(
            accountWorkspaceId = null,
            accountVault = null,
            startWorkspaceId = "ws_a",
            recordingId = "rec_a_out",
            deviceId = "dev_test",
            meetingId = "work|ev1|0",
            brandId = "brand_1",
            consentVersion = 0,
            nowMs = clock.now,
        )

        assertNull(switched)
        assertNull(loggedOut)
        assertTrue(otherVault.allSessions().isEmpty(), "不能把甲的場次寫進乙的 Vault")
        assertTrue(otherVault.allMeetingLabels().isEmpty(), "不能拿乙的快照寫甲的標題")
        assertTrue(vault.allSessions().isEmpty())
    }

    @Test
    fun `重開 App 的新連線仍讀得到同一個行程標題與場次`() {
        val directory = tempDir()
        val file = File(directory, "vault.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        try {
            val firstVault = Vault(MissyDatabase(driver), clock)
            CalendarStore(firstVault).saveSuccess(selected, emptyList(), listOf(event), clock.now)
            val created = RecordingStart.begin(
                firstVault, "rec_reopen", "ws_a", "dev_test", "work|ev1|0", "brand_1", 0, clock.now,
            )
            driver.close()
            val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
            try {
                val reopened = Vault(MissyDatabase(reopenedDriver), clock)
                assertEquals(created.started_at, reopened.session("rec_reopen")?.started_at)
                assertEquals("work|ev1|0", reopened.session("rec_reopen")?.meeting_id)
                assertEquals("晴禾選品・五店擴點討論", reopened.meetingLabel("rec_reopen")?.title)
            } finally {
                reopenedDriver.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `換另一個帳號的 Vault 看不到甲的標籤`() {
        seedSnapshot(listOf(event))
        RecordingStart.begin(vault, "rec_mine", "ws_a", "dev", "work|ev1|0", "", 0, clock.now)

        val otherVault = Vault(testDatabase(), clock)
        assertNull(otherVault.meetingLabel("rec_mine"))
        assertTrue(otherVault.allMeetingLabels().isEmpty())
    }

    private fun seedSnapshot(events: List<CalendarEvent>) {
        CalendarStore(vault).saveSuccess(selected, emptyList(), events, clock.now)
    }
}
