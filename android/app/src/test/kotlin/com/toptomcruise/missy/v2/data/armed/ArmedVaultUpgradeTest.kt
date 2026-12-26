package com.toptomcruise.missy.v2.data.armed

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.CalendarSourceIdentity
import com.toptomcruise.missy.v2.data.calendar.CalendarStore
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #257：待錄只多用既有的 local_setting，不升版、也不動既有資料；票 #246 升到第 11 版、票 #232 升到第 12 版、票 #291 升到第 13 版、票 #339 升到第 14 版。 */
class ArmedVaultUpgradeTest {
    private val clock = FixedClock(1_700_000_000_000L)
    private val taipei = ZoneId.of("Asia/Taipei")

    @Test
    fun `目前最新版資料庫開待錄，既有錄音草稿待辦案子聯絡人行事曆全不變`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val started = 1_700_000_000_000L
        val vault = Vault(MissyDatabase(driver), clock, { taipei })
        vault.saveSession(
            Recording_session(
                recording_id = "rec_keep", workspace_id = "ws_test", device_id = "device_test",
                meeting_id = "work|ev1|0", brand_id = "brand_keep", started_at = started, ended_at = started + 60_000,
                duration_ms = 60_000, segment_count = 1, consent_version = 0,
                audio_expires_at = started + 7L * 86_400_000, transcript_expires_at = started + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        vault.insertMeetingLabelIfAbsent("rec_keep", "升級前的標題", 1_000, 2_000)
        vault.insertCallLabelIfAbsent("rec_keep", "INCOMING", "林玉芬")
        val contact = vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_keep"), phone = "0912-345-678"))
        val contactId = (contact as ContactWriteResult.Saved).contact.id
        vault.saveDraft(
            draft {
                workspaceId = "ws_test"; draftId = "draft_keep"; recordingId = "rec_keep"; revision = 3
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "升級前的草稿" }
            },
        )
        vault.saveDeal(
            Deal.newBuilder().setWorkspaceId("ws_test").setDealId("deal_keep").setBrandId("brand_keep")
                .setBrandDisplayName("山霧設計").setShortName("升級前的商機").setRevision(4)
                .setCreatedAt(timestampFromEpochMillis(1)).setUpdatedAt(timestampFromEpochMillis(2)).build(),
        )
        val event = CalendarEvent("work", "ev1", 0, "升級前的行程", started + 1_000, started + 2_000, false)
        CalendarStore(vault).saveSuccess(mapOf("work" to CalendarSourceIdentity("tom@example.invalid", "com.google", null)), emptyList(), listOf(event), started)
        assertEquals(19, MissyDatabase.Schema.version, "目前最新版是第 19 版（票 #477 補 skip_rule 本機稱呼）")

        // 模擬舊的第 8 版資料庫升級到現在版本（8→11 遷移後既有資料不變）。
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 8", 0)
        MissyDatabase.Schema.migrate(driver, 8, MissyDatabase.Schema.version).value

        val store = ArmedStore(vault)
        store.setUntil(started + 1)
        store.saveChoices(LocalDate.of(2026, 12, 18), mapOf("work|ev1|0" to true))
        store.setSeries("work|ev1", true)
        store.addAttempted(LocalDate.of(2026, 12, 18), "work|ev1|0")

        assertEquals(started, vault.session("rec_keep")?.started_at)
        assertEquals("升級前的標題", vault.meetingLabel("rec_keep")?.title)
        assertEquals("林玉芬", vault.callLabel("rec_keep")?.counterpart_name)
        assertEquals("林玉芬", vault.contact(contactId)?.name)
        assertEquals("升級前的草稿", vault.draft("draft_keep").summary.conclusion)
        assertEquals("升級前的商機", vault.deal("deal_keep")?.shortName)
        val stored = CalendarStore(vault).load()
        assertEquals(listOf("升級前的行程"), stored.events.map { it.title })
        assertTrue(stored.selected.containsKey("work"))
        assertEquals(started + 1, store.until())
    }

    @Test
    fun `壞掉的待錄設定略過，不影響既有資料也不閃退`() {
        val vault = Vault(com.toptomcruise.missy.v2.data.testDatabase(), clock, { taipei })
        vault.putSetting(ArmedStore.KEY_CHOICES, "{bad json")
        vault.putSetting(ArmedStore.KEY_SERIES, "not-json")
        vault.putSetting(ArmedStore.KEY_ATTEMPTED, "[]")
        vault.putSetting(ArmedStore.KEY_UNTIL, "not-a-number")
        val store = ArmedStore(vault)
        assertEquals(emptyMap<String, Boolean>(), store.choices(LocalDate.of(2026, 12, 18)))
        assertEquals(emptyMap<String, Boolean>(), store.series())
        assertEquals(emptySet<String>(), store.attempted(LocalDate.of(2026, 12, 18)))
        assertEquals(null, store.until())
    }
}
