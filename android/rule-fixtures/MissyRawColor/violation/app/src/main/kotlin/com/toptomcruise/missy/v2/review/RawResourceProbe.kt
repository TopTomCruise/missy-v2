package com.toptomcruise.missy.v2.review

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import com.toptomcruise.missy.v2.R

@Composable
fun RawResourceProbe() {
    Text(stringResource(R.string.audit_encoded_typography), color = colorResource(R.color.audit_raw)) // expect: MissyRawColor
}
