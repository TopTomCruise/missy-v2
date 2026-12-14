package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.time.Instant
import java.time.ZoneId

/**
 * 首頁多場草稿的隨機序列 Oracle：真 Vault（記憶體 SQLite）＋假時鐘，
 * 每一步都把資料庫投影成首頁，和一份刻意寫得笨的參考模型逐張比對。
 * 隨機交錯：錄音、停止、處理完成、處理失敗、草稿到達、看過、答待查、決定待辦、稍後、復原、時間前進。
 *
 * 永遠成立的兩件事：
 * 1. 沒在錄音時，首頁的錄音槽一定是「可以開始錄音」。
 * 2. 每一份草稿在首頁剛好出現一次（待處理／稍後／已處理其中之一）。
 */
class HomeDraftFeedOraclePropertyTest {
    private val zone = ZoneId.systemDefault()

    @Property(tries = 40)
    fun `random home sequence matches the reference model`(
        @ForAll @Size(min = 8, max = 40) ops: List<@IntRange(min = 0, max = 13) Int>,
    ) {
        val clock = FixedClock(1_766_000_000_000L)
        val vault: Vault = testVault(clock)
        val reference = Reference(clock.now)
        val harness = Harness(vault, clock, reference)
        var executed = 0

        // 先放三份草稿（一份是更早的），後面的隨機操作才不會大多空轉。
        harness.seedDraft(daysAgo = 0, read = false)
        harness.seedDraft(daysAgo = 1, read = false)
        harness.seedDraft(daysAgo = 2, read = true)
        assertMatches(harness.project(), reference)

        ops.forEachIndexed { step, op ->
            if (harness.apply(op, step)) executed++
            assertMatches(harness.project(), reference)
            val slot = HomeRecordingRules.slot(
                signedIn = true,
                microphoneDenied = false,
                recording = reference.open != null,
                interrupted = false,
            )
            if (reference.open == null) {
                assertTrue(HomeRecordingRules.canStart(slot), "沒在錄音時應該可以開始錄音：$slot")
            } else {
                assertEquals(HomeRecordingSlot.Recording, slot)
            }
            val projected = harness.project()
            assertEquals(
                projected.drafts.map { it.draftId }.toSet(),
                projected.buckets.allDraftIds.toSet(),
                "每份草稿只能出現在首頁一次：${projected.buckets.allDraftIds}",
            )
            assertEquals(projected.drafts.size, projected.buckets.allDraftIds.size)
            val rawIds = vault.allDrafts().map { it.draft_id }.toSet()
            assertEquals(
                reference.drafts.map { it.draftId }.toSet(),
                rawIds,
                "讀不出來的草稿只能跳過投影，原始資料不能刪",
            )
            assertEquals(
                rawIds - reference.broken,
                projected.drafts.map { it.draftId }.toSet(),
                "壞一份只影響那一份；其他草稿一份都不能少",
            )
        }
        // 13 是「把壞掉的那份修回來」：沒有壞掉的就一定是空轉，不列入比例。
        val workable = ops.count { it != 13 }
        assertTrue(
            executed * 2 >= workable,
            "隨機操作大多被略過（executed=$executed / ${ops.size}，可執行 $workable）：$ops",
        )
        println("home-stack oracle steps executed=$executed / ${ops.size}")
    }

    private fun assertMatches(projected: Project, reference: Reference) {
        val referenceRead = reference.drafts.associate { it.draftId to it.read }
        projected.drafts.forEach { draft ->
            assertEquals(referenceRead[draft.draftId], draft.read, "${draft.draftId} 的本機已讀不能被補拉洗掉")
        }
        assertEquals(reference.activeIds(), projected.buckets.active.map { it.draftId }, "待處理")
        assertEquals(reference.snoozedIds(projected.nowMs), projected.buckets.snoozed.map { it.draftId }, "稍後")
        assertEquals(reference.handledTodayIds(projected.nowMs, zone), projected.buckets.handledToday.map { it.draftId }, "今天收據")
        assertEquals(reference.handledEarlierIds(projected.nowMs, zone), projected.buckets.handledEarlier.map { it.draftId }, "更早收據")
    }

    private data class Project(
        val drafts: List<HomeDraft>,
        val buckets: HomeDraftBuckets,
        val nowMs: Long,
    )

