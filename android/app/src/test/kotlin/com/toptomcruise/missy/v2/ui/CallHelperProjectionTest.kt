package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.handoff.LastHandoffReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperProblem
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReport
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperState
import com.toptomcruise.missy.v2.data.handoff.RecorderSource
import com.toptomcruise.missy.v2.data.handoff.RecorderSourceKind
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #183 的純投影：每個狀態的一句話、下一步、待交接與來源只按真實回報；沒回報不寫 0 段或可用。 */
class CallHelperProjectionTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = at(2026, 12, 19, 14, 38)

    @Test
    fun `正在確認 只留卡內一個重查，交接與來源全部正在確認且沒有 0 段`() {
        val view = view(null, checking = true, last = LastHandoffReading.Stored(at(2026, 12, 19, 13, 40)))

        assertEquals(CallHelperKind.CHECKING, view.kind)
        assertEquals("正在確認", view.title)
        assertEquals("正在確認手機上的通話錄音助手，請稍等。", view.body)
        assertEquals(CallHelperActionKind.RECHECK, view.actionKind)
        assertEquals("重新確認", view.actionLabel)
        assertFalse(view.actionPrimary)
        assertFalse(view.topbarRecheck, "checking 不可再於頂欄長出第二個重查入口")
        assertEquals("正在確認", view.pendingLabel)
        assertEquals("正在確認", view.lastLabel, "checking 不從本機收據先露上次交接")
        assertEquals(listOf("電話", "LINE 通話", "雲端分機", "Google Meet"), view.sources.map { it.name })
        assertTrue(view.sources.all { it.value == "正在確認" })
        assertEquals("正在確認", view.summaryLabel)
        assertEquals(CallHelperTone.NORMAL, view.summaryTone)
        assertFalse(view.toString().contains("0\u00A0段"))
        assertFalse(view.toString().contains("可用"))
    }

    @Test
    fun `未安裝 唯一實心下載助手，交接與來源如實寫尚未開始與尚未安裝`() {
        val view = view(RecorderHelperReading.NotInstalled, last = LastHandoffReading.None)

        assertEquals(CallHelperKind.NOT_INSTALLED, view.kind)
        assertEquals("還沒安裝助手", view.title)
        assertEquals("安裝 Missy 通話錄音助手後，通話結束會自動交給 Missy。", view.body)
        assertEquals(CallHelperActionKind.DOWNLOAD_NOTICE, view.actionKind)
        assertEquals("下載助手", view.actionLabel)
        assertTrue(view.actionPrimary)
        assertTrue(view.topbarRecheck)
        assertEquals(CallHelperTone.NORMAL, view.tone)
        assertEquals("尚未開始", view.pendingLabel)
        assertEquals("還沒有交接", view.lastLabel)
        assertTrue(view.sources.all { it.value == "尚未安裝" })
        assertEquals("未安裝", view.summaryLabel)
        assertEquals(CallHelperTone.NORMAL, view.summaryTone)
    }

    @Test
    fun `需配對 開助手配對，來源一律配對後顯示不把全關當成未開啟`() {
        val report = report(
            RecorderHelperState.SETUP_INCOMPLETE,
            sources = sources(),
        )

        val view = view(RecorderHelperReading.Report(report), last = LastHandoffReading.None)

        assertEquals(CallHelperKind.SETUP_INCOMPLETE, view.kind)
        assertEquals("還沒完成配對", view.title)
        assertEquals("助手已安裝，還沒跟 Missy 配對。開啟助手輸入配對碼，完成後就會開始交接通話。", view.body)
        assertEquals(CallHelperActionKind.OPEN_PAIR, view.actionKind)
        assertEquals("開啟助手配對", view.actionLabel)
        assertTrue(view.actionPrimary)
        assertTrue(view.topbarRecheck)
        assertEquals("尚未開始", view.pendingLabel)
        assertEquals("還沒有交接", view.lastLabel)
        assertTrue(view.sources.all { it.value == "配對後顯示" && !it.enabled })
        assertEquals("需配對", view.summaryLabel)
        assertEquals(CallHelperTone.NORMAL, view.summaryTone)
    }

    @Test
    fun `要更新 警示底與更新助手，待交接與來源寫更新後顯示`() {
        val last = LastHandoffReading.Stored(at(2026, 12, 19, 13, 40))

        val view = view(RecorderHelperReading.UpdateRequired, last = last)

        assertEquals(CallHelperKind.UPDATE_REQUIRED, view.kind)
        assertEquals("要更新助手", view.title)
        assertEquals("助手版本太舊，沒辦法把通話交給 Missy。更新後就能繼續。", view.body)
        assertEquals(CallHelperActionKind.UPDATE_NOTICE, view.actionKind)
        assertEquals("更新助手", view.actionLabel)
        assertTrue(view.actionPrimary)
        assertEquals(CallHelperTone.WARN, view.tone)
        assertTrue(view.topbarRecheck)
        assertEquals("更新後顯示", view.pendingLabel)
        assertNull(view.pendingDetail)
        assertFalse(view.pendingWarn)
        assertEquals("今天 13:40", view.lastLabel)
        assertTrue(view.sources.all { it.value == "更新後顯示" && !it.enabled })
        assertEquals("要更新", view.summaryLabel)
        assertEquals(CallHelperTone.WARN, view.summaryTone)
    }

    @Test
    fun `要更新 沒有本帳號成功收據才寫還沒有交接`() {
        val view = view(RecorderHelperReading.UpdateRequired, last = LastHandoffReading.None)

        assertEquals("還沒有交接", view.lastLabel)
    }

    @Test
    fun `不可用回報 依實際原因顯示句子與真實交接來源資料`() {
        val report = report(
            RecorderHelperState.UNAVAILABLE,
            problem = RecorderHelperProblem.NOT_RESTORED_AFTER_BOOT,
            pending = 2,
            oldest = at(2026, 12, 19, 13, 34),
            sources = sources(RecorderSourceKind.PHONE),
        )

        val view = view(
            RecorderHelperReading.Report(report),
            last = LastHandoffReading.Stored(at(2026, 12, 19, 13, 20)),
        )

        assertEquals(CallHelperKind.UNAVAILABLE_REPORTED, view.kind)
        assertEquals("助手目前無法使用", view.title)
        assertEquals("手機重新開機後，助手還沒重新連上。開啟助手重新連線後再回來。", view.body)
        assertEquals(CallHelperActionKind.OPEN_REPAIR, view.actionKind)
        assertEquals("開啟助手修復", view.actionLabel)
        assertTrue(view.actionPrimary)
        assertEquals(CallHelperTone.WARN, view.tone)
        assertTrue(view.topbarRecheck)
        assertEquals("2 段", normalized(view.pendingLabel))
        assertEquals("最早 今天 13:34 · 助手恢復後會再補收", normalized(view.pendingDetail.orEmpty()))
        assertTrue(view.pendingWarn)
        assertEquals("今天 13:20", view.lastLabel)
        assertEquals(
            listOf("已開啟", "未開啟", "未開啟", "未開啟"),
            view.sources.map { it.value },
        )
        assertEquals(listOf(true, false, false, false), view.sources.map { it.enabled })
        assertEquals("不可用", view.summaryLabel)
        assertEquals(CallHelperTone.WARN, view.summaryTone)
    }

    @Test
    fun `不可用回報 各 problem 用各自的原因不混句`() {
        fun body(problem: RecorderHelperProblem?) =
            view(RecorderHelperReading.Report(report(RecorderHelperState.UNAVAILABLE, problem = problem))).body

        assertEquals("助手已停止。開啟助手重新連線後再回來。", body(RecorderHelperProblem.DAEMON_STOPPED))
        assertEquals("無線偵錯配對已失效。開啟助手重新配對後再回來。", body(RecorderHelperProblem.PAIRING_LOST))
        assertEquals("手機重新開機後，助手還沒重新連上。開啟助手重新連線後再回來。", body(RecorderHelperProblem.NOT_RESTORED_AFTER_BOOT))
        assertEquals("助手回報目前無法使用。開啟助手重新連線後再回來。", body(null))
    }

    @Test
    fun `讀取失敗與空回應 只可重查且不推測停止或重開機`() {
        val view = view(RecorderHelperReading.Unreadable, last = LastHandoffReading.Unreadable)

        assertEquals(CallHelperKind.UNAVAILABLE_READ_FAILURE, view.kind)
        assertEquals("助手目前無法使用", view.title)
        assertEquals("讀不到助手狀態，請重新確認。", view.body)
        assertEquals(CallHelperActionKind.RECHECK, view.actionKind)
        assertEquals("重新確認", view.actionLabel)
        assertTrue(view.actionPrimary)
        assertFalse(view.topbarRecheck, "卡內已有唯一重查，不重複入口")
        assertEquals(CallHelperTone.WARN, view.tone)
        assertEquals("讀不到", view.pendingLabel)
        assertEquals("讀不到上次交接", view.lastLabel)
        assertTrue(view.sources.all { it.value == "讀不到" })
        assertEquals("不可用", view.summaryLabel)
        assertEquals(CallHelperTone.WARN, view.summaryTone)
        val all = "${view.title} ${view.body} ${view.pendingLabel} ${view.lastLabel}"
        assertFalse(all.contains("停止"))
        assertFalse(all.contains("重開機"))
        assertFalse(all.contains("重新開機"))
    }

    @Test
    fun `簽章不符 寫無法確認來源且只可重查，不顯示可用也不給開啟`() {
        val view = view(RecorderHelperReading.Untrusted, last = LastHandoffReading.None)

        assertEquals(CallHelperKind.UNAVAILABLE_UNTRUSTED, view.kind)
        assertEquals("助手目前無法使用", view.title)
        assertEquals("無法確認助手來源，請確認安裝的是 V2 版錄音助手。", view.body)
        assertEquals(CallHelperActionKind.RECHECK, view.actionKind)
        assertEquals("重新確認", view.actionLabel)
        assertFalse(view.topbarRecheck)
        assertEquals(CallHelperTone.WARN, view.tone)
        assertEquals("無法確認", view.pendingLabel)
        assertEquals("還沒有交接", view.lastLabel)
        assertTrue(view.sources.all { it.value == "無法確認" })
        assertEquals("不可用", view.summaryLabel)
        assertEquals(CallHelperTone.WARN, view.summaryTone)
        assertFalse(view.actionLabel.contains("開啟"))
        assertFalse(view.title == "可用")
        assertFalse(view.body.contains("可用"))
    }

    @Test
    fun `可用 白底 done 勾、外框開啟助手，0 段只來自 READY 真實回報`() {
        val report = report(
            RecorderHelperState.READY,
            pending = 0,
            sources = sources(RecorderSourceKind.PHONE, RecorderSourceKind.LINE_CALL),
        )

        val view = view(
            RecorderHelperReading.Report(report),
            last = LastHandoffReading.Stored(at(2026, 12, 19, 14, 20)),
        )

        assertEquals(CallHelperKind.READY, view.kind)
        assertEquals("可用", view.title)
        assertEquals("通話結束後自動交給 Missy。", view.body)
        assertEquals(CallHelperActionKind.OPEN_APP, view.actionKind)
        assertEquals("開啟助手", view.actionLabel)
        assertFalse(view.actionPrimary, "READY 沿用 V0 的安靜外框膠囊")
        assertEquals(CallHelperTone.DONE, view.tone)
        assertTrue(view.topbarRecheck)
        assertEquals("0 段", normalized(view.pendingLabel))
        assertNull(view.pendingDetail)
        assertFalse(view.pendingWarn)
        assertEquals("今天 14:20", view.lastLabel)
        assertEquals(
            listOf("已開啟", "已開啟", "未開啟", "未開啟"),
            view.sources.map { it.value },
        )
        assertEquals(listOf(true, true, false, false), view.sources.map { it.enabled })
        assertEquals("可用", view.summaryLabel)
        assertEquals(CallHelperTone.DONE, view.summaryTone)
    }

    @Test
    fun `上次交接時間跨午夜與跨日按同一時區重算，讀不到時不假裝沒有`() {
        val justAfterMidnight = at(2026, 12, 20, 0, 5)
        val yesterday = CallHelperProjection.view(
            RecorderHelperReading.Report(report(RecorderHelperState.READY)),
            checking = false,
            last = LastHandoffReading.Stored(at(2026, 12, 19, 23, 40)),
            nowMs = justAfterMidnight,
            zone = zone,
        )
        val earlier = CallHelperProjection.view(
            RecorderHelperReading.Report(report(RecorderHelperState.READY)),
            checking = false,
            last = LastHandoffReading.Stored(at(2026, 12, 17, 9, 0)),
            nowMs = justAfterMidnight,
            zone = zone,
        )

        assertEquals("昨天 23:40", yesterday.lastLabel)
        assertEquals("12月17日（四） 09:00", earlier.lastLabel)
    }

    private fun view(
        reading: RecorderHelperReading?,
        checking: Boolean = false,
        last: LastHandoffReading = LastHandoffReading.None,
    ): CallHelperView = CallHelperProjection.view(reading, checking, last, now, zone)

    private fun report(
        state: RecorderHelperState,
        problem: RecorderHelperProblem? = null,
        pending: Int = 0,
        oldest: Long? = null,
        sources: List<RecorderSource> = sources(),
    ) = RecorderHelperReport(state, problem, pending, oldest, sources)

    private fun sources(vararg enabled: RecorderSourceKind): List<RecorderSource> =
        RecorderSourceKind.entries.map { RecorderSource(it, it in enabled) }

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun normalized(text: String): String = text.replace('\u00A0', ' ').replace("\u2060", "")
}
