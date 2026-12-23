package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatLog
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.dropDealStageColumns
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** 票 #374：第 14 版升到第 15 版只補一張對話表；對話跟逐字稿同一個期限清掉，各帳號分開。 */
class ChatMigrationTest {
    private val clock = FixedClock()

    private fun entry(id: String, createdAtMs: Long) = ChatEntry(
        id = id,
        kind = ChatKind.CARD,
        text = "加好了。",
        state = ChatState.CREATED,
        card = ChatCard(ChatCard.BRAND, "brand_1"),
        createdAtMs = createdAtMs,
    )

    @Test
    fun `升級補上對話表，同一個 id 只留一筆，過期與別的帳號讀不到`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        driver.execute(null, "DROP TABLE chat_entry", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 14", 0)
        MissyDatabase.Schema.migrate(driver, 14, MissyDatabase.Schema.version).value
        val vault = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        val log = ChatLog(vault, "ws_a")
        val now = clock.nowMs()

        log.add(entry("chat_old", now - Retention.TRANSCRIPT_MS))
        log.add(entry("chat_new", now))
        log.add(entry("chat_new", now).copy(text = "第二次收到同一份回應"))
        vault.deleteExpiredChatEntries(now)

        assertEquals(listOf(entry("chat_new", now)), log.entries())
        assertEquals(emptyList<ChatEntry>(), ChatLog(vault, "ws_b").entries())
    }
}
