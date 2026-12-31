package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 示意稿每個狀態都有一個測試；同一測試在 412dp 寬下跑 100% 與 130% 字級。
 * 文字只要被截斷（hasVisualOverflow）就會進 LocalTextOverflowProbe，測試直接轉紅。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1CatalogRenderTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val overflow = mutableStateListOf<String>()

    private fun render(id: T1StateId) {
        scale.floatValue = 1f
        overflow.clear()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale.floatValue),
                LocalTextOverflowProbe provides overflow,
            ) {
                T1CatalogApp(id)
            }
        }
        verify(id, "100%")
        scale.floatValue = 1.3f
        overflow.clear()
        compose.waitForIdle()
        verify(id, "130%")
    }

    private fun verify(id: T1StateId, fontScale: String) {
        val tag = "t1:${id.name}"
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 5_000)
        compose.onNodeWithTag(tag).assertIsDisplayed()
        val marker = marker(id)
        compose.waitUntil(5_000) {
            compose.onAllNodes(markerMatcher(marker)).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "${id.name} @$fontScale 有文字被截斷：${overflow.joinToString(" | ")}",
            overflow.isEmpty(),
        )
    }

    private fun marker(id: T1StateId): String = when (id) {
        T1StateId.CI_SETTINGS -> "公司資料"
        T1StateId.CI_LIST -> "搜尋內容或來源"
        T1StateId.CI_LIST_SEARCH -> "SL-240"
        T1StateId.CI_LIST_SEARCH_EMPTY -> "找不到「海外」"
        T1StateId.CI_LIST_FILTER_DISABLED -> "活動已結束"
        T1StateId.CI_EMPTY -> "還沒有公司資料"
        T1StateId.CI_DETAIL -> "讓 Missy 回答時使用"
        T1StateId.CI_DETAIL_URL -> "senchuan.example/support"
        T1StateId.CI_DETAIL_SPOKEN -> "看原話"
        T1StateId.CI_SOURCE_PREVIEW -> "原文："
        T1StateId.CI_EDIT -> "原本來源"
        T1StateId.CI_EDIT_DISCARD -> "放棄這次修改？"
        T1StateId.CI_DETAIL_DISABLED -> "回答不會用到，內容仍保留"
        T1StateId.CI_DELETE_CONFIRM -> "刪除這則公司資料？"
        T1StateId.CI_DELETED_TOAST -> "已刪除「價格」"
        T1StateId.CI_RECENTLY_DELETED -> "復原這則"
        T1StateId.CI_DETAIL_UNCERTAIN -> "來源讀不清楚，待確認"
        T1StateId.CI_OFFLINE_LIST -> "目前沒有網路"
        T1StateId.CI_OFFLINE_EDIT -> "還沒存到"
        T1StateId.A0 -> "用 Google 登入"
        T1StateId.A0E -> "登入沒有成功"
        T1StateId.A1 -> "開始錄音"
        T1StateId.A3 -> "沒有麥克風權限"
        T1StateId.A4 -> "手機空間不太夠"
        T1StateId.A5 -> "晴禾選品・五店擴點討論"
        T1StateId.A6 -> "今天沒有下一場了。"
        T1StateId.A7 -> "現在錄一場"
        T1StateId.A8 -> "已更新"
        T1StateId.B1 -> "錄音中"
        T1StateId.B2 -> "收不到聲音"
        T1StateId.B3 -> "停止錄音？"
        T1StateId.B4 -> "錄音在 14:32 中斷"
        T1StateId.C1 -> "正在轉逐字稿"
        T1StateId.C2 -> "等網路中"
        T1StateId.C3 -> "有一段轉不出來"
        T1StateId.C4 -> "逐字稿好了，正在整理"
        T1StateId.C5 -> "比平常久一點"
        T1StateId.C6 -> "摘要還沒整理出來"
        T1StateId.C7 -> "今天的整理次數用完了"
        T1StateId.C8 -> "正在轉逐字稿"
        T1StateId.C9 -> "這段錄音沒有聽到說話"
        T1StateId.C9T -> "這段錄音沒有聽到說話"
        T1StateId.C10 -> "等網路中"
        T1StateId.D0 -> "會後草稿好了"
        T1StateId.D1 -> "會後草稿好了"
        T1StateId.D1B -> "可能是私人"
        T1StateId.D1P -> "逐項處理"
        T1StateId.D2 -> "待查"
        T1StateId.D2B -> "可能是私人"
        T1StateId.D2D -> "刪除這份草稿？"
        T1StateId.D2M -> "刪除這份草稿？"
        T1StateId.SKIP_A2 -> "略過 1 通未整理的通話"
        T1StateId.SKIP_A3 -> "略過 3 通未整理的通話"
        T1StateId.SKIP_A4 -> "略過 9 通未整理的通話"
        T1StateId.SKIP_A5 -> "正在判斷"
        T1StateId.SKIP_B1 -> "這是業務通話"
        T1StateId.SKIP_B2 -> "王淑芬"
        T1StateId.SKIP_B3 -> "只剩紀錄"
        T1StateId.SKIP_B4 -> "沒有留下略過的原因"
        T1StateId.SKIP_B5 -> "公司電話 M+"
        T1StateId.SKIP_B6 -> "錄音保留到今天"
        T1StateId.SKIP_B7 -> "錄音已到期"
        T1StateId.SKIP_B8 -> "正在救回"
        T1StateId.SKIP_B9 -> "沒有網路，先留著"
        T1StateId.SKIP_B10 -> "目前沒有以後都略過的人"
        T1StateId.SKIP_B11 -> "已取消以後都略過"
        T1StateId.SKIP_B12 -> "陳怡君（廠商）"
        T1StateId.SKIP_D2 -> "以後都略過這個對象"
        T1StateId.SKIP_D3 -> "刪除這份草稿？"
        T1StateId.SKIP_D4 -> "已刪除草稿"
        T1StateId.SKIP_D5 -> "已刪除草稿，以後都略過林美玲"
        T1StateId.SKIP_D8 -> "刪除這份草稿？"
        T1StateId.SKIP_R1 -> "0987654321"
        T1StateId.SKIP_R2 -> "以後都略過"
        T1StateId.D2W -> "正在送出"
        T1StateId.D3 -> "確認無誤"
        T1StateId.D3S -> "你補的"
        T1StateId.D3E -> "確認無誤"
        T1StateId.D4 -> "部分內容"
        T1StateId.D13 -> "這場確認了"
        T1StateId.D13F -> "確認無誤"
        T1StateId.D13N -> "這場確認了"
        T1StateId.D5, T1StateId.D5H -> "整理 POS 欄位對照表寄給林經理"
        T1StateId.D5L -> "已移到稍後"
        T1StateId.D5O -> "送出"
        T1StateId.D5Q -> "已依你的回覆改期限"
        T1StateId.D5R -> "這裡在別處改過"
        T1StateId.D5A -> "再送一次會用你的內容"
        T1StateId.D5X -> "已收掉"
        T1StateId.D6 -> "已移除這張待辦卡"
        T1StateId.D12 -> "這場都處理好了"
        T1StateId.D12A -> "已加入待辦"
        T1StateId.D7 -> "今日門市導入訪談重點與下週三對齊"
        T1StateId.D7G -> "謝謝今天撥空"
        T1StateId.D7E -> "主旨"
        T1StateId.D7A -> "POS欄位對照表.xlsx"
        T1StateId.D7L -> "由你在 LINE 送出"
        T1StateId.D8 -> "離線"
        T1StateId.D9 -> "還沒送出"
        T1StateId.D10 -> "有新建議"
        T1StateId.D7R -> "採用這段"
        T1StateId.D11 -> "Missy 記住的詞 3"
        T1StateId.D11T -> "我們現在線上店用九一APP"
        T1StateId.D11G -> "改錯字"
        T1StateId.D11W -> "改成"
        T1StateId.D11A -> "已改 3 處"
        T1StateId.D11V -> "修正用詞"
        T1StateId.D11F -> "正確的詞"
        T1StateId.D11E -> "原本聽到的詞"
        T1StateId.D11S -> "這段是誰說的？"
        T1StateId.D11N -> "講者改名"
        T1StateId.D11P -> "已把這 3 段"
        T1StateId.D11Q -> "全場 7 段一起改"
        T1StateId.D11D -> "已拆成兩段"
        T1StateId.E1 -> "播放"
        T1StateId.E1P -> "停止"
        T1StateId.E1F -> "這段原音暫時打不開"
        T1StateId.E2 -> "原音已在"
        T1StateId.E3 -> "這段原話已在"
        T1StateId.E4 -> "原始音檔僅存於原錄音裝置"
        T1StateId.F1 -> "開始錄音"
        T1StateId.F2 -> "先以兩家旗艦門市導入"
        T1StateId.F3 -> "先合作一檔換季活動"
        T1StateId.F4 -> "正在轉逐字稿"
        T1StateId.F5 -> "正在錄音"
        T1StateId.F6 -> "還有 1 封信稿沒寄"
        T1StateId.F7 -> "錄音在 14:32 中斷"
        T1StateId.FP -> "逐項處理"
        T1StateId.S1 -> "這場是"
        T1StateId.S2 -> "已移到"
        T1StateId.S3 -> "這場是哪個商機"
        T1StateId.S5 -> "Missy 直接歸到這裡"
        T1StateId.S3Q -> "晴禾生活"
        T1StateId.S3A -> "＋ 新增『山霧設計』"
        T1StateId.S3N -> "已有同名"
        T1StateId.S3I -> "品牌名稱最多 40 字"
        T1StateId.S3O -> "沒有網路，連上後再試"
        T1StateId.S4 -> "五店擴點"
        T1StateId.S9 -> "客戶在意的事"
        T1StateId.S9C -> "五店同月上線"
        T1StateId.S9L -> "明天 09:00 再問你一次"
        T1StateId.S9F -> "客戶在意的事"
        T1StateId.S27, T1StateId.S27H -> "整理 POS 欄位對照表寄給林經理"
        T1StateId.S27U -> "已完成"
        T1StateId.S28 -> "貼上 LINE、Email，或打一句"
        T1StateId.S29 -> "林經理 12/22 15:42"
        T1StateId.S30 -> "整理中…"
        T1StateId.S31 -> "看不出要更新什麼"
        T1StateId.S32 -> "沒有網路，內容還在"
        T1StateId.S33 -> "要放棄這段內容嗎？"
        T1StateId.S8 -> "建議新增"
        T1StateId.S23 -> "逐項處理（2 項）"
        T1StateId.S24 -> "已更新案情"
        T1StateId.S25 -> "已復原"
        T1StateId.G1 -> "五店擴點"
        T1StateId.G2 -> "已連接"
        T1StateId.G3 -> "Gmail 授權已過期"
        T1StateId.G4 -> "連接中…"
        T1StateId.G5 -> "再試一次"
        T1StateId.CAL10 -> "讀取的行事曆"
        T1StateId.CAL11 -> "未允許"
        T1StateId.CAL12 -> "手機上的行事曆"
        T1StateId.CAL13 -> "這次沒有讀成功"
        T1StateId.N3 -> "整理 POS 欄位對照表"
        T1StateId.N10 -> "這件不會再提醒。"
        T1StateId.N12 -> "這件已移除"
        T1StateId.H1 -> "通話自動錄音"
        T1StateId.H2 -> "可用"
        T1StateId.H3 -> "正在確認手機上的通話錄音助手"
        T1StateId.H4 -> "還沒安裝助手"
        T1StateId.H4D -> "V2 版錄音助手尚未開放下載。"
        T1StateId.H5 -> "還沒完成配對"
        T1StateId.H6 -> "要更新助手"
        T1StateId.H6D -> "V2 版錄音助手尚未提供更新下載。"
        T1StateId.H7 -> "助手目前無法使用"
        T1StateId.H8 -> "通話結束後自動交給 Missy"
        T1StateId.H9 -> "無法確認助手來源"
        T1StateId.H10 -> "讀不到助手狀態"
        T1StateId.K1 -> "還沒有聯絡人"
        T1StateId.K2 -> "陳怡君"
        T1StateId.K3 -> "林彥廷"
        T1StateId.K4 -> "新增聯絡人"
        T1StateId.K5 -> "收起欄位"
        T1StateId.K6 -> "看既有聯絡人"
        T1StateId.K7 -> "離開編輯？"
        T1StateId.K8 -> "沒有儲存，內容都還在。"
        T1StateId.K9 -> "儲存中…"
        T1StateId.K10 -> "編輯聯絡人"
        T1StateId.K11 -> "週年活動"
        T1StateId.K12 -> "沒有 Email"
        T1StateId.K13 -> "選收件人"
        T1StateId.K14 -> "lin@qinghe.example"
        T1StateId.K15 -> "聯絡人已存好，信稿沒有更新，可以再試一次"
        T1StateId.K16 -> "收件人有變動，請再選一次"
        T1StateId.K17 -> "新光茶飲"
        T1StateId.K18 -> "沒有網路，連上後再試"
        T1StateId.K19 -> "還沒有品牌"
        T1StateId.K20 -> "自己輸入"
        T1StateId.K21 -> "辨識名片中"
        T1StateId.K22 -> "核對名片"
        T1StateId.K23 -> "辨識沒有成功"
        T1StateId.K24 -> "這張照片讀不到"
        T1StateId.K25 -> "沒有相機權限"
        T1StateId.K26 -> "沒有認出欄位，可以自己填"
        T1StateId.K27 -> "離開核對？"
        T1StateId.K28 -> "雲端現在的內容"
        T1StateId.K29 -> "這筆聯絡人已在其他裝置刪除"
        T1StateId.K30 -> "刪除沒有送出，聯絡人還在"
        T1StateId.K31 -> "沒有刪除"
        T1StateId.CALL_C7 -> "沒有網路，連上後再試"
        T1StateId.K32 -> "雲端現在的內容"
        T1StateId.K33 -> "晴禾選品"
        T1StateId.K34 -> "加入 35 家"
        T1StateId.K35 -> "加入了 3 家"
        T1StateId.S34 -> "階段紀錄"
        T1StateId.S35 -> "清除"
        T1StateId.S36 -> "略過"
        T1StateId.S37 -> "忽略"
        T1StateId.S38 -> "Missy 記的"
        T1StateId.S39 -> "Missy 建議"
        T1StateId.CALL_C7X -> "雲端現在的內容"
        T1StateId.ARM_A1 -> "今天有行程要勾選"
        T1StateId.ARM_A2 -> "待錄中"
        T1StateId.ARM_B1 -> "啟用待錄"
        T1StateId.ARM_B2 -> "模型正在看今天的行程"
        T1StateId.ARM_B4 -> "今天已啟用"
        T1StateId.ARM_B5 -> "其他 2 場不錄"
        T1StateId.ARM_B6 -> "沒有麥克風權限"
        T1StateId.ARM_B7 -> "通知未允許"
        T1StateId.ARM_B8 -> "未允許讀取行事曆"
        T1StateId.ARM_B9 -> "還沒有勾選行事曆"
        T1StateId.ARM_B11 -> "讀取的行事曆"
        T1StateId.ARM_B12 -> "模型連不上，重複行程照上次"
        T1StateId.ARM_B13 -> "今天沒有會自動錄的行程"
        T1StateId.CALL_C4 -> "這通電話是哪個品牌？"
        T1StateId.CALL_C5 -> "記住這支電話？"
        T1StateId.CALL_C6 -> "姓名待補"
        T1StateId.CALL_C9 -> "這通 LINE 通話是哪個品牌？"
        T1StateId.CALL_C10 -> "記住這個 LINE 名稱？"
    }

    private fun markerMatcher(marker: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $marker") { node ->
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { texts += it }
            texts.any { normalize(it).contains(normalize(marker)) }
        }

    private fun normalize(text: String): String = text.replace("\u2060", "").replace("\u00A0", " ")


    @Test
    fun a0() = render(T1StateId.A0)

    @Test
    fun a0e() = render(T1StateId.A0E)

    @Test
    fun a1() = render(T1StateId.A1)

    @Test
    fun a3() = render(T1StateId.A3)

    @Test
    fun a4() = render(T1StateId.A4)

    @Test
    fun a5() = render(T1StateId.A5)

    @Test
    fun a6() = render(T1StateId.A6)

    @Test
    fun a7() = render(T1StateId.A7)

    @Test
    fun a8() = render(T1StateId.A8)

    @Test
    fun b1() = render(T1StateId.B1)

    @Test
    fun b2() = render(T1StateId.B2)

    @Test
    fun b3() = render(T1StateId.B3)

    @Test
    fun b4() = render(T1StateId.B4)

    @Test
    fun c1() = render(T1StateId.C1)

    @Test
    fun c2() = render(T1StateId.C2)

    @Test
    fun c3() = render(T1StateId.C3)

    @Test
    fun c4() = render(T1StateId.C4)

    @Test
    fun c5() = render(T1StateId.C5)

    @Test
    fun c6() = render(T1StateId.C6)

    @Test
    fun c7() = render(T1StateId.C7)

    @Test
    fun c8() = render(T1StateId.C8)

    @Test
    fun c9() = render(T1StateId.C9)

    @Test
    fun c9t() = render(T1StateId.C9T)

    @Test
    fun c10() = render(T1StateId.C10)

    @Test
    fun d0() = render(T1StateId.D0)

    @Test
    fun d1() = render(T1StateId.D1)

    @Test
    fun d1b() = render(T1StateId.D1B)

    @Test
    fun d1p() = render(T1StateId.D1P)

    @Test
    fun d2() = render(T1StateId.D2)

    @Test
    fun d2b() = render(T1StateId.D2B)

    @Test
    fun d2d() = render(T1StateId.D2D)

    @Test
    fun d2m() = render(T1StateId.D2M)

    @Test
    fun skipA2() = render(T1StateId.SKIP_A2)

    @Test
    fun skipA3() = render(T1StateId.SKIP_A3)

    @Test
    fun skipA4() = render(T1StateId.SKIP_A4)

    @Test
    fun skipA5() = render(T1StateId.SKIP_A5)

    @Test
    fun skipB1() = render(T1StateId.SKIP_B1)

    @Test
    fun skipB2() = render(T1StateId.SKIP_B2)

    @Test
    fun skipB3() = render(T1StateId.SKIP_B3)

    @Test
    fun skipB4() = render(T1StateId.SKIP_B4)

    @Test
    fun skipB5() = render(T1StateId.SKIP_B5)

    @Test
    fun skipB6() = render(T1StateId.SKIP_B6)

    @Test
    fun skipB7() = render(T1StateId.SKIP_B7)

    @Test
    fun skipB8() = render(T1StateId.SKIP_B8)

    @Test
    fun skipB9() = render(T1StateId.SKIP_B9)

    @Test
    fun skipB10() = render(T1StateId.SKIP_B10)

    @Test
    fun skipB11() = render(T1StateId.SKIP_B11)

    @Test
    fun skipB12() = render(T1StateId.SKIP_B12)

    @Test
    fun skipD2() = render(T1StateId.SKIP_D2)

    @Test
    fun skipD3() = render(T1StateId.SKIP_D3)

    @Test
    fun skipD4() = render(T1StateId.SKIP_D4)

    @Test
    fun skipD5() = render(T1StateId.SKIP_D5)

    @Test
    fun skipD8() = render(T1StateId.SKIP_D8)

    @Test
    fun skipR1() = render(T1StateId.SKIP_R1)

    @Test
    fun skipR2() = render(T1StateId.SKIP_R2)

    @Test
    fun d2w() = render(T1StateId.D2W)

    @Test
    fun d3() = render(T1StateId.D3)

    @Test
    fun d3s() = render(T1StateId.D3S)

    @Test
    fun d3e() = render(T1StateId.D3E)

    @Test
    fun d4() = render(T1StateId.D4)

    @Test
    fun d13() = render(T1StateId.D13)

    @Test
    fun d13f() = render(T1StateId.D13F)

    @Test
    fun d13n() = render(T1StateId.D13N)

    @Test
    fun d5() = render(T1StateId.D5)

    @Test
    fun d5h() = render(T1StateId.D5H)

    @Test
    fun d5l() = render(T1StateId.D5L)

    @Test
    fun d5o() = render(T1StateId.D5O)

    @Test
    fun d5q() = render(T1StateId.D5Q)

    @Test
    fun d5r() = render(T1StateId.D5R)

    @Test
    fun d5a() = render(T1StateId.D5A)

    @Test
    fun d5x() = render(T1StateId.D5X)

    @Test
    fun d6() = render(T1StateId.D6)

    @Test
    fun d12() = render(T1StateId.D12)

    @Test
    fun d12a() = render(T1StateId.D12A)

    @Test
    fun d7() = render(T1StateId.D7)

    @Test
    fun d7g() = render(T1StateId.D7G)

    @Test
    fun d7e() = render(T1StateId.D7E)

    @Test
    fun d7a() = render(T1StateId.D7A)

    @Test
    fun d7l() = render(T1StateId.D7L)

    @Test
    fun d8() = render(T1StateId.D8)

    @Test
    fun d9() = render(T1StateId.D9)

    @Test
    fun d10() = render(T1StateId.D10)

    @Test
    fun d7r() = render(T1StateId.D7R)

    @Test
    fun d11() = render(T1StateId.D11)

    @Test
    fun d11t() = render(T1StateId.D11T)

    @Test
    fun d11g() = render(T1StateId.D11G)

    @Test
    fun d11w() = render(T1StateId.D11W)

    @Test
    fun d11a() = render(T1StateId.D11A)

    @Test
    fun d11v() = render(T1StateId.D11V)

    @Test
    fun d11f() = render(T1StateId.D11F)

    @Test
    fun d11e() = render(T1StateId.D11E)

    @Test
    fun d11s() = render(T1StateId.D11S)

    @Test
    fun d11n() = render(T1StateId.D11N)

    @Test
    fun d11p() = render(T1StateId.D11P)

    @Test
    fun d11q() = render(T1StateId.D11Q)

    @Test
    fun d11d() = render(T1StateId.D11D)

    @Test
    fun e1() = render(T1StateId.E1)

    @Test
    fun e1p() = render(T1StateId.E1P)

    @Test
    fun e1f() = render(T1StateId.E1F)

    @Test
    fun e2() = render(T1StateId.E2)

    @Test
    fun e3() = render(T1StateId.E3)

    @Test
    fun e4() = render(T1StateId.E4)

    @Test
    fun f1() = render(T1StateId.F1)

    @Test
    fun f2() = render(T1StateId.F2)

    @Test
    fun f3() = render(T1StateId.F3)

    @Test
    fun f4() = render(T1StateId.F4)

    @Test
    fun f5() = render(T1StateId.F5)

    @Test
    fun f6() = render(T1StateId.F6)

    @Test
    fun f7() = render(T1StateId.F7)

    @Test
    fun fp() = render(T1StateId.FP)

    @Test
    fun s1() = render(T1StateId.S1)

    @Test
    fun s2() = render(T1StateId.S2)

    @Test
    fun s3() = render(T1StateId.S3)

    @Test
    fun s5() {
        render(T1StateId.S5)
        assertTrue(compose.onAllNodes(markerMatcher("Missy 直接歸到這裡")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(markerMatcher("4 件已加入")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(markerMatcher("1 件待確認")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(markerMatcher("這幾件是哪個商機？")).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithTag("draft-auto-expand").performTouchInput { click() }
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(markerMatcher("歸到 五店擴點")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(markerMatcher("歸到 品牌官網改版")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun s3q() = render(T1StateId.S3Q)

    @Test
    fun s3a() = render(T1StateId.S3A)

    @Test
    fun s3n() = render(T1StateId.S3N)

    @Test
    fun s3i() = render(T1StateId.S3I)

    @Test
    fun s3o() = render(T1StateId.S3O)

    @Test
    fun s4() = render(T1StateId.S4)

    @Test
    fun s9() = render(T1StateId.S9)

    @Test
    fun s9c() = render(T1StateId.S9C)

    @Test
    fun s9l() = render(T1StateId.S9L)

    @Test
    fun s9f() = render(T1StateId.S9F)

    @Test
    fun s27() = render(T1StateId.S27)

    @Test
    fun s27h() = render(T1StateId.S27H)

    @Test
    fun s27u() = render(T1StateId.S27U)

    @Test
    fun s28() = render(T1StateId.S28)

    @Test
    fun s29() = render(T1StateId.S29)

    @Test
    fun s30() = render(T1StateId.S30)

    @Test
    fun s31() = render(T1StateId.S31)

    @Test
    fun s32() = render(T1StateId.S32)

    @Test
    fun s33() = render(T1StateId.S33)

    @Test
    fun s8() = render(T1StateId.S8)

    @Test
    fun s23() = render(T1StateId.S23)

    @Test
    fun s24() = render(T1StateId.S24)

    @Test
    fun s25() = render(T1StateId.S25)

    @Test
    fun g1() = render(T1StateId.G1)

    @Test
    fun g2() = render(T1StateId.G2)

    @Test
    fun g3() = render(T1StateId.G3)

    @Test
    fun g4() = render(T1StateId.G4)

    @Test
    fun g5() = render(T1StateId.G5)

    @Test
    fun cal10() = render(T1StateId.CAL10)

    @Test
    fun cal11() = render(T1StateId.CAL11)

    @Test
    fun cal12() = render(T1StateId.CAL12)

    @Test
    fun cal13() = render(T1StateId.CAL13)

    @Test
    fun g5OfflineRetryIsDisabledAndFlashesOfflineIcon() {
        compose.setContent { T1CatalogApp(T1StateId.G5) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasTestTag("gmail-retry"), 5_000)
        val retry = compose.onAllNodes(hasTestTag("gmail-retry")).onFirst()
        retry.performScrollTo().assertIsNotEnabled()
        retry.performTouchInput { click() }
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertTrue(
            "斷網時點再試一次要閃既有的離線圖示",
            compose.onAllNodes(
                hasContentDescription("沒有網路") and hasAnyAncestor(hasTestTag("gmail-message")),
            ).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun n3() = render(T1StateId.N3)

    @Test
    fun n10() = render(T1StateId.N10)

    @Test
    fun n12() = render(T1StateId.N12)

    @Test
    fun h1() = render(T1StateId.H1)

    @Test
    fun h2() = render(T1StateId.H2)

    @Test
    fun h3() = render(T1StateId.H3)

    @Test
    fun h4() = render(T1StateId.H4)

    @Test
    fun h4d() = render(T1StateId.H4D)

    @Test
    fun h5() = render(T1StateId.H5)

    @Test
    fun h6() = render(T1StateId.H6)

    @Test
    fun h6d() = render(T1StateId.H6D)

    @Test
    fun h7() = render(T1StateId.H7)

    @Test
    fun h8() = render(T1StateId.H8)

    @Test
    fun h9() = render(T1StateId.H9)

    @Test
    fun h10() = render(T1StateId.H10)

    @Test
    fun k1() = render(T1StateId.K1)

    @Test
    fun k2() = render(T1StateId.K2)

    @Test
    fun k3() = render(T1StateId.K3)

    @Test
    fun k4() = render(T1StateId.K4)

    @Test
    fun k5() = render(T1StateId.K5)

    @Test
    fun k6() = render(T1StateId.K6)

    @Test
    fun k7() = render(T1StateId.K7)

    @Test
    fun k8() = render(T1StateId.K8)

    @Test
    fun k9() = render(T1StateId.K9)

    @Test
    fun k10() = render(T1StateId.K10)

    @Test
    fun k11() = render(T1StateId.K11)

    @Test fun armA1() = render(T1StateId.ARM_A1)
    @Test fun armA2() = render(T1StateId.ARM_A2)
    @Test fun armB1() = render(T1StateId.ARM_B1)
    @Test fun armB2() = render(T1StateId.ARM_B2)
    @Test fun armB4() = render(T1StateId.ARM_B4)
    @Test fun armB5() = render(T1StateId.ARM_B5)
    @Test fun armB6() = render(T1StateId.ARM_B6)
    @Test fun armB7() = render(T1StateId.ARM_B7)
    @Test fun armB8() = render(T1StateId.ARM_B8)
    @Test fun armB9() = render(T1StateId.ARM_B9)
    @Test fun armB11() = render(T1StateId.ARM_B11)
    @Test fun armB12() = render(T1StateId.ARM_B12)
    @Test fun armB13() = render(T1StateId.ARM_B13)

    @Test
    fun k12() = render(T1StateId.K12)

    @Test
    fun k13() = render(T1StateId.K13)

    @Test
    fun k14() = render(T1StateId.K14)

    @Test
    fun k15() = render(T1StateId.K15)

    @Test
    fun k16() = render(T1StateId.K16)

    @Test
    fun k17() = render(T1StateId.K17)

    @Test
    fun k18() = render(T1StateId.K18)

    @Test
    fun k19() = render(T1StateId.K19)

    @Test fun k20() = render(T1StateId.K20)
    @Test fun k21() = render(T1StateId.K21)
    @Test fun k22() = render(T1StateId.K22)
    @Test fun k23() = render(T1StateId.K23)
    @Test fun k24() = render(T1StateId.K24)
    @Test fun k25() = render(T1StateId.K25)
    @Test fun k26() = render(T1StateId.K26)
    @Test fun k27() = render(T1StateId.K27)
    @Test fun k28() = render(T1StateId.K28)
    @Test fun k29() = render(T1StateId.K29)
    @Test fun k30() = render(T1StateId.K30)
    @Test fun k31() = render(T1StateId.K31)
    @Test fun callC7() = render(T1StateId.CALL_C7)
    @Test fun k32() = render(T1StateId.K32)
    @Test fun callC7x() = render(T1StateId.CALL_C7X)

    @Test
    fun d5QuickRepliesKeepOneLineAt130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                T1CatalogApp(T1StateId.D5)
            }
        }
        compose.waitForIdle()
        val reply = compose.onNode(hasClickAction() and hasTextIn("這週五前")).fetchSemanticsNode().boundsInRoot
        val other = compose.onNode(hasClickAction() and hasTextIn("其他")).fetchSemanticsNode().boundsInRoot
        assertEquals("「其他」應該和其他快捷回覆一樣高（單行）", reply.height, other.height, 1f)
    }

    @Test
    fun tabLabelsShareTheSameBottomAt130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                T1CatalogApp(T1StateId.D2)
            }
        }
        compose.waitForIdle()
        val summary = compose.onNode(hasTextIn("摘要") and isTab()).fetchSemanticsNode().boundsInRoot
        val todo = compose.onNode(hasTextIn("待辦") and isTab()).fetchSemanticsNode().boundsInRoot
        assertEquals("分頁列的文字底線應該對齊", todo.bottom, summary.bottom, 1f)
    }

    private fun isTab(): SemanticsMatcher =
        SemanticsMatcher("Role 是 Tab") { node ->
            node.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Tab
        }

    private fun hasTextIn(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { texts += it }
            texts.any { normalize(it).contains(normalize(text)) }
        }

    @Test
    fun callC4() = render(T1StateId.CALL_C4)

    @Test
    fun callC5() = render(T1StateId.CALL_C5)

    @Test
    fun callC6() = render(T1StateId.CALL_C6)

    @Test
    fun callC9() = render(T1StateId.CALL_C9)

    @Test
    fun callC10() = render(T1StateId.CALL_C10)

    @Test
    fun s38() = render(T1StateId.S38)

    @Test
    fun s39() = render(T1StateId.S39)
}
