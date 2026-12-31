package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.chat.ChatUnclearValue
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

private val chip = ChatFileChip("翻拍報價單.jpg", "圖片・2.1 MB")

private fun sent(text: String, failure: String? = null) = ChatItemView("u1", mine = true, text = text, fileChip = chip, failure = failure)

private fun missy(text: String, block: ChatFileBlock? = null, note: String? = null) =
    ChatItemView("u1:file", mine = false, text = text, fileBlock = block, fileNote = note)

private fun chat(vararg items: ChatItemView) = ChatView(items = items.asList())

private val doubtful = listOf(
    ChatUnclearValue("公司名", "晴禾餐飲", "原圖有點糊，可能是「晴禾餐飲」或「晴和餐飲」", false),
    ChatUnclearValue("聯絡人", "林志明", "手寫簽名不太清楚，確認是不是「林志明」", false),
    ChatUnclearValue("金額", "NT$ 128,000", "末位像 0 也像 8，請對一下是不是 128,000", false),
)

private val saved = ChatCompanyInfoCardView(
    title = "已記成公司資料",
    badge = "3 則",
    sourceLabel = "來自 翻拍報價單.jpg",
    rows = listOf(
        ChatCompanyInfoRowView("cinfo_1", "產品價格", "SL-240 崁燈 1,450 元；SL-510 軌道燈 2,800 元", clickable = true),
        ChatCompanyInfoRowView("cinfo_2", "年約優惠", "年約滿 50 盞享 85 折", clickable = true),
        ChatCompanyInfoRowView("cinfo_3", "交期保固", "常備款交期 14 天，保固 3 年", clickable = true),
    ),
    hint = "點任一列可修改",
    canUndo = true,
    canManage = true,
)

private val blurry = chat(
    sent("這張報價單是哪家、多少錢？"),
    missy(
        "這張翻拍有點糊，標起來的人名、公司名和數字請確認一下，我先不當成確定。",
        ChatFileBlock.Unclear("u1:file", chip.name, doubtful),
        FILE_ANSWER_NOTE,
    ),
)

private val pdfChip = ChatFileChip("2027_森川照明_型錄報價.pdf", "12 頁・3.4 MB", pdf = true)
private val contract = ChatFileChip("年度經銷合約草案.pdf", "44 頁・8.2 MB", pdf = true)

private fun asked(text: String, file: ChatFileChip = pdfChip, failure: String? = null) =
    ChatItemView("u1", mine = true, text = text, fileChip = file, failure = failure)

private val pdfPoints = listOf("SL-240 崁燈 1,450 元；SL-510 軌道燈 2,800 元", "年約滿 50 盞享 85 折", "常備款交期 14 天，保固 3 年")

private fun partial(title: String, fraction: Float, canStop: Boolean, lead: String) = chat(
    asked("幫我整理這份合約的重點", contract),
    missy(
        lead,
        ChatFileBlock.Partial(
            "u1:pdf", contract.name, title, fraction,
            listOf("年度採購滿 200 萬元，隔年續約享基本 82 折。", "未滿一年提前解約，須補回已享專案折扣差額。"),
            listOf(6, 14), canStop,
        ),
    ),
)

private fun page(): Bitmap = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).also { bitmap ->
    val canvas = Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.WHITE)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f }
    listOf("森川照明 2027 產品型錄", "SL-240 崁燈　單價 1,450 元", "SL-510 軌道燈　單價 2,800 元", "年約滿 50 盞享 85 折")
        .forEachIndexed { index, line -> canvas.drawText(line, 40f, 90f + index * 70f, paint) }
}

private fun pdfStates(): List<Pair<String, ChatView>> = listOf(
    "Pdf_attached" to ChatView(file = ChatComposerFileView(attached = pdfChip)),
    "Pdf_reading" to chat(
        asked("整理重點"),
        ChatItemView("u1:reading", mine = false, text = "", fileBlock = ChatFileBlock.Reading("u1", pdfChip.name, page = 9, total = 12)),
        ChatItemView("u2", mine = true, text = "順便幫我查今天下午有幾場會？"),
        ChatItemView("u2:reply", mine = false, text = "今天下午有兩場：14:00 和晴禾餐飲、16:30 和禾日選物。"),
    ),
    "Pdf_answer" to chat(
        asked("整理重點"),
        missy("幫你整理好重點了，點頁碼可以看原文。", ChatFileBlock.Points("u1:pdf", pdfPoints, canSave = true, pages = listOf(3, 7, 0)), PDF_ANSWER_NOTE),
    ),
    "Pdf_source" to ChatView(file = ChatComposerFileView(source = ChatPageSourceView(3, page()))),
    "Pdf_partial" to partial("只讀到第 40 / 44 頁", 40f / 44f, true, "這份有 44 頁，目前只讀到第 40 頁。先整理讀到的部分，剩下的要不要接著讀？"),
    "Pdf_partial_stopped" to partial("只讀到第 40 / 44 頁", 40f / 44f, false, "已停在第 40 頁，以下先整理讀到的部分。"),
    "Pdf_unread_page" to partial("還有 1 頁沒讀到", 43f / 44f, true, "第 3 頁沒讀到，以下只整理讀到的部分。"),
    "Pdf_encrypted" to chat(
        asked("", ChatFileChip("合約_密碼保護.pdf", "PDF・1.1 MB", pdf = true), "有密碼，讀不到"),
        missy("這份 PDF 有設密碼，我打不開。換一份沒有密碼的檔案，或直接拍給我看。", ChatFileBlock.Rejected("u1", retake = true)),
    ),
    "Pdf_corrupted" to chat(
        asked("", ChatFileChip("掃描附件_損壞.pdf", "PDF・88 KB", pdf = true), "檔案壞掉了"),
        missy("這份檔案壞掉了，打不開。換一份正常的，或直接拍給我看。", ChatFileBlock.Rejected("u1", retake = true)),
    ),
    "Pdf_too_large" to chat(
        asked("", ChatFileChip("大型產品型錄.pdf", "PDF・58 MB", pdf = true), "超過 50 MB"),
        missy("這份檔案有 58 MB，超過 50 MB 上限。請壓小一點或分開傳。", ChatFileBlock.Rejected("u1", retake = false)),
    ),
)

