package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatCompanyInfoSave
import com.toptomcruise.missy.v2.ChatFileOutcome
import com.toptomcruise.missy.v2.ChatFilePoint
import com.toptomcruise.missy.v2.ChatFileReply
import com.toptomcruise.missy.v2.ChatFileUnclear
import com.toptomcruise.missy.v2.ChatFileUse
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.CompanyInfoSource
import com.toptomcruise.missy.v2.CompanyInfoSourceKind
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.data.chat.PdfOpener
import com.toptomcruise.missy.v2.data.chat.PdfPages
import com.toptomcruise.missy.v2.data.net.ApiException
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 一份假的 PDF：記下畫過哪幾頁、同時幾張點陣圖、在哪條執行緒畫。 */
internal class FakePdf(
    val pages: Int,
    val failure: Exception? = null,
    val broken: Set<Int> = emptySet(),
) : PdfOpener {
    val rendered = mutableListOf<Int>()
    private val bitmaps = mutableListOf<Bitmap>()
    var mostAlive = 0
    var onMain = false

    override fun open(file: File): PdfPages {
        failure?.let { throw it }
        return object : PdfPages {
            override val count = pages

            override fun render(number: Int, longest: Int): Bitmap {
                if (number in broken) throw IOException("這一頁畫不出來")
                onMain = onMain || Looper.myLooper() == Looper.getMainLooper()
                rendered += number
                return Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).also {
                    it.eraseColor(Color.WHITE)
                    bitmaps += it
                    mostAlive = maxOf(mostAlive, bitmaps.count { each -> !each.isRecycled })
                }
            }

            override fun close() = Unit
        }
    }
}