    private class Reference(private var nowMs: Long) {
        data class RefSession(val recordingId: String, val startedAt: Long, var draftId: String? = null)
        data class RefDraft(
            val draftId: String,
            val recordingId: String,
            val startedAt: Long,
            var read: Boolean = false,
            var pendingOpen: Int = 1,
            var todoOpen: Int = 1,
            var snoozedUntilMs: Long? = null,
        )

        val drafts = mutableListOf<RefDraft>()
        /** 目前讀不出來、首頁應跳過但原始 row 還在的草稿。 */
        val broken = mutableSetOf<String>()
        val ended = mutableListOf<RefSession>()
        var open: RefSession? = null
        private var counter = 0

        fun nextId(prefix: String) = "${prefix}_${counter++}"

        fun advance(ms: Long) {
            nowMs += ms
        }

        fun start(recordingId: String) {
            open = RefSession(recordingId, nowMs)
        }

        fun stop() {
            val session = open ?: return
            ended += session
            open = null
        }

        fun addDraft(draftId: String, recordingId: String, startedAt: Long) {
            drafts += RefDraft(draftId, recordingId, startedAt)
        }

        fun latestEndedWithoutDraft(): RefSession? = ended.lastOrNull { it.draftId == null }

        fun attachDraft(session: RefSession, draftId: String) {
            session.draftId = draftId
            addDraft(draftId, session.recordingId, session.startedAt)
        }

        fun handled(d: RefDraft): Boolean = d.read && d.pendingOpen == 0 && d.todoOpen == 0

        private fun sorted() = drafts
            .filter { it.draftId !in broken }
            .sortedWith(compareByDescending<RefDraft> { it.startedAt }.thenByDescending { it.draftId })

        fun activeIds(): List<String> =
            sorted().filter { !handled(it) && !(it.snoozedUntilMs != null && it.snoozedUntilMs!! > nowMs) }
                .map { it.draftId }

        fun snoozedIds(now: Long): List<String> =
            sorted().filter { !handled(it) && it.snoozedUntilMs != null && it.snoozedUntilMs!! > now }.map { it.draftId }

        fun handledTodayIds(now: Long, zone: ZoneId): List<String> = handledOn(now, zone, today = true)

        fun handledEarlierIds(now: Long, zone: ZoneId): List<String> = handledOn(now, zone, today = false)

        private fun handledOn(now: Long, zone: ZoneId, today: Boolean): List<String> {
            val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            return sorted().filter {
                handled(it) && (Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == day) == today
            }.map { it.draftId }
        }
    }

    private class Harness(private val vault: Vault, private val clock: FixedClock, private val reference: Reference) {
        private var sessions = 0
        private val brokenBackups = mutableMapOf<String, Draft>()

        fun project(): Project {
            val sessionRows = vault.allSessions()
            val settings = vault.settings()
            val drafts = vault.allDrafts().mapNotNull { row ->
                // 與首頁一樣：一份草稿的壞資料只跳過那一份，其他照常投影。
                runCatching {
                    val draft = Draft.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
                    val startedAt = sessionRows.firstOrNull { it.recording_id == draft.recordingId }?.started_at ?: 0
                    val pending = vault.pending(draft.draftId)
                    HomeDraft(
                        draftId = draft.draftId,
                        recordingId = draft.recordingId,
                        startedAtMs = startedAt,
                        conclusion = draft.summary.conclusion,
                        pendingOpen = pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN },
                        todoOpen = vault.todos(draft.draftId).count { it.state == TodoState.TODO_STATE_SUGGESTED },
                        letterCount = vault.letters(draft.draftId).size,
                        read = row.read_at != null,
                        snoozedUntilMs = HomeDraftRules.wakeAtMs(settings, draft.draftId),
                    )
                }.getOrNull()
            }
            return Project(
                drafts = drafts,
                buckets = HomeDraftRules.buckets(drafts, clock.nowMs()),
                nowMs = clock.nowMs(),
            )
        }

        fun seedDraft(daysAgo: Long, read: Boolean) {
            val startedAt = clock.nowMs() - daysAgo * 24 * 60 * 60_000 - (sessions + 1) * 1_000
            val recordingId = "rec_seed_${sessions++}"
            saveSession(recordingId, startedAt, endedAt = startedAt + 60_000)
            val draftId = reference.nextId("draft_seed")
            saveDraft(draftId, recordingId)
            reference.addDraft(draftId, recordingId, startedAt)
            if (read) {
                vault.markDraftRead(draftId, Instant.ofEpochMilli(clock.nowMs()).toString())
                reference.drafts.last().read = true
            }
        }

