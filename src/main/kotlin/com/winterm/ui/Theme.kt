package com.winterm.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

data class TerminalTheme(
    val name: String,
    val background: Color,
    val foreground: Color,
    val cursor: Color,
    val selectionBackground: Color,
    val tabBarBackground: Color,
    val activeTabBackground: Color,
    val searchMatchBackground: Color,
    val searchCurrentBackground: Color,
    val ansi16: IntArray,
) {
    val backgroundArgb: Int = background.toArgb()
    val foregroundArgb: Int = foreground.toArgb()
    val cursorArgb: Int = cursor.toArgb()
    val selectionBackgroundArgb: Int = selectionBackground.toArgb()
    val searchMatchArgb: Int = searchMatchBackground.toArgb()
    val searchCurrentArgb: Int = searchCurrentBackground.toArgb()

    companion object {
        val OneDark = TerminalTheme(
            name = "One Dark",
            background = Color(0xFF1E2127),
            foreground = Color(0xFFABB2BF),
            cursor = Color(0xFF528BFF),
            selectionBackground = Color(0x663E4451),
            tabBarBackground = Color(0xFF16181D),
            activeTabBackground = Color(0xFF282C34),
            searchMatchBackground = Color(0x55E5C07B),
            searchCurrentBackground = Color(0xBBE5C07B),
            ansi16 = intArrayOf(
                0xFF282C34.toInt(), 0xFFE06C75.toInt(), 0xFF98C379.toInt(), 0xFFE5C07B.toInt(),
                0xFF61AFEF.toInt(), 0xFFC678DD.toInt(), 0xFF56B6C2.toInt(), 0xFFABB2BF.toInt(),
                0xFF5C6370.toInt(), 0xFFE06C75.toInt(), 0xFF98C379.toInt(), 0xFFE5C07B.toInt(),
                0xFF61AFEF.toInt(), 0xFFC678DD.toInt(), 0xFF56B6C2.toInt(), 0xFFFFFFFF.toInt(),
            ),
        )

        val TokyoNight = TerminalTheme(
            name = "Tokyo Night",
            background = Color(0xFF1A1B26),
            foreground = Color(0xFFC0CAF5),
            cursor = Color(0xFF7AA2F7),
            selectionBackground = Color(0x6633467C),
            tabBarBackground = Color(0xFF13141C),
            activeTabBackground = Color(0xFF24283B),
            searchMatchBackground = Color(0x55E0AF68),
            searchCurrentBackground = Color(0xBBE0AF68),
            ansi16 = intArrayOf(
                0xFF15161E.toInt(), 0xFFF7768E.toInt(), 0xFF9ECE6A.toInt(), 0xFFE0AF68.toInt(),
                0xFF7AA2F7.toInt(), 0xFFBB9AF7.toInt(), 0xFF7DCFFF.toInt(), 0xFFA9B1D6.toInt(),
                0xFF414868.toInt(), 0xFFF7768E.toInt(), 0xFF9ECE6A.toInt(), 0xFFE0AF68.toInt(),
                0xFF7AA2F7.toInt(), 0xFFBB9AF7.toInt(), 0xFF7DCFFF.toInt(), 0xFFC0CAF5.toInt(),
            ),
        )

        val CatppuccinMocha = TerminalTheme(
            name = "Catppuccin",
            background = Color(0xFF1E1E2E),
            foreground = Color(0xFFCDD6F4),
            cursor = Color(0xFFF5E0DC),
            selectionBackground = Color(0x6645475A),
            tabBarBackground = Color(0xFF181825),
            activeTabBackground = Color(0xFF313244),
            searchMatchBackground = Color(0x55F9E2AF),
            searchCurrentBackground = Color(0xBBF9E2AF),
            ansi16 = intArrayOf(
                0xFF45475A.toInt(), 0xFFF38BA8.toInt(), 0xFFA6E3A1.toInt(), 0xFFF9E2AF.toInt(),
                0xFF89B4FA.toInt(), 0xFFF5C2E7.toInt(), 0xFF94E2D5.toInt(), 0xFFBAC2DE.toInt(),
                0xFF585B70.toInt(), 0xFFF38BA8.toInt(), 0xFFA6E3A1.toInt(), 0xFFF9E2AF.toInt(),
                0xFF89B4FA.toInt(), 0xFFF5C2E7.toInt(), 0xFF94E2D5.toInt(), 0xFFA6ADC8.toInt(),
            ),
        )

        val BuiltInThemes = listOf(OneDark, TokyoNight, CatppuccinMocha)
    }
}
