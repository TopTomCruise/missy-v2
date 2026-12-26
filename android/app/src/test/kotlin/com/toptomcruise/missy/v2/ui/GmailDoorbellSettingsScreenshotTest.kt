package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 票 #453 截圖驗收：設定頁「即時通知」狀態（運作中／未開通知讀取／未安裝）在 100% 與 130% 字級零截斷。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GmailDoorbellSettingsScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun captureDoorbellStatesAt100And130() {
        val actions = object : T1Actions {}
        val states = listOf(
            CallHelperView(kind = CallHelperKind.READY, notificationAccessGranted = true),
            CallHelperView(kind = CallHelperKind.READY, notificationAccessGranted = false),
            CallHelperView(kind = CallHelperKind.NOT_INSTALLED),
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale.floatValue),
                LocalTextOverflowProbe provides overflow,
            ) {
                MissyTheme {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(MissyColors.canvas)
                            .padding(MissySpacing.pageGutter),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
                    ) {
                        states.forEach { state ->
                            GmailDoorbellStatusSection(state, actions)
                        }
                    }
                }
            }
        }
        val out = File("build/reports/doorbell-453").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            overflow.clear()
            compose.waitForIdle()
            assertTrue("@$percent 有文字被截斷：${overflow.joinToString(" | ")}", overflow.isEmpty())
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "doorbell-$percent.png").outputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
    }
}
