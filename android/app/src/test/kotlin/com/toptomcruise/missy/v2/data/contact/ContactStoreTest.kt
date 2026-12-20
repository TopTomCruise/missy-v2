package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContactStoreTest {
    private val vault: Vault = testVault()

    @Test
    fun `新增聯絡人可讀回全部欄位並依品牌列出`() {
        val saved = saved(
            vault.createContact(
                ContactDraft(
                    name = " 林玉芬 ",
                    brandIds = listOf("brand_shanwu", "brand_qinghe"),
                    phone = " +886 912 345 678 ",
                    companyPhone = "02-2345-6789",
                    phoneExtension = "101",
                    lineName = " yufen ",
                    email = " YuFen@Example.com ",
                    company = " 山霧設計 ",
                    title = " 業務經理 ",
                    taxId = "12345678",
                ),
            ),
        )

        assertTrue(saved.id.isNotBlank())
        val read = vault.contact(saved.id)
        assertNotNull(read)
        assertEquals("林玉芬", read!!.name)
        assertEquals(listOf("brand_qinghe", "brand_shanwu"), read.brandIds)
        assertEquals("+886 912 345 678", read.phone)
        assertEquals("02-2345-6789", read.companyPhone)
        assertEquals("101", read.phoneExtension)
        assertEquals("yufen", read.lineName)
        assertEquals("yufen@example.com", read.email)
        assertEquals("山霧設計", read.company)
        assertEquals("業務經理", read.title)
        assertEquals("12345678", read.taxId)
        assertEquals(listOf(read), vault.allContacts())
        assertEquals(listOf(read), vault.contactsForBrand("brand_shanwu"))
        assertEquals(listOf(read), vault.contactsForBrand("brand_qinghe"))
        assertTrue(vault.contactsForBrand("brand_other").isEmpty())
    }

    @Test
    fun `缺少姓名品牌或聯絡方式都不收，其餘欄位可空`() {
        val cases = listOf(
            ContactDraft(name = "  ", brandIds = listOf("brand_a"), phone = "0912345678") to ContactProblem.NAME_REQUIRED,
            ContactDraft(name = "甲", brandIds = emptyList(), phone = "0912345678") to ContactProblem.BRAND_REQUIRED,
            ContactDraft(name = "甲", brandIds = listOf(" ", ""), phone = "0912345678") to ContactProblem.BRAND_REQUIRED,
            ContactDraft(name = "甲", brandIds = listOf("brand_a"), company = "山霧設計", title = "經理") to
                ContactProblem.CONTACT_METHOD_REQUIRED,
        )
        for ((draft, problem) in cases) {
            assertEquals(ContactWriteResult.Invalid(problem), vault.createContact(draft), "$draft")
        }
        assertTrue(vault.allContacts().isEmpty(), "不合法的資料一筆都不能寫進去")

        val phoneOnly = saved(
            vault.createContact(ContactDraft(name = "只有手機", brandIds = listOf("brand_a"), phone = "0912-345-678")),
        )
        assertEquals(Contact("${phoneOnly.id}", phoneOnly.name, listOf("brand_a"), phone = "0912-345-678"), phoneOnly)
        assertTrue(phoneOnly.companyPhone == null && phoneOnly.lineName == null && phoneOnly.email == null)
        assertTrue(phoneOnly.company == null && phoneOnly.title == null && phoneOnly.taxId == null)
        saved(vault.createContact(ContactDraft(name = "只有 LINE", brandIds = listOf("brand_a"), lineName = "amy")))
        saved(vault.createContact(ContactDraft(name = "只有信箱", brandIds = listOf("brand_a"), email = "a@example.com")))
        saved(vault.createContact(ContactDraft(name = "只有公司電話", brandIds = listOf("brand_a"), companyPhone = "02-2345-6789")))
        assertEquals(4, vault.allContacts().size)
    }

    @Test
    fun `修改聯絡人會更新欄位與品牌關聯`() {
        val original = saved(
            vault.createContact(
                ContactDraft(
                    name = "林玉芬",
                    brandIds = listOf("brand_a", "brand_b"),
                    phone = "0912-345-678",
                    email = "old@example.com",
                    title = "專員",
                ),
            ),
        )

        val updated = saved(
            vault.updateContact(
                original.id,
                ContactDraft(
                    name = " 林玉芬（新） ",
                    brandIds = listOf("brand_c"),
                    phone = "0987-654-321",
                    companyPhone = "02-2345-6789",
                    phoneExtension = "202",
                    lineName = "yufen2",
                    email = "NEW@Example.com",
                    company = "晴禾選品",
                    title = "經理",
                    taxId = "87654321",
                ),
            ),
        )

        assertEquals(original.id, updated.id)
        assertEquals("林玉芬（新）", updated.name)
        assertEquals(listOf("brand_c"), updated.brandIds)
        assertEquals("0987-654-321", updated.phone)
        assertEquals("02-2345-6789", updated.companyPhone)
        assertEquals("202", updated.phoneExtension)
        assertEquals("yufen2", updated.lineName)
        assertEquals("new@example.com", updated.email)
        assertEquals("晴禾選品", updated.company)
        assertEquals("經理", updated.title)
        assertEquals("87654321", updated.taxId)
        assertEquals(listOf(updated), vault.allContacts())
        assertTrue(vault.contactsForBrand("brand_a").isEmpty())
        assertTrue(vault.contactsForBrand("brand_b").isEmpty())
        assertEquals(listOf(updated), vault.contactsForBrand("brand_c"))
    }

    @Test
    fun `刪除聯絡人後清單與品牌查詢都找不到，重複刪除不報錯`() {
        val contact = saved(
            vault.createContact(
                ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"),
            ),
        )

        assertTrue(vault.deleteContact(contact.id))
        assertEquals(null, vault.contact(contact.id))
        assertTrue(vault.allContacts().isEmpty())
        assertTrue(vault.contactsForBrand("brand_a").isEmpty())
        assertTrue(!vault.deleteContact(contact.id))
    }

    @Test
    fun `存進已存在的電話回報原聯絡人不覆蓋也不合併`() {
        val alice = saved(
            vault.createContact(
                ContactDraft(
                    name = "林玉芬",
                    brandIds = listOf("brand_a"),
                    phone = "0912-345-678",
                    email = "alice@example.com",
                    title = "經理",
                ),
            ),
        )

        val duplicate = vault.createContact(
            ContactDraft(
                name = "另一個人",
                brandIds = listOf("brand_b"),
                phone = "+886 912 345 678",
                email = "bob@example.com",
                title = "別人的職稱",
            ),
        )
        assertEquals(ContactWriteResult.Existing(alice), duplicate)
        assertEquals(alice, vault.contact(alice.id), "原聯絡人的欄位與品牌都不能被蓋掉")
        assertEquals(1, vault.allContacts().size, "不可以合併或新增第二筆")
        assertTrue(vault.contactsForBrand("brand_b").isEmpty())
    }

    @Test
    fun `同品牌同事共用總機且都沒有分機時兩位都存得進去，來電配到該品牌`() {
        val first = saved(
            vault.createContact(
                ContactDraft(
                    name = "業務甲",
                    brandIds = listOf("brand_a"),
                    companyPhone = "02-2345-6789",
                ),
            ),
        )
        val secondCandidate = vault.createContact(
            ContactDraft(
                name = "業務乙",
                brandIds = listOf("brand_a"),
                companyPhone = "0223456789",
            ),
        )
        val second = saved(secondCandidate)

        assertTrue(first.id != second.id, "公司電話不能當成同一個人，第二位要能新增")
        assertEquals(listOf(first, second), vault.allContacts())
        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            vault.matchContactByPhone("02-2345-6789", liveBrandIds = setOf("brand_a")),
            "來電時仍彙整所有共用總機的人，同品牌算一個",
        )
        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            vault.matchContactByPhone("+886 2 2345 6789", liveBrandIds = setOf("brand_a")),
        )
    }

    @Test
    fun `不同品牌同事共用總機且都沒有分機時兩位都存得進去，來電回兩個候選`() {
        val first = saved(
            vault.createContact(
                ContactDraft(
                    name = "業務甲",
                    brandIds = listOf("brand_a"),
                    companyPhone = "02-2345-6789",
                ),
            ),
        )
        val secondCandidate = vault.createContact(
            ContactDraft(
                name = "業務乙",
                brandIds = listOf("brand_b"),
                companyPhone = "02-2345-6789",
            ),
        )
        val second = saved(secondCandidate)

        assertTrue(first.id != second.id, "不同品牌的第二位同事也要能新增")
        assertEquals(listOf(first, second), vault.allContacts())
        assertEquals(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_b")),
            vault.matchContactByPhone("02-2345-6789", liveBrandIds = setOf("brand_a", "brand_b")),
            "不同品牌共用總機時只列兩個候選，不代選",
        )
    }

    @Test
    fun `公司電話不管分機或和手機欄同號都不擋新增與修改`() {
        val mobileOwner = saved(
            vault.createContact(
                ContactDraft(name = "手機本人", brandIds = listOf("brand_a"), phone = "0912-345-678"),
            ),
        )
        val companyCandidate = vault.createContact(
            ContactDraft(
                name = "公司電話本人",
                brandIds = listOf("brand_b"),
                companyPhone = "0912-345-678",
            ),
        )
        val company = saved(companyCandidate)
        assertTrue(mobileOwner.id != company.id, "A 的手機填在 B 的公司電話欄，也不能把 B 當成 A")

        val sameExtensionCandidate = vault.createContact(
            ContactDraft(
                name = "同總機同分機的另一人",
                brandIds = listOf("brand_c"),
                companyPhone = "02-2345-6789",
                phoneExtension = "101",
            ),
        )
        val sameExtension = saved(sameExtensionCandidate)
        val sameExtensionAgainCandidate = vault.createContact(
            ContactDraft(
                name = "同總機同分機的第三人",
                brandIds = listOf("brand_d"),
                companyPhone = "0223456789",
                phoneExtension = " 101 ",
            ),
        )
        val sameExtensionAgain = saved(sameExtensionAgainCandidate)
        assertTrue(sameExtension.id != sameExtensionAgain.id, "公司電話連同分機相同也不當同一個人")

        val updatedCandidate = vault.updateContact(
            company.id,
            ContactDraft(
                name = "公司電話本人（改）",
                brandIds = listOf("brand_b"),
                companyPhone = "0912345678",
                phoneExtension = "101",
                title = "經理",
            ),
        )
        val updated = saved(updatedCandidate)
        assertEquals(company.id, updated.id)
        assertEquals("公司電話本人（改）", updated.name)
        assertEquals("經理", updated.title)
        assertEquals(4, vault.allContacts().size)
        assertEquals(mobileOwner, vault.contact(mobileOwner.id))
        assertEquals(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_b")),
            vault.matchContactByPhone("0912-345-678", liveBrandIds = setOf("brand_a", "brand_b")),
            "配對仍同時手機與公司電話：A 的手機與 B 的公司電話都是同號",
        )
    }

    @Test
    fun `存進已存在的 Email 回報原聯絡人不覆蓋也不合併，不同信箱可並存`() {
        val alice = saved(
            vault.createContact(
                ContactDraft(
                    name = "林玉芬",
                    brandIds = listOf("brand_a"),
                    email = "alice@example.com",
                    lineName = "alice-line",
                ),
            ),
        )

        val duplicate = vault.createContact(
            ContactDraft(
                name = "另一個人",
                brandIds = listOf("brand_b"),
                email = " ALICE@Example.COM ",
                phone = "0987-654-321",
            ),
        )
        assertEquals(ContactWriteResult.Existing(alice), duplicate)
        assertEquals(alice, vault.contact(alice.id), "原聯絡人不被覆蓋")
        assertEquals(1, vault.allContacts().size, "不合併也不新增")
        assertTrue(vault.contactsForBrand("brand_b").isEmpty())

        val sameDomainOtherMailbox = saved(
            vault.createContact(
                ContactDraft(name = "同公司的另一人", brandIds = listOf("brand_b"), email = "bob@example.com"),
            ),
        )
        assertEquals(2, vault.allContacts().size, "同網域不同完整信箱是不同人")
        assertEquals("bob@example.com", sameDomainOtherMailbox.email)
    }

    @Test
    fun `修改成別人的電話或 Email 回報既有那位且原資料不動`() {
        val alice = saved(
            vault.createContact(
                ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678", email = "alice@example.com"),
            ),
        )
        val bob = saved(
            vault.createContact(
                ContactDraft(name = "王小明", brandIds = listOf("brand_b"), phone = "0987-654-321", email = "bob@example.com"),
            ),
        )
        val bobDraft = ContactDraft(name = "王小明", brandIds = listOf("brand_b"), phone = "0987-654-321", email = "bob@example.com")

        assertEquals(
            ContactWriteResult.Existing(alice),
            vault.updateContact(bob.id, bobDraft.copy(phone = "+886 912 345 678")),
            "改電話撞到別人要回報既有那位",
        )
        assertEquals(bob, vault.contact(bob.id), "撞到別人時整筆都不改")
        assertEquals(
            ContactWriteResult.Existing(alice),
            vault.updateContact(bob.id, bobDraft.copy(email = "ALICE@example.com")),
            "改 Email 撞到別人要回報既有那位",
        )
        assertEquals(bob, vault.contact(bob.id), "撞到別人時整筆都不改")
        assertEquals(alice, vault.contact(alice.id))
    }

    @Test
    fun `電話整碼比對不同寫法視為同一支，不比末幾碼`() {
        saved(
            vault.createContact(
                ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"),
            ),
        )
        val live = setOf("brand_a")

        assertEquals(ContactBrandMatch.Single("brand_a"), vault.matchContactByPhone("+886 912 345 678", liveBrandIds = live))
        assertEquals(ContactBrandMatch.Single("brand_a"), vault.matchContactByPhone("0912345678", liveBrandIds = live))
        assertEquals(ContactBrandMatch.Single("brand_a"), vault.matchContactByPhone("(0912) 345.678", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByPhone("345-678", liveBrandIds = live), "不能用末幾碼猜")
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByPhone("0912-345-679", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByPhone("", liveBrandIds = live))
    }

    @Test
    fun `公司總機同號不同分機配對到各自的人`() {
        saved(
            vault.createContact(
                ContactDraft(
                    name = "業務甲",
                    brandIds = listOf("brand_a"),
                    companyPhone = "02-2345-6789",
                    phoneExtension = "101",
                ),
            ),
        )
        saved(
            vault.createContact(
                ContactDraft(
                    name = "業務乙",
                    brandIds = listOf("brand_b"),
                    companyPhone = "0223456789",
                    phoneExtension = "102",
                ),
            ),
        )
        val live = setOf("brand_a", "brand_b")

        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            vault.matchContactByPhone("+886 2 2345 6789", extension = "101", liveBrandIds = live),
        )
        assertEquals(
            ContactBrandMatch.Single("brand_b"),
            vault.matchContactByPhone("02-2345-6789", extension = "102", liveBrandIds = live),
        )
        assertEquals(
            ContactBrandMatch.NotFound,
            vault.matchContactByPhone("02-2345-6789", extension = "999", liveBrandIds = live),
            "沒有這個分機不能猜成共用總機的人",
        )
    }

    @Test
    fun `共用總機來電沒分機時同品牌算一個不同品牌算多個候選`() {
        val first = saved(
            vault.createContact(
                ContactDraft(
                    name = "業務甲",
                    brandIds = listOf("brand_a"),
                    companyPhone = "02-2345-6789",
                    phoneExtension = "101",
                ),
            ),
        )
        saved(
            vault.createContact(
                ContactDraft(
                    name = "業務乙",
                    brandIds = listOf("brand_a"),
                    companyPhone = "02-2345-6789",
                    phoneExtension = "102",
                ),
            ),
        )
        val live = setOf("brand_a", "brand_b")

        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            vault.matchContactByPhone("02-2345-6789", liveBrandIds = live),
            "共用總機的人都在同一個品牌時，仍然只有一個品牌",
        )

        saved(
            vault.createContact(
                ContactDraft(
                    name = "業務丙",
                    brandIds = listOf("brand_b"),
                    companyPhone = "02-2345-6789",
                    phoneExtension = "103",
                ),
            ),
        )
        assertEquals(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_b")),
            vault.matchContactByPhone("02-2345-6789", liveBrandIds = live),
            "多個品牌時只給候選，不代選",
        )
        assertEquals(3, vault.allContacts().size)
        assertEquals(first.id, vault.contactsForBrand("brand_a").first().id)
    }

    @Test
    fun `LINE 名稱去頭尾空白後完全相同才配對，不同大小寫或中間空白不算`() {
        saved(
            vault.createContact(
                ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), lineName = "  Amy Lin  "),
            ),
        )
        val live = setOf("brand_a", "brand_b")

        assertEquals(ContactBrandMatch.Single("brand_a"), vault.matchContactByLine("Amy Lin", liveBrandIds = live))
        assertEquals(ContactBrandMatch.Single("brand_a"), vault.matchContactByLine("  Amy Lin  ", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByLine("amy lin", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByLine("Amy  Lin", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByLine("Amy", liveBrandIds = live), "不能只比前幾字")
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByLine("   ", liveBrandIds = live))

        saved(
            vault.createContact(
                ContactDraft(name = "同名的人", brandIds = listOf("brand_b"), lineName = "Amy Lin"),
            ),
        )
        assertEquals(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_b")),
            vault.matchContactByLine("Amy Lin", liveBrandIds = live),
            "同名時只給多個候選，不代選",
        )
    }

    @Test
    fun `Email 不分大小寫完整信箱比對，不從網域或公司名推`() {
        saved(
            vault.createContact(
                ContactDraft(
                    name = "林玉芬",
                    brandIds = listOf("brand_a"),
                    email = "Sales@ShanWu.Example",
                    company = "山霧設計",
                ),
            ),
        )
        saved(
            vault.createContact(
                ContactDraft(name = "另一人", brandIds = listOf("brand_b"), email = "other@shanwu.example"),
            ),
        )
        val live = setOf("brand_a", "brand_b")

        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            vault.matchContactByEmail("sales@shanwu.example", liveBrandIds = live),
        )
        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            vault.matchContactByEmail("  SALES@SHANWU.EXAMPLE  ", liveBrandIds = live),
        )
        assertEquals(
            ContactBrandMatch.Single("brand_b"),
            vault.matchContactByEmail("other@shanwu.example", liveBrandIds = live),
        )
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByEmail("shanwu.example", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByEmail("sales", liveBrandIds = live), "不可以只比 @ 前面")
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByEmail("山霧設計", liveBrandIds = live))
        assertEquals(ContactBrandMatch.NotFound, vault.matchContactByEmail("", liveBrandIds = live))
    }

    @Test
    fun `品牌被改名不影響配對`() {
        val original = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId("deal_rename")
            .setBrandId("brand_rename")
            .setBrandDisplayName("山霧")
            .setShortName("改名前")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(original)
        saved(
            vault.createContact(
                ContactDraft(name = "林玉芬", brandIds = listOf("brand_rename"), phone = "0912-345-678"),
            ),
        )

        val before = vault.allDeals().map { it.brandId }.toSet()
        assertEquals(
            ContactBrandMatch.Single("brand_rename"),
            vault.matchContactByPhone("+886 912 345 678", liveBrandIds = before),
        )

        vault.saveDeal(
            original.toBuilder()
                .setBrandDisplayName("山霧設計")
                .setShortName("改名後")
                .setRevision(2)
                .build(),
        )
        assertEquals("山霧設計", vault.deal("deal_rename")?.brandDisplayName)
        val after = vault.allDeals().map { it.brandId }.toSet()
        assertEquals(
            ContactBrandMatch.Single("brand_rename"),
            vault.matchContactByPhone("+886 912 345 678", liveBrandIds = after),
            "配對看的是品牌 id，不是顯示名稱",
        )
    }

    @Test
    fun `品牌已不存在時不回這個品牌`() {
        saved(
            vault.createContact(
                ContactDraft(
                    name = "林玉芬",
                    brandIds = listOf("brand_a", "brand_b"),
                    phone = "0912-345-678",
                ),
            ),
        )

        assertEquals(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_b")),
            vault.matchContactByPhone("0912-345-678", liveBrandIds = setOf("brand_a", "brand_b")),
        )
        assertEquals(
            ContactBrandMatch.Single("brand_b"),
            vault.matchContactByPhone("0912-345-678", liveBrandIds = setOf("brand_b")),
            "已刪除的品牌不能出現在答案裡",
        )
        assertEquals(
            ContactBrandMatch.NotFound,
            vault.matchContactByPhone("0912-345-678", liveBrandIds = setOf("brand_other")),
            "品牌全都不存在時等於找不到",
        )
        assertEquals(
            ContactBrandMatch.NotFound,
            vault.matchContactByPhone("0912-345-678", liveBrandIds = emptySet()),
        )
    }

    @Test
    fun `一位聯絡人屬於多個品牌時回多個候選，不同新增順序結果一樣`() {
        val firstVault = testVault()
        val secondVault = testVault()
        val contacts = listOf(
            ContactDraft(name = "甲", brandIds = listOf("brand_b"), companyPhone = "02-2345-6789", phoneExtension = "101"),
            ContactDraft(name = "乙", brandIds = listOf("brand_c", "brand_a"), companyPhone = "0223456789", phoneExtension = "102"),
        )
        contacts.forEach { firstVault.createContact(it) }
        contacts.reversed().forEach { secondVault.createContact(it) }
        val live = setOf("brand_a", "brand_b", "brand_c")
        val expected = ContactBrandMatch.Multiple(listOf("brand_a", "brand_b", "brand_c"))

        assertEquals(expected, firstVault.matchContactByPhone("02-2345-6789", liveBrandIds = live))
        assertEquals(expected, secondVault.matchContactByPhone("+886 2 2345 6789", liveBrandIds = live))
        assertEquals(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_c")),
            firstVault.matchContactByPhone("02-2345-6789", extension = "102", liveBrandIds = live),
            "單一聯絡人屬多個品牌時也是多個候選，不代選",
        )
    }

    // ---------------------------------------------------------------- helpers

    private fun saved(result: ContactWriteResult): Contact {
        assertTrue(result is ContactWriteResult.Saved, "預期新增成功：$result")
        return (result as ContactWriteResult.Saved).contact
    }
}
