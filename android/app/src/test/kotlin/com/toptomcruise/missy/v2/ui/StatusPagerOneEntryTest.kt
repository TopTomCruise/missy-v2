package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #372：狀況更新逐項看也能左右滑、點兩側、點進度條翻件，不再放翻件按鈕。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatusPagerOneEntryTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun flipButtonsAt(index: Int): Int {
        val ui = catalogUi(T1StateId.S8)
        val pager = requireNotNull(ui.statusPager).copy(index = index)
        compose.setContent { T1CatalogScreen(ui.copy(statusPager = pager), actions = object : T1Actions {}) }
        compose.waitForIdle()
        // 畫面文字為了不留孤字會插 U+2060，比對前拿掉。
        return compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().count { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .map { it.text.replace("\u2060", "") }
                .any { it.startsWith("上一件") || it.startsWith("下一件") }
        }
    }

    @Test
    fun 狀況更新第一件沒有翻件按鈕() = assertEquals(0, flipButtonsAt(0))

    @Test
    fun 狀況更新第二件沒有翻件按鈕() = assertEquals(0, flipButtonsAt(1))
}
