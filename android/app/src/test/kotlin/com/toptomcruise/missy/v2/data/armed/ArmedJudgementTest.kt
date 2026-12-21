package com.toptomcruise.missy.v2.data.armed

import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.executeSqlForTest
import com.toptomcruise.missy.v2.data.testDatabase
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #258：待錄雲端模型判斷的行為、批次限制、競態與隱私（純協調器，時間／行事曆／服務／模型都是替身）。 */
class ArmedJudgementTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(taipei("2026-12-18T13:35"))
    private val vault = Vault(testDatabase(), clock, { zone })
    private val calendar = FakeCalendar()
    private val permissions = FakePermissions()
    private val alarms = FakeAlarms()
    private val notifier = FakeNotifier()
    private val service = FakeService()

    private fun taipei(local: String): Long = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
    private fun clockAt(local: String) { clock.now = taipei(local) }
    private fun event(
        id: String,
        title: String,
        start: String,
        end: String,
        recurring: Boolean = false,
        allDay: Boolean = false,
        declined: Boolean = false,
        cancelled: Boolean = false,
    ) = CalendarEvent(
        calendarId = "work", eventId = id,
        instanceStartMs = if (recurring) taipei(start) else 0L,
        title = title, startMs = taipei(start), endMs = taipei(end),
        allDay = allDay, declined = declined, cancelled = cancelled, recurring = recurring,
    )
    private fun coordinator(judge: ArmedEventJudge? = null) = ArmedRecordingCoordinator(
        vault, clock, { zone }, calendar, permissions, alarms, notifier, service, judge,
    )
    private suspend fun await(label: String, predicate: () -> Boolean) {
        withTimeout(3_000) { while (!predicate()) delay(5) }
    }
    private fun page(armed: ArmedRecordingCoordinator) = armed.page(clock.now)

    private class FakeJudge(
        private val handler: suspend (Int, List<ArmedJudgeEvent>, List<ArmedJudgeExample>) -> List<ArmedJudgeResult>?,
    ) : ArmedEventJudge {
        data class Call(val events: List<ArmedJudgeEvent>, val examples: List<ArmedJudgeExample>)
        val calls = Collections.synchronizedList(mutableListOf<Call>())
        private val active = AtomicInteger()
        val maxActive = AtomicInteger()
        override suspend fun judge(events: List<ArmedJudgeEvent>, examples: List<ArmedJudgeExample>): List<ArmedJudgeResult>? {
            val index = synchronized(calls) { calls += Call(events, examples); calls.size - 1 }
            val now = active.incrementAndGet(); maxActive.updateAndGet { maxOf(it, now) }
            try { return handler(index, events, examples) } finally { active.decrementAndGet() }
        }
    }

    @Test
    fun `啟用後先顯示 B2 判斷中骨架不先顯示結果，模型回來才分成三塊`() = runBlocking {
        calendar.eventsNow = listOf(
            event("biz", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("no", "晚間聚餐", "2026-12-18T19:00", "2026-12-18T20:00"),
            event("maybe", "采盟實業・合作洽談", "2026-12-18T15:45", "2026-12-18T16:15"),
        )
        val gate = CompletableDeferred<Unit>()
        val judge = FakeJudge { _, events, _ ->
            gate.await()
            events.map { item ->
                when (item.title) {
                    "晴禾選品・五店擴點討論" -> ArmedJudgeResult(item.occurrenceKey, ArmedEventVerdict.BUSINESS)
                    "晚間聚餐" -> ArmedJudgeResult(item.occurrenceKey, ArmedEventVerdict.NOT_BUSINESS)
                    else -> ArmedJudgeResult(item.occurrenceKey, ArmedEventVerdict.UNCERTAIN)
                }
            }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val judging = page(armed)
        assertTrue(judging.enabled && judging.judging)
        assertTrue(judging.attention.isEmpty() && judging.willRecord.isEmpty() && judging.others.isEmpty(), "判斷中不可先顯示結果")
        val job = launch(Dispatchers.Default) { armed.runJudgement() }
        await("等模型呼叫") { judge.calls.size == 1 }
        val sent = judge.calls.single()
        assertEquals(listOf("work|biz|0", "work|maybe|0", "work|no|0"), sent.events.map { it.occurrenceKey })
        assertEquals(listOf("晴禾選品・五店擴點討論", "采盟實業・合作洽談", "晚間聚餐"), sent.events.map { it.title })
        assertEquals(taipei("2026-12-18T14:00"), sent.events.first().startMs)
        assertEquals(taipei("2026-12-18T15:00"), sent.events.first().endMs)
        assertTrue(sent.examples.isEmpty(), "沒有例子就不附")
        gate.complete(Unit)
        job.join()

        val done = page(armed)
        assertFalse(done.judging)
        assertFalse(done.modelOffline)
        assertEquals(listOf("采盟實業・合作洽談"), done.attention.map { it.title })
        assertTrue(done.attention.none { it.checked })
        assertEquals(listOf("晴禾選品・五店擴點討論"), done.willRecord.map { it.title })
        assertEquals(listOf("晚間聚餐"), done.others.map { it.title })
    }

    @Test
    fun `只送今天勾選行事曆未開始非全天沒婉拒沒取消且沒有上次選擇的重複行程，最多 30 筆`() = runBlocking {
        vault.putSetting(ArmedStore.KEY_SERIES, JSONObject().put("work|recOn", true).put("work|recOff", false).toString())
        val many = (1..32).map { index ->
            event("bulk$index", "行程$index", "2026-12-18T14:00", "2026-12-18T14:30").copy(
                startMs = taipei("2026-12-18T14:00") + index * 60_000L,
                endMs = taipei("2026-12-18T14:30") + index * 60_000L,
            )
        }
        calendar.eventsNow = listOf(
            event("done", "已結束", "2026-12-18T11:00", "2026-12-18T12:00"),
            event("started", "已開始", "2026-12-18T13:00", "2026-12-18T14:00"),
            event("allday", "全天", "2026-12-18T14:00", "2026-12-18T15:00", allDay = true),
            event("declined", "婉拒", "2026-12-18T14:00", "2026-12-18T15:00", declined = true),
            event("cancelled", "取消", "2026-12-18T14:00", "2026-12-18T15:00", cancelled = true),
            event("tomorrow", "明天", "2026-12-19T14:00", "2026-12-19T15:00"),
            event("recOn", "每週進度會議", "2026-12-18T15:00", "2026-12-18T15:30", recurring = true),
            event("recOff", "每週晨會", "2026-12-18T15:10", "2026-12-18T15:20", recurring = true),
            event("recNew", "每月檢討", "2026-12-18T14:00", "2026-12-18T14:20", recurring = true),
        ) + many
        val judge = FakeJudge { _, events, _ -> events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.UNCERTAIN) } }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        assertTrue(armed.judgingNow())
        armed.runJudgement()
        val sent = judge.calls.single().events
        assertEquals(30, sent.size)
        assertTrue(sent.any { it.occurrenceKey == "work|recNew|${taipei("2026-12-18T14:00")}" }, "沒有上次選擇的重複行程要送")
        assertTrue(sent.none { it.title == "每週進度會議" || it.title == "每週晨會" }, "已有上次選擇的重複行程不送")
        for (excluded in listOf("已結束", "已開始", "全天", "婉拒", "取消", "明天")) {
            assertTrue(sent.none { it.title == excluded }, "$excluded 不送")
        }
        val done = page(armed)
        assertEquals(listOf("每週進度會議"), done.willRecord.map { it.title })
        assertEquals(listOf("每週晨會"), done.others.map { it.title })
    }

    @Test
    fun `模型缺 key 當不確定、多的 key 忽略，使用者判斷期間改的選擇不被覆蓋`() = runBlocking {
        calendar.eventsNow = listOf(
            event("changed", "我已勾的", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("missing", "模型漏回的", "2026-12-18T15:00", "2026-12-18T16:00"),
            event("ok", "模型說業務", "2026-12-18T16:00", "2026-12-18T17:00"),
        )
        val gate = CompletableDeferred<Unit>()
        val judge = FakeJudge { _, _, _ ->
            gate.await()
            listOf(
                ArmedJudgeResult("work|changed|0", ArmedEventVerdict.NOT_BUSINESS),
                ArmedJudgeResult("work|ok|0", ArmedEventVerdict.BUSINESS),
                ArmedJudgeResult("not-in-batch", ArmedEventVerdict.NOT_BUSINESS),
            )
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val job = launch(Dispatchers.Default) { armed.runJudgement() }
        await("等模型呼叫") { judge.calls.size == 1 }
        val changedKey = calendar.eventsNow.first { it.eventId == "changed" }.storageString()
        assertEquals("我已勾的", armed.toggle(changedKey, true, clock.now))
        gate.complete(Unit)
        job.join()

        val done = page(armed)
        assertEquals(listOf("我已勾的", "模型說業務"), done.willRecord.map { it.title })
        assertEquals(listOf("模型漏回的"), done.attention.map { it.title })
        assertFalse(done.attention.single().checked)
        assertTrue(done.others.isEmpty(), "不在請求裡的 key 要忽略")
        assertTrue(vault.setting(ArmedStore.KEY_CHOICES).orEmpty().contains("work|missing|0") == false, "缺的 key 不寫入選擇")
    }

    @Test
    fun `判斷中按停用就丟掉結果，不再套用；重新啟用是新的一次`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val judge = FakeJudge { index, events, _ ->
            (if (index == 0) gate1 else gate2).await()
            events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val first = launch(Dispatchers.Default) { armed.runJudgement() }
        await("第一次呼叫") { judge.calls.size == 1 }
        armed.disable(clock.now)
        assertFalse(page(armed).enabled)
        gate1.complete(Unit)
        first.join()
        assertFalse(page(armed).enabled)
        assertTrue(vault.setting(ArmedStore.KEY_CHOICES).orEmpty().isEmpty(), "停用後回來的結果不可套用")
        assertNull(vault.setting(ArmedStore.KEY_JUDGED_DAY))

        assertTrue(armed.enable(clock.now))
        assertTrue(page(armed).judging)
        val second = launch(Dispatchers.Default) { armed.runJudgement() }
        await("第二次呼叫") { judge.calls.size == 2 }
        gate2.complete(Unit)
        second.join()
        assertEquals(listOf("晴禾"), page(armed).willRecord.map { it.title })
    }

    @Test
    fun `連按啟用停用再啟用同一時間只有一個判斷在途，舊結果一律丟掉`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        val gate1 = CompletableDeferred<Unit>()
        val gate2 = CompletableDeferred<Unit>()
        val judge = FakeJudge { index, events, _ ->
            if (index == 0) {
                gate1.await()
                events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.NOT_BUSINESS) }
            } else {
                gate2.await()
                events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) }
            }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val first = launch(Dispatchers.Default) { armed.runJudgement() }
        await("第一個在途") { judge.calls.size == 1 }
        armed.disable(clock.now)
        assertTrue(armed.enable(clock.now))
        val second = launch(Dispatchers.Default) { armed.runJudgement() }
        // 舊請求還卡著時，第二個不可同時送模型。
        delay(60)
        assertEquals(1, judge.calls.size, "同一時間只能有一個判斷在途")
        gate1.complete(Unit)
        await("舊結果丟掉、第二個才開始") { judge.calls.size == 2 }
        assertEquals(1, judge.maxActive.get())
        assertTrue(page(armed).judging, "第二個還在等模型")
        gate2.complete(Unit)
        first.join(); second.join()
        val done = page(armed)
        assertEquals(listOf("晴禾"), done.willRecord.map { it.title }, "套用新的業務結果，不是舊的不是")
        assertTrue(done.others.isEmpty())
    }

    @Test
    fun `判斷總時間到期限就當連不上，不無限等模型`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        val judge = FakeJudge { _, _, _ -> delay(5_000); error("不應等到模型回來") }
        val armed = ArmedRecordingCoordinator(vault, clock, { zone }, calendar, permissions, alarms, notifier, service, judge, judgementTimeoutMs = 120)
        assertTrue(armed.enable(clock.now))
        val started = System.nanoTime()
        armed.runJudgement()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue(elapsedMs < 1_500, "總期限到點就要回來：${elapsedMs}ms")
        assertTrue(page(armed).modelOffline)
        assertFalse(page(armed).judging)
        assertEquals(listOf("晴禾"), page(armed).attention.map { it.title })
    }

    @Test
    fun `模型連不上逾時額度用完或 500：重複行程照上次，其他放要你看一下不勾並顯示 B12`() = runBlocking {
        vault.putSetting(ArmedStore.KEY_SERIES, JSONObject().put("work|recOn", true).put("work|recOff", false).toString())
        calendar.eventsNow = listOf(
            event("recOn", "每週進度會議", "2026-12-18T15:00", "2026-12-18T15:30", recurring = true),
            event("recOff", "每週晨會", "2026-12-18T15:20", "2026-12-18T15:40", recurring = true),
            event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("ev2", "晚間聚餐", "2026-12-18T19:00", "2026-12-18T20:00"),
        )
        val failures = listOf<suspend (Int, List<ArmedJudgeEvent>, List<ArmedJudgeExample>) -> List<ArmedJudgeResult>?>(
            { _, _, _ -> null },
            { _, _, _ -> throw java.io.IOException("timeout") },
        )
        val key = ArmedStore.KEY_CHOICES
        failures.forEach { handler ->
            val armed = coordinator(FakeJudge(handler))
            assertTrue(armed.enable(clock.now))
            assertTrue(page(armed).judging)
            armed.runJudgement()
            val done = page(armed)
            assertFalse(done.judging)
            assertTrue(done.modelOffline, "模型失敗要在上方顯示一行")
            assertEquals(listOf("每週進度會議"), done.willRecord.map { it.title })
            assertEquals(listOf("每週晨會"), done.others.map { it.title })
            assertEquals(listOf("晴禾選品・五店擴點討論", "晚間聚餐"), done.attention.map { it.title })
            assertTrue(done.attention.none { it.checked })
            assertTrue(vault.setting(key).orEmpty().isEmpty(), "失敗不寫入單次或重複的假結果")
            armed.disable(clock.now)
        }
    }

    @Test
    fun `今天沒有要判斷的行程不呼叫雲端`() = runBlocking {
        calendar.eventsNow = emptyList()
        val judge = FakeJudge { _, _, _ -> error("不應呼叫") }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        assertFalse(armed.judgingNow())
        assertFalse(page(armed).judging)
        assertFalse(page(armed).modelOffline)
        armed.runJudgement()
        assertTrue(judge.calls.isEmpty())
        armed.disable(clock.now)

        vault.putSetting(ArmedStore.KEY_SERIES, JSONObject().put("work|rec", true).toString())
        calendar.eventsNow = listOf(event("rec", "每週例會", "2026-12-18T14:00", "2026-12-18T14:30", recurring = true))
        assertTrue(armed.enable(clock.now))
        assertFalse(armed.judgingNow())
        armed.runJudgement()
        assertTrue(judge.calls.isEmpty())
        assertEquals(listOf("每週例會"), page(armed).willRecord.map { it.title })
    }

    @Test
    fun `判斷期間行程被改或刪，結果只套用到送出時仍存在的同一場，不把刪除的加回來`() = runBlocking {
        calendar.eventsNow = listOf(
            event("modified", "原本標題", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("deleted", "會被刪", "2026-12-18T15:00", "2026-12-18T16:00"),
        )
        val gate = CompletableDeferred<Unit>()
        val judge = FakeJudge { _, events, _ ->
            gate.await()
            events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val job = launch(Dispatchers.Default) { armed.runJudgement() }
        await("等模型呼叫") { judge.calls.size == 1 }
        clockAt("2026-12-18T13:40")
        calendar.freshEvents = listOf(
            event("modified", "改過的標題", "2026-12-18T15:30", "2026-12-18T16:30"),
            event("new", "期間新增", "2026-12-18T17:00", "2026-12-18T18:00"),
        )
        gate.complete(Unit)
        job.join()

        val done = page(armed)
        assertEquals(listOf("改過的標題", "期間新增"), done.attention.map { it.title })
        assertTrue(done.willRecord.isEmpty(), "被改行程不能套舊結果")
        assertTrue(done.others.isEmpty())
        assertFalse(vault.setting(ArmedStore.KEY_CHOICES).orEmpty().contains("deleted"), "已刪行程不能寫回")
        assertEquals("2026-12-18", vault.setting(ArmedStore.KEY_JUDGED_DAY))
    }

    @Test
    fun `Tom 之後的勾選為準，當天不重判，隔天重新啟用要重新判斷並帶上他的例子`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"))
        var response = ArmedEventVerdict.BUSINESS
        val judge = FakeJudge { _, events, _ -> events.map { ArmedJudgeResult(it.occurrenceKey, response) } }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        armed.runJudgement()
        assertEquals(listOf("晴禾選品・五店擴點討論"), page(armed).willRecord.map { it.title })
        val key = calendar.eventsNow.single().storageString()
        assertEquals("晴禾選品・五店擴點討論", armed.toggle(key, false, clock.now))
        assertEquals(listOf("晴禾選品・五店擴點討論"), page(armed).others.map { it.title })

        armed.disable(clock.now)
        assertTrue(armed.enable(clock.now))
        assertFalse(armed.judgingNow(), "當天已判斷過，不再重判")
        armed.runJudgement()
        assertEquals(1, judge.calls.size)
        assertEquals(listOf("晴禾選品・五店擴點討論"), page(armed).others.map { it.title }, "模型的業務結果不可蓋掉 Tom 的取消")

        clockAt("2026-12-19T09:00")
        calendar.eventsNow = listOf(event("ev2", "泓宇科技・年度提案", "2026-12-19T10:00", "2026-12-19T11:00"))
        response = ArmedEventVerdict.BUSINESS
        assertTrue(armed.enable(clock.now))
        assertTrue(armed.judgingNow(), "隔天重新啟用要重新判斷")
        armed.runJudgement()
        assertEquals(2, judge.calls.size)
        assertEquals(
            listOf(ArmedJudgeExample("晴禾選品・五店擴點討論", false)),
            judge.calls.last().examples,
            "下一次請求帶上 Tom 上次改的選擇",
        )
        assertEquals(listOf("泓宇科技・年度提案"), page(armed).willRecord.map { it.title })
    }

    @Test
    fun `單次與重複行程的使用者選擇只留最近 20 筆例子，只有標題錄否與時間且最新在前`() = runBlocking {
        val events = (1..22).map { index ->
            event("ev$index", "行程$index", "2026-12-18T14:00", "2026-12-18T14:30", recurring = index % 2 == 0).copy(
                instanceStartMs = if (index % 2 == 0) taipei("2026-12-18T14:00") + index * 60_000L else 0L,
                startMs = taipei("2026-12-18T14:00") + index * 60_000L,
                endMs = taipei("2026-12-18T14:30") + index * 60_000L,
            )
        }
        calendar.eventsNow = events
        val judge = FakeJudge { _, _, _ -> emptyList() }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        events.forEachIndexed { index, ev ->
            armed.toggle(ev.storageString(), index % 2 == 0, clock.now + index)
        }
        val seriesSaved = JSONObject(vault.setting(ArmedStore.KEY_SERIES) ?: "{}")
        assertEquals(11, seriesSaved.keys().asSequence().count(), "重複行程的系列選擇也要記下來")
        val stored = JSONArray(vault.setting(ArmedStore.KEY_EXAMPLES))
        assertEquals(20, stored.length())
        assertEquals("行程22", stored.getJSONObject(0).getString("title"))
        assertEquals("行程3", stored.getJSONObject(19).getString("title"))
        assertFalse(stored.getJSONObject(0).getBoolean("record"))
        assertEquals(taipei("2026-12-18T13:35") + 21, stored.getJSONObject(0).getLong("atMs"))
        for (index in 0 until stored.length()) {
            val item = stored.getJSONObject(index)
            assertEquals(setOf("title", "record", "atMs"), item.keys().asSequence().toSet())
        }
        // 把今天標記成已判斷，隔天會重新送並附上最近 20 筆例子。
        vault.putSetting(ArmedStore.KEY_JUDGED_DAY, "2026-12-18")
        clockAt("2026-12-19T09:00")
        calendar.eventsNow = listOf(event("next", "下一天", "2026-12-19T10:00", "2026-12-19T11:00"))
        assertTrue(armed.enable(clock.now))
        armed.runJudgement()
        val sent = judge.calls.single().examples
        assertEquals(20, sent.size)
        assertEquals(ArmedJudgeExample("行程22", false), sent.first())
        assertEquals(ArmedJudgeExample("行程3", true), sent.last())
    }

    @Test
    fun `換帳號或登出時在途判斷作廢，結果不套用也不寫進別的帳號`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        val gate = CompletableDeferred<Unit>()
        val judge = FakeJudge { _, events, _ ->
            gate.await()
            events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val job = launch(Dispatchers.Default) { armed.runJudgement() }
        await("等模型呼叫") { judge.calls.size == 1 }
        armed.clearForAccountChange()
        gate.complete(Unit)
        job.join()
        assertTrue(vault.setting(ArmedStore.KEY_CHOICES).orEmpty().isEmpty())
        assertNull(vault.setting(ArmedStore.KEY_JUDGED_DAY))
        val otherVault = Vault(testDatabase(), clock, { zone })
        val other = ArmedRecordingCoordinator(otherVault, clock, { zone }, calendar, permissions, alarms, notifier, service, judge)
        assertFalse(other.page(clock.now).enabled)
        assertTrue(otherVault.setting(ArmedStore.KEY_CHOICES).orEmpty().isEmpty())
    }

    @Test
    fun `午夜待錄關閉，隔天重新啟用重新判斷`() = runBlocking {
        calendar.eventsNow = listOf(event("late", "晚間會議", "2026-12-18T23:30", "2026-12-18T23:50"))
        clockAt("2026-12-18T22:00")
        var calls = 0
        val judge = FakeJudge { _, events, _ -> calls++; events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) } }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        assertTrue(armed.judgingNow())
        armed.runJudgement()
        assertEquals(1, calls)
        clockAt("2026-12-19T00:00")
        assertFalse(page(armed).enabled)
        assertFalse(armed.active(clock.now))
        clockAt("2026-12-19T09:00")
        calendar.eventsNow = listOf(event("next", "隔天會議", "2026-12-19T10:00", "2026-12-19T11:00"))
        assertTrue(armed.enable(clock.now))
        assertTrue(armed.judgingNow())
        armed.runJudgement()
        assertEquals(2, calls)
        assertEquals(listOf("隔天會議"), page(armed).willRecord.map { it.title })
    }

    @Test
    fun `結果的選擇與當天已判斷在同一個交易寫入，失敗時全部回滾不留半套`() = runBlocking {
        val db = testDatabase(); val localVault = Vault(db, clock, { zone })
        db.executeSqlForTest("CREATE TRIGGER fail_judged_day BEFORE INSERT ON local_setting WHEN NEW.key = 'armed_judged_day_v1' BEGIN SELECT RAISE(ABORT, 'boom'); END")
        calendar.eventsNow = listOf(
            event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("ev2", "晚間聚餐", "2026-12-18T19:00", "2026-12-18T20:00"),
        )
        val judge = FakeJudge { _, events, _ ->
            events.mapIndexed { index, item -> ArmedJudgeResult(item.occurrenceKey, if (index == 0) ArmedEventVerdict.BUSINESS else ArmedEventVerdict.NOT_BUSINESS) }
        }
        val armed = ArmedRecordingCoordinator(localVault, clock, { zone }, calendar, permissions, alarms, notifier, service, judge)
        assertTrue(armed.enable(clock.now))
        armed.runJudgement()
        assertFalse(page(armed).judging)
        assertTrue(localVault.setting(ArmedStore.KEY_CHOICES).orEmpty().isEmpty(), "交易失敗不可留下半套選擇")
        assertNull(localVault.setting(ArmedStore.KEY_JUDGED_DAY))
        assertEquals(listOf("晴禾選品・五店擴點討論", "晚間聚餐"), page(armed).attention.map { it.title })
        db.executeSqlForTest("DROP TRIGGER fail_judged_day")
        armed.disable(clock.now)
        assertTrue(armed.enable(clock.now))
        armed.runJudgement()
        assertEquals("2026-12-18", localVault.setting(ArmedStore.KEY_JUDGED_DAY))
        assertEquals(listOf("晴禾選品・五店擴點討論"), page(armed).willRecord.map { it.title })
        assertEquals(listOf("晚間聚餐"), page(armed).others.map { it.title })
    }

    @Test
    fun `同系列兩場都送時各自套用自己的業務或不是，不互相蓋掉`() = runBlocking {
        calendar.eventsNow = listOf(
            event("series", "同系列第一場", "2026-12-18T14:00", "2026-12-18T14:30", recurring = true),
            event("series", "同系列第二場", "2026-12-18T15:00", "2026-12-18T15:30", recurring = true),
        )
        val judge = FakeJudge { _, events, _ ->
            events.mapIndexed { index, item ->
                ArmedJudgeResult(item.occurrenceKey, if (index == 0) ArmedEventVerdict.BUSINESS else ArmedEventVerdict.NOT_BUSINESS)
            }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        armed.runJudgement()
        val done = page(armed)
        assertEquals(listOf("同系列第一場"), done.willRecord.map { it.title })
        assertEquals(listOf("同系列第二場"), done.others.map { it.title })
        assertTrue(done.attention.isEmpty())
    }

    @Test
    fun `只送同系列 A，判斷期間新增同系列 B 不套 A 的結果也不跨日沿用`() = runBlocking {
        calendar.eventsNow = listOf(event("series", "原本那場", "2026-12-18T14:00", "2026-12-18T14:30", recurring = true))
        val gate = CompletableDeferred<Unit>()
        val judge = FakeJudge { _, events, _ ->
            gate.await()
            events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val job = launch(Dispatchers.Default) { armed.runJudgement() }
        await("等模型呼叫") { judge.calls.size == 1 }
        calendar.freshEvents = listOf(
            event("series", "原本那場", "2026-12-18T14:00", "2026-12-18T14:30", recurring = true),
            event("series", "中途新增的那場", "2026-12-18T16:00", "2026-12-18T16:30", recurring = true),
        )
        gate.complete(Unit)
        job.join()
        var done = page(armed)
        assertEquals(listOf("原本那場"), done.willRecord.map { it.title })
        assertEquals(listOf("中途新增的那場"), done.attention.map { it.title })
        assertTrue(done.others.isEmpty())

        clockAt("2026-12-19T09:00")
        calendar.eventsNow = listOf(event("series", "隔天那場", "2026-12-19T14:00", "2026-12-19T14:30", recurring = true))
        assertTrue(armed.enable(clock.now))
        assertTrue(armed.judgingNow(), "模型結果不可當成跨日的上一次選擇")
        armed.runJudgement()
        assertEquals(2, judge.calls.size)
        done = page(armed)
        assertEquals(listOf("隔天那場"), done.willRecord.map { it.title })
    }

    @Test
    fun `排隊等舊請求時取消行事曆勾選清空快照，不可再送出待判斷標題`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"))
        val gate = CompletableDeferred<Unit>()
        val judge = FakeJudge { index, events, _ ->
            if (index == 0) { gate.await(); emptyList() } else events.map { ArmedJudgeResult(it.occurrenceKey, ArmedEventVerdict.BUSINESS) }
        }
        val armed = coordinator(judge)
        assertTrue(armed.enable(clock.now))
        val first = launch(Dispatchers.Default) { armed.runJudgement() }
        await("第一個在途") { judge.calls.size == 1 }
        armed.disable(clock.now)
        assertTrue(armed.enable(clock.now))
        val second = launch(Dispatchers.Default) { armed.runJudgement() }
        // 第二個還在排隊等舊請求時，行事曆勾選被取消、快照清空。
        calendar.selectedNow = 0
        calendar.eventsNow = emptyList()
        gate.complete(Unit)
        first.join(); second.join()
        assertEquals(1, judge.calls.size, "清空快照後不可把 B 的標題送出")
        assertFalse(page(armed).enabled)
        assertEquals(ArmedBlocker.CALENDAR_SELECTION, page(armed).blocker)
    }

    private class FakeCalendar : ArmedCalendar {
        var allowedNow = true
        var selectedNow = 1
        var eventsNow: List<CalendarEvent> = emptyList()
        var freshEvents: List<CalendarEvent>? = null
        var rereadResult = true
        override fun allowed(): Boolean = allowedNow
        override fun selectedCount(): Int = selectedNow
        override fun events(): List<CalendarEvent> = eventsNow
        override fun calendarName(calendarId: String): String = "工作"
        override suspend fun rereadNow(): Boolean {
            if (!rereadResult) return false
            freshEvents?.let { eventsNow = it; freshEvents = null }
            return true
        }
    }
    private class FakePermissions : ArmedPermissions {
        var microphone = true; var notifications = true
        override fun microphone(): Boolean = microphone
        override fun notifications(): Boolean = notifications
    }
    private class FakeAlarms : ArmedAlarms {
        var lastScheduled: Long? = null; var cancelled = false
        override fun scheduleAt(epochMs: Long) { lastScheduled = epochMs; cancelled = false }
        override fun cancel() { cancelled = true }
    }
    private class FakeNotifier : ArmedNotifier {
        data class Unrecorded(val occurrenceKey: String, val title: String, val startClock: String, val reason: ArmedUnrecordedReason)
        data class Skipped(val occurrenceKey: String, val title: String, val startClock: String)
        val unrecorded = mutableListOf<Unrecorded>(); val skipped = mutableListOf<Skipped>()
        override fun skipped(occurrenceKey: String, title: String, startClock: String) { skipped += Skipped(occurrenceKey, title, startClock) }
        override fun unrecorded(occurrenceKey: String, title: String, startClock: String, reason: ArmedUnrecordedReason) { unrecorded += Unrecorded(occurrenceKey, title, startClock, reason) }
    }
    private class FakeService : ArmedService {
        var armCalls = 0; var leaveCalls = 0; var stopCalls = 0; var capturingNow = false; var startSucceeds = true
        val startedKeys = mutableListOf<String>(); val startedStopAt = mutableListOf<Long>()
        override fun armStandby(): Boolean { armCalls++; return true }
        override fun leaveStandby() { leaveCalls++ }
        override fun capturing(): Boolean = capturingNow
        override fun standbyActive(): Boolean = armCalls > 0 && leaveCalls == 0
        override fun startRecorder(meetingKey: String, autoStopAtMs: Long): Boolean {
            if (!startSucceeds) return false
            startedKeys += meetingKey; startedStopAt += autoStopAtMs; return true
        }
    }
}
