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
import com.toptomcruise.missy.v2.PendingMailCandidate
import com.toptomcruise.missy.v2.PendingMailItem
import com.toptomcruise.missy.v2.PendingMailKind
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

/** 票 #433 PR 3 截圖驗收：陌生寄件人、兩品牌來信與授權過期提醒在 100% 與 130% 字級零截斷。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class PendingMailScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun capturePendingMailsAndExpiryAt100And130() {
        val brandA = PendingMailCandidate.newBuilder().setBrandId("brand_a").setBrandName("山霧美業").build()
        val brandB = PendingMailCandidate.newBuilder().setBrandId("brand_b").setBrandName("小島餐飲").build()
        val pending = listOf(
            PendingMailItem.newBuilder()
                .setMailId("pm_amb")
                .setKind(PendingMailKind.PENDING_MAIL_KIND_AMBIGUOUS)
                .setSenderName("林經理")
                .setSenderEmail("lin@group.example")
                .setReceivedOn("2026-12-25")
                .setExcerpt("下週二方便對報價嗎？")
                .setExcerptIsSummary(true)
                .addCandidates(brandA)
                .addCandidates(brandB)
                .build(),
            PendingMailItem.newBuilder()
                .setMailId("pm_unk")
                .setKind(PendingMailKind.PENDING_MAIL_KIND_UNKNOWN)
                .setSenderName("陳店長")
                .setSenderEmail("chen@newshop.example")
                .setReceivedOn("2026-12-25")
                .setExcerpt("想詢問門市導入費用")
                .setExcerptIsSummary(false)
                .build(),
        )
        val actions = object : T1Actions {}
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
                        HomeBriefSection(
                            cards = emptyList(),
                            online = true,
                            actions = actions,
                            pendingMails = pending,
                            gmailExpiryNotice = "Gmail 授權已過期，7 天後將自動刪除從信讀來的紀錄；重新連接即可保留。",
                            brandChoices = listOf(brandA, brandB),
                        )
                    }
                }
            }
        }
        val out = File("build/reports/mail-433-3").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            overflow.clear()
            compose.waitForIdle()
            assertTrue("@$percent 有文字被截斷：${overflow.joinToString(" | ")}", overflow.isEmpty())
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "pending-mail-$percent.png").outputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
    }
}