internal val chatFileStates: List<Pair<String, ChatView>> = listOf(
    "Idle" to ChatView(),
    "Picker" to ChatView(file = ChatComposerFileView(picking = true)),
    "Attached" to ChatView(file = ChatComposerFileView(attached = chip)),
    "Recording" to ChatView(file = ChatComposerFileView(attached = chip, voice = ChatVoiceView(7_000, List(24) { (it % 6) / 8f + 0.1f }))),
    "Ask_intent" to chat(sent(""), missy("收到這份了。要記成公司資料，還是只看這次？", ChatFileBlock.Ask("u1:file"))),
    "Reading" to chat(
        sent("整理重點"),
        ChatItemView("u1:reading", mine = false, text = "", fileBlock = ChatFileBlock.Reading("u1", chip.name)),
        ChatItemView("u2", mine = true, text = "順便幫我查今天下午有幾場會？"),
        ChatItemView("u2:reply", mine = false, text = "今天下午有兩場：14:00 和晴禾餐飲、16:30 和禾日選物。"),
    ),
    "Ask_answer" to chat(
        sent("整理重點"),
        missy(
            "幫你整理好重點了。",
            ChatFileBlock.Points("u1:file", listOf("SL-240 崁燈 1,450 元；SL-510 軌道燈 2,800 元", "年約滿 50 盞享 85 折", "常備款交期 14 天，保固 3 年"), canSave = true),
            FILE_ANSWER_NOTE,
        ),
    ),
    "Saved_card" to chat(
        sent("這是新的產品報價，幫我記成公司資料"),
        ChatItemView("u1:0", mine = false, text = "記好了，之後問產品或寫信都會用到。", companyInfo = saved, fileNote = FILE_SAVE_NOTE),
    ),
    "Saved_undone" to chat(
        sent("記成公司資料"),
        ChatItemView(
            "u1:0", mine = false, text = "",
            companyInfo = ChatCompanyInfoCardView(title = "已取消儲存", badge = null, sourceLabel = "來自 翻拍報價單.jpg", rows = emptyList(), canUndo = false),
            retryLabel = "再存一次",
        ),
    ),
    "Blurry" to blurry,
    "Blurry_edit" to blurry.copy(
        file = ChatComposerFileView(unclear = ChatUnclearSheetView("u1:file", 0, "公司名", "晴禾餐飲", "原圖有點糊，可能是「晴禾餐飲」或「晴和餐飲」")),
    ),
    "Queued" to chat(
        sent("整理重點"),
        missy("現在排在前面的人比較多，這份正在排隊，輪到就開始讀。你一樣可以先聊別的事。", ChatFileBlock.Queued("u1", chip.name)),
    ),
    "Offline" to ChatView(online = false, draft = "SL-510 軌道燈年約最低幾折？", draftSeq = 1, file = ChatComposerFileView(attached = chip)),
    "Send_failed" to chat(
        sent("SL-510 年約幾折？", failure = "沒送到"),
        missy("這份檔案沒送到，我沒有看到內容，所以不能判斷裡面有沒有寫。要再送一次嗎？", ChatFileBlock.Unsent("u1")),
    ),
    "Too_large" to chat(
        ChatItemView("u1", mine = true, text = "", fileChip = ChatFileChip("大型產品照片.png", "圖片・58 MB"), failure = "超過 50 MB"),
        missy("這份檔案有 58 MB，超過 50 MB 上限。請壓小一點或分開傳。", ChatFileBlock.Rejected("u1", retake = false)),
    ),
    "Corrupted" to chat(
        ChatItemView("u1", mine = true, text = "", fileChip = ChatFileChip("掃描附件_損壞.jpg", "圖片・88 KB"), failure = "檔案壞掉了"),
        missy("這份檔案壞掉了，打不開。換一份正常的，或直接拍給我看。", ChatFileBlock.Rejected("u1", retake = true)),
    ),
)

/** 票 #527：核定示意稿裡圖檔用得到的每個狀態，在 360dp、100%／130% 字級各拍一張。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatFileScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<ChatView>(ChatView())
    private val out = File("build/reports/chat-files-527")

    @Test
    fun captureChatFilesAt100() = captureAll(1f)

    @Test
    fun captureChatFilesAt130() = captureAll(1.3f)

    private fun captureAll(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                T1CatalogScreen(catalogUi(T1StateId.K3))
                MissyTheme { MissySheet(MissyView(chat = shown.value), object : T1Actions {}) {} }
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        for ((name, state) in chatFileStates + pdfStates()) {
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
            capture("$name-$percent")
        }
        println("Chat file screenshots: ${out.absolutePath}")
    }

    private fun topWindow(): View? = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView

    private fun capture(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            topWindow()?.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
