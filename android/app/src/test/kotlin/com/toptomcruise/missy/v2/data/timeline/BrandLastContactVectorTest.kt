package com.toptomcruise.missy.v2.data.timeline

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.testVault
import java.io.File
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 票 #419：問 Missy「哪幾家最久沒聯絡」的上次聯絡，雲端與手機讀同一份案例。 */
class BrandLastContactVectorTest {
    @Test
    fun 同一組案例_手機品牌清單的上次聯絡一樣() {
        val dir = System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors")
        val vectors = JSONObject(File(dir, "brand-last-contact.json").readText())
        val now = Instant.parse("${vectors.getString("today")}T04:00:00Z").toEpochMilli()
        val vault = testVault(FixedClock(now))
        val cases = vectors.getJSONArray("cases").let { items -> (0 until items.length()).map(items::getJSONObject) }
        cases.forEach { item ->
            val brand = item.getString("brand")
            item.getJSONArray("meetings").strings().forEach { day ->
                vault.saveDraft(
                    Draft.newBuilder().setWorkspaceId("ws_test").setDraftId("draft_${brand}_$day")
                        .setRecordingId("rec_${brand}_$day").setBrandId(brand).setRevision(1)
                        .setOccurredAt(timestampFromEpochMillis(Instant.parse("${day}T02:00:00Z").toEpochMilli()))
                        .build(),
                )
            }
            item.getJSONArray("notes").strings().forEachIndexed { index, day ->
                vault.saveDeal(
                    Deal.newBuilder().setWorkspaceId("ws_test").setDealId("deal_${brand}_$index").setBrandId(brand)
                        .setShortName("紀錄").setRevision(1).setLastNoteOn(day).build(),
                )
            }
        }

        val last = brandLastContact(vault, now, ZoneId.of("Asia/Taipei"))

        assertEquals(
            cases.associate { it.getString("brand") to it.getString("expected") },
            cases.associate { it.getString("brand") to last[it.getString("brand")]?.toString().orEmpty() },
        )
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)
}
