package dev.sona.recorder

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.core.content.edit

internal data class Appearance(val mode: Int = 0, val systemColors: Boolean = false) {
    fun isDark(night: Boolean) = when (mode) {
        1 -> false
        2 -> true
        else -> night
    }

    fun save(prefs: SharedPreferences) = prefs.edit {
        putInt("mode", mode)
        putBoolean("systemColors", systemColors)
    }

    companion object {
        fun read(prefs: SharedPreferences) = Appearance(
            prefs.getInt("mode", 0).takeIf { it in 0..2 } ?: 0,
            prefs.getBoolean("systemColors", false)
        )
    }
}

internal val LocalRecorderPalette = staticCompositionLocalOf<RecorderPalette> { error("Missing recorder theme") }

internal class RecorderPalette(context: Context, dark: Boolean, useSystem: Boolean) {
    val purple = if (dark) purpleDark else purpleLight
    val system: ColorScheme? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else null
    val active = if (useSystem && system != null) system else purple
    val monitor = MonitorColors(
        if (useSystem && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (dark) system else dynamicDarkColorScheme(context)
        } else null
    )
}

// A dark monitor keeps the level scale, clipping warnings and marker colors legible in either mode.
internal class MonitorColors(scheme: ColorScheme?) {
    val panel = scheme?.surfaceContainer ?: Ink
    val top = scheme?.surfaceContainerHigh ?: Color(0xff332844)
    val bottom = scheme?.surfaceContainerLow ?: Color(0xff211b30)
    val wave = scheme?.primary ?: Lilac
    val played = scheme?.tertiary ?: Mint
    val silent = scheme?.outline ?: Color(0xff6c627c)
    val title = scheme?.onSurface ?: Color(0xfff3ecff)
    val hint = scheme?.onSurfaceVariant ?: Color(0xffd0c4e3)
    val button = scheme?.secondaryContainer ?: Color(0xff514364)
    val buttonText = scheme?.onSecondaryContainer ?: Color(0xfff2e8ff)
    val tabs = scheme?.surfaceContainerHighest ?: Color(0xff3d3252)
    val add = scheme?.primaryContainer ?: Color(0xff46385f)
    val addIcon = scheme?.onPrimaryContainer ?: Lilac
    val track = scheme?.outlineVariant ?: Color(0xff54486b)
    val meter = scheme?.surfaceContainer ?: Color(0xff292138)
    val meterLabel = scheme?.onSurface ?: Color(0xffe6dcf8)
    val meterValue = scheme?.onSurface ?: Color(0xffefe7fa)
    val meterOff = scheme?.outlineVariant ?: Color(0xff51465f)
    val scale = scheme?.onSurfaceVariant ?: Color(0xffc7bed4)
}

private val purpleDark = darkColorScheme(
    background = Color(0xff141219),
    surface = Color(0xff1d1a23),
    surfaceContainer = Color(0xff282431),
    surfaceContainerHigh = Color(0xff332d40),
    surfaceContainerHighest = Color(0xff40394c),
    surfaceVariant = Color(0xff383142),
    primary = Color(0xffcfbaff),
    onPrimary = Color(0xff361769),
    primaryContainer = Color(0xff503883),
    onPrimaryContainer = Color(0xffefe4ff),
    secondaryContainer = Color(0xff3d374b),
    onSecondaryContainer = Color(0xffeee6fa),
    onBackground = Color(0xfff6f0ff),
    onSurface = Color(0xfff6f0ff),
    onSurfaceVariant = Color(0xffc7bed4),
    tertiary = Color(0xff8fe3ce),
    error = Color(0xffffa28e)
)

private val purpleLight = lightColorScheme(
    background = Color(0xfff6f3fb),
    surface = Color(0xfffefbff),
    surfaceContainer = Color(0xffede8f6),
    surfaceContainerHigh = Color(0xffe6dff0),
    surfaceContainerHighest = Color(0xffe0d9eb),
    surfaceVariant = Color(0xffebe6f4),
    primary = Color(0xff6441ae),
    primaryContainer = Color(0xffe9ddff),
    onPrimaryContainer = Color(0xff422573),
    onBackground = Color(0xff211d2b),
    onSurface = Color(0xff211d2b),
    onSurfaceVariant = Color(0xff62596f),
    tertiary = Color(0xff006b5d),
    error = Color(0xffa5311c)
)