        fun apply(op: Int, step: Int): Boolean = when (op) {
            0 -> {
                if (reference.open != null) {
                    vault.finishSession(
                        recordingId = reference.open!!.recordingId,
                        endedAt = clock.nowMs(),
                        durationMs = 60_000,
                        segmentCount = 1,
                        interruptedAt = null,
                    )
                    reference.stop()
                }
                val recordingId = "rec_live_${sessions++}"
                saveSession(recordingId, clock.nowMs(), endedAt = null)
                reference.start(recordingId)
                true
            }
            1 -> {
                if (reference.open == null) {
                    val recordingId = "rec_live_${sessions++}"
                    saveSession(recordingId, clock.nowMs(), endedAt = null)
                    reference.start(recordingId)
                }
                vault.finishSession(
                    recordingId = reference.open!!.recordingId,
                    endedAt = clock.nowMs(),
                    durationMs = 60_000,
                    segmentCount = 1,
                    interruptedAt = null,
                )
                reference.stop()
                true
            }
            2 -> {
                val session = reference.latestEndedWithoutDraft()
                if (session == null) {
                    arriveDraft()
                } else {
                    val draftId = reference.nextId("draft")
                    saveDraft(draftId, session.recordingId)
                    reference.attachDraft(session, draftId)
                }
                true
            }
            3 -> {
                val session = reference.latestEndedWithoutDraft() ?: endedSession()
                vault.putProcessing(session.recordingId, "FAILED", "摘要還沒整理出來")
                true
            }
            4 -> {
                val draft = reference.drafts.firstOrNull { !it.read && it.draftId !in reference.broken } ?: arriveDraft()
                vault.markDraftRead(draft.draftId, Instant.ofEpochMilli(clock.nowMs()).toString())
                draft.read = true
                true
            }
            5 -> {
                val draft = reference.drafts.firstOrNull {
                    it.pendingOpen > 0 && it.draftId !in reference.broken
                } ?: arriveDraft()
                val card = vault.pendingCard("q_${draft.draftId}")!!
                vault.updatePending(
                    card.withStatus(PendingStatus.PENDING_STATUS_ANSWERED).withRevision(2).withAnswer("你補的"),
                )
                draft.pendingOpen = 0
                true
            }
            6 -> {
                val draft = reference.drafts.firstOrNull {
                    it.todoOpen > 0 && it.draftId !in reference.broken
                } ?: arriveDraft()
                val todo = vault.todo("t_${draft.draftId}") ?: error("剛建立的待辦不見了")
                vault.saveTodo(todo.toBuilder().setState(TodoState.TODO_STATE_ADDED).build())
                draft.todoOpen = 0
                true
            }
            7 -> {
                val draft = reference.drafts.firstOrNull {
                    it.draftId !in reference.broken &&
                        !reference.handled(it) && (it.snoozedUntilMs == null || it.snoozedUntilMs!! <= clock.nowMs())
                } ?: arriveDraft()
                val wakeAt = HomeDraftRules.snoozeUntilMs(clock.nowMs())
                vault.setSetting(HomeDraftRules.snoozeKey(draft.draftId), wakeAt.toString())
                draft.snoozedUntilMs = wakeAt
                true
            }
            8 -> {
                val draft = reference.drafts.firstOrNull {
                    it.snoozedUntilMs != null && it.draftId !in reference.broken
                } ?: run {
                    val fresh = arriveDraft()
                    val wakeAt = HomeDraftRules.snoozeUntilMs(clock.nowMs())
                    vault.setSetting(HomeDraftRules.snoozeKey(fresh.draftId), wakeAt.toString())
                    fresh.snoozedUntilMs = wakeAt
                    fresh
                }
                vault.clearSetting(HomeDraftRules.snoozeKey(draft.draftId))
                draft.snoozedUntilMs = null
                true
            }
            9 -> {
                val advance = ((step % 6) + 1) * 60L * 60_000
                clock.now += advance
                reference.advance(advance)
                true
            }
            10 -> {
                // 沒有錄音時，另一場處理完、草稿自己到達。
                arriveDraft()
                true
            }
            11 -> {
                // 補拉同一份草稿（雲端 payload 沒有 readAt）：本機已看過必須保留。
                // 只挑待查／待辦都還没動過的草稿，避免用子表較舊的 payload 蓋掉後續決定。
                val draft = reference.drafts.firstOrNull {
                    it.draftId !in reference.broken && it.read && it.pendingOpen == 1 && it.todoOpen == 1
                }
                if (draft == null) {
                    false
                } else {
                    vault.saveDraft(vault.draft(draft.draftId).toBuilder().clearReadAt().build())
                    true
                }
            }
            12 -> {
                // 某份草稿本身的 payload 壞掉：首頁只跳過那一份，原始 row 留著。
                val draft = reference.drafts.firstOrNull {
                    it.draftId !in reference.broken && it.pendingOpen == 1 && it.todoOpen == 1
                }
                if (draft == null) {
                    false
                } else {
                    brokenBackups[draft.draftId] = vault.draft(draft.draftId)
                    corruptDraftPayload(draft.draftId)
                    reference.broken += draft.draftId
                    true
                }
            }
            else -> {
                // 修好或重新同步後，那一份要自己回到首頁。
                val draftId = reference.broken.firstOrNull()
                val backup = draftId?.let(brokenBackups::remove)
                if (draftId == null || backup == null) {
                    false
                } else {
                    vault.saveDraft(backup)
                    reference.broken -= draftId
                    true
                }
            }
        }

