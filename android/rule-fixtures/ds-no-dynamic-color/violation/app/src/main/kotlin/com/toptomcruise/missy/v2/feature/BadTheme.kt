package com.toptomcruise.missy.v2.feature

@Composable
fun BadTheme(context: Context, dark: Boolean) {
    val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context) // expect: ds-no-dynamic-color
    MaterialTheme(colorScheme = scheme) { }
}
