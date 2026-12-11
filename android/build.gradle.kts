plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.sqldelight) apply false
}

/**
 * DESIGN.md guard rails live in :lint-rules as Android Lint checks (UAST resolves call targets, so star imports,
 * import aliases, string templates and line breaks cannot hide a banned call). :app:lintDebug enforces them on the
 * real sources with abortOnError; :lint-rules:test proves every issue red on rule-fixtures/<IssueId>/violation and
 * green on rule-fixtures/<IssueId>/allowed. Both already run under `check`; this alias keeps the old entry point.
 */
tasks.register("checkRules") {
    group = "verification"
    description = "DESIGN.md 規則：:app 的自訂 lint 與 :lint-rules 的紅綠 fixture 測試。"
    dependsOn(":lint-rules:test", ":app:lintDebug")
}
