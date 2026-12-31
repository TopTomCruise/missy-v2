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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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

/** 票 #498：問卷、示範、記第一個客戶的每個狀態出圖（360dp，100% 與 200%）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class OnboardingScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val generation = mutableIntStateOf(0)
    private val shown = mutableStateOf(onboardingStates.first().second)

    @Test
    fun captureAt100() = captureAll(1f)

    @Test
    fun captureAt200() = captureAll(2f)

    private fun captureAll(fontScale: Float) {
        // 面板是另一個視窗，只有系統字級它才吃得到。
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val actions = object : OnboardingActions {
            override fun retryStartup() = Unit
            override fun edit(field: OnboardingField, value: String) = Unit
            override fun editUrl(value: String) = Unit
            override fun finishQuestionnaire() = Unit
            override fun record(field: OnboardingField?) = Unit
            override fun micAnswered(granted: Boolean) = Unit
            override fun closeMicSheet() = Unit
            override fun cancelRecording() = Unit
            override fun finishRecording() = Unit
            override fun resendRecording() = Unit
            override fun discardRecording() = Unit
            override fun readUrl() = Unit
            override fun dismissUrlStatus() = Unit
            override fun openPicker() = Unit
            override fun closePicker() = Unit
            override fun retryDemo() = Unit
            override fun useGenericDemo() = Unit
            override fun resumeDemo() = Unit
            override fun endDemo() = Unit
            override fun addDemoTodo() = Unit
            override fun demoHome() = Unit
            override fun demoBrands() = Unit
            override fun demoDeal() = Unit
            override fun demoMissy() = Unit
            override fun closeCapture() = Unit
            override fun send(text: String) = true
            override fun speak() = Unit
            override fun feature(phrase: String) = Unit
            override fun dismissFeatures() = Unit
            override fun undoDismissFeatures() = Unit
            override fun openEditor() = Unit
            override fun closeEditor() = Unit
            override fun saveEditor(values: List<String>) = Unit
        }
        val app = object : T1Actions {}
        compose.setContent {
            key(generation.intValue) {
                val (view, home) = shown.value
                MissyTheme {
                    Box(Modifier.fillMaxSize()) {
                        if (view != null) {
                            OnboardingSky()
                            OnboardingPage(view, home, actions, app) {}
                        }
                    }
                }
            }
        }
        val out = File("build/reports/onboarding-498").apply { mkdirs() }
        val percent = (fontScale * 100).toInt()
        // 首頁多出來的幾塊要放在真首頁上拍，見 OnboardingJourneyTest。
        onboardingStates.filter { it.second.first != null }.forEachIndexed { index, (name, state) ->
            shown.value = state
            generation.intValue++
            compose.waitForIdle()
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