        private fun endedSession(): Reference.RefSession {
            val startedAt = clock.nowMs() - 30 * 60_000 - (sessions + 1) * 1_000
            val recordingId = "rec_ended_${sessions++}"
            saveSession(recordingId, startedAt, endedAt = clock.nowMs())
            val session = Reference.RefSession(recordingId, startedAt)
            reference.ended += session
            return session
        }

        private fun arriveDraft(): Reference.RefDraft {
            val startedAt = clock.nowMs() - 2 * 60 * 60_000 - (sessions + 1) * 1_000
            val recordingId = "rec_arrive_${sessions++}"
            saveSession(recordingId, startedAt, endedAt = clock.nowMs())
            val draftId = reference.nextId("draft_arrive")
            saveDraft(draftId, recordingId)
            reference.addDraft(draftId, recordingId, startedAt)
            return reference.drafts.last()
        }

        private fun saveSession(recordingId: String, startedAt: Long, endedAt: Long?) {
            vault.saveSession(
                Recording_session(
                    recording_id = recordingId,
                    workspace_id = "ws_test",
                    device_id = "device_test",
                    meeting_id = "",
                    brand_id = "",
                    started_at = startedAt,
                    ended_at = endedAt,
                    duration_ms = endedAt?.minus(startedAt) ?: 0,
                    segment_count = 1,
                    consent_version = 3,
                    audio_expires_at = startedAt + 7L * 24 * 60 * 60_000,
                    transcript_expires_at = startedAt + 30L * 24 * 60 * 60_000,
                    interrupted_at = null,
                ),
            )
        }

        /** 把整份草稿的 payload 換成讀不出來的內容；row 還在，首頁只跳過這一張。 */
        private fun corruptDraftPayload(draftId: String) {
            val row = vault.draftRow(draftId) ?: return
            vault.queries.insertDraft(
                draft_id = row.draft_id,
                workspace_id = row.workspace_id,
                recording_id = row.recording_id,
                revision = row.revision,
                state = row.state,
                read_at = row.read_at,
                summary_json = row.summary_json,
                framework_json = row.framework_json,
                evidence_json = row.evidence_json,
                transcript_meta_json = row.transcript_meta_json,
                items_json = row.items_json,
                brand_facts_json = row.brand_facts_json,
                payload_json = "{",
                fetched_at = row.fetched_at,
            )
        }

        private fun saveDraft(draftId: String, recordingId: String) {            val pending = pendingQuestion {
                pendingId = "q_$draftId"
                this.draftId = draftId
                workspaceId = "ws_test"
                questionKey = "budget"
                status = PendingStatus.PENDING_STATUS_OPEN
                revision = 1
                reason = "原話沒有提到"
            }
            val todo = todoCard {
                todoId = "t_$draftId"
                this.draftId = draftId
                workspaceId = "ws_test"
                text = "整理欄位對照表"
                state = TodoState.TODO_STATE_SUGGESTED
                revision = 1
            }
            vault.saveDraft(
                Draft.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setDraftId(draftId)
                    .setRecordingId(recordingId)
                    .setRevision(1)
                    .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "結論 $draftId" })
                    .addPending(pending)
                    .addTodos(todo)
                    .build(),
            )
        }
    }
}
