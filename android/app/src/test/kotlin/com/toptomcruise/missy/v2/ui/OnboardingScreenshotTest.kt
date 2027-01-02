package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performScrollTo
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

/** 票 #498：問卷、示範、記第一個客戶的每個狀態出圖（360×740，100%、130%、200%）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class OnboardingScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val statusTags = listOf("URL", "FILE").flatMap { kind ->
        ReadingStatus.entries.map { "onboarding-${kind.lowercase()}-status:${it.name}" }
    }

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf(onboardingStates.first().second)

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun captureWideAt100() = captureAll(1f, "wide")

    @Test
    fun captureAt100() = captureAll(1f)

    @Test
    fun captureAt130() = captureAll(1.3f)

    @Test
    fun captureAt200() = captureAll(2f)

    private fun captureAll(fontScale: Float, folder: String = "") {
        // 面板是另一個視窗，只有系統字級它才吃得到。
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val app = object : T1Actions {}
        compose.setContent {
            key(generation.intValue) {
                val (view, home) = shown.value
                MissyTheme {
                    Box(Modifier.fillMaxSize()) {
                        if (view != null) {
                            OnboardingSky()
                            OnboardingPage(view, home, noOnboardingActions, app) {}
                        }
                    }
                }
            }
        }
        val out = File("build/reports/onboarding-498", folder).apply { mkdirs() }
        val percent = (fontScale * 100).toInt()
        // 首頁多出來的幾塊要放在真首頁上拍，見 OnboardingJourneyTest。
        onboardingStates.filter { it.second.first != null }.forEachIndexed { index, (name, state) ->
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
            // 讀取結果在問卷下半部：捲進畫面才拍得到。
            statusTags.forEach { tag ->
                val status = compose.onAllNodes(hasTestTag(tag))
                if (status.fetchSemanticsNodes().isNotEmpty()) status[0].performScrollTo()
            }
            compose.capture(File(out, "%02d-%s-%d.png".format(index, name, percent)))
        }
    }
}

/** 畫面本身，上面有面板就再疊上面板。 */
internal fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, T1TestHostActivity>.capture(file: File) {
    waitForIdle()
    val view = activity.window.decorView
    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
    runOnUiThread {
        val canvas = Canvas(bitmap)
        view.draw(canvas)
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
    }
    file.parentFile?.mkdirs()
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
