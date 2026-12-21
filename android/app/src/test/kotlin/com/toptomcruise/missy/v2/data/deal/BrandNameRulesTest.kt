package com.toptomcruise.missy.v2.data.deal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 票 #245：品牌名稱規則跟雲端 brands.ts 同一套；UI 與資料層共用這一份。 */
class BrandNameRulesTest {
    @Test
    fun 名稱去頭尾空白_空白超過40字與換行都不合格() {
        assertEquals(BrandNameResult.Ok("山霧設計"), BrandNameRules.normalize("  山霧設計 \t "))
        assertEquals(BrandNameResult.Invalid(BrandNameProblem.EMPTY), BrandNameRules.normalize(""))
        assertEquals(BrandNameResult.Invalid(BrandNameProblem.EMPTY), BrandNameRules.normalize(" \t\n "))
        assertEquals(BrandNameResult.Ok("一".repeat(40)), BrandNameRules.normalize("一".repeat(40)))
        assertEquals(BrandNameResult.Invalid(BrandNameProblem.TOO_LONG), BrandNameRules.normalize("一".repeat(41)))
        assertEquals(BrandNameResult.Invalid(BrandNameProblem.CONTROL_CHARS), BrandNameRules.normalize("山霧\n設計"))
        assertEquals(BrandNameResult.Invalid(BrandNameProblem.CONTROL_CHARS), BrandNameRules.normalize("山霧\r設計"))
        assertEquals(BrandNameResult.Invalid(BrandNameProblem.CONTROL_CHARS), BrandNameRules.normalize("山霧\u0000設計"))
    }

    @Test
    fun 不合格的原因說得出來() {
        assertEquals("品牌名稱不可空白", BrandNameRules.errorMessage(BrandNameProblem.EMPTY))
        assertEquals("品牌名稱最多 40 字", BrandNameRules.errorMessage(BrandNameProblem.TOO_LONG))
        assertEquals("品牌名稱不可含換行或其他控制字元", BrandNameRules.errorMessage(BrandNameProblem.CONTROL_CHARS))
    }

    @Test
    fun 同名比對去頭尾空白且英文不分大小寫() {
        assertTrue(BrandNameRules.sameName(" 晴禾選品 ", "晴禾選品"))
        assertTrue(BrandNameRules.sameName("Acme", " acme "))
        assertTrue(BrandNameRules.sameName("ACME", "acme"))
        assertFalse(BrandNameRules.sameName("晴禾", "晴禾選品"))
        assertFalse(BrandNameRules.sameName("Acme 2", "Acme"))
    }
}
