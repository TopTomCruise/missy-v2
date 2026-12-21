package com.toptomcruise.missy.v2.data.armed

import com.toptomcruise.missy.v2.CalendarEventJudgementEvent
import com.toptomcruise.missy.v2.CalendarEventJudgementExample
import com.toptomcruise.missy.v2.CalendarEventJudgementRequest
import com.toptomcruise.missy.v2.CalendarEventVerdict
import com.toptomcruise.missy.v2.data.net.CloudApi
import kotlinx.coroutines.CancellationException

/** 正式路徑：把待錄判斷批次轉成契約請求送雲端；任何失敗、逾時或壞回應都回 null（照模型連不上處理）。 */
class CloudArmedEventJudge(private val api: CloudApi) : ArmedEventJudge {
    override suspend fun judge(events: List<ArmedJudgeEvent>, examples: List<ArmedJudgeExample>): List<ArmedJudgeResult>? {
        val request = CalendarEventJudgementRequest.newBuilder().apply {
            events.forEach { event ->
                addEvents(
                    CalendarEventJudgementEvent.newBuilder()
                        .setOccurrenceKey(event.occurrenceKey)
                        .setTitle(event.title)
                        .setStartMs(event.startMs)
                        .setEndMs(event.endMs)
                        .build(),
                )
            }
            examples.forEach { example ->
                addExamples(
                    CalendarEventJudgementExample.newBuilder()
                        .setTitle(example.title)
                        .setRecord(example.record)
                        .build(),
                )
            }
        }.build()
        return try {
            api.judgeCalendarEvents(request).resultsList.map { result ->
                val verdict = when (result.verdict) {
                    CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS -> ArmedEventVerdict.BUSINESS
                    CalendarEventVerdict.CALENDAR_EVENT_VERDICT_NOT_BUSINESS -> ArmedEventVerdict.NOT_BUSINESS
                    else -> ArmedEventVerdict.UNCERTAIN
                }
                ArmedJudgeResult(result.occurrenceKey, verdict)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
}
