package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #74 換頁共享元素：下一步（首頁草稿清單）與品牌頁的品牌字標互相接續；
 * 會後草稿已歸到卡按「看這兩個案子」進品牌頁時，品牌字標與案子短名稱同時接過去。
 * 只從 Compose UI（semantics 樹）觀察：過場中途共享元素只有一個、位置介於起訖之間，結束落在目標。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1SharedTransitionTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1Ui())
    private val driver = Driver(state)
    private val brandPage = catalogUi(T1StateId.S4).brandPage!!

    private fun render(ui: T1Ui, reduced: Boolean = false) {
        state.value = ui
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides reduced) {
                T1CatalogScreen(state.value, actions = driver)
            }
        }
        compose.waitForIdle()
    }

    private fun bounds(tag: String): Rect =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { node ->
            // sharedBounds 過場中元素會暫時離開目標父層的版面範圍；boundsInRoot 會被父層裁成 0，改量實際位置與尺寸。
            Rect(
                node.positionInRoot.x,
                node.positionInRoot.y,
                node.positionInRoot.x + node.size.width,
                node.positionInRoot.y + node.size.height,
            )
        }

    private fun count(tag: String): Int =
        compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun screenCount(screen: String): Int =
        compose.onAllNodesWithTag("missy-screen:$screen", useUnmergedTree = true).fetchSemanticsNodes().size

    private fun advanceFrames(frames: Int) {
        repeat(frames) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun assertBetween(label: String, mid: Rect, start: Rect, end: Rect) {
        val mx = mid.center.x
        val sx = start.center.x
        val ex = end.center.x
        val my = mid.center.y
        val sy = start.center.y
        val ey = end.center.y
        val xMoved = abs(ex - sx) > 8f
        val yMoved = abs(ey - sy) > 8f
        assertTrue("$label 起訖位置相同，無法驗中途：start=$start end=$end", xMoved || yMoved)
        if (xMoved) {
            assertTrue("$label x 應介於起訖之間：mid=$mx start=$sx end=$ex", mx > min(sx, ex) + 1f && mx < max(sx, ex) - 1f)
        }
        if (yMoved) {
            assertTrue("$label y 應介於起訖之間：mid=$my start=$sy end=$ey", my > min(sy, ey) + 1f && my < max(sy, ey) - 1f)
        }
    }

    private fun captureBitmap(): android.graphics.Bitmap {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(android.graphics.Canvas(bitmap)) }
        return bitmap
    }

    private fun assertFadeBlend(label: String, mid: Int, start: Int, end: Int) {
        fun channels(color: Int) = intArrayOf((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF)
        val s = channels(start)
        val e = channels(end)
        val m = channels(mid)
        assertTrue("$label 起訖像素應不同：start=${Integer.toHexString(start)} end=${Integer.toHexString(end)}", (0..2).any { abs(s[it] - e[it]) > 8 })
        assertTrue(
            "$label 中途應是透明度混合，不是硬切：start=${Integer.toHexString(start)} mid=${Integer.toHexString(mid)} end=${Integer.toHexString(end)}",
            (0..2).any { abs(m[it] - s[it]) > 3 } && (0..2).any { abs(m[it] - e[it]) > 3 },
        )
    }

    @Test
    fun homeToBrandShareBrandMonogramMidAndLand() {
        render(catalogUi(T1StateId.D1).copy(brandPage = brandPage))
        val tag = "shared-brand-monogram"
        val start = bounds(tag)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("nav-brands").performClick()
        advanceFrames(12)
        assertEquals("底部導覽進品牌中途共享字標只能有一個", 1, count(tag))
        val mid = bounds(tag)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals("底部導覽進品牌結束共享字標只能有一個", 1, count(tag))
        val end = bounds(tag)
        assertTrue("字標應移到品牌頁標題：start=$start end=$end", abs(end.center.x - start.center.x) > 4f || abs(end.center.y - start.center.y) > 4f)
        assertBetween("首頁→品牌頁品牌字標", mid, start, end)
        val density = compose.activity.resources.displayMetrics.density
        assertEquals("品牌頁字標停在 16dp 頁邊", 16f * density, end.left, 1.5f)
        assertEquals("品牌頁字標是詳情標題 52dp", 52f * density, end.width, 1.5f)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun brandToHomeShareBrandMonogramMidAndLand() {
        render(catalogUi(T1StateId.D1).copy(screen = T1Screen.Brand, brandPage = brandPage))
        val tag = "shared-brand-monogram"
        val start = bounds(tag)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("nav-next").performClick()
        advanceFrames(14)
        assertEquals("品牌頁底部導覽回首頁中途共享字標只能有一個", 1, count(tag))
        val mid = bounds(tag)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals("品牌頁底部導覽回首頁結束共享字標只能有一個", 1, count(tag))
        val end = bounds(tag)
        assertTrue("字標應回到首頁草稿卡：start=$start end=$end", abs(end.center.x - start.center.x) > 4f || abs(end.center.y - start.center.y) > 4f)
        assertBetween("品牌頁→首頁品牌字標", mid, start, end)
        val density = compose.activity.resources.displayMetrics.density
        assertEquals("回首頁卡片字標在 16dp 頁邊＋20dp 卡內距", 36f * density, end.left, 1.5f)
        assertEquals("回首頁字標是列尺寸 28dp", 28f * density, end.width, 1.5f)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun draftToBrandSharesBrandMonogramAndDealShortNameMidAndLand() {
        render(catalogUi(T1StateId.S2).copy(brandPage = brandPage))
        val monoTag = "shared-brand-monogram"
        val dealTag = "shared-deal-short:deal_web"
        val startMono = bounds(monoTag)
        val startDeal = bounds(dealTag)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deal-open-brand").performClick()
        advanceFrames(12)
        assertEquals("過場中途品牌字標只能有一個", 1, count(monoTag))
        assertEquals("過場中途案子短名稱只能有一個", 1, count(dealTag))
        val midMono = bounds(monoTag)
        val midDeal = bounds(dealTag)
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()
        assertEquals("過場結束品牌字標只能有一個", 1, count(monoTag))
        assertEquals("過場結束案子短名稱只能有一個", 1, count(dealTag))
        val endMono = bounds(monoTag)
        val endDeal = bounds(dealTag)
        assertTrue(
            "品牌字標應變形或移動：start=$startMono end=$endMono",
            abs(endMono.center.x - startMono.center.x) > 4f ||
                abs(endMono.center.y - startMono.center.y) > 4f ||
                abs(endMono.width - startMono.width) > 4f,
        )
        assertTrue("案子短名稱應移動：start=$startDeal end=$endDeal", abs(endDeal.center.x - startDeal.center.x) > 4f || abs(endDeal.center.y - startDeal.center.y) > 4f)
        assertBetween("草稿→品牌品牌字標", midMono, startMono, endMono)
        assertBetween("草稿→品牌案子短名稱", midDeal, startDeal, endDeal)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun reducedMotionHomeToBrandFadesInPlaceWithin150ms() {
        render(catalogUi(T1StateId.D1).copy(brandPage = brandPage), reduced = true)
        val tag = "shared-brand-monogram"
        val start = bounds(tag)
        val probeX = 42
        val probeY = 160
        val startPixel = captureBitmap().getPixel(probeX, probeY)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("nav-brands").performClick()
        compose.waitForIdle()
        advanceFrames(4)
        assertEquals("移除動畫中途兩個畫面都還在淡換", 1, screenCount("Home"))
        assertEquals("移除動畫中途兩個畫面都還在淡換", 1, screenCount("Brand"))
        assertEquals("移除動畫中途畫面不位移（首頁）", 0f, bounds("missy-screen:Home").left, 1f)
        assertEquals("移除動畫中途畫面不位移（品牌頁）", 0f, bounds("missy-screen:Brand").left, 1f)
        assertEquals("移除動畫中途共享字標只能有一個", 1, count(tag))
        val mid = bounds(tag)
        val midPixel = captureBitmap().getPixel(probeX, probeY)
        assertTrue("移除動畫時字標不應在起訖之間移動：start=$start mid=$mid", mid.center != start.center)
        val density = compose.activity.resources.displayMetrics.density
        assertEquals("移除動畫時字標直接落在目標位置（不位移）", 16f * density, mid.left, 1.5f)
        assertEquals("移除動畫時字標直接落在目標尺寸（不縮放）", 52f * density, mid.width, 1.5f)
        advanceFrames(8)
        assertEquals("移除動畫 150ms 內淡完（來源畫面收起）", 0, screenCount("Home"))
        assertEquals("移除動畫後留在目標畫面", 1, screenCount("Brand"))
        assertEquals("移除動畫結束共享字標只能有一個", 1, count(tag))
        val end = bounds(tag)
        assertEquals("移除動畫結束字標落在目標位置", mid.left, end.left, 0.5f)
        assertEquals("移除動畫結束字標落在目標位置", mid.top, end.top, 0.5f)
        val endPixel = captureBitmap().getPixel(probeX, probeY)
        assertFadeBlend("首頁→品牌頁移除動畫", midPixel, startPixel, endPixel)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun reducedMotionDraftToBrandFadesBothSharedElementsInPlace() {
        render(catalogUi(T1StateId.S2).copy(brandPage = brandPage), reduced = true)
        val monoTag = "shared-brand-monogram"
        val dealTag = "shared-deal-short:deal_web"
        val startMono = bounds(monoTag)
        val startDeal = bounds(dealTag)
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deal-open-brand").performClick()
        compose.waitForIdle()
        advanceFrames(4)
        assertEquals("移除動畫中途草稿畫面還在淡換", 1, screenCount("Draft"))
        assertEquals("移除動畫中途品牌畫面還在淡換", 1, screenCount("Brand"))
        assertEquals("移除動畫中途畫面不位移", 0f, bounds("missy-screen:Brand").left, 1f)
        assertEquals("移除動畫中途品牌字標只能有一個", 1, count(monoTag))
        assertEquals("移除動畫中途案子短名稱只能有一個", 1, count(dealTag))
        val midMono = bounds(monoTag)
        val midDeal = bounds(dealTag)
        assertTrue("移除動畫時字標不應移動：start=$startMono mid=$midMono", midMono.center != startMono.center)
        assertTrue("移除動畫時短名稱不應移動：start=$startDeal mid=$midDeal", midDeal.center != startDeal.center)
        advanceFrames(8)
        assertEquals("移除動畫 150ms 內淡完（草稿畫面收起）", 0, screenCount("Draft"))
        assertEquals("移除動畫後留在品牌頁", 1, screenCount("Brand"))
        val endMono = bounds(monoTag)
        val endDeal = bounds(dealTag)
        assertEquals("移除動畫字標直接落在品牌頁位置", endMono.left, midMono.left, 0.5f)
        assertEquals("移除動畫字標直接落在品牌頁位置", endMono.top, midMono.top, 0.5f)
        assertEquals("移除動畫短名稱直接落在品牌頁位置", endDeal.left, midDeal.left, 0.5f)
        assertEquals("移除動畫短名稱直接落在品牌頁位置", endDeal.top, midDeal.top, 0.5f)
        compose.mainClock.autoAdvance = true
    }

    private class Driver(private val state: MutableState<T1Ui>) : T1Actions {
        override fun openDraftById(draftId: String, tab: DraftTab) {
            state.value = state.value.copy(screen = T1Screen.Draft, tab = tab)
        }

        override fun backHome() {
            state.value = state.value.copy(screen = T1Screen.Home)
        }

        override fun openBrand(brandId: String) {
            state.value = state.value.copy(screen = T1Screen.Brand)
        }

        override fun openBrands() {
            state.value = state.value.copy(screen = T1Screen.Brand)
        }
    }
}
