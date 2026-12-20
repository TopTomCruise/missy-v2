package com.toptomcruise.missy.v2.data.contact

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = com.toptomcruise.missy.v2.data.account.TestWorkApp::class)
class ContactAccountTest : AccountSwitchTestBase() {
    @Test
    fun 換帳號看不到別人的聯絡人換回來自己的還在() {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val alice = saved(
            jia.vault.createContact(
                ContactDraft(name = "甲的通訊錄", brandIds = listOf("brand_a"), phone = "0912-345-678"),
            ),
        )

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        assertTrue("乙看不到甲的聯絡人", yi.vault.allContacts().isEmpty())
        assertEquals(null, yi.vault.contact(alice.id))
        assertEquals(
            ContactBrandMatch.NotFound,
            yi.vault.matchContactByPhone("0912-345-678", liveBrandIds = setOf("brand_a")),
        )
        val bob = saved(
            yi.vault.createContact(
                ContactDraft(name = "乙的通訊錄", brandIds = listOf("brand_b"), phone = "0987-654-321"),
            ),
        )

        app.signIn("ws_jia")
        val jiaAgain = app.currentAccount()
        assertEquals(listOf(alice), jiaAgain.vault.allContacts())
        assertEquals(
            ContactBrandMatch.NotFound,
            jiaAgain.vault.matchContactByPhone("0987-654-321", liveBrandIds = setOf("brand_b")),
        )
        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            jiaAgain.vault.matchContactByPhone("0912-345-678", liveBrandIds = setOf("brand_a")),
        )
        assertEquals(null, jiaAgain.vault.contact(bob.id))
        assertEquals(listOf(alice.id), jiaAgain.vault.contactsForBrand("brand_a").map { it.id })
    }

    @Test
    fun 登出與到期清理後聯絡人照現有本機資料保留() {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val contact = saved(
            jia.vault.createContact(
                ContactDraft(
                    name = "登出後還要留著",
                    brandIds = listOf("brand_a"),
                    phone = "0912-345-678",
                    email = "keep@example.com",
                ),
            ),
        )

        app.signedOut()
        assertEquals(null, app.account)
        app.accounts.cleanupExpired(clock.nowMs())

        app.signIn("ws_jia")
        val back = app.currentAccount()
        assertEquals(contact, back.vault.contact(contact.id))
        assertEquals(listOf(contact), back.vault.contactsForBrand("brand_a"))
        assertEquals(
            ContactBrandMatch.Single("brand_a"),
            back.vault.matchContactByPhone("+886 912 345 678", liveBrandIds = setOf("brand_a")),
        )
        assertTrue("聯絡人操作不送雲端", cloud("ws_jia").received.isEmpty())
        assertTrue("聯絡人操作不送雲端", cloud("ws_jia").uploads.isEmpty())
        assertTrue("聯絡人操作不送雲端", cloud("ws_jia").drafts.isEmpty())
    }

    @Test
    fun 聯絡人操作不送雲端也不寫進日誌或錯誤訊息() {
        val app = launchApp()
        app.signIn("ws_jia")
        val vault = app.currentAccount().vault
        val secrets = listOf(
            "PRIVATE_NAME_7731",
            "0912-345-678",
            "private-mail-7731@example.com",
            "private-line-7731",
            "PRIVATE_COMPANY_7731",
        )
        ShadowLog.clear()
        val created = saved(
            vault.createContact(
                ContactDraft(
                    name = "PRIVATE_NAME_7731",
                    brandIds = listOf("brand_a"),
                    phone = "0912-345-678",
                    email = "private-mail-7731@example.com",
                    lineName = "private-line-7731",
                    company = "PRIVATE_COMPANY_7731",
                ),
            ),
        )
        vault.createContact(
            ContactDraft(name = "duplicate", brandIds = listOf("brand_b"), phone = "+886 912 345 678"),
        )
        val invalid = vault.createContact(
            ContactDraft(name = "PRIVATE_NAME_7731", brandIds = listOf("brand_a"), company = "PRIVATE_COMPANY_7731"),
        )
        assertTrue(invalid is ContactWriteResult.Invalid)
        assertFalse("錯誤訊息不能帶個資：$invalid", secrets.any { it in invalid.toString() })
        vault.updateContact(created.id, ContactDraft(name = "PRIVATE_NAME_7731", brandIds = listOf("brand_a"), phone = "0987-654-321"))
        vault.deleteContact(created.id)

        val logs = ShadowLog.getLogs().map { it.msg.orEmpty() + " " + it.throwable?.toString().orEmpty() }
        for (secret in secrets) {
            assertTrue("日誌不能出現聯絡人個資 $secret", logs.none { it.contains(secret) })
        }
        val cloud = cloud("ws_jia")
        assertTrue(cloud.received.isEmpty())
        assertTrue(cloud.uploads.isEmpty())
        assertTrue(cloud.drafts.isEmpty())
    }

    private fun saved(result: ContactWriteResult): Contact {
        assertTrue("預期成功：$result", result is ContactWriteResult.Saved)
        return (result as ContactWriteResult.Saved).contact
    }
}
