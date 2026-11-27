package com.winterm.ui

import androidx.compose.ui.graphics.Color
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class AppSettingsTest {

    @Test
    fun `hex normalization and parsing handles valid and invalid colors`() {
        assertEquals("#1A2B3C", AppSettings.normalizeHex("1a2b3c"))
        assertEquals("#0C0C0C", AppSettings.normalizeHex(" #0c0c0c "))
        assertNull(AppSettings.normalizeHex("#123"))
        assertNull(AppSettings.normalizeHex("GGGGGG"))
        assertEquals(Color(0xFF1A2B3C), AppSettings.parseHexColor("#1a2b3c"))
    }

    @Test
    fun `custom background overrides base theme background`() {
        val settings = AppSettings(themeIndex = 0, customBackgroundHex = "#0C0C0C")
        val resolved = settings.resolveTheme()
        assertEquals(Color(0xFF0C0C0C), resolved.background)
        assertEquals(TerminalTheme.OneDark.foreground, resolved.foreground)
    }

    @Test
    fun `settings persist and reload cleanly`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("settings.properties")
        val original = AppSettings(
            themeIndex = 2,
            customBackgroundHex = "#0F1F1C",
            fontFamily = "Consolas",
            fontSizePx = 18f,
        )
        AppSettingsStore.save(original, file)
        val loaded = AppSettingsStore.load(file)
        assertEquals(original, loaded)
    }
}
