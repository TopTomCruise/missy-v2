package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.data.deal.DealPhase
import org.json.JSONArray
import org.json.JSONObject

/** 讀進來還沒整理／整理好給人看／按過加入／按過整批復原、還沒收完。 */
enum class ImportStage { READ, PREVIEW, APPLIED, UNDOING }

/** 寫下的一位聯絡人，復原時只收回這次做的。`values`＝寫完那一刻的值，被改過就不動。 */
data class ContactRecord(
    val index: Int,
    val contactId: String,
    val created: Boolean,
    val filled: List<String> = emptyList(),
    val values: Map<String, String> = emptyMap(),
    val joinedBrand: String = "",
)

/** 一筆往來或待辦。`sent`＝送出去了；`id` 空＝還沒收到雲端給的編號。`index` 是名單裡的位置。 */
data class EntryRecord(val index: Int, val id: String = "", val sent: Boolean = false)

/**
 * 一個案子要寫到哪個商機；動手前整份記下來，接著做時照這份，不重算。
 * `created`＝這次開的（復原時收回）；`name`＝要開的名稱；`dealId` 空＝還沒開好。
 */
data class DealRecord(
    val index: Int,
    val dealId: String = "",
    val created: Boolean = false,
    val name: String = "",
    val sent: Boolean = false,
    val notes: List<EntryRecord> = emptyList(),
    val todos: List<EntryRecord> = emptyList(),
)

/** 一家寫到哪裡；每做完一步就存，斷網或被關掉之後接著做。 */
data class ItemOutcome(
    val done: Boolean = false,
    val message: String = "",
    val brandId: String = "",
    val createdBrand: Boolean = false,
    /** 補進既有品牌的備註；`noteBase`＝送出時的版本，重送要用同一個。 */
    val noteWritten: String = "",
    val noteBase: Long = -1,
    val noteSaved: Boolean = false,
    val contacts: List<ContactRecord> = emptyList(),
    val deals: List<DealRecord> = emptyList(),
    val dealsPlanned: Boolean = false,
) {
    /** 這一家在商機上寫了（或正在寫）東西。 */
    val wroteDeals: Boolean get() = deals.any { it.created || it.notes.isNotEmpty() || it.todos.isNotEmpty() }
}

/** 一次匯入的全部狀態，只存這支手機；完成或放棄就清掉。 */
data class ImportSession(
    /** 這次匯入的編號：送雲端的每個動作都用它組 id，重送不會多一份。 */
    val batch: String,
    val rows: List<SourceRow>,
    val total: Int,
    val over: Boolean,
    val stage: ImportStage = ImportStage.READ,
    val draft: ImportDraft = ImportDraft(emptyList(), emptyList()),
    val outcomes: Map<Int, ItemOutcome> = emptyMap(),
) {
    fun toJson(): String = JSONObject()
        .put("batch", batch)
        .put("total", total)
        .put("over", over)
        .put("stage", stage.name)
        .put("rows", array(rows) { JSONObject().put("row", it.row).put("sheet", it.sheet).put("cells", JSONArray(it.cells)) })
        .put("items", array(draft.items, ::itemJson))
        .put("unclear", array(draft.unclear) { JSONObject().put("row", it.row).put("sheet", it.sheet).put("text", it.text) })
        .put("known", array(draft.known, ::knownJson))
        .putOpt("keepOverdue", draft.keepOverdue)
        .put("outcomes", JSONObject().also { out -> outcomes.forEach { (id, outcome) -> out.put(id.toString(), outcomeJson(outcome)) } })
        .toString()

    companion object {
        /** 存壞了或是舊格式就當沒有，不讓畫面打不開。 */
        fun read(json: String): ImportSession? = runCatching {
            val root = JSONObject(json)
            val outcomes = root.getJSONObject("outcomes")
            ImportSession(
                batch = root.getString("batch"),
                rows = objects(root.getJSONArray("rows")) { SourceRow(it.getInt("row"), it.getString("sheet"), strings(it.getJSONArray("cells"))) },
                total = root.getInt("total"),
                over = root.getBoolean("over"),
                stage = ImportStage.valueOf(root.getString("stage")),
                draft = ImportDraft(
                    objects(root.getJSONArray("items"), ::readItem),
                    objects(root.getJSONArray("unclear")) { UnclearRow(it.getInt("row"), it.getString("sheet"), it.getString("text")) },
                    known = optObjects(root, "known", ::readKnown),
                    keepOverdue = if (root.has("keepOverdue")) root.getBoolean("keepOverdue") else null,
                ),
                outcomes = outcomes.keys().asSequence().associate { it.toInt() to readOutcome(outcomes.getJSONObject(it)) },
            )
        }.getOrNull()
    }
}

private fun <T> array(items: List<T>, encode: (T) -> JSONObject) = JSONArray().also { out -> items.forEach { out.put(encode(it)) } }

private fun <T> objects(array: JSONArray, decode: (JSONObject) -> T): List<T> = List(array.length()) { decode(array.getJSONObject(it)) }

private fun strings(array: JSONArray): List<String> = List(array.length()) { array.getString(it) }

/** 上一版存的名單沒有這幾欄，讀成空的，不能整份作廢。 */
private fun <T> optObjects(json: JSONObject, key: String, decode: (JSONObject) -> T): List<T> =
    json.optJSONArray(key)?.let { objects(it, decode) }.orEmpty()

private fun entries(items: List<ImportedEntry>) = array(items) { JSONObject().put("text", it.text).put("date", it.date) }

private fun readEntry(json: JSONObject) = ImportedEntry(json.getString("text"), json.getString("date"))

