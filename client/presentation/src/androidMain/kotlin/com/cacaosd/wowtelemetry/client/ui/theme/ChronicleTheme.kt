package com.cacaosd.wowtelemetry.client.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

@Composable
@JvmName("ChronicleThemeAndroid")
fun ChronicleTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkChronicleColorScheme,
        content = content,
    )
}