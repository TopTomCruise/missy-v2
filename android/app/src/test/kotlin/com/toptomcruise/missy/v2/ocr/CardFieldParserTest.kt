package com.toptomcruise.missy.v2.ocr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CardFieldParserTest {
    private fun lines(vararg text: String) = text.map { CardOcrLine(it, 0.9f) }

    @Test fun `S-85 card fields keep email and phone candidates without inventing missing values`() {
        val fields = CardFieldParser.parse(lines(
            "範例科技股份有限公司",
            "陳大文 David Chen",
            "業務經理 Sales Manager",
            "手機 0912 345 678",
            "電話 +886 2 5555 0101",
            "Email david.chen@xingye.example",
            "網站 www.xingye.example",
            "地址 台北市信義區範例路 100 號",
        ))
        assertEquals("陳大文", fields.name?.value)
        assertEquals("業務經理 Sales Manager", fields.title?.value)
        assertEquals("範例科技股份有限公司", fields.company?.value)
        assertEquals("david.chen@xingye.example", fields.email?.value)
        assertEquals("0912 345 678", fields.mobile?.value)
        assertEquals("+886 2 5555 0101", fields.phone?.value)
        assertEquals("www.xingye.example", fields.website?.value)
        assertEquals("台北市信義區範例路 100 號", fields.address?.value)
    }

    @Test fun `S-85 missing email is null and a date is not a phone or website`() {
        val fields = CardFieldParser.parse(lines(
            "陳大文",
            "業務經理",
            "日期 2026-10-24",
            "電話 02-2345-6789",
        ))
        assertNull(fields.email)
        assertNull(fields.website)
        assertNull(fields.mobile)
        assertEquals("02-2345-6789", fields.phone?.value)
    }

    @Test fun `S-85 ambiguous email and phone lines choose the first plausible candidate`() {
        val fields = CardFieldParser.parse(lines(
            "Email david.chen@xingye.example 或 sales@xingye.example",
            "手機 0912 345 678 / 電話 02-2345-6789",
        ))
        assertEquals("david.chen@xingye.example", fields.email?.value)
        assertEquals("0912 345 678", fields.mobile?.value)
        assertEquals("02-2345-6789", fields.phone?.value)
    }

    @Test fun `S-85 OCR labels without separators still yield candidates`() {
        val fields = CardFieldParser.parse(lines(
            "手機0912 345 678",
            "電話+886 2 5555 0101",
            "地址台北市信義區範例路 100 號",
        ))
        assertEquals("0912 345 678", fields.mobile?.value)
        assertEquals("+886 2 5555 0101", fields.phone?.value)
        assertEquals("台北市信義區範例路 100 號", fields.address?.value)
    }

    @Test fun `S-85 an email domain never becomes a website or company`() {
        val fields = CardFieldParser.parse(lines("david.chen@xingye.example"))
        assertEquals("david.chen@xingye.example", fields.email?.value)
        assertNull(fields.website)
        assertNull(fields.company)
        assertNull(fields.name)
    }

    @Test fun `S-85 marketing slogans before a bilingual name do not become the name`() {
        val fields = CardFieldParser.parse(lines(
            "智慧協作 打造美好工作",
            "Better Work Better Future",
            "林小雨 Alice Lin",
        ))
        assertEquals("林小雨", fields.name?.value)
    }

    @Test fun `S-85 department title before a bilingual name is the title, not the name`() {
        val fields = CardFieldParser.parse(lines(
            "品牌副總",
            "林小雨 Alice Lin",
        ))
        assertEquals("林小雨", fields.name?.value)
        assertEquals("品牌副總", fields.title?.value)
    }

    @Test fun `S-85 a card with only a department title leaves the name empty`() {
        val fields = CardFieldParser.parse(lines("品牌副總"))
        assertNull(fields.name)
        assertEquals("品牌副總", fields.title?.value)
    }

    @Test fun `S-208 名片手機與公司電話分開且傳真不成為公司電話而分機不併入號碼`() {
        val fields = CardFieldParser.parse(lines(
            "王小明",
            "業務經理",
            "傳真 02-2345-6780",
            "手機 0912-345-678",
            "電話 02-2345-6789 分機 0012",
            "Email amy@brand-a.example",
        ))
        assertEquals("0912-345-678", fields.mobile?.value)
        assertEquals("02-2345-6789", fields.phone?.value, "傳真號碼不是公司電話，分機也不併入")
        assertEquals("0012", fields.extension?.value, "分機保留前導零")
    }

    @Test fun `S-208 行動電話標籤不被內層電話覆蓋`() {
        val fields = CardFieldParser.parse(lines("行動電話 0912-345-678"))
        assertEquals("0912-345-678", fields.mobile?.value)
        assertNull(fields.phone, "行動電話是完整的手機標籤，不進公司電話候選")
    }

    @Test fun `S-208 無分機標示時不拆解尾端數字`() {
        val fields = CardFieldParser.parse(lines("電話 02-2345-6789 12"))
        assertNull(fields.extension)
        assertEquals("02-2345-6789 12", fields.phone?.value, "原候選保留待確認")
    }
}

class CardFieldParserTicket192Test {
    private fun lines(vararg text: String) = text.map { CardOcrLine(it, 0.9f) }

    @Test fun `S-192 LINE 名稱與統編標籤會取出候選值`() {
        val fields = CardFieldParser.parse(lines(
            "晴禾選品股份有限公司",
            "林彥廷",
            "採購經理",
            "手機 0912-345-678",
            "電話 02-2712-3456 分機 208",
            "LINE 彥廷 Lin",
            "Email lin@qinghe.example",
            "統編 24567891",
        ))
        assertEquals("彥廷 Lin", fields.lineName?.value)
        assertEquals("24567891", fields.taxId?.value)
        assertEquals("208", fields.extension?.value)
    }

    @Test fun `S-192 沒標 LINE 或統編時留空不猜`() {
        val fields = CardFieldParser.parse(lines(
            "林彥廷",
            "採購經理",
            "手機 0912-345-678",
            "Email lin@qinghe.example",
            "網站 www.qinghe.example",
        ))
        assertNull(fields.lineName)
        assertNull(fields.taxId)
    }
}
