package com.toptomcruise.missy.v2.data.draft

import java.io.File
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * 離線寫入佇列已整組刪除（票 #112）。離線只留錄音與上傳；會改資料的動作一律連網送出。
 *
 * 這一份就是那條防線：正式程式只要再出現「寫進佇列」的入口（INSERT INTO legacy_write）
 * 或離線動作清單（`enum class MutationKind`），這裡就紅。升級前留下的舊列只能被讀、送、刪。
 */
class NoOfflineWritesTest {
    private val module = File(".")

    private fun main(path: String): String {
        val file = File(module, "src/main/$path")
        assertFalse(!file.isFile, "找不到 $file：這一條防線要讀正式原始碼，路徑改了就要一起改")
        return file.readText()
    }

    @Test
    fun `正式程式沒有把動作寫進舊佇列的入口`() {
        val vaultSq = main("sqldelight/com/toptomcruise/missy/v2/data/db/Vault.sq")
        assertFalse(
            Regex("""INSERT\s+(OR\s+\w+\s+)?INTO\s+legacy_write""", RegexOption.IGNORE_CASE).containsMatchIn(vaultSq),
            "legacy_write 只能讀、送、刪：新增 INSERT 就是離線佇列從後門回來（票 #112）。",
        )
        val vault = main("kotlin/com/toptomcruise/missy/v2/data/db/Vault.kt")
        assertFalse(
            Regex("""fun\s+(insert|enqueue)(LegacyWrite|Mutation)\b""").containsMatchIn(vault),
            "資料層沒有新增舊列的入口：只有讀、送、刪（票 #112）。",
        )
    }

    @Test
    fun `離線動作清單已經不存在`() {
        val mutations = main("kotlin/com/toptomcruise/missy/v2/data/draft/Mutations.kt")
        assertFalse(
            Regex("""enum\s+class\s+MutationKind\b""").containsMatchIn(mutations),
            "MutationKind 是離線佇列的動作清單，已隨佇列刪除；舊列只認 MutationRoute（票 #112）。",
        )
    }
}
