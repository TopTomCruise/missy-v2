package com.toptomcruise.missy.v2.data.db

/** 標成私人前的完整本機列快照：4 秒內復原要把草稿、逐字稿與相關列原樣放回。 */
data class PrivateDraftSnapshot(
    val draft: Draft,
    val letters: List<Letter>,
    val suggestions: List<Suggestion>,
    val todos: List<Todo_card>,
    val pendings: List<Pending_question>,
    val brandFacts: List<Brand_fact>,
    val transcriptLines: List<Transcript_line>,
    val transcriptMeta: Transcript_meta?,
    val callLabel: Call_label?,
    val meetingLabel: Meeting_label?,
    val dueReminders: List<Due_reminder>,
    val processing: Processing_state?,
    val previousManualPrivateAt: Long?,
)
