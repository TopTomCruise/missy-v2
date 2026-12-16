package com.toptomcruise.missy.v2.designsystem

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ui.DraftScreen
import com.toptomcruise.missy.v2.ui.NoActions
import com.toptomcruise.missy.v2.ui.NoticeView
import com.toptomcruise.missy.v2.ui.T1StateId
import com.toptomcruise.missy.v2.ui.T1TestHostActivity
import com.toptomcruise.missy.v2.ui.catalogUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #72 快訊驗收：從 Compose 畫面量停留時間、復原與剩餘時間條。
 * 時鐘先暫停，逐段推進，才量得到 2 秒與 4 秒的邊界。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MissySnackbarUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private data class Asked(val message: String, val undoLabel: String? = null)

    private val asked = mutableStateOf<Asked?>(null)
    private var undoCount = 0
    private lateinit var host: SnackbarHostState

    private fun startHost() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MissyTheme {
                host = remember { SnackbarHostState() }
                Box(Modifier.fillMaxSize()) {
                    LaunchedEffect(asked.value) {
                        asked.value?.let { request ->
                            val result = host.showMissySnackbar(request.message, request.undoLabel)
                            if (result == SnackbarResult.ActionPerformed) undoCount++
                        }
                    }
                    MissySnackbarHost(host)
                }
            }
        }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun show(request: Asked) {
        ask(request)
        // 讓 SnackbarHost 進場並開始計時；之後的時間都相對這一刻。
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
    }

    private fun ask(request: Asked) {
        compose.runOnUiThread { asked.value = request }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun advance(millis: Long) {
        compose.mainClock.advanceTimeBy(millis)
        compose.waitForIdle()
    }

    private fun countText(text: String): Int =
        compose.onAllNodes(hasTextPart(text)).fetchSemanticsNodes().size

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        values.any { it.replace("\u2060", "").contains(text) }
    }

    private fun hasTag(tag: String) = SemanticsMatcher.expectValue(SemanticsProperties.TestTag, tag)

    @Test
    fun plainNoticeStaysTwoSecondsThenDisappears() {
        startHost()
        show(Asked("已加入待辦"))
        assertEquals("一般快訊要出現", 1, countText("已加入待辦"))
        assertTrue("一般快訊不該有剩餘時間條", compose.onAllNodes(hasTag("missy-snackbar-timer")).fetchSemanticsNodes().isEmpty())

        advance(1_700)
        assertEquals("2 秒內還在", 1, countText("已加入待辦"))
        advance(400)
        assertEquals("一般快訊 2 秒後要消失", 0, countText("已加入待辦"))
    }

    @Test
    fun undoableNoticeStaysFourSecondsWithRemainingBar() {
        startHost()
        show(Asked("已移除這張待辦卡", "復原"))
        assertEquals("可復原快訊要出現", 1, countText("已移除這張待辦卡"))
        assertEquals("可復原快訊要附剩餘時間條", 1, compose.onAllNodes(hasTag("missy-snackbar-timer")).fetchSemanticsNodes().size)

        advance(2_200) // 距開始約 2.4 秒
        assertEquals("可復原快訊不能 2 秒就消失", 1, countText("已移除這張待辦卡"))
        advance(1_400) // 約 3.8 秒
        assertEquals("4 秒前還在", 1, countText("已移除這張待辦卡"))
        advance(600) // 約 4.4 秒
        assertEquals("可復原快訊 4 秒後要消失", 0, countText("已移除這張待辦卡"))
    }

    @Test
    fun pressingUndoRunsTheUndoActionAndDismisses() {
        startHost()
        show(Asked("已移除這張待辦卡", "復原"))
        compose.onNode(hasTextPart("復原") and hasClickAction()).assertIsDisplayed().performClick()
        advance(300)
        assertEquals("按復原要真的執行復原", 1, undoCount)
        assertTrue("按復原後快訊要收起", compose.onAllNodes(hasTextPart("已移除這張待辦卡")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun snackbarSitsSixteenDpAboveTheBottom() {
        startHost()
        show(Asked("已加入待辦"))
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val bar = compose.onNode(hasTag("missy-snackbar")).fetchSemanticsNode().boundsInRoot
        val density = compose.activity.resources.displayMetrics.density
        val expected = root.bottom - 16f * density
        assertTrue(
            "快訊要離底 16dp：實際 bottom=${bar.bottom}，預期=$expected（root=${root.bottom}）",
            kotlin.math.abs(bar.bottom - expected) <= 1f,
        )
    }

    @Test
    fun draftPlainNoticeAlsoLastsTwoSeconds() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MissyTheme {
                DraftScreen(
                    catalogUi(T1StateId.D2).copy(notice = NoticeView("已加入待辦")),
                    NoActions,
                )
            }
        }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertEquals("草稿頁的一般快訊要出現", 1, countText("已加入待辦"))
        advance(2_100)
        assertEquals("草稿頁的一般快訊也要 2 秒後消失", 0, countText("已加入待辦"))
    }
}
