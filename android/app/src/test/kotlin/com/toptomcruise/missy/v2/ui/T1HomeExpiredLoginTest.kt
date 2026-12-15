package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 過期時首頁一定看得到「用 Google 登入」（票 #40）：錄音槽落到「沒有麥克風權限」或
 * 「上一場中斷」那兩張卡時也一樣，按下去就是真的登入動作。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1HomeExpiredLoginTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private var signInCalls = 0

    private val actions = object : T1Actions {
        override fun signInWithGoogle() {
            signInCalls++
        }
    }

    @Test
    fun expiredWithMicrophoneDeniedStillShowsGoogleSignIn() {
        render(T1StateId.A3)
        compose.onNode(hasNormalized("沒有麥克風權限，無法錄音")).assertExists()
        compose.onNode(hasNormalized("用 Google 登入") and hasClickAction()).performScrollTo().assertExists()
    }

    @Test
    fun expiredWithInterruptedRecordingStillShowsGoogleSignIn() {
        render(T1StateId.B4)
        compose.onNode(hasNormalized("錄音在 14:32 中斷")).performScrollTo().assertExists()
        compose.onNode(hasNormalized("用 Google 登入") and hasClickAction()).performScrollTo().assertExists()
    }

    @Test
    fun theLoginEntryOnThoseCardsIsTheRealSignInAction() {
        render(T1StateId.A3)
        compose.onNode(hasNormalized("用 Google 登入") and hasClickAction()).performScrollTo().performClick()
        assertEquals(1, signInCalls)
        // 過期不是登出：同一張卡上原本的入口照樣在。
        compose.onNode(hasNormalized("去開啟麥克風") and hasClickAction()).performScrollTo().assertExists()
    }

    @Test
    fun notExpiredCardsKeepOnlyTheirOwnActions() {
        render(T1StateId.A3, expired = false)
        compose.onNode(hasNormalized("沒有麥克風權限，無法錄音")).assertExists()
        compose.onAllNodes(hasNormalized("用 Google 登入") and hasClickAction()).assertCountEquals(0)
    }

    private fun render(id: T1StateId, expired: Boolean = true) {
        val ui = catalogUi(id).let { it.copy(home = it.home.copy(expired = expired)) }
        compose.setContent { MissyTheme { HomeScreen(ui, actions) } }
        compose.waitForIdle()
    }

    /** 排版本會插 word joiner 與不換行空格；比對前先清掉。 */
    private fun hasNormalized(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace("\u2060", "").replace("\u00A0", " ").contains(text)
            }
        }
}
