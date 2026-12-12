package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterField

/**
 * 雲端背景 Agent 推進版本時，人碰過的欄位永遠留人的版本（contract/AGENTS.md §2）。
 * 這裡只做「合併」，不改任何人的字：local 的該欄 ownership revision 比 server 新才整欄留下。
 * 附件另外處理：任一邊有人移除留下 tombstone，另一邊都不能讓它復活。
 */
object LetterMerge {
    fun merge(local: Letter?, server: Letter): Letter {
        if (local == null) return server
        val builder = server.toBuilder()
        val localOwnership = local.ownershipList.associateBy { it.field }
        val serverOwnership = server.ownershipList.associateBy { it.field }
        for (field in LetterField.values()) {
            if (field == LetterField.LETTER_FIELD_UNSPECIFIED) continue
            if (field == LetterField.LETTER_FIELD_ATTACHMENTS) continue
            val localHuman = localOwnership[field]?.takeIf { it.owner == FieldOwner.FIELD_OWNER_HUMAN }?.revision ?: -1
            val serverHuman = serverOwnership[field]?.takeIf { it.owner == FieldOwner.FIELD_OWNER_HUMAN }?.revision ?: -1
            if (localHuman > serverHuman) copyField(local, builder, field)
        }
        builder.clearAttachments()
        builder.addAllAttachments(mergeAttachments(local, server))
        builder.revision = maxOf(local.revision, server.revision)
        return builder.build()
    }

    /**
     * 有等待中／被拒絕的變更時，人改過的欄位一律留本機版本：
     * 即使伺服器版本比較新（例如衝突後已經推進），使用者的字也要留到他決定重送或放棄。
     */
    fun keepLocalHumanFields(local: Letter, merged: Letter): Letter {
        val builder = merged.toBuilder()
        val localOwnership = local.ownershipList.associateBy { it.field }
        for (field in LetterField.values()) {
            if (field == LetterField.LETTER_FIELD_UNSPECIFIED) continue
            if (field == LetterField.LETTER_FIELD_ATTACHMENTS) continue
            if (localOwnership[field]?.owner != FieldOwner.FIELD_OWNER_HUMAN) continue
            copyField(local, builder, field)
        }
        builder.revision = maxOf(local.revision, merged.revision)
        return builder.build()
    }

    private fun mergeAttachments(local: Letter, server: Letter): List<LetterAttachment> {
        val merged = LinkedHashMap<String, LetterAttachment>()
        for (attachment in server.attachmentsList) merged[attachment.attachmentId] = attachment
        for (attachment in local.attachmentsList) {
            val existing = merged[attachment.attachmentId]
            if (existing == null) {
                merged[attachment.attachmentId] = attachment
                continue
            }
            // 人移除的 tombstone 優先於任何 PRESENT，AI 的建議不會讓它回來。
            if (existing.state == AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN ||
                attachment.state == AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN
            ) {
                merged[attachment.attachmentId] = if (attachment.state == AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN) {
                    attachment
                } else {
                    existing
                }
            }
        }
        return merged.values.toList()
    }

    private fun copyField(local: Letter, builder: Letter.Builder, field: LetterField) {
        when (field) {
            LetterField.LETTER_FIELD_SUBJECT -> builder.subject = local.subject
            LetterField.LETTER_FIELD_BODY -> {
                builder.clearParagraphs()
                builder.addAllParagraphs(local.paragraphsList)
            }
            LetterField.LETTER_FIELD_TO -> {
                builder.clearTo()
                builder.addAllTo(local.toList)
            }
            LetterField.LETTER_FIELD_CC -> {
                builder.clearCc()
                builder.addAllCc(local.ccList)
            }
            LetterField.LETTER_FIELD_BCC -> {
                builder.clearBcc()
                builder.addAllBcc(local.bccList)
            }
            else -> return
        }
        val ownership = local.ownershipList.filter { it.field == field }
        if (ownership.isNotEmpty()) {
            builder.clearOwnership()
            builder.addAllOwnership(local.ownershipList)
        }
    }
}
