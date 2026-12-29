package com.toptomcruise.missy.v2.lint

import com.android.tools.lint.client.api.IssueRegistry
import com.android.tools.lint.client.api.Vendor
import com.android.tools.lint.detector.api.CURRENT_API
import com.android.tools.lint.detector.api.Issue

/** Every DESIGN.md and code-safety issue; rule-fixtures/ has one folder per id. */
val missyIssues: List<Issue> = MissyDesignSystemDetector.ISSUES + MissyTypographyDetector.TYPOGRAPHY +
    MissyStateFlowDetector.SELF_WRITE + MissyChatBoundaryDetector.ISSUE + MissyDuplicateButtonActionDetector.ISSUE

class MissyIssueRegistry : IssueRegistry() {
    override val issues: List<Issue> = missyIssues
    override val api: Int = CURRENT_API
    override val vendor: Vendor = Vendor(vendorName = "Missy V2", identifier = "missy-v2-design-system")
}
