package com.toptomcruise.missy.v2.data.handoff

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.HANDOFF_ID
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OCCURRED
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OTHER_WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import java.io.File
import java.io.RandomAccessFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 助手交接落地（票 #181）：本機多一場已結束的錄音、各段排進上傳；
 * 同一份重送不多第二場；壞掉或中斷的那一份不留半份，其他場次照常。
 */
class CallHandoffStoreTest {
    private val clock = FixedClock(OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("handoff-")
    private val vault = Vault(testDatabase(), clock)
    private val ownership = HandoffFixtures.Ownership()

    @Test
    fun `S-148 沒有行事曆事件仍建立一場錄音且不是會議`() {
        val stored = stored(store().accept(handoff(), open()))

        assertFalse(stored.duplicate)
        val session = vault.session(stored.recordingId)!!
        assertEquals("", session.meeting_id, "沒有對到行事曆就沒有 meeting，但仍是一場可整理的錄音")
        assertEquals("", session.brand_id, "這一場的來源是 #184 的範圍，這次不猜品牌")
        assertEquals(OCCURRED, session.started_at, "場次時間是通話發生時間，不是交接時間")
        assertEquals(2_000L, session.duration_ms)
        assertEquals(2L, session.segment_count)
        assertTrue(session.ended_at != null, "交接進來就是已結束的場次，首頁才排得上處理")
        val segments = vault.segments(stored.recordingId)
        assertEquals(listOf(0L, 1L), segments.map { it.idx })
        assertEquals(
            listOf(ProcessingCoordinator.PHASE_LOCAL, ProcessingCoordinator.PHASE_LOCAL),
            segments.map { it.state },
            "兩段都要排進既有分段上傳",
        )
        assertEquals(listOf(0L, 1_000L), segments.map { it.start_ms })
        assertEquals(listOf(1_000L, 2_000L), segments.map { it.end_ms })
        segments.forEach { segment ->
            assertTrue(File(segment.file_path).isFile, "段檔要在本機沙盒：${segment.file_path}")
            assertTrue(segment.local_digest.startsWith("sha256:"), "上了上傳要比對的指紋")
        }
        assertEquals(CallHandoffStore.STATUS_STORED, vault.handoffReceipt(HANDOFF_ID)!!.status)
    }

    @Test
    fun `S-159 同一份交接重送只建立一場錄音`() {
        val first = stored(store().accept(handoff(), open()))
        val second = stored(store().accept(handoff(), open()))

        assertTrue(second.duplicate, "第二份是重送，不是新的一場")
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, vault.allSessions().count { it.recording_id == first.recordingId })
        assertEquals(2, vault.segments(first.recordingId).size, "重送不覆蓋掉第一份的各段")
    }

    @Test
    fun `換一個 Vault 連線後重送仍是同一場`() {
        // 真的資料庫檔：App 重開是新的連線，不是記憶體裡的同一個 Vault。
        val directory = TestDatabaseDirs.newDir("handoff-db-")
        val file = File(directory, "vault.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        try {
            val firstVault = Vault(MissyDatabase(driver), clock)
            val first = stored(
                CallHandoffStore(firstVault, filesDir, clock, WORKSPACE, "dev", 1, ownership).accept(handoff(), open()),
            )
            val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
            try {
                val reopened = Vault(MissyDatabase(reopenedDriver), clock)
                val again = stored(
                    CallHandoffStore(reopened, filesDir, clock, WORKSPACE, "dev", 1, ownership).accept(handoff(), open()),
                )
                assertTrue(again.duplicate)
                assertEquals(first.recordingId, again.recordingId)
                assertEquals(1, reopened.allSessions().count { it.recording_id == first.recordingId })
            } finally {
                reopenedDriver.close()
            }
        } finally {
            driver.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun `壞 WAV 不留半份錄音且其他場次照常`() {
        vault.saveSession(otherSession("rec_other", startedAt = OCCURRED - 3_600_000))
        val recordingId = HandoffProtocol.recordingIdFor(HANDOFF_ID)

        val result = store().accept(handoff(), open(wavBytes(valid = false)))

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_BAD_AUDIO), result)
        assertNull(vault.session(recordingId))
        assertTrue(vault.segments(recordingId).isEmpty())
        assertFalse(handoffDir(WORKSPACE, recordingId).exists(), "不留半份檔")
        assertTrue(vault.session("rec_other") != null, "其他場次照常")
        assertEquals(
            CallHandoffStore.REASON_BAD_AUDIO,
            vault.handoffReceipt(HANDOFF_ID)!!.reason,
            "拒收要留下可查的原因",
        )
    }

