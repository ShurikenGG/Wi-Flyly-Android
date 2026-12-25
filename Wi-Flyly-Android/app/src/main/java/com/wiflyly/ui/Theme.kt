package com.wiflyly.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.wiflyly.Core

private val Light = lightColorScheme(
    primary = Color(0xFF1F5EFF), onPrimary = Color.White, primaryContainer = Color(0xFFDBE5FF),
    onPrimaryContainer = Color(0xFF00184D), secondaryContainer = Color(0xFFFFE2A8), onSecondaryContainer = Color(0xFF2B1D00),
    background = Color(0xFFF3F6FB), surface = Color(0xFFF3F6FB))

private val Dark = darkColorScheme(
    primary = Color(0xFF7AA2FF), onPrimary = Color(0xFF002266), primaryContainer = Color(0xFF17347A),
    onPrimaryContainer = Color(0xFFDBE5FF), secondaryContainer = Color(0xFF6B4A00), onSecondaryContainer = Color(0xFFFFE2A8),
    background = Color(0xFF0B1220), surface = Color(0xFF0B1220))

@Composable
fun WiFlylyTheme(content: @Composable () -> Unit) {
    val choice = rememberTick().let { Core.settings.theme }
    val dark = when (choice) {
        "light" -> false
        "dark", "amoled" -> true
        else -> isSystemInDarkTheme()
    }
    val colors = when {
        choice == "amoled" -> Dark.copy(background = Color.Black, surface = Color.Black)
        dark -> Dark
        else -> Light
    }
    val view = LocalView.current
    SideEffect {
        (view.context as? Activity)?.window?.let {
            WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = !dark
            WindowCompat.getInsetsController(it, view).isAppearanceLightNavigationBars = !dark
        }
    }
    MaterialTheme(colorScheme = colors) { Surface(color = colors.background, content = content) }
}
