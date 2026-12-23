package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.toptomcruise.missy.v2.LetterField

/** 收件人欄打開時填的字；沒改字就是跟這一串一樣。 */
internal fun recipientsText(letter: LetterView): String = letter.to.joinToString(", ") { recipientLabel(it) }

private fun textOf(letter: LetterView, field: LetterField): String = when (field) {
    LetterField.LETTER_FIELD_TO -> recipientsText(letter)
    LetterField.LETTER_FIELD_SUBJECT -> letter.subject
    LetterField.LETTER_FIELD_BODY -> letterBody(letter)
    else -> error("這一欄沒有編輯框：$field")
}

/** 正在編輯哪一封的哪一欄、打到哪：三件事綁在一起，不從目前分頁或預設信稿推（票 #356）。 */
class LetterEditing(val letterId: String, val field: LetterField, initial: String) {
    var text by mutableStateOf(initial)
        internal set
}

/**
 * 信稿原地編輯的唯一狀態與唯一出口。開編輯一定要交出是哪一封；
 * 送出時照存下的那一封那一欄送，任何離開方式都走這裡。
 */
class LetterEditor(letters: List<LetterView>, initial: Pair<LetterView, LetterField>?) {
    var current by mutableStateOf(initial?.let { (letter, field) -> LetterEditing(letter.id, field, textOf(letter, field)) })
        private set

    /** 畫面最後一次看到的信稿；離開整頁後還要拿它判斷有沒有改字。 */
    var letters: List<LetterView> = letters

    fun of(letterId: String, field: LetterField): LetterEditing? =
        current?.takeIf { it.letterId == letterId && it.field == field }

    fun of(letterId: String): LetterEditing? = current?.takeIf { it.letterId == letterId }

    /** 打開一欄；原本開著別欄，先把它存回它自己那一封。 */
    fun open(actions: T1Actions, letter: LetterView, field: LetterField) {
        if (of(letter.id, field) != null) return
        save(actions)
        current = LetterEditing(letter.id, field, actions.letterDraft(letter.id, field) ?: textOf(letter, field))
    }

    fun type(actions: T1Actions, editing: LetterEditing, text: String) {
        editing.text = text
        actions.setLetterDraft(editing.letterId, editing.field, text)
    }

    /**
     * 把打的字存回它自己那一封那一欄，編輯框不動。真的改過字才送（票 #347）。
     * 這封信上一筆還沒送完就排在它後面。回 false＝資料層現在不收（沒網路），字留在本機稿。
     */
    fun save(actions: T1Actions): Boolean {
        val editing = current ?: return true
        val letter = letters.firstOrNull { it.id == editing.letterId } ?: return false
        // 沒打過字（本機沒有這一欄的稿）就不送：框裡只是打開時那一份，信稿可能已經換新了。
        if (actions.letterDraft(letter.id, editing.field) == null) return true
        return when {
            editing.text == textOf(letter, editing.field) -> {
                actions.discardLetterDraft(letter.id, editing.field)
                true
            }
            editing.field == LetterField.LETTER_FIELD_TO ->
                actions.editLetter(letter.id, editing.field, recipients = parseRecipients(editing.text), whenFree = true) != null
            else -> actions.editLetter(letter.id, editing.field, editing.text, whenFree = true) != null
        }
    }

    /** 離開編輯：交出去了才收掉編輯框；資料層不收就留著，打的字看得到、能再按完成。 */
    fun leave(actions: T1Actions) {
        if (save(actions)) current = null
    }

    /** 按了復原：框裡如果就是被復原掉的那一版，收起來，畫面照復原後的信稿。 */
    fun closeIfUndone(actions: T1Actions) {
        val editing = current ?: return
        if (actions.letterDraftUndone(editing.letterId, editing.field)) current = null
    }

    /** 採用建議改掉了內文：框裡沒改字就收起來，免得之後用舊字蓋回去；改過的留著給人決定。 */
    fun closeIfUnchanged(actions: T1Actions, letter: LetterView) {
        val editing = of(letter.id, LetterField.LETTER_FIELD_BODY) ?: return
        if (editing.text != letterBody(letter)) return
        actions.discardLetterDraft(letter.id, editing.field)
        current = null
    }

    /** 複製用：畫面上看到什麼就複製什麼（含還在框裡的字）。不在這裡送，免得「已複製」蓋掉「復原」。 */
    fun shown(letter: LetterView): LetterView {
        val editing = of(letter.id) ?: return letter
        return when (editing.field) {
            LetterField.LETTER_FIELD_SUBJECT -> letter.copy(subject = editing.text)
            LetterField.LETTER_FIELD_BODY -> letter.copy(paragraphs = listOf(ParagraphView(editing.text, null)))
            else -> letter
        }
    }
}

/**
 * 整頁離開（返回、跳到別頁）與 App 退到背景時存回正在打的字。
 * 退到背景只存不收，回來接著打；[pickingFile] 時不存：系統的檔案選取器也算退到背景，
 * 先送出文字會讓選回來的附件被「這封信還有動作在路上」擋掉。
 */
@Composable
internal fun SaveLetterEditsOnLeave(editor: LetterEditor, actions: T1Actions, pickingFile: () -> Boolean) {
    DisposableEffect(editor) {
        onDispose { editor.leave(actions) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!pickingFile()) editor.save(actions)
    }
}
