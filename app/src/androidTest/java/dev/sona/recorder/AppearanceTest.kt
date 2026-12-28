package dev.sona.recorder

import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class AppearanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun upgradingKeepsTheOldModeAndPaletteChangesLeaveAudioSettingsAlone() {
        val name = "appearance-test-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, 0)
        try {
            assertEquals(Appearance(), Appearance.read(prefs))
            for (mode in 0..2) {
                prefs.edit().clear().putInt("mode", mode).putString("config", "keep").apply()
                val old = Appearance.read(prefs)
                assertEquals(Appearance(mode, false), old)
                val synced = old.copy(systemColors = true)
                synced.save(prefs)
                assertEquals(synced, Appearance.read(prefs))
                for (night in listOf(false, true)) {
                    assertEquals(if (mode == 0) night else mode == 2, synced.isDark(night))
                }
                val changed = synced.copy(mode = (mode + 1) % 3)
                changed.save(prefs)
                assertEquals(changed, Appearance.read(prefs))
                changed.copy(systemColors = false).save(prefs)
                assertEquals(Appearance(changed.mode, false), Appearance.read(prefs))
                assertEquals("keep", prefs.getString("config", null))
            }
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun systemColorsFollowAndroidWhileTheSignalPanelAlwaysUsesDarkTones() {
        for (dark in listOf(false, true)) {
            val brand = RecorderPalette(context, dark, false)
            assertEquals(if (dark) Color(0xffcfbaff) else Color(0xff6441ae), brand.active.primary)
            assertEquals(Ink, brand.monitor.panel)
            assertEquals(Lilac, brand.monitor.wave)
            val system = RecorderPalette(context, dark, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val night = dynamicDarkColorScheme(context)
                val expected = if (dark) night else dynamicLightColorScheme(context)
                assertNotNull(system.system)
                assertEquals(expected.primary, system.active.primary)
                assertEquals(expected.surface, system.active.surface)
                assertEquals(expected.primaryContainer, system.active.primaryContainer)
                assertEquals(night.primary, system.monitor.wave)
                assertEquals(night.surfaceContainer, system.monitor.panel)
            } else {
                assertNull(system.system)
                assertSame(system.purple, system.active)
                assertEquals(Lilac, system.monitor.wave)
                assertEquals(Ink, system.monitor.panel)
            }
        }
    }
}