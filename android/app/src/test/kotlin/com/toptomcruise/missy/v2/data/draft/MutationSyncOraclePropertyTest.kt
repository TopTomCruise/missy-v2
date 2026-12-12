package com.toptomcruise.missy.v2.data.draft

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.state.MutationSync
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.nio.file.Files

/**
 * E：同步狀態的 Oracle。用隨機操作序列（編輯、送出成功、回應遺失、拒絕、衝突、重新讀取、重開）
 * 打在真的 Vault ＋ DraftEditor ＋ MutationSender 上，對照一份純記憶體的雲端參考模型，每一步驗：
 *
 * 1. 使用者最後一次輸入永遠找得到：已同步（雲端事實就是那一句）、等待中或已被拒絕（本機還留著）。
 * 2. 一題最多一筆事實（雲端用 pending_id 去重），回應遺失重送也不會長出第二筆。
 * 3. 沒有空白事實。
 */
class MutationSyncOraclePropertyTest {
    @Property(tries = 150)
    fun `隨機同步序列不會弄丟使用者的字，也不會重複或空白成事實`(
        @ForAll @Size(min = 1, max = 24) ops: List<@IntRange(min = 0, max = 6) Int>,
    ) {
        val directory = Files.createTempDirectory("missy-oracle").toFile()
        val databaseFile = java.io.File(directory, "vault.db")
        val clock = FixedClock()
        val cloud = ReferenceCloud(draftId = DRAFT_ID, pendingId = PENDING_ID)
        cloud.pendingRevision = 2

        var driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        var vault = Vault(MissyDatabase(driver), clock)
        var counter = 0
        var editor = DraftEditor(vault, cloud, clock, {}) { "cm_oracle_sync_${counter++}" }
        var sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
        )
        fun rebind() {
            editor = DraftEditor(vault, cloud, clock, {}) { "cm_oracle_sync_${counter++}" }
            sender = MutationSender(
                vault = vault,
                api = cloud,
                clock = clock,
                onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
                onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
            )
        }
        vault.saveDraft(seedDraft(cloud))

        var lastInput: String? = null
        var externalCounter = 0
        for ((step, op) in ops.withIndex()) {
            when (op) {
                0 -> {
                    val text = "第 $step 次輸入"
                    assertNotNull(editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, text))
                    lastInput = text
                }
                1 -> runBlocking { sender.flush() }
                2 -> {
                    // 下一次送出伺服器會套用，但回應在網路途中遺失；重送同一個 id 只能有一筆。
                    cloud.loseNextResponse = true
                    runBlocking { sender.flush() }
                }
                3 -> {
                    cloud.rejectNext = true
                    runBlocking { sender.flush() }
                }
                4 -> {
                    // 只有本機還有沒送出的變更時才可能撞版本（別的裝置先補了同一題）。
                    if (vault.mutations().any { it.status == MutationStatus.PENDING }) {
                        externalCounter += 1
                        cloud.advanceExternally("別的裝置補的 $externalCounter")
                        runBlocking { sender.flush() }
                    }
                }
                5 -> runBlocking { editor.refresh(DRAFT_ID) }
                6 -> {
                    // App 重開：同一份 SQLite 檔，新的驅動與新的編輯器／送出端。
                    driver.close()
                    driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
                    vault = Vault(MissyDatabase(driver), clock)
                    rebind()
                }
            }
            assertInvariants(vault, cloud, lastInput, ops, step)
        }
        driver.close()
        directory.deleteRecursively()
    }

    private fun assertInvariants(vault: Vault, cloud: ReferenceCloud, lastInput: String?, ops: List<Int>, step: Int) {
        val context = "ops=$ops step=$step"
        // 一題一筆事實，而且不可能是空白（空白在手機端就擋掉，伺服器也會 400）。
        assertTrue(cloud.facts.size <= 1, "一題最多一筆事實：$context")
        assertTrue(cloud.facts.values.none { it.isBlank() }, "不能有空白事實：$context")

        val input = lastInput ?: return
        val sync = MutationSync.of(vault.mutationsForEntity(PENDING_ID))
        when (sync.state) {
            // 已同步：雲端事實就是使用者最後輸入的那一句。
            MutationSyncState.SYNCED -> assertEquals(input, cloud.facts[PENDING_ID], "已同步代表雲端事實就是那一句：$context")
            // 等待或已被拒絕：使用者的字還在本機，畫面拿得到（被拒絕時另附原因類別）。
            MutationSyncState.WAITING,
            MutationSyncState.REJECTED,
            -> {
                assertEquals(input, vault.pendingRow(PENDING_ID)!!.local_answer, "本機的答案不能在同步過程中消失：$context")
                if (sync.state == MutationSyncState.REJECTED) assertNotNull(sync.rejection, "被拒絕要附可顯示的原因類別：$context")
            }
        }
    }

    private fun seedDraft(cloud: ReferenceCloud) = cloud.serverDraft()

    private companion object {
        const val DRAFT_ID = "draft_oracle_sync"
        const val PENDING_ID = "pending_oracle_sync"
    }
}