private fun dealJson(deal: ImportedDeal) = JSONObject()
    .put("name", deal.name)
    .put("stage", deal.stage?.name.orEmpty())
    .put("notes", entries(deal.notes))
    .put("todos", entries(deal.todos))
    .put("picked", deal.pickedDealId)

private fun readDeal(json: JSONObject) = ImportedDeal(
    name = json.getString("name"),
    stage = json.getString("stage").takeIf { it.isNotEmpty() }?.let(DealPhase::valueOf),
    notes = objects(json.getJSONArray("notes"), ::readEntry),
    todos = objects(json.getJSONArray("todos"), ::readEntry),
    pickedDealId = json.getString("picked"),
)

private fun knownJson(deal: KnownDeal) = JSONObject()
    .put("dealId", deal.dealId)
    .put("brandId", deal.brandId)
    .put("name", deal.name)
    .put("notes", entries(deal.notes))
    .put("todos", entries(deal.todos))
    .put("stage", deal.stage.name)

private fun readKnown(json: JSONObject) = KnownDeal(
    json.getString("dealId"),
    json.getString("brandId"),
    json.getString("name"),
    objects(json.getJSONArray("notes"), ::readEntry),
    objects(json.getJSONArray("todos"), ::readEntry),
    DealPhase.valueOf(json.getString("stage")),
)

private fun records(items: List<EntryRecord>) =
    array(items) { JSONObject().put("index", it.index).put("id", it.id).put("sent", it.sent) }

private fun readRecord(json: JSONObject) = EntryRecord(json.getInt("index"), json.getString("id"), json.getBoolean("sent"))

private fun dealRecordJson(record: DealRecord) = JSONObject()
    .put("index", record.index)
    .put("dealId", record.dealId)
    .put("created", record.created)
    .put("name", record.name)
    .put("sent", record.sent)
    .put("notes", records(record.notes))
    .put("todos", records(record.todos))

private fun readDealRecord(json: JSONObject) = DealRecord(
    index = json.getInt("index"),
    dealId = json.getString("dealId"),
    created = json.getBoolean("created"),
    name = json.getString("name"),
    sent = json.getBoolean("sent"),
    notes = objects(json.getJSONArray("notes"), ::readRecord),
    todos = objects(json.getJSONArray("todos"), ::readRecord),
)

private fun itemJson(item: ImportItem) = JSONObject()
    .put("id", item.id)
    .put("name", item.name)
    .put("note", item.note)
    .put("unsure", item.unsure)
    .put("sheet", item.sheet)
    .put("kind", item.kind.name)
    .put("brandId", item.brandId.orEmpty())
    .put("targets", JSONArray(item.targets))
    .put("excluded", item.excluded)
    .put("heldNumbers", JSONArray(item.heldNumbers))
    .put("deals", array(item.deals, ::dealJson))
    .put("sources", JSONArray(item.sources))
    .put(
        "contacts",
        array(item.contacts) {
            JSONObject().put("name", it.name).put("title", it.title).put("email", it.email).put("phone", it.phone)
                .put("companyPhone", it.companyPhone).put("extension", it.extension).put("emailHeld", it.emailHeld)
        },
    )

private fun readItem(json: JSONObject) = ImportItem(
    id = json.getInt("id"),
    name = json.getString("name"),
    note = json.getString("note"),
    unsure = json.getBoolean("unsure"),
    sheet = json.getString("sheet"),
    kind = ImportKind.valueOf(json.getString("kind")),
    brandId = json.getString("brandId").ifEmpty { null },
    targets = strings(json.getJSONArray("targets")),
    excluded = json.getBoolean("excluded"),
    heldNumbers = strings(json.getJSONArray("heldNumbers")),
    deals = optObjects(json, "deals", ::readDeal),
    sources = json.optJSONArray("sources")?.let(::strings).orEmpty(),
    contacts = objects(json.getJSONArray("contacts")) {
        ImportedContact(
            it.getString("name"), it.getString("title"), it.getString("email"), it.getString("phone"),
            it.getString("companyPhone"), it.getString("extension"), it.getBoolean("emailHeld"),
        )
    },
)

private fun outcomeJson(outcome: ItemOutcome) = JSONObject()
    .put("done", outcome.done)
    .put("message", outcome.message)
    .put("brandId", outcome.brandId)
    .put("createdBrand", outcome.createdBrand)
    .put("noteWritten", outcome.noteWritten)
    .put("noteBase", outcome.noteBase)
    .put("noteSaved", outcome.noteSaved)
    .put("deals", array(outcome.deals, ::dealRecordJson))
    .put("dealsPlanned", outcome.dealsPlanned)
    .put(
        "contacts",
        array(outcome.contacts) { record ->
            JSONObject().put("index", record.index).put("contactId", record.contactId).put("created", record.created)
                .put("filled", JSONArray(record.filled)).put("values", JSONObject(record.values)).put("joinedBrand", record.joinedBrand)
        },
    )

private fun readOutcome(json: JSONObject) = ItemOutcome(
    done = json.getBoolean("done"),
    message = json.getString("message"),
    brandId = json.getString("brandId"),
    createdBrand = json.getBoolean("createdBrand"),
    noteWritten = json.getString("noteWritten"),
    noteBase = json.getLong("noteBase"),
    noteSaved = json.getBoolean("noteSaved"),
    deals = optObjects(json, "deals", ::readDealRecord),
    dealsPlanned = json.optBoolean("dealsPlanned"),
    contacts = objects(json.getJSONArray("contacts")) { record ->
        val values = record.getJSONObject("values")
        ContactRecord(
            index = record.getInt("index"),
            contactId = record.getString("contactId"),
            created = record.getBoolean("created"),
            filled = strings(record.getJSONArray("filled")),
            values = values.keys().asSequence().associateWith { values.getString(it) },
            joinedBrand = record.getString("joinedBrand"),
        )
    },
)
