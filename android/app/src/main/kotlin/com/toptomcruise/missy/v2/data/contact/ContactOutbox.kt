package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.data.db.Vault
import org.json.JSONArray
import org.json.JSONObject

/**
 * 手機已經改好、雲端還沒確認收到的聯絡人內容（票 #541）。存在這個帳號的手機資料裡，斷線或 App 重開都接得上：
 * [Unsent] 送到之前，背景 Pull 不能拿雲端的舊內容蓋掉；[FirstCreate] 讓回應遺失的新增用原本那一次的內容與 id 重送。
 * 只放會上雲的四個欄位，沒有電話與 LINE 名稱。
 */
internal class ContactOutbox(private val vault: Vault) {
    /** @param base 改之前的雲端版本；@param wanted 手機現在要的內容。 */
    data class Unsent(val base: ContactCloudBase, val wanted: ContactCloudBase)

    data class FirstCreate(val mutationId: String, val fields: ContactCloudBase)

    fun unsent(contactId: String): Unsent? = vault.setting(UNSENT + contactId)?.let { raw ->
        runCatching { JSONObject(raw).let { Unsent(it.getJSONObject("base").fields(), it.getJSONObject("wanted").fields()) } }.getOrNull()
    }

    fun keepUnsent(contactId: String, unsent: Unsent) = vault.setSetting(
        UNSENT + contactId,
        JSONObject().put("base", unsent.base.json()).put("wanted", unsent.wanted.json()).toString(),
    )

    fun clearUnsent(contactId: String) = vault.clearSetting(UNSENT + contactId)

    fun unsentContactIds(): List<String> = idsOf(UNSENT)

    fun firstCreate(contactId: String): FirstCreate? = vault.setting(CREATE + contactId)?.let { raw ->
        runCatching { JSONObject(raw).let { FirstCreate(it.getString("id"), it.getJSONObject("fields").fields()) } }.getOrNull()
    }

    fun keepFirstCreate(contactId: String, create: FirstCreate) =
        vault.setSetting(CREATE + contactId, JSONObject().put("id", create.mutationId).put("fields", create.fields.json()).toString())

    fun clearFirstCreate(contactId: String) = vault.clearSetting(CREATE + contactId)

    fun firstCreateContactIds(): List<String> = idsOf(CREATE)

    private fun idsOf(prefix: String): List<String> =
        vault.settings().keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }

    private fun ContactCloudBase.json(): JSONObject = JSONObject()
        .put("revision", revision).put("name", name).put("email", email).put("title", title).put("brandIds", JSONArray(brandIds))

    private fun JSONObject.fields(): ContactCloudBase = getJSONArray("brandIds").let { ids ->
        ContactCloudBase(
            getLong("revision"), getString("name"), getString("email"), getString("title"),
            List(ids.length()) { ids.getString(it) },
        )
    }

    private companion object {
        const val UNSENT = "contact_unsent:"
        const val CREATE = "contact_first_create:"
    }
}
