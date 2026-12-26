package com.toptomcruise.missy.v2.data.prep

import com.toptomcruise.missy.v2.MeetingPrepLastTalked
import com.toptomcruise.missy.v2.MeetingPrepQuestion
import com.toptomcruise.missy.v2.MeetingPrepResponse
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarAttendee
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testDatabase
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 票 #435／#200：會議對應商機與隱私邊界單元測試。
 */
class MeetingMappingStoreTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-25T05:00:00Z").toEpochMilli())

    private fun event(
        eventId: String,
        instanceStartMs: Long = 0L,
        recurring: Boolean = false,
        title: String = "晴禾選品・對欄位",
        location: String? = "台北市信義區秘密辦公室 12F",
        description: String? = "內部備註：底價 80 萬，不要給對方看到",
        attendees: List<CalendarAttendee> = listOf(CalendarAttendee("ceo@secret.example", "林執行長")),
    ) = CalendarEvent(
        calendarId = "work",
        eventId = eventId,
        instanceStartMs = instanceStartMs,
        title = title,
        startMs = Instant.parse("2026-12-25T06:00:00Z").toEpochMilli(),
        endMs = Instant.parse("2026-12-25T07:00:00Z").toEpochMilli(),
        allDay = false,
        location = location,
        description = description,
        attendees = attendees,
        recurring = recurring,
    )

    @Test
    fun calendarLocationAttendeesDescriptionNeverLeavePhone() {
        val secret = event("ev_private")
        val req = buildMeetingPrepRequest(secret, confirmedDealId = "deal_1", today = "2026-12-25")
        val json = ProtoJson.write(req)
        assertTrue(json.contains("晴禾選品・對欄位"))
        assertFalse(json.contains("秘密辦公室"))
        assertFalse(json.contains("ceo@secret.example"))
        assertFalse(json.contains("林執行長"))
        assertFalse(json.contains("底價 80 萬"))
        assertFalse(json.contains("location"))
        assertFalse(json.contains("attendees"))
        assertFalse(json.contains("description"))
    }

    @Test
    fun suggestedDealIsNotSavedUntilUserConfirms() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val store = MeetingMappingStore(vault)
        val ev = event("ev_new")
        // 還沒按確認：resolve 一律 null。
        assertNull(store.resolve(ev))
        // 快取了含有建議商機的回應也不算已確認對應。
        val responseWithSuggestion = MeetingPrepResponse.newBuilder()
            .setOccurrenceKey("work|ev_new|0")
            .addSuggestedDeals(
                com.toptomcruise.missy.v2.MeetingPrepSuggestedDeal.newBuilder()
                    .setDealId("deal_a")
                    .setBrandId("brand_a")
                    .setBrandName("晴禾選品")
                    .setDealName("POS 導入")
                    .setReason("標題相符"),
            )
            .build()
        store.saveCachedResponse("work|ev_new|0", responseWithSuggestion)
        assertNull(store.resolve(ev))

        val mapping = ConfirmedMeetingDeal("brand_a", "晴禾選品", "deal_a", "POS 導入", clock.nowMs())
        store.confirm(ev, mapping)
        assertEquals(mapping, store.resolve(ev))
    }

    @Test
    fun confirmedRecurringSeriesAutoAppliesToNextInstance() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val store = MeetingMappingStore(vault)
        val thisWeek = event("series_1", instanceStartMs = 1_766_640_000_000L, recurring = true)
        val nextWeek = event("series_1", instanceStartMs = 1_767_244_800_000L, recurring = true)
        val mapping = ConfirmedMeetingDeal("brand_a", "晴禾選品", "deal_pos", "五店 POS", clock.nowMs())
        store.confirm(thisWeek, mapping)

        assertEquals(mapping, store.resolve(nextWeek))
        assertEquals(mapping, store.resolveByKey("work|series_1|1767244800000"))

        // 換案後，同系列下一場跟著改。
        val updated = ConfirmedMeetingDeal("brand_a", "晴禾選品", "deal_erp", "總倉 ERP", clock.nowMs() + 1000)
        store.confirm(nextWeek, updated)
        assertEquals(updated, store.resolve(nextWeek))
    }

    @Test
    fun multipleMeetingsKeyedByOccurrenceNeverSwap() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val store = MeetingMappingStore(vault)
        val ev1 = event("ev_1", title = "晴禾")
        val ev2 = event("ev_2", title = "山嵐")
        val m1 = ConfirmedMeetingDeal("brand_1", "晴禾", "deal_1", "POS", clock.nowMs())
        val m2 = ConfirmedMeetingDeal("brand_2", "山嵐", "deal_2", "豆機", clock.nowMs())
        store.confirm(ev1, m1)
        store.confirm(ev2, m2)

        assertEquals(m1, store.resolve(ev1))
        assertEquals(m2, store.resolve(ev2))
        store.clear(ev1)
        assertNull(store.resolve(ev1))
        assertEquals(m2, store.resolve(ev2))
    }

    @Test
    fun accountSwitchIsolatesMeetingMappings() {
        val vaultA = Vault(testDatabase(), clock, { taipei })
        val vaultB = Vault(testDatabase(), clock, { taipei })
        val storeA = MeetingMappingStore(vaultA)
        val storeB = MeetingMappingStore(vaultB)
        val ev = event("shared_ev")
        val mA = ConfirmedMeetingDeal("brand_a", "甲客戶", "deal_a", "案 A", clock.nowMs())
        storeA.confirm(ev, mA)

        assertEquals(mA, storeA.resolve(ev))
        assertNull(storeB.resolve(ev))
    }

    @Test
    fun cachedResponseWorksOffline() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val store = MeetingMappingStore(vault)
        val resp = MeetingPrepResponse.newBuilder()
            .setOccurrenceKey("work|ev1|0")
            .setDealId("deal_1")
            .setHasHistory(true)
            .setLastTalked(
                MeetingPrepLastTalked.newBuilder()
                    .setText("上次先確認 2 家試點。")
                    .setEstimated(true)
                    .setDate("2026-12-20"),
            )
            .addQuestions(
                MeetingPrepQuestion.newBuilder()
                    .setId("meddic:E")
                    .setKind("meddic")
                    .setCategory("E")
                    .setText("確認預算決策者"),
            )
            .build()
        store.saveCachedResponse("work|ev1|0", resp)
        val loaded = store.cachedResponse("work|ev1|0")
        assertNotNull(loaded)
        assertEquals("上次先確認 2 家試點。", loaded!!.lastTalked.text)
        assertTrue(loaded.lastTalked.estimated)
        assertEquals("meddic:E", loaded.questionsList.first().id)
    }
}
