package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.LetterField

/** 收件人欄打開時填的字；沒改字就是跟這一串一樣。 */
internal fun recipientsText(letter: LetterView): String = letter.to.joinToString(", ") { recipientLabel(it) }

/**
 * 信稿編輯框關掉時的唯一出口（票 #347）：真的改過字才送。
 * 沒改就不送出、版號不動，改好的建議照樣能採用。
 */
internal fun T1Actions.editLetterIfChanged(letter: LetterView, field: LetterField, typed: String) {
    // 沒打過字（本機沒有這一欄的稿）就不送：框裡只是打開時那一份，信稿可能已經換新了。
    if (letterDraft(letter.id, field) == null) return
    val current = when (field) {
        LetterField.LETTER_FIELD_TO -> recipientsText(letter)
        LetterField.LETTER_FIELD_SUBJECT -> letter.subject
        else -> letterBody(letter)
    }
    when {
        typed == current -> discardLetterDraft(letter.id, field)
        field == LetterField.LETTER_FIELD_TO -> editLetter(letter.id, field, recipients = parseRecipients(typed))
        else -> editLetter(letter.id, field, typed)
    }
}
