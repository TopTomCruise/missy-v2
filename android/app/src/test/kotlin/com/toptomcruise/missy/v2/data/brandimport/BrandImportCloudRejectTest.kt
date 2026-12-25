package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportContact
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.ContactState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** 票 #442：雲端沒收下的聯絡人，電話不能跟著不見，也不能算加入完成。 */
class BrandImportCloudRejectTest {
    private val clock = FixedClock(1_798_000_000_000)
    private val vault = Vault(testDatabase(), clock, { ZoneId.of("Asia/Taipei") })
    private val api = FakeCloudApi()
    private val catalog = BrandCatalog(vault, api)
    private val contacts = ContactCloud(vault, api, "ws_test", clock, CoroutineScope(Dispatchers.Unconfined), { true }, { true }, { emptySet() })
    private val run = BrandImportRun(vault, api, catalog, TimelineWrites(vault, api, catalog, "ws_test") { true }, contacts) { true }

    private fun import(batch: String, title: String = "", email: String = "", phone: String = ""): ImportSession = runBlocking {
        api.importAnswer = { request ->
            val person = BrandImportContact.newBuilder().setRow(1).setName("林經理").setTitle(title).setEmail(email)
            Regex("〔電話\\d+〕").find(request.getRows(0).getCells(4))?.let { person.addPhones(it.value) }
            BrandImportResponse.newBuilder()
                .addCompanies(BrandImportCompany.newBuilder().setName("山霧美業").addRows(1).addContacts(person))
                .build()
        }
        val rows = listOf(SourceRow(1, "", listOf("山霧美業", "林經理", title, email, phone)))
        val started = ImportSession(batch, rows, 1, false).also(run::save)
        run.apply((run.analyze(started) as ImportAnalyzed.Ready).session)
    }

    private fun colleagueTakesTheEmail() {
        val brandId = vault.allContacts().firstOrNull()?.brandIds?.first() ?: api.brands.keys.first()
        api.contacts["c_other"] = com.toptomcruise.missy.v2.Contact.newBuilder()
            .setContactId("c_other").setName("陳老闆").setEmail("info@example.com").addBrandIds(brandId)
            .setState(ContactState.CONTACT_STATE_ACTIVE).setRevision(1).build()
    }

    private fun saved() = vault.allContacts().single { it.name == "林經理" }

    @Test
    fun `an email taken on another phone during apply still lets the phone and title in`() {
        import("first")
        api.beforeContactWrite = ::colleagueTakesTheEmail
        val applied = import("second", title = "經理", email = "info@example.com", phone = "0922-333-444")
        assertEquals("0922-333-444" to "經理", saved().phone to saved().title)
        assertEquals(null, saved().email)
        assertEquals(listOf(true), applied.outcomes.values.map { it.done })
    }

    @Test
    fun `a new contact whose email turns out taken is still created without it`() {
        api.beforeContactWrite = ::colleagueTakesTheEmail
        val applied = import("first", email = "info@example.com", phone = "0922-333-444")
        assertEquals("0922-333-444", saved().phone)
        assertEquals(listOf(true), applied.outcomes.values.map { it.done })
    }

    @Test
    fun `a change the cloud keeps refusing does not count as done`() {
        import("first")
        api.beforeContactWrite = {
            api.contacts.keys.toList().forEach { id ->
                val current = api.contacts.getValue(id)
                api.contacts[id] = current.toBuilder().setRevision(current.revision + 1).build()
            }
        }
        val applied = import("second", title = "經理")
        assertEquals(listOf(false), applied.outcomes.values.map { it.done })
    }
}
