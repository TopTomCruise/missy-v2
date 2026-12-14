package com.toptomcruise.missy.v2.data.account

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 舊檔的主人是誰要看每一張有 `workspace_id` 的表。這份清單直接對著資料庫結構檢查：
 * 以後多一張有 workspace_id 的表而沒補進 [WORKSPACE_TABLES]，這裡就會紅。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AccountDatabasesSchemaTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val dir: File = java.nio.file.Files.createTempDirectory("missy-accounts-schema").toFile()

    @After
    fun removeDatabase() {
        dir.deleteRecursively()
    }

    @Test
    fun 每一張有workspace_id的表都在舊檔主人清單裡() {
        Class.forName("org.sqlite.JDBC")
        val file = File(dir, "schema.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        try {
            MissyDatabase.Schema.create(driver).value
            val withWorkspace = driver.executeQuery(
                identifier = null,
                sql = "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'",
                parameters = 0,
                mapper = { cursor ->
                    app.cash.sqldelight.db.QueryResult.Value(
                        buildList {
                            while (cursor.next().value) add(cursor.getString(0)!!)
                        },
                    )
                },
            ).value
            val expected = withWorkspace.filter { table -> hasWorkspaceId(driver, table) }.toSet()
            assertTrue(
                "有 workspace_id 卻不在 WORKSPACE_TABLES：${expected - WORKSPACE_TABLES.toSet()}",
                expected.all { it in WORKSPACE_TABLES },
            )
            assertTrue(
                "WORKSPACE_TABLES 列了不存在的表：${WORKSPACE_TABLES - expected}",
                WORKSPACE_TABLES.all { it in expected },
            )
        } finally {
            driver.close()
        }
    }

    private fun hasWorkspaceId(driver: JdbcSqliteDriver, table: String): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "PRAGMA table_info($table)",
            parameters = 0,
            mapper = { cursor ->
                app.cash.sqldelight.db.QueryResult.Value(
                    buildList {
                        while (cursor.next().value) add(cursor.getString(1)!!)
                    },
                )
            },
        ).value.contains("workspace_id")
}
