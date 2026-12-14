package com.toptomcruise.missy.v2.data.account

import java.io.File

/**
 * 測試用資料庫放在專案的 `build/` 底下，不放系統暫存區：
 * 這裡本來就不進 git、每次建置會被覆寫，刪不掉也沒有人受害（Windows 上 SQLDelight 的
 * 連線是每個執行緒一條，關不掉背景執行緒那一條時檔案會鎖住）。
 * 每次整套測試第一次用到時清掉上一次留下的，清理只在這裡做一次。
 */
internal object TestDatabaseDirs {
    /** `android/app/build/test-databases`；執行目錄可能是 `android/` 或 `android/app/`。 */
    private val root: File by lazy {
        val cwd = File(System.getProperty("user.dir")).absoluteFile
        val candidates = listOf(
            File(cwd, "build"),
            File(cwd, "app/build"),
            File(cwd.parentFile, "build"),
        )
        val build = candidates.firstOrNull { it.isDirectory } ?: File(cwd, "build")
        File(build, "test-databases").also { dir ->
            dir.deleteRecursively()
            dir.mkdirs()
        }
    }

    /** 每個測試一個新的子資料夾。 */
    fun newDir(prefix: String): File =
        java.nio.file.Files.createTempDirectory(root.toPath(), prefix).toFile()

    /** 測試結束盡量刪；刪不掉不讓測試紅（下次整套測試開始前會清掉）。 */
    fun release(dir: File) {
        dir.deleteRecursively()
    }
}
