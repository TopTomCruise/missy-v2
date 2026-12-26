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
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #434 截圖驗收：幫我盯著卡片（對話收合／展開、商機頁精簡）在 100% 與 130% 字級零截斷。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class WatchCardScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun captureWatchCardsAt100And130() {
        val quietWatch = WatchRule.newBuilder()
            .setWatchId("w_quiet")
            .setBrandName("山霧美業")
            .setDealId("deal_1")
            .setDealName("會員系統")
            .setKind(WatchKind.WATCH_KIND_QUIET_DAYS)
            .setState(WatchState.WATCH_STATE_ACTIVE)
            .setQuietDays(3)
            .setExpiresOn("2027-01-24")
            .build()
        val timeWatch = WatchRule.newBuilder()
            .setWatchId("w_time")
            .setBrandName("晴禾選品")
            .setDealId("deal_2")
            .setDealName("門市導入")
            .setKind(WatchKind.WATCH_KIND_AT_TIME)
            .setState(WatchState.WATCH_STATE_ACTIVE)
            .setTargetDate("2026-12-30")
            .setTimeOfDay("07:30")
            .setReminderText("問預算")
            .build()
        val mailWatch = WatchRule.newBuilder()
            .setWatchId("w_mail")
            .setBrandName("小島餐飲")
            .setDealId("deal_3")
            .setDealName("POS 導入")
            .setKind(WatchKind.WATCH_KIND_MAIL_REPLY)
            .setState(WatchState.WATCH_STATE_ACTIVE)
            .setContactLabel("老闆回信")
            .setExpiresOn("2027-01-24")
            .build()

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
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        WatchCard(watch = quietWatch, onUpdate = {}, onStop = {}, onResume = {})
                        WatchCard(watch = timeWatch, initiallyExpanded = true, onUpdate = {}, onStop = {}, onResume = {})
                        WatchCard(watch = mailWatch, onUpdate = {}, onStop = {}, onResume = {})
                        DealWatchSection(
                            dealId = "deal_1",
                            watches = listOf(quietWatch),
                            online = true,
                            onUpdate = { _, _ -> },
                            onStop = {},
                            onResume = {},
                        )
                    }
                }
            }
        }
        val out = File("build/reports/watch-434").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            overflow.clear()
            compose.waitForIdle()
            assertTrue("@$percent 有文字被截斷：${overflow.joinToString(" | ")}", overflow.isEmpty())
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "watch-cards-$percent.png").outputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
    }
}