    @Test
    fun `壞 WAV 之後同一份重送還是同一個可查的原因`() {
        store().accept(handoff(), open(wavBytes(valid = false)))

        val again = store().accept(handoff(), open())

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_BAD_AUDIO), again, "不重試壞掉的那一份")
    }

    @Test
    fun `retryAfterReadRestored 暫時讀不到的那一份恢復後同一 ID 仍收得下`() {
        val recordingId = HandoffProtocol.recordingIdFor(HANDOFF_ID)

        val first = store().accept(handoff()) { null }

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_STORAGE_FAILED), first)
        assertNull(vault.session(recordingId))
        assertFalse(handoffDir(WORKSPACE, recordingId).exists(), "不留半份檔")
        assertNull(vault.handoffReceipt(HANDOFF_ID), "暫時失敗不是永久拒收，不能留下會擋住重送的收據")

        // 權限補回來（或空間空出來）後，新的 Store、同一份交接、同一個 ID 要真的收下。
        val retry = stored(store().accept(handoff(), open()))

        assertFalse(retry.duplicate)
        assertEquals(2, vault.segments(retry.recordingId).size)
        assertEquals(CallHandoffStore.STATUS_STORED, vault.handoffReceipt(HANDOFF_ID)!!.status)
    }

    @Test
    fun `truncatedHelperMustNotDeleteOriginal 被截斷的長通話整份拒收並留下超限原因`() {
        // 小 app 的 HandoffAudio 只留 24 段，但 payload 保留整個通話時長並設 complete=false。
        val truncated = handoff(
            segments = HandoffProtocol.MAX_SEGMENTS,
            complete = false,
            durationMs = 14_401_000,
            segmentMs = HandoffProtocol.MAX_SEGMENT_MS,
        )

        val result = store().accept(truncated, open())

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_TOO_MANY_SEGMENTS), result)
        assertEquals(
            HandoffProtocol.STATUS_REJECTED to CallHandoffStore.REASON_TOO_MANY_SEGMENTS,
            HandoffAck.of(result),
            "助手只刪 STORED 的那一份，回 REJECTED 它才會留著唯一的完整原檔",
        )
        assertEquals(
            CallHandoffStore.REASON_TOO_MANY_SEGMENTS,
            vault.handoffReceipt(HANDOFF_ID)!!.reason,
            "永久拒收要留下可查的原因",
        )
        assertTrue(vault.allSessions().isEmpty(), "被截斷的不能當成完整的一場")
        assertFalse(handoffDir(WORKSPACE, HandoffProtocol.recordingIdFor(HANDOFF_ID)).exists())
    }

    @Test
    fun `replayAfterAccountChange 兩個帳號共用 filesDir 也不會覆寫或刪掉別人的檔案`() {
        val otherVault = Vault(testDatabase(), clock)
        val mine = stored(store().accept(handoff(), open()))
        val mineFiles = vault.segments(mine.recordingId).map { File(it.file_path) }
        val before = mineFiles.associate { it.absolutePath to it.readBytes().toList() }
        assertTrue(before.isNotEmpty())

        // 乙的金庫與甲的檔案在同一個 filesDir：重送同一份不能替乙建場、也不能動甲的音檔。
        val result = CallHandoffStore(otherVault, filesDir, clock, OTHER_WORKSPACE, "dev_other", 1, ownership)
            .accept(handoff(), open())

        assertEquals(CallHandoffResult.OtherAccount, result)
        assertTrue(otherVault.allSessions().isEmpty(), "乙不能因為重送多一場")
        assertEquals(
            before,
            mineFiles.associate { it.absolutePath to it.readBytes().toList() },
            "甲的音檔不能被乙覆寫或刪掉",
        )
        assertFalse(handoffDir(OTHER_WORKSPACE, mine.recordingId).exists(), "乙沒有任何自己的目錄")
    }

    @Test
    fun `第二十五段的入口走到 Store 留下 TOO_MANY_SEGMENTS 收據`() {
        val payload = HandoffFixtures.payload(segments = HandoffProtocol.MAX_SEGMENTS + 1)

        val step = HandoffIntake.of(payload)

        assertTrue(step is HandoffIntake.Step.Oversized, "解析層就要告訴接收器這是超限，不是一般壞 payload：$step")
        val result = store().rejectOversized((step as HandoffIntake.Step.Oversized).handoffId)

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_TOO_MANY_SEGMENTS), result)
        val receipt = vault.handoffReceipt(HANDOFF_ID)!!
        assertEquals(CallHandoffStore.STATUS_REJECTED, receipt.status)
        assertEquals(CallHandoffStore.REASON_TOO_MANY_SEGMENTS, receipt.reason)
        assertTrue(vault.allSessions().isEmpty())
    }

    @Test
    fun `超過協定上限的交接整份拒收並留下原因`() {
        val tooMany = Handoff(
            handoffId = HANDOFF_ID,
            kind = HandoffKind.AUDIO,
            sourceKind = HandoffSource.PHONE_INCOMING,
            occurredAtMs = OCCURRED,
            durationMs = 1_000,
            complete = true,
            segments = (1..HandoffProtocol.MAX_SEGMENTS + 1).map {
                HandoffSegment(it, HandoffFixtures.segmentUri(HANDOFF_ID, it), 1_000)
            },
        )

        val result = store().accept(tooMany, open())

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_TOO_MANY_SEGMENTS), result)
        assertEquals(CallHandoffStore.REASON_TOO_MANY_SEGMENTS, vault.handoffReceipt(HANDOFF_ID)!!.reason)
        assertTrue(vault.allSessions().isEmpty())
    }

    @Test
    fun `沒有音訊的交接不建立空場次`() {
        val metadataOnly = handoff(kind = HandoffKind.METADATA_ONLY, source = HandoffSource.LINE_CALL, segments = 0)

        val result = store().accept(metadataOnly, open())

        assertEquals(CallHandoffResult.NoAudio, result)
        assertTrue(vault.allSessions().isEmpty())
        assertNull(vault.handoffReceipt(HANDOFF_ID), "沒有收下任何東西，不必留收據")
    }

    @Test
    fun `本機檔名只有場次識別與段號，不含電話或姓名`() {
        val stored = stored(store().accept(handoff(), open()))

        val directory = handoffDir(WORKSPACE, stored.recordingId)
        val names = directory.listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(listOf("00000.wav", "00001.wav"), names)
        assertTrue(names.none { it.contains("886") || it.contains("王") }, "檔名不能含電話或姓名：$names")
        val session = vault.session(stored.recordingId)!!
        assertTrue(session.recording_id.matches(Regex("""rec_[0-9a-f]{30}""")))
    }

    @Test
    fun `異常帳號值只在 recordings 底下寫自己的檔且不碰正常帳號`() {
        val normal = stored(store().accept(handoff(), open()))
        val normalFiles = vault.segments(normal.recordingId).associate { it.file_path to File(it.file_path).readBytes().toList() }
        val recordings = File(filesDir, "recordings").toPath().normalize().toFile()
        val oddDirectories = mutableMapOf<String, File>()
        val oddRecordings = mutableMapOf<String, File>()
        val oddVaults = mutableMapOf<String, Vault>()

        for ((odd, handoffId) in listOf(".." to "hnd_odd_dotdot", "." to "hnd_odd_dot")) {
            val oddVault = Vault(testDatabase(), clock)
            val oddStored = stored(
                CallHandoffStore(oddVault, filesDir, clock, odd, "dev_odd", 3, HandoffFixtures.Ownership())
                    .accept(handoff(handoffId = handoffId), open()),
            )
            val files = oddVault.segments(oddStored.recordingId).map { File(it.file_path).toPath().normalize().toFile() }
            assertTrue(files.isNotEmpty(), "帳號 $odd 要真的寫下段檔")
            files.forEach { file ->
                assertTrue(
                    file.path.startsWith(recordings.path + File.separator),
                    "帳號 $odd 的段檔跑到 recordings 外：${file.path}",
                )
                assertEquals(
                    recordings,
                    file.parentFile.parentFile.parentFile,
                    "帳號 $odd 的段檔要在 recordings/<該帳號目錄>/<場次>/ 底下：${file.path}",
                )
            }
            assertFalse(
                File(recordings, oddStored.recordingId).exists(),
                "帳號 $odd 的場次不能直接放在共同目錄 recordings/ 下",
            )
            oddDirectories[odd] = files.first().parentFile.parentFile
            oddRecordings[odd] = files.first().parentFile
            oddVaults[odd] = oddVault
        }
        assertTrue(oddDirectories[".."] != oddDirectories["."], "兩個異常帳號值不能共用同一個目錄：$oddDirectories")

        // 清理也只清自己的：兩個異常帳號各自清掉自己的場次目錄（帳號目錄留空），正常帳號的目錄與音檔不動。
        val afterRetention = OCCURRED + Retention.AUDIO_MS + 1
        for ((odd, oddVault) in oddVaults) {
            RetentionCleanup.run(oddVault, filesDir, afterRetention)
            assertFalse(oddRecordings.getValue(odd).exists(), "帳號 $odd 過期後要清得掉自己的場次目錄")
            assertTrue(
                oddDirectories.getValue(odd).listFiles().isNullOrEmpty(),
                "帳號 $odd 清理完不能留下別的檔：${oddDirectories.getValue(odd).listFiles()?.toList()}",
            )
            assertTrue(handoffDir(WORKSPACE, normal.recordingId).isDirectory, "帳號 $odd 的清理不能動到正常帳號的目錄")
        }
        assertEquals(
            normalFiles,
            vault.segments(normal.recordingId).associate { it.file_path to File(it.file_path).readBytes().toList() },
            "正常帳號的音檔不能被異常帳號的寫入或清理動到",
        )
        assertTrue(handoffDir(WORKSPACE, normal.recordingId).isDirectory, "正常帳號的既有位置不變")
    }

    @Test
    fun `異常帳號值的同一份重送仍只一場`() {
        val oddVault = Vault(testDatabase(), clock)
        val ownershipForOdd = HandoffFixtures.Ownership()
        fun store() = CallHandoffStore(oddVault, filesDir, clock, "..", "dev_odd", 3, ownershipForOdd)

        val first = stored(store().accept(handoff(), open()))
        val second = stored(store().accept(handoff(), open()))

        assertTrue(second.duplicate, "重送不是新的一場")
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, oddVault.allSessions().size)
        assertEquals(2, oddVault.segments(first.recordingId).size, "重送不覆蓋掉第一份的各段")
    }

    @Test
    fun `保留期清理只清自己帳號的交接目錄`() {
        val mine = stored(store().accept(handoff(), open()))
        val otherVault = Vault(testDatabase(), clock)
        val theirs = stored(
            CallHandoffStore(otherVault, filesDir, clock, OTHER_WORKSPACE, "dev_other", 3, HandoffFixtures.Ownership())
                .accept(handoff(handoffId = "hnd_other_account"), open()),
        )
        val mineDir = handoffDir(WORKSPACE, mine.recordingId)
        val theirsDir = handoffDir(OTHER_WORKSPACE, theirs.recordingId)
        assertTrue(mineDir.isDirectory && theirsDir.isDirectory)

        val afterRetention = OCCURRED + Retention.AUDIO_MS + 1
        RetentionCleanup.run(vault, filesDir, afterRetention)

        assertFalse(mineDir.exists(), "過期的交接目錄要在保留期到了之後清掉")
        assertTrue(theirsDir.isDirectory, "甲的清理不能動到乙的目錄")
        assertTrue(vault.segments(mine.recordingId).all { it.audio_removed == 1L })

        RetentionCleanup.run(otherVault, filesDir, afterRetention)
        assertFalse(theirsDir.exists())
    }

    /**
     * 審查反例 r3d 的結論（票 #181 補強）：助手把「撞到 24 段上限」與「不是掛斷時收的（RECONCILE）」
     * 都寫成 complete=false，durationMs 又是音檔長度（等於各段之和），V2 分不出完整與截斷，
     * 所以一律保守拒收：助手只刪 STORED 的那一份，原音還在，等契約能分再說。
     */
    @Test
    fun `無法證明完整的交接一律拒收且助手留著原音`() {
        val cannotProve = handoff(segments = 2, complete = false, durationMs = 2_000)

        val result = store().accept(cannotProve, open())

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_TOO_MANY_SEGMENTS), result)
        assertEquals(
            HandoffProtocol.STATUS_REJECTED to CallHandoffStore.REASON_TOO_MANY_SEGMENTS,
            HandoffAck.of(result),
            "回 REJECTED 助手才不會刪掉唯一的原音",
        )
        assertEquals(CallHandoffStore.REASON_TOO_MANY_SEGMENTS, vault.handoffReceipt(HANDOFF_ID)!!.reason)
        assertTrue(vault.allSessions().isEmpty(), "無法證明完整的不能當成完整的一場")
        assertFalse(handoffDir(WORKSPACE, HandoffProtocol.recordingIdFor(HANDOFF_ID)).exists(), "不留半份檔")
        assertEquals(result, store().accept(cannotProve, open()), "重送同一個答案，不進第二條路")
    }

    @Test
    fun `不同帳號的交接各進自己的金庫`() {
        val otherVault = Vault(testDatabase(), clock)
        val mine = stored(store().accept(handoff(), open()))
        val otherFiles = TestDatabaseDirs.newDir("handoff-other-")
        val theirs = stored(
            CallHandoffStore(otherVault, otherFiles, clock, OTHER_WORKSPACE, "dev_other", 1, HandoffFixtures.Ownership())
                .accept(handoff(handoffId = "hnd_other_account"), open()),
        )

        assertTrue(theirs.recordingId != mine.recordingId)
        assertNull(otherVault.session(mine.recordingId), "別人的資料庫看不到我這一場")
        assertNull(vault.session(theirs.recordingId))
    }


    // ---------------------------------------------------------------- 票 #485：長通話自動分段收件

    @Test
    fun `長通話單一檔案自動切成十分鐘小段且時間無縫、尾段不丟、跨帳號隔離`() {
        val duration = 2 * 60 * 60_000L + 3_000L
        val handoffId = "hnd_long_2h"
        val longHandoff = handoff(
            handoffId = handoffId,
            source = HandoffSource.LINE_CALL,
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )

        val stored = stored(
            store().accept(longHandoff) { _: String -> HandoffFixtures.SyntheticWavStream(duration) },
        )

        assertFalse(stored.duplicate)
        val session = vault.session(stored.recordingId)!!
        assertEquals(duration, session.duration_ms, "總長度要等於原音實際長度")
        assertEquals(13L, session.segment_count)
        assertEquals(duration, session.ended_at!! - session.started_at)
        val segments = vault.segments(stored.recordingId)
        assertEquals(13, segments.size)
        assertEquals((0L until 13L).toList(), segments.map { it.idx })
        var expectedStart = 0L
        var totalData = 0L
        segments.forEachIndexed { index, segment ->
            val expectedDuration = if (index < 12) HandoffProtocol.MAX_SEGMENT_MS else 3_000L
            assertEquals(expectedStart, segment.start_ms, "第 ${index + 1} 段起點要接續上一段")
            assertEquals(expectedStart + expectedDuration, segment.end_ms)
            val file = File(segment.file_path)
            assertTrue(file.isFile, "第 ${index + 1} 段要落地：${segment.file_path}")
            val check = HandoffWav.check(file, HandoffProtocol.MAX_SEGMENT_BYTES)
            assertTrue(check is HandoffWav.Check.Valid, "第 ${index + 1} 段標頭要合法：$check")
            val info = (check as HandoffWav.Check.Valid).info
            assertEquals(expectedDuration, info.durationMs)
            assertEquals(expectedDuration * 32, info.dataBytes)
            assertEquals(44L + info.dataBytes, file.length())
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(44)
                val expectedByte = HandoffFixtures.syntheticBlockValue(totalData / 32_000).toInt() and 0xff
                assertEquals(expectedByte, raf.read(), "第 ${index + 1} 段開頭的音訊要對到原始位置")
            }
            totalData += info.dataBytes
            expectedStart += expectedDuration
        }
        assertEquals(duration, expectedStart)
        assertEquals(duration * 32, totalData)
        val last = segments.last()
        RandomAccessFile(last.file_path, "r").use { raf ->
            raf.seek(raf.length() - 1)
            val expectedTail = HandoffFixtures.syntheticBlockValue((totalData - 1) / 32_000).toInt() and 0xff
            assertEquals(expectedTail, raf.read(), "尾段最後一個 byte 不能丟")
        }

        val before = vault.segments(stored.recordingId).associate {
            it.file_path to (File(it.file_path).length() to it.local_digest)
        }
        val otherVault = Vault(testDatabase(), clock)
        val other = CallHandoffStore(otherVault, filesDir, clock, OTHER_WORKSPACE, "dev_other", 1, ownership)
            .accept(longHandoff) { _: String -> throw AssertionError("乙不應讀甲的原檔") }

        assertEquals(CallHandoffResult.OtherAccount, other)
        assertTrue(otherVault.allSessions().isEmpty())
        assertEquals(
            before,
            vault.segments(stored.recordingId).associate {
                it.file_path to (File(it.file_path).length() to it.local_digest)
            },
            "乙的重送不能改動或刪掉甲的分段檔",
        )
        assertFalse(handoffDir(OTHER_WORKSPACE, stored.recordingId).exists())
    }

    @Test
    fun `長通話同一交接重送不再讀原檔也不重複片段`() {
        val duration = 15 * 60_000L
        val handoffId = "hnd_long_resend"
        val longHandoff = handoff(
            handoffId = handoffId,
            source = HandoffSource.GOOGLE_MEET,
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )

        val first = stored(store().accept(longHandoff) { _: String -> HandoffFixtures.SyntheticWavStream(duration) })
        val filesBefore = vault.segments(first.recordingId).associate {
            it.file_path to (File(it.file_path).length() to it.local_digest)
        }
        val second = stored(store().accept(longHandoff) { _: String -> throw AssertionError("重送不應再讀原檔") })

        assertTrue(second.duplicate)
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, vault.allSessions().count { it.recording_id == first.recordingId })
        assertEquals(2, vault.segments(first.recordingId).size)
        assertEquals(
            filesBefore,
            vault.segments(first.recordingId).associate {
                it.file_path to (File(it.file_path).length() to it.local_digest)
            },
        )
        assertEquals(
            listOf("00000.wav", "00001.wav"),
            handoffDir(WORKSPACE, first.recordingId).listFiles().orEmpty().map { it.name }.sorted(),
        )
    }

    @Test
    fun `切段中途來源中斷不留半份，同一 ID 重試成功且不重複片段`() {
        val duration = 25 * 60_000L
        val handoffId = "hnd_long_interrupted"
        val longHandoff = handoff(
            handoffId = handoffId,
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )
        val recordingId = HandoffProtocol.recordingIdFor(handoffId)

        val first = store().accept(longHandoff) { _: String ->
            HandoffFixtures.FailingInputStream(
                HandoffFixtures.SyntheticWavStream(duration),
                failAfter = 25_000_000L,
            )
        }

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_STORAGE_FAILED), first)
        assertNull(vault.handoffReceipt(handoffId), "暫時失敗不能留收據擋住重試")
        assertNull(vault.session(recordingId))
        assertTrue(vault.segments(recordingId).isEmpty())
        assertFalse(handoffDir(WORKSPACE, recordingId).exists(), "中斷不能留下半份")

        val retry = stored(store().accept(longHandoff) { _: String -> HandoffFixtures.SyntheticWavStream(duration) })

        assertFalse(retry.duplicate)
        assertEquals(recordingId, retry.recordingId)
        val segments = vault.segments(recordingId)
        assertEquals(listOf(600_000L, 600_000L, 300_000L), segments.map { it.end_ms - it.start_ms })
        assertEquals(listOf(0L, 600_000L, 1_200_000L), segments.map { it.start_ms })
        assertEquals(1, vault.allSessions().count { it.recording_id == recordingId })
        assertEquals(
            listOf("00000.wav", "00001.wav", "00002.wav"),
            handoffDir(WORKSPACE, recordingId).listFiles().orEmpty().map { it.name }.sorted(),
        )
        assertEquals(CallHandoffStore.STATUS_STORED, vault.handoffReceipt(handoffId)!!.status)
    }

    @Test
    fun `切段中途被系統中斷留下殘檔，重開後同一 ID 收下且不重複片段`() {
        val duration = 15 * 60_000L
        val handoffId = "hnd_long_crash"
        val longHandoff = handoff(
            handoffId = handoffId,
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )
        val recordingId = HandoffProtocol.recordingIdFor(handoffId)
        val directory = handoffDir(WORKSPACE, recordingId)
        File(directory, "incoming").mkdirs()
        File(directory, "incoming/00000.part").writeBytes(ByteArray(1024) { 7 })
        File(directory, "00000.wav").writeBytes(ByteArray(100) { 1 })
        File(directory, "99999.wav").writeBytes(ByteArray(100) { 2 })

        val stored = stored(store().accept(longHandoff) { _: String -> HandoffFixtures.SyntheticWavStream(duration) })

        assertEquals(recordingId, stored.recordingId)
        assertEquals(1, vault.allSessions().size)
        val segments = vault.segments(recordingId)
        assertEquals(2, segments.size)
        assertEquals(listOf(600_000L, 300_000L), segments.map { it.end_ms - it.start_ms })
        assertEquals(
            listOf("00000.wav", "00001.wav"),
            directory.listFiles().orEmpty().map { it.name }.sorted(),
            "中斷留下的殘檔與多餘段號不能留著",
        )
        assertFalse(File(directory, "incoming").exists())
    }

    @Test
    fun `長通話切完超過二十四段整份拒收並留下超限收據`() {
        val duration = (HandoffProtocol.MAX_SEGMENTS + 1) * HandoffProtocol.MAX_SEGMENT_MS
        val handoffId = "hnd_long_too_many"
        val longHandoff = handoff(
            handoffId = handoffId,
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )

        val result = store().accept(longHandoff) { _: String -> HandoffFixtures.SyntheticWavStream(duration) }

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_TOO_MANY_SEGMENTS), result)
        assertEquals(
            HandoffProtocol.STATUS_REJECTED to CallHandoffStore.REASON_TOO_MANY_SEGMENTS,
            HandoffAck.of(result),
        )
        assertEquals(CallHandoffStore.REASON_TOO_MANY_SEGMENTS, vault.handoffReceipt(handoffId)!!.reason)
        assertTrue(vault.allSessions().isEmpty())
        assertFalse(handoffDir(WORKSPACE, HandoffProtocol.recordingIdFor(handoffId)).exists())
    }

    @Test
    fun `六十五秒整仍依實際總長略過，六十六秒不因長通話規則誤判`() {
        val short = stored(
            store().accept(
                handoff(handoffId = "hnd_short_65", segments = 1, durationMs = 65_000, segmentMs = 65_000),
                open(wavBytes(65 * 32_000)),
            ),
        )
        val shortSession = vault.session(short.recordingId)!!
        assertEquals(65_000L, shortSession.duration_ms)
        assertEquals(1, vault.segments(short.recordingId).size)
        assertEquals(CallJudgementOutcome.TOO_SHORT, vault.callJudgement(short.recordingId)?.result)

        val above = stored(
            store().accept(
                handoff(handoffId = "hnd_above_65", segments = 1, durationMs = 66_000, segmentMs = 66_000),
                open(wavBytes(66 * 32_000)),
            ),
        )
        val aboveSession = vault.session(above.recordingId)!!
        assertEquals(66_000L, aboveSession.duration_ms)
        assertEquals(1, vault.segments(above.recordingId).size)
        assertNull(vault.callJudgement(above.recordingId))
    }


    @Test
    fun `合法 WAV 尾段只有一個取樣仍保留，調整前一段切點且時間連續`() {
        val n = 38_400_002
        val h = handoff(handoffId = "hnd_one_sample", segments = 1, durationMs = 1_200_000L, segmentMs = 1_200_000L)
        val result = stored(store().accept(h, open(wavBytes(n))))
        val parts = vault.segments(result.recordingId)
        assertEquals(n.toLong(), parts.sumOf { File(it.file_path).length() - 44L })
        assertTrue(parts.all { it.end_ms > it.start_ms && it.end_ms - it.start_ms <= 600_000L })
        assertEquals(1_200_000L, vault.session(result.recordingId)!!.duration_ms)
        assertEquals(0L, parts.first().start_ms)
        assertEquals(1_200_000L, parts.last().end_ms)
        parts.zipWithNext().forEach { (left, right) -> assertEquals(left.end_ms, right.start_ms) }
    }

    @Test
    fun `雙聲道長通話用累計取樣換算時間，總長不因逐段取整變短`() {
        val duration = 1_229_000L
        val h = handoff(
            handoffId = "hnd_stereo_rounding",
            segments = 1,
            durationMs = duration,
            segmentMs = duration,
        )
        val result = stored(
            store().accept(h) { _: String -> HandoffFixtures.SyntheticWavStream(duration, channels = 2) },
        )
        val parts = vault.segments(result.recordingId)
        assertEquals(duration, vault.session(result.recordingId)!!.duration_ms)
        assertEquals(duration, parts.sumOf { it.end_ms - it.start_ms })
        assertEquals(0L, parts.first().start_ms)
        assertEquals(duration, parts.last().end_ms)
        parts.zipWithNext().forEach { (left, right) -> assertEquals(left.end_ms, right.start_ms) }
        assertTrue(parts.all { it.end_ms > it.start_ms && it.end_ms - it.start_ms <= 600_000L })
        assertEquals(duration * 64, parts.sumOf { File(it.file_path).length() - 44L })
        parts.forEach { part ->
            val file = File(part.file_path)
            assertTrue(HandoffWav.check(file, HandoffProtocol.MAX_SEGMENT_BYTES) is HandoffWav.Check.Valid)
            assertTrue(file.length() - 44L <= HandoffProtocol.MAX_SEGMENT_BYTES)
        }
    }

    // ---------------------------------------------------------------- 測試資料

    private fun store(): CallHandoffStore =
        CallHandoffStore(vault, filesDir, clock, WORKSPACE, "dev_test", 3, ownership)

    private fun handoffDir(workspace: String, recordingId: String) =
        File(filesDir, "recordings/$workspace/$recordingId")

    private fun stored(result: CallHandoffResult): CallHandoffResult.Stored {
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return result as CallHandoffResult.Stored
    }

    private fun otherSession(recordingId: String, startedAt: Long) = Recording_session(
        recording_id = recordingId,
        workspace_id = WORKSPACE,
        device_id = "dev_test",
        meeting_id = "",
        brand_id = "",
        started_at = startedAt,
        ended_at = startedAt + 60_000,
        duration_ms = 60_000,
        segment_count = 0,
        consent_version = 3,
        audio_expires_at = startedAt + 7L * 86_400_000,
        transcript_expires_at = startedAt + 30L * 86_400_000,
        interrupted_at = null,
    )
}
