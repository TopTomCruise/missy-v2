package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 輸入框裡一行字要上下置中；多行和高的輸入框照舊從上面開始。量畫出來的字，不看版面參數。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class T1InputAlignmentTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun 一行字上下置中() {
        show()
        for (tag in listOf("typed", "placeholder", "single")) {
            val (above, below) = gaps(tag)
            assertTrue("$tag 上面 $above px、下面 $below px", abs(above - below) <= 4)
        }
    }

    @Test
    fun 多行和高的輸入框從上面開始() {
        show()
        val (two, _) = gaps("two-lines")
        val (tall, under) = gaps("tall")
        assertTrue("兩行：上面 $two px", two <= 32)
        assertTrue("高框：上面 $tall px、下面 $under px", tall <= 32 && under > tall * 3)
    }

    private fun show() {
        compose.setContent {
            MissyTheme {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    T1Input("霽雲算力", {}, Modifier.testTag("typed"))
                    T1Input("", {}, Modifier.testTag("placeholder"), placeholder = "想怎麼說都可以")
                    T1Input("霽雲算力", {}, Modifier.testTag("single"), singleLine = true)
                    T1Input("霽雲算力\n伺服器租賃", {}, Modifier.testTag("two-lines"))
                    T1Input("霽雲算力", {}, Modifier.testTag("tall"), minHeight = 120.dp)
                }
            }
        }
        compose.waitForIdle()
    }

    /** 字的上緣到框頂、下緣到框底各幾個像素。 */
    private fun gaps(tag: String): Pair<Int, Int> {
        val box = compose.onNode(hasTestTag(tag)).fetchSemanticsNode().boundsInWindow
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val top = box.top.toInt()
        val bottom = box.bottom.toInt()
        // 避開外框線和圓角。
        val rows = (top + 6 until bottom - 6).filter { y ->
            (box.left.toInt() + 24 until box.right.toInt() - 24).any { x -> Color.luminance(bitmap.getPixel(x, y)) < 0.6f }
        }
        return (rows.first() - top) to (bottom - 1 - rows.last())
    }
}
