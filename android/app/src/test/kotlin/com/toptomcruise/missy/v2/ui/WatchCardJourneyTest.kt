package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 票 #434：對話卡片展開修改、停掉與復原、商機頁「Missy 在盯」顯示與隱藏。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class WatchCardJourneyTest {
    @get:Rule
    val rule = createAndroidComposeRule<T1TestHostActivity>()

    private fun sampleWatch(
        id: String = "watch_1",
        state: WatchState = WatchState.WATCH_STATE_ACTIVE,
        quietDays: Int = 3,
    ): WatchRule = WatchRule.newBuilder()
        .setWatchId(id)
        .setBrandId("brand_shanwu")
        .setBrandName("山霧美業")
        .setDealId("deal_1")
        .setDealName("會員系統")
        .setKind(WatchKind.WATCH_KIND_QUIET_DAYS)
        .setState(state)
        .setQuietDays(quietDays)
        .setExpiresOn("2027-01-24")
        .setRevision(1L)
        .build()

    @Test
    fun `點卡片展開改天數、停掉收成不盯了、按復原恢復`() {
        var watch by mutableStateOf(sampleWatch())
        var lastUpdate: UpdateWatchRequest? = null
        var stopped = false
        var resumed = false

        rule.setContent {
            MissyTheme {
                WatchCard(
                    watch = watch,
                    solo = false,
                    onUpdate = { req ->
                        lastUpdate = req
                        watch = watch.toBuilder().setQuietDays(req.quietDays).setRevision(watch.revision + 1).build()
                    },
                    onStop = {
                        stopped = true
                        watch = watch.toBuilder().setState(WatchState.WATCH_STATE_STOPPED).build()
                    },
                    onResume = {
                        resumed = true
                        watch = watch.toBuilder().setState(WatchState.WATCH_STATE_ACTIVE).build()
                    },
                )
            }
        }

        // 預設收合：看得到品牌・商機、摘要與結束日
        rule.onNodeWithText(noOrphan("山霧美業・會員系統")).assertIsDisplayed()
        rule.onNodeWithText(noOrphan("${numberWithUnit(3, "天")}沒有新往來，就提醒你")).assertIsDisplayed()
        rule.onNodeWithText(noOrphan("盯到 ${numberWithUnit(1, "月")} ${numberWithUnit(24, "日")}")).assertIsDisplayed()

        // 點卡片展開 → 選「5 天」→ 立即更新
        rule.onNodeWithTag("watch-hit:watch_1").performClick()
        rule.onNodeWithText(numberWithUnit(5, "天")).performClick()
        assertEquals(5, lastUpdate?.quietDays)
        rule.onNodeWithText(noOrphan("${numberWithUnit(5, "天")}沒有新往來，就提醒你")).assertIsDisplayed()

        // 點「停掉」→ 收成「不盯了」＋「復原」
        rule.onNodeWithTag("watch-stop:watch_1").performClick()
        assertTrue(stopped)
        rule.onNodeWithTag("watch-stopped:watch_1").assertIsDisplayed()
        rule.onNodeWithText(noOrphan("不盯了")).assertIsDisplayed()

        // 點「復原」→ 回到原本的卡片
        rule.onNodeWithTag("watch-resume:watch_1").performClick()
        assertTrue(resumed)
        rule.onNodeWithTag("watch-card:watch_1").assertIsDisplayed()
    }

    @Test
    fun `商機頁沒有在盯就不出現區段；有在盯就顯示精簡卡（省略品牌列）`() {
        var watches by mutableStateOf(emptyList<WatchRule>())
        rule.setContent {
            MissyTheme {
                Column(Modifier.padding(16.dp)) {
                    DealWatchSection(
                        dealId = "deal_1",
                        watches = watches,
                        online = true,
                        onUpdate = { _, _ -> },
                        onStop = {},
                        onResume = {},
                    )
                }
            }
        }
        rule.onNodeWithTag("deal-watch-section").assertDoesNotExist()

        watches = listOf(sampleWatch())
        rule.onNodeWithTag("deal-watch-section").assertIsDisplayed()
        rule.onNodeWithText("Missy 在盯").assertIsDisplayed()
        rule.onNodeWithText(noOrphan("${numberWithUnit(3, "天")}沒有新往來，就提醒你")).assertIsDisplayed()
        rule.onNodeWithText(noOrphan("山霧美業・會員系統")).assertDoesNotExist()
    }

    @Test
    fun `130 字級展開後仍可操作不崩潰`() {
        rule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.3f)) {
                MissyTheme {
                    WatchCard(
                        watch = WatchRule.newBuilder()
                            .setWatchId("w_time")
                            .setBrandName("晴禾選品")
                            .setDealName("門市導入")
                            .setKind(WatchKind.WATCH_KIND_AT_TIME)
                            .setState(WatchState.WATCH_STATE_ACTIVE)
                            .setTargetDate("2026-12-30")
                            .setTimeOfDay("07:30")
                            .setReminderText("問預算")
                            .build(),
                        initiallyExpanded = true,
                        onUpdate = {},
                        onStop = {},
                        onResume = {},
                    )
                }
            }
        }
        rule.onNodeWithText(noOrphan("晴禾選品・門市導入")).assertIsDisplayed()
        rule.onNodeWithText("哪一天").assertIsDisplayed()
        rule.onNodeWithText("幾點").assertIsDisplayed()
        rule.onNodeWithText(noOrphan("提醒完就結束")).assertIsDisplayed()
    }

    @Test
    fun `回信追蹤對不到人時卡片直接寫這家任何人回信都會告訴你`() {
        rule.setContent {
            MissyTheme {
                WatchCard(
                    watch = WatchRule.newBuilder()
                        .setWatchId("w_any")
                        .setBrandName("山霧美業")
                        .setKind(WatchKind.WATCH_KIND_MAIL_REPLY)
                        .setState(WatchState.WATCH_STATE_ACTIVE)
                        .setAnySender(true)
                        .setExpiresOn("2027-01-24")
                        .build(),
                    onUpdate = {},
                    onStop = {},
                    onResume = {},
                )
            }
        }
        rule.onNodeWithText(noOrphan("這家任何人回信都會告訴你")).assertIsDisplayed()
    }
}
