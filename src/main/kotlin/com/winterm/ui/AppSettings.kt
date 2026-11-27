package com.winterm.ui

import androidx.compose.ui.graphics.Color
import com.winterm.render.FontManager
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties

/**
 * 终端外观配置（支持持久化至 `~/.winterm-compose/settings.properties`）。
 */
data class AppSettings(
    val themeIndex: Int = 0,
    val customBackgroundHex: String? = null,
    val fontFamily: String = FontManager.DEFAULT_FONT_FAMILY,
    val fontSizePx: Float = DEFAULT_FONT_SIZE_PX,
) {
    fun resolveTheme(): TerminalTheme {
        val base = TerminalTheme.BuiltInThemes[themeIndex.coerceIn(0, TerminalTheme.BuiltInThemes.lastIndex)]
        val customBg = parseHexColor(customBackgroundHex) ?: return base
        val tabBarBg = Color(
            red = (customBg.red * 0.78f).coerceIn(0f, 1f),
            green = (customBg.green * 0.78f).coerceIn(0f, 1f),
            blue = (customBg.blue * 0.78f).coerceIn(0f, 1f),
            alpha = 1f,
        )
        return base.copy(
            background = customBg,
            tabBarBackground = tabBarBg,
        )
    }

    companion object {
        const val MIN_FONT_SIZE_PX = 10f
        const val MAX_FONT_SIZE_PX = 28f
        const val DEFAULT_FONT_SIZE_PX = 15f

        /** 常用深色终端背景色预设 */
        val BackgroundPresets: List<Pair<String, String>> = listOf(
            "纯黑" to "#0C0C0C",
            "曜石" to "#121417",
            "One Dark" to "#1E2127",
            "Tokyo" to "#1A1B26",
            "Mocha" to "#1E1E2E",
            "Nord" to "#2E3440",
            "Solarized" to "#002B36",
            "墨绿" to "#0F1F1C",
        )

        fun normalizeHex(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim().removePrefix("#")
            if (trimmed.length != 6) return null
            if (!trimmed.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            return "#${trimmed.uppercase()}"
        }

        fun parseHexColor(raw: String?): Color? {
            val normalized = normalizeHex(raw) ?: return null
            val rgb = normalized.substring(1).toIntOrNull(16) ?: return null
            return Color(0xFF000000L or rgb.toLong())
        }
    }
}

object AppSettingsStore {

    private fun defaultFile(): Path {
        val home = System.getProperty("user.home") ?: "."
        return Paths.get(home, ".winterm-compose", "settings.properties")
    }

    fun load(path: Path = defaultFile()): AppSettings {
        if (!Files.exists(path)) return AppSettings()
        return try {
            val props = Properties()
            Files.newInputStream(path).use { props.load(it) }
            val themeIdx = props.getProperty("themeIndex")?.toIntOrNull()
                ?.coerceIn(0, TerminalTheme.BuiltInThemes.lastIndex) ?: 0
            val bgHex = AppSettings.normalizeHex(props.getProperty("customBackgroundHex"))
            val fontFamily = props.getProperty("fontFamily")?.trim()
                ?.takeIf { it.isNotEmpty() } ?: FontManager.DEFAULT_FONT_FAMILY
            val fontSize = props.getProperty("fontSizePx")?.toFloatOrNull()
                ?.coerceIn(AppSettings.MIN_FONT_SIZE_PX, AppSettings.MAX_FONT_SIZE_PX)
                ?: AppSettings.DEFAULT_FONT_SIZE_PX
            AppSettings(
                themeIndex = themeIdx,
                customBackgroundHex = bgHex,
                fontFamily = fontFamily,
                fontSizePx = fontSize,
            )
        } catch (_: Exception) {
            AppSettings()
        }
    }

    fun save(settings: AppSettings, path: Path = defaultFile()) {
        try {
            path.parent?.let { Files.createDirectories(it) }
            val props = Properties()
            props.setProperty("themeIndex", settings.themeIndex.toString())
            if (settings.customBackgroundHex != null) {
                props.setProperty("customBackgroundHex", settings.customBackgroundHex)
            }
            props.setProperty("fontFamily", settings.fontFamily)
            props.setProperty("fontSizePx", settings.fontSizePx.toString())
            Files.newOutputStream(path).use { props.store(it, "WinTerm Compose Settings") }
        } catch (_: Exception) {
            // 忽略磁盘只读/权限异常，不影响终端使用
        }
    }
}