/**
 * 票 #527：在對話傳 PDF。走「＋」→選檔案→手機存原檔、逐頁轉圖→分批送假雲端→畫面。
 * 系統的 PdfRenderer 在 Robolectric 開不起來，這裡換成假的開檔器；真檔案要在實機量。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatPdfJourneyTest : CompanyInfoUiHarness() {
    private val cloud get() = api.base.base
    private var pdf = FakePdf(12)

    @Before
    fun files() {
        File(context.filesDir, "chat-files").deleteRecursively()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    // ---------------------------------------------------------------- 讀

    @Test
    fun 選PDF打字問_8頁一批送完_重點帶頁碼_點頁碼看原頁() {
        cloud.chatModel = { request -> read(request, "第一批的重點。".takeIf { first(request) == 1 } ?: "第二批的重點。") }
        open()
        attach()
        assertTrue(count("12 頁・") > 0)
        say("整理重點")
        settle { count("第二批的重點。") > 0 }

        assertEquals(listOf((1..8).toList(), (9..12).toList()), cloud.chatCalls.map { call -> call.file.pagesList.map { it.page } })
        assertTrue(cloud.chatCalls.all { it.file.pageCount == 12 })
        assertEquals("第一批由對話模型決定用途", ChatFileUse.CHAT_FILE_USE_UNSPECIFIED, cloud.chatCalls[0].fileUse)
        assertEquals(ChatFileUse.CHAT_FILE_USE_ANSWER, cloud.chatCalls[1].fileUse)
        assertEquals(2, cloud.chatCalls.map { it.requestId }.toSet().size)
        val codes = cloud.chatCalls.flatMap { call -> call.file.pagesList.map { it.checkCode } }
        assertTrue(codes.all { it.matches(Regex("\\d{6}")) })
        assertEquals("同一批裡的核對碼不重複", 8, codes.take(8).toSet().size)
        assertTrue(count("幫你整理好重點了，點頁碼可以看原文。") > 0)
        assertTrue(count("第 1 頁") > 0 && count("第 9 頁") > 0)
        assertEquals(1, count(PDF_ANSWER_NOTE))
        assertEquals("轉好的頁不落地", setOf("original.pdf", "meta.json"), storedFiles().map { it.name }.toSet())
        val fileId = storedFiles().first().parentFile!!.name
        val other = ChatFiles(context.filesDir, context.cacheDir, "ws_other") { clock.now }.also { it.pdf = pdf }
        assertEquals("別的帳號看不到", null, other.meta(fileId))
        assertEquals(null, other.pages(fileId, listOf(1)))
        assertEquals("一次只有一張點陣圖", 1, pdf.mostAlive)
        assertFalse("不在主執行緒畫", pdf.onMain)

        compose.onNodeWithTag("chat-file-page:9").performScrollTo().performClick()
        settle { exists("chat-page-source") && count("正在打開…") == 0 }
        assertTrue(count("來源：第 9 頁") > 0)
    }

    @Test
    fun 有一頁沒送到_就說那一頁沒讀到_不當成文件沒寫() {
        pdf = FakePdf(4, broken = setOf(3))
        cloud.chatModel = { request -> read(request) }
        open()
        attach()
        say("保固多久？")
        settle { count("第 3 頁沒讀到") > 0 }
        assertEquals(listOf(1, 2, 4), cloud.chatCalls.single().file.pagesList.map { it.page })
        assertEquals(0, count("沒看到直接寫到這件事"))
        assertTrue(count("還有 1 頁沒讀到") > 0)
    }

    @Test
    fun 模型沒看到的那一頁一樣算沒讀到() {
        pdf = FakePdf(6)
        cloud.chatModel = { request -> read(request, "保固 3 年。", unread = listOf(5)) }
        open()
        attach()
        say("保固多久？")
        settle { count("第 5 頁沒讀到") > 0 }
        assertTrue(count("保固 3 年。") > 0)
    }

    @Test
    fun 整份讀完沒寫到_才說沒看到() {
        pdf = FakePdf(3)
        cloud.chatModel = { request -> read(request) }
        open()
        attach()
        say("保固多久？")
        settle { count("這份檔案裡沒看到直接寫到這件事。") > 0 }
    }

    @Test
    fun 第二題不用重傳_雲端要看才由手機整份再送() {
        cloud.chatModel = { request ->
            when {
                request.hasFile() -> read(request, if (request.messagesList.last().text.contains("保固")) "保固第 ${first(request)} 頁。" else "交期第 ${first(request)} 頁。")
                request.hasFile -> ChatTurnResponse.newBuilder().setFile(
                    ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_NEEDED).setUse(ChatFileUse.CHAT_FILE_USE_ANSWER),
                ).build()
                else -> ChatTurnResponse.newBuilder().setReply("沒有檔案可以看。").build()
            }
        }
        open()
        attach()
        say("交期多久？")
        settle { count("交期第 9 頁。") > 0 }

        say("保固呢？")
        settle { count("保固第 9 頁。") > 0 }
        val again = cloud.chatCalls.takeLast(2)
        assertEquals(listOf((1..8).toList(), (9..12).toList()), again.map { call -> call.file.pagesList.map { it.page } })
        assertTrue(count("交期第 9 頁。") > 0)
    }

    @Test
    fun 看不清楚的值照樣要確認_確認後再讀一次時帶著() {
        pdf = FakePdf(3)
        cloud.chatModel = { request ->
            ChatTurnResponse.newBuilder().setFile(
                ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(request.fileUse.takeIf { it != ChatFileUse.CHAT_FILE_USE_UNSPECIFIED } ?: ChatFileUse.CHAT_FILE_USE_ANSWER)
                    .addPoints(ChatFilePoint.newBuilder().setText("年約 85 折。").setPage(1))
                    .addUnclear(ChatFileUnclear.newBuilder().setLabel("金額").setValue("128,000").setHint("末位糊").setPage(2)),
            ).build()
        }
        open()
        attach()
        say("整理重點")
        settle { exists("chat-unclear-row:0") }
        assertTrue(count("看不太清楚") > 0)

        compose.onNodeWithTag("chat-unclear-row:0").performScrollTo().performClick()
        settle { exists("chat-unclear-sheet") }
        compose.onNodeWithTag("chat-unclear-confirm").performClick()
        settle { count("已全部確認") > 0 }

        compose.onNode(hasTag("chat-file-save:")).performScrollTo().performClick()
        settle { cloud.chatCalls.size == 2 }
        assertEquals(listOf("第 2\u00A0頁・金額：128,000"), cloud.chatCalls.last().file.checkedList)
    }

    @Test
    fun 超過40頁_停在第40頁_可以先不讀_也可以接著讀完() {
        pdf = FakePdf(44)
        cloud.chatModel = { request -> read(request, "第 ${first(request)} 頁起的重點。") }
        open()
        attach()
        say("整理重點")
        settle { count("只讀到第 40 / 44 頁") > 0 }
        assertEquals(5, cloud.chatCalls.size)
        assertTrue(count("目前只讀到第 40 頁") > 0)

        compose.onNode(hasTag("chat-file-stop:")).performScrollTo().performClick()
        settle { count("已停在第 40 頁，以下先整理讀到的部分。") > 0 }

        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { count("第 41 頁起的重點。") > 0 }
        assertEquals(listOf(41, 42, 43, 44), cloud.chatCalls.last().file.pagesList.map { it.page })
        assertEquals(0, count("只讀到第"))
        assertTrue(count("第 1 頁起的重點。") > 0)
    }

    @Test
    fun 讀太久也停下來_不是一直轉() {
        cloud.chatModel = { request ->
            clock.now += PDF_RUN_MS
            read(request, "第 ${first(request)} 頁起的重點。")
        }
        open()
        attach()
        say("整理重點")
        settle { count("只讀到第 8 / 12 頁") > 0 }
        assertEquals(1, cloud.chatCalls.size)
    }

    @Test
    fun 讀到一半斷線_說清楚讀到第幾頁_接著讀只送剩下的() {
        cloud.chatModel = { request ->
            if (first(request) == 9 && cloud.chatCalls.size == 2) throw ApiException.network(IOException("斷了"))
            read(request, "第 ${first(request)} 頁起的重點。")
        }
        open()
        attach()
        say("整理重點")
        settle { count("只讀到第 8 / 12 頁") > 0 }
        assertEquals(0, count("沒送到"))

        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { count("第 9 頁起的重點。") > 0 }
        assertEquals((9..12).toList(), cloud.chatCalls.last().file.pagesList.map { it.page })
        assertEquals(cloud.chatCalls[1].requestId, cloud.chatCalls[2].requestId)
    }

    @Test
    fun 讀到一半App被關_重開看得到讀到哪_可以接著讀() {
        cloud.chatModel = { request -> read(request, "第 ${first(request)} 頁起的重點。") }
        cloud.fileGateAfter = 1
        cloud.fileGate = CompletableDeferred()
        open()
        attach()
        say("整理重點")
        settle { cloud.chatCalls.size == 1 && count("第 9 / 12 頁") > 0 }

        cloud.fileGate = null
        reopen()
        install()
        openChat()
        settle { count("只讀到第 8 / 12 頁") > 0 }
        assertEquals(0, count("沒送到"))
        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { count("第 9 頁起的重點。") > 0 }
    }

    @Test
    fun 記成公司資料_各批併成一張卡_只記一次() {
        cloud.chatModel = { request -> saved("SL-${first(request)} 單價 1,450 元。") }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { count("已記成公司資料") > 0 }
        assertEquals(2, cloud.chatCalls.size)
        assertTrue(cloud.chatCalls.all { it.fileUse == ChatFileUse.CHAT_FILE_USE_SAVE })
        assertEquals(2, activeCount())
        assertEquals(1, count("已記成公司資料"))
    }

    @Test
    fun 記公司資料中途斷線_先記讀到的_接著讀完後半段也記進去() {
        cloud.chatModel = { request ->
            if (first(request) == 9 && cloud.chatCalls.size == 2) throw ApiException.network(IOException("斷了"))
            saved("SL-${first(request)} 單價 1,450 元。")
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { activeCount() == 1 && count("只讀到第 8 / 12 頁") > 0 }

        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { activeCount() == 2 }
        assertEquals(2, count("已記成公司資料"))
        assertEquals(0, count("只讀到第"))
    }

    @Test
    fun 後面幾批的提醒也要講_不能只講第一批() {
        cloud.chatModel = { request ->
            saved("SL-${first(request)} 單價 1,450 元。", note = "有 1 則跟原文對不上，沒有記。".takeIf { first(request) == 9 })
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { activeCount() == 2 }
        settle { count("第 9～12 頁：有 1 則跟原文對不上，沒有記。") > 0 }
    }

    @Test
    fun 整份都被擋下_講原因_不說沒看到() {
        pdf = FakePdf(3)
        cloud.chatModel = {
            ChatTurnResponse.newBuilder().setFile(
                ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(ChatFileUse.CHAT_FILE_USE_SAVE)
                    .setReply("有 2 則跟原文對不上，沒有記。"),
            ).build()
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { count("有 2 則跟原文對不上，沒有記。") > 0 }
        assertEquals(0, count("沒看到可以記的"))
    }

    @Test
    fun 兩頁各有一個一樣的看不清楚的值_各留一欄_看得出是哪一頁() {
        cloud.chatModel = { request -> doubted(request, page = first(request), hint = "末位糊") }
        open()
        attach()
        say("整理重點")
        settle { exists("chat-unclear-row:1") }
        assertTrue(count("第 1 頁・末位糊") > 0)
        assertTrue(count("第 9 頁・末位糊") > 0)
    }

    @Test
    fun 確認過的值只帶給它那一頁那一批() {
        cloud.chatModel = { request ->
            if (first(request) == 1) doubted(request, page = 2, hint = "末位糊") else read(request, "第二批的重點。")
        }
        open()
        attach()
        say("整理重點")
        settle { exists("chat-unclear-row:0") }
        compose.onNodeWithTag("chat-unclear-row:0").performScrollTo().performClick()
        settle { exists("chat-unclear-sheet") }
        compose.onNodeWithTag("chat-unclear-confirm").performClick()
        settle { count("已全部確認") > 0 }

        compose.onNode(hasTag("chat-file-save:")).performScrollTo().performClick()
        settle { cloud.chatCalls.size == 4 }
        val (front, back) = cloud.chatCalls.takeLast(2)
        assertEquals(listOf("第 2\u00A0頁・金額：128,000"), front.file.checkedList)
        assertEquals("第 2 頁的金額不能套用到第 9～12 頁", emptyList<String>(), back.file.checkedList)
    }

    @Test
    fun 接著讀的那一批全被擋下_也要講原因() {
        cloud.chatModel = { request ->
            when {
                first(request) == 1 -> saved("SL-1 單價 1,450 元。")
                cloud.chatCalls.size == 2 -> throw ApiException.network(IOException("斷了"))
                else -> rejected()
            }
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { activeCount() == 1 && count("只讀到第 8 / 12 頁") > 0 }

        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { cloud.chatCalls.size == 3 && !exists("chat-reading") }
        settle { count("有 1 則跟原文對不上，沒有記。") > 0 }
    }

    @Test
    fun 超過40頁接著讀的全被擋下_也要講原因() {
        pdf = FakePdf(44)
        cloud.chatModel = { request ->
            when {
                first(request) == 1 -> saved("SL-1 單價 1,450 元。", note = "有 1 則跟原文對不上，沒有記。")
                first(request) < 41 -> saving()
                else -> rejected()
            }
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { activeCount() == 1 && count("只讀到第 40 / 44 頁") > 0 }

        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { cloud.chatCalls.size == 6 && !exists("chat-reading") }
        settle { count("第 41～44 頁：有 1 則跟原文對不上，沒有記。") > 0 }
        assertEquals("前一輪講過的只在結果卡那句，不重複", 1, count("第 1～8 頁：有 1 則跟原文對不上，沒有記。"))
    }

    @Test
    fun 接著讀完記成第二張卡_前一輪沒記成的提醒還在_只講一次() {
        pdf = FakePdf(44)
        cloud.chatModel = { request ->
            when (first(request)) {
                1 -> saved("SL-1 單價 1,450 元。", note = "有 1 則跟原文對不上，沒有記。")
                41 -> saved("SL-41 單價 1,450 元。")
                else -> saving()
            }
        }
        open()
        attach()
        compose.onNodeWithTag("chat-quick-save").performClick()
        settle { activeCount() == 1 && count("有 1 則跟原文對不上，沒有記。") > 0 }

        compose.onNode(hasTag("chat-file-resume:")).performScrollTo().performClick()
        settle { activeCount() == 2 && count("已記成公司資料") == 2 }
        assertEquals(1, count("有 1 則跟原文對不上，沒有記。"))
    }

    // ---------------------------------------------------------------- 打不開、清掉

    @Test
    fun 有密碼和壞掉各有說法_不上傳不存檔() {
        pdf = FakePdf(1, failure = SecurityException("password"))
        open()
        take("密碼.pdf")
        settle { count("這份 PDF 有設密碼，我打不開。換一份沒有密碼的檔案，或直接拍給我看。") > 0 }
        assertTrue(count("有密碼，讀不到") > 0)

        pdf = FakePdf(1, failure = IOException("壞了"))
        install()
        take("壞掉.pdf")
        settle { count("這份檔案壞掉了，打不開。換一份正常的，或直接拍給我看。") > 0 }
        assertEquals(0, cloud.chatCalls.size)
        assertEquals(emptyList<File>(), storedFiles())
    }

    @Test
    fun 滿一天原檔清掉_匯入到一半留下的下次啟動就清() {
        cloud.chatModel = { request -> read(request, "交期 14 天。") }
        open()
        attach()
        say("交期多久？")
        settle { count("交期 14 天。") > 0 }
        assertTrue(storedFiles().any { it.name == "original.pdf" })

        val half = File(context.cacheDir, "chat-import/half").apply { parentFile?.mkdirs(); writeText("%PDF-") }
        val unfinished = File(context.filesDir, "chat-files/other/file_00/original.pdf").apply { parentFile?.mkdirs(); writeText("%PDF-") }
        ChatFiles.sweepHalf(context.filesDir, context.cacheDir, System.currentTimeMillis() + 1_000)
        assertFalse(half.exists() || unfinished.exists())
        assertTrue("做完的那一份不動", storedFiles().any { it.name == "original.pdf" })

        clock.now += ChatFiles.KEEP_MS
        compose.runOnUiThread { presenter.value.closeMissy() }
        openChat()
        assertEquals(0, count("交期 14 天。"))
        assertEquals(emptyList<File>(), storedFiles())
    }

    @Test
    fun 排隊中取消第一批_檔案刪掉() {
        cloud.fileStates = listOf(com.toptomcruise.missy.v2.ChatFileState.CHAT_FILE_STATE_QUEUED)
        cloud.fileGate = CompletableDeferred()
        open()
        attach()
        say("交期多久？")
        settle { exists("chat-queued") }
        compose.onNodeWithTag("chat-queue-cancel").performScrollTo().performClick()
        settle { count("已移掉這份檔案") > 0 }
        assertEquals(emptyList<File>(), storedFiles())
    }

    // ---------------------------------------------------------------- 小工具

    private fun open() {
        show()
        install()
        openChat()
    }

    /** 換上假的開檔器與「選檔案」（真機是系統畫面）。重開 App 後要再接一次。 */
    private fun install() {
        repository.chat.files.pdf = pdf
        val files = presenter.value.chatFilePlatform
        files.documents = { take("森川照明_型錄.pdf") }
    }

    private fun take(name: String) = compose.runOnUiThread {
        val bytes = "%PDF-1.7\n假的".toByteArray()
        presenter.value.chatFilePlatform.take(name, bytes.size.toLong(), { ByteArrayInputStream(bytes) })
    }

    private fun attach() {
        compose.onNodeWithTag("chat-attach").performClick()
        settle { exists("chat-pick-file") }
        compose.onNodeWithTag("chat-pick-file").performClick()
        settle { exists("chat-attached") }
    }

    private fun storedFiles(): List<File> =
        File(context.filesDir, "chat-files").walk().filter { it.isFile && it.name != "attached" }.toList()

    private fun first(request: ChatTurnRequest) = request.file.getPages(0).page

    /** 這一批的回覆：每一句重點出自這批的第一頁。 */
    private fun read(request: ChatTurnRequest, vararg points: String, unread: List<Int> = emptyList()): ChatTurnResponse =
        ChatTurnResponse.newBuilder().setFile(
            ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(ChatFileUse.CHAT_FILE_USE_ANSWER)
                .addAllPoints(points.map { ChatFilePoint.newBuilder().setText(it).setPage(first(request)).build() })
                .addAllUnreadPages(unread),
        ).build()

    /** 這一批有一個看不清楚的金額。 */
    private fun doubted(request: ChatTurnRequest, page: Int, hint: String): ChatTurnResponse = ChatTurnResponse.newBuilder().setFile(
        ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ)
            .setUse(request.fileUse.takeIf { it != ChatFileUse.CHAT_FILE_USE_UNSPECIFIED } ?: ChatFileUse.CHAT_FILE_USE_ANSWER)
            .addUnclear(ChatFileUnclear.newBuilder().setLabel("金額").setValue("128,000").setHint(hint).setPage(page)),
    ).build()

    /** 要記、但這一批什麼都沒有；[note] 是沒記成的原因。 */
    private fun saving(note: String = ""): ChatTurnResponse = ChatTurnResponse.newBuilder().setFile(
        ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(ChatFileUse.CHAT_FILE_USE_SAVE).setReply(note),
    ).build()

    private fun rejected() = saving("有 1 則跟原文對不上，沒有記。")

    private fun saved(content: String, note: String? = null): ChatTurnResponse = ChatTurnResponse.newBuilder()
        .setDoneReply("記好了，之後問產品或寫信都會用到。")
        .addActions(
            ChatAction.newBuilder().setAction("companyInfo.save").setCompanyInfoSave(
                ChatCompanyInfoSave.newBuilder().addItems(
                    draft("價格", content).toBuilder().setSource(
                        CompanyInfoSource.newBuilder().setKind(CompanyInfoSourceKind.COMPANY_INFO_SOURCE_KIND_FILE)
                            .setLabel("森川照明_型錄.pdf 第 1 頁").setDate("2026-12-30").setExcerpt(content),
                    ),
                ),
            ),
        )
        .setFile(
            ChatFileReply.newBuilder().setOutcome(ChatFileOutcome.CHAT_FILE_OUTCOME_READ).setUse(ChatFileUse.CHAT_FILE_USE_SAVE)
                .setReply(note.orEmpty()),
        )
        .build()
}
