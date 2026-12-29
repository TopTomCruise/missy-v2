package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** 票 #495：卡片、改內容面板、收音畫面在 360dp、100%／130% 字級各拍一張。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ChatProfileScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf<Pair<T1Ui, MissyView?>>(catalogUi(T1StateId.K3) to null)
    private val out = File("build/reports/self-intro-495")

    private val rows = listOf(
        "公司" to "鼎廚餐飲設備",
        "賣什麼" to "商用廚房設備、排煙與冷凍工程",
        "最適合的客戶" to "中部的連鎖餐飲",
        "其他" to "公司在台中，跟我一起跑業務的有三個人",
    )

    private fun chat(vararg items: ChatItemView): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K3) to MissyView(chat = ChatView(items = items.asList()))

    private fun said(text: String) = ChatItemView("u1", mine = true, text = text)

    private fun card(view: ChatProfileCardView, text: String = "", retry: String? = null) =
        ChatItemView("u1:0", mine = false, text = text, retryLabel = retry, profile = view)

    private val saved = chat(
        said("我在鼎廚餐飲設備，賣商用廚房設備、排煙與冷凍工程"),
        card(ChatProfileCardView(rows.take(2), note = "記住了：公司、賣什麼", canUndo = true)),
    )
    private val asked = chat(said("你記得我什麼"), card(ChatProfileCardView(rows)))
    private val undone = chat(said("我換公司了，現在在鼎廚"), card(ChatProfileCardView(emptyList(), note = "已復原")))
    private val conflict = chat(
        said("改成中部的連鎖餐飲"),
        card(
            ChatProfileCardView(rows.take(2), pending = listOf("想改最適合的客戶：中部的連鎖餐飲")),
            text = "這份資料剛在別處改過，沒有改。",
        ),
    )
    private val audioFailed = chat(
        card(
            ChatProfileCardView(emptyList(), canDiscard = true),
            text = "現在聽不了，錄音還在手機上，可以再送一次。",
            retry = "再送一次",
        ),
    )
    private val silent = chat(
        card(
            ChatProfileCardView(rows.take(2), canDiscard = true),
            text = "沒聽到說話，沒有記任何事。",
            retry = "再送一次",
        ),
    )

    private fun editor(): Pair<T1Ui, MissyView?> = catalogUi(T1StateId.K3) to
        MissyView(chat = ChatView(profileEditor = ProfileEditorView(1, rows.map { it.second })))

    private fun recording(view: ProfileRecorderView): Pair<T1Ui, MissyView?> =
        catalogUi(T1StateId.K3) to MissyView(chat = ChatView(profileRecorder = view))

    @Test
    fun captureProfileAt100() = captureProfile(1f)

    @Test
    fun captureProfileAt130() = captureProfile(1.3f)

    private fun captureProfile(fontScale: Float) {
        // 面板是另一個視窗，只有系統字級它才吃得到。
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent {
            key(generation.intValue) {
                val (ui, missy) = shown.value
                T1CatalogScreen(ui)
                if (missy != null) MissyTheme { MissySheet(missy, object : T1Actions {}) {} }
            }
        }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        val levels = List(24) { 0.3f + (it * 7 % 10) / 14f }
        for ((name, state) in listOf(
            "01-remembered" to saved,
            "02-what-you-know" to asked,
            "03-undone" to undone,
            "04-conflict" to conflict,
            "05-audio-failed" to audioFailed,
            "06-silent" to silent,
            "07-recording" to recording(ProfileRecorderView(elapsedMs = 5_000, levels = levels)),
            "08-listening" to recording(ProfileRecorderView(processing = true)),
            "09-edit" to editor(),
        )) {
            show(state)
            capture("$name-$percent")
        }
        // 超過上限：打進去再拍。
        show(editor())
        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("profile-input:3")))
            .performScrollTo().performTextReplacement("跑中部與南部的連鎖餐飲。".repeat(170))
        compose.waitForIdle()
        compose.onNode(hasTestTag("profile-too-long")).performScrollTo()
        capture("10-too-long-$percent")
        println("Profile screenshots: ${out.absolutePath}")
    }

    private fun show(state: Pair<T1Ui, MissyView?>) {
        shown.value = state
        generation.intValue++
        compose.waitForIdle()
    }

    /** 最上面那個視窗：有面板就是面板，沒有就是畫面本身。 */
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
