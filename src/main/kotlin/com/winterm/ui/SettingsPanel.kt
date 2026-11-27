package com.winterm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winterm.render.FontManager

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsPanel(
    settings: AppSettings,
    theme: TerminalTheme,
    onSettingsChange: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val installedFonts = remember { FontManager.availableMonospaceFonts() }
    var hexInput by remember(settings.customBackgroundHex) {
        mutableStateOf(settings.customBackgroundHex ?: "")
    }
    var customFontInput by remember(settings.fontFamily) {
        mutableStateOf(settings.fontFamily)
    }

    val panelBg = theme.activeTabBackground
    val borderCol = theme.foreground.copy(alpha = 0.16f)
    val labelCol = theme.foreground.copy(alpha = 0.72f)

    Column(
        modifier = modifier
            .width(340.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(panelBg)
            .border(1.dp, borderCol, RoundedCornerShape(10.dp))
            .padding(14.dp)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 标题栏
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "外观设置",
                color = theme.foreground,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            PanelChip("×", theme, selected = false, onClick = onDismiss)
        }

        // 1. 配色主题
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("配色主题", color = labelCol, fontSize = 11.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TerminalTheme.BuiltInThemes.forEachIndexed { idx, t ->
                    PanelChip(
                        label = t.name,
                        theme = theme,
                        selected = settings.themeIndex == idx,
                        onClick = {
                            onSettingsChange(settings.copy(themeIndex = idx))
                        },
                    )
                }
            }
        }

        // 2. 背景色（预设色块 + 自定义 #RRGGBB）
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("背景色", color = labelCol, fontSize = 11.sp, modifier = Modifier.weight(1f))
                if (settings.customBackgroundHex != null) {
                    PanelChip("恢复默认", theme, selected = false) {
                        hexInput = ""
                        onSettingsChange(settings.copy(customBackgroundHex = null))
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppSettings.BackgroundPresets.forEach { (_, hex) ->
                    val swatchColor = AppSettings.parseHexColor(hex) ?: Color.Black
                    val isSelected = settings.customBackgroundHex.equals(hex, ignoreCase = true)
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) theme.cursor else theme.foreground.copy(alpha = 0.25f),
                                shape = CircleShape,
                            )
                            .clickable {
                                hexInput = hex
                                onSettingsChange(settings.copy(customBackgroundHex = hex))
                            },
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val previewCol = AppSettings.parseHexColor(hexInput) ?: theme.background
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(previewCol)
                        .border(1.dp, borderCol, RoundedCornerShape(4.dp)),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(theme.tabBarBackground)
                        .border(1.dp, borderCol, RoundedCornerShape(5.dp))
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = hexInput,
                        onValueChange = { next ->
                            if (next.length <= 7) {
                                hexInput = next
                                AppSettings.normalizeHex(next)?.let { valid ->
                                    onSettingsChange(settings.copy(customBackgroundHex = valid))
                                }
                            }
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = theme.foreground, fontSize = 12.sp),
                        cursorBrush = SolidColor(theme.cursor),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (hexInput.isEmpty()) {
                        Text("#RRGGBB 自定义背景色", color = theme.foreground.copy(alpha = 0.35f), fontSize = 11.sp)
                    }
                }
            }
        }

        // 3. 字体选择（自动列出本机全部等宽字体，支持滚轮滚动）
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("终端字体（本机已安装 ${installedFonts.size} 款等宽字体）", color = labelCol, fontSize = 11.sp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 132.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    installedFonts.forEach { family ->
                        PanelChip(
                            label = family,
                            theme = theme,
                            selected = settings.fontFamily.equals(family, ignoreCase = true),
                            onClick = {
                                customFontInput = family
                                onSettingsChange(settings.copy(fontFamily = family))
                            },
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(26.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(theme.tabBarBackground)
                        .border(1.dp, borderCol, RoundedCornerShape(5.dp))
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = customFontInput,
                        onValueChange = { customFontInput = it },
                        singleLine = true,
                        textStyle = TextStyle(color = theme.foreground, fontSize = 12.sp),
                        cursorBrush = SolidColor(theme.cursor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Enter) {
                                    val trimmed = customFontInput.trim()
                                    if (trimmed.isNotEmpty()) {
                                        onSettingsChange(settings.copy(fontFamily = trimmed))
                                    }
                                    true
                                } else {
                                    false
                                }
                            },
                    )
                }
                PanelChip("应用", theme, selected = false) {
                    val trimmed = customFontInput.trim()
                    if (trimmed.isNotEmpty()) {
                        onSettingsChange(settings.copy(fontFamily = trimmed))
                    }
                }
            }
        }

        // 4. 文字大小
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("文字大小", color = labelCol, fontSize = 11.sp, modifier = Modifier.weight(1f))
                Text("${settings.fontSizePx.toInt()} px", color = theme.foreground, fontSize = 12.sp)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PanelChip("－", theme, selected = false) {
                    val next = (settings.fontSizePx - 1f).coerceAtLeast(AppSettings.MIN_FONT_SIZE_PX)
                    onSettingsChange(settings.copy(fontSizePx = next))
                }
                PanelChip("＋", theme, selected = false) {
                    val next = (settings.fontSizePx + 1f).coerceAtMost(AppSettings.MAX_FONT_SIZE_PX)
                    onSettingsChange(settings.copy(fontSizePx = next))
                }
                Spacer(Modifier.width(4.dp))
                listOf(12f, 14f, 15f, 16f, 18f, 20f, 24f).forEach { sz ->
                    PanelChip(
                        label = "${sz.toInt()}",
                        theme = theme,
                        selected = settings.fontSizePx.toInt() == sz.toInt(),
                        onClick = { onSettingsChange(settings.copy(fontSizePx = sz)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelChip(
    label: String,
    theme: TerminalTheme,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(24.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(if (selected) theme.cursor.copy(alpha = 0.28f) else theme.tabBarBackground)
            .border(
                width = 1.dp,
                color = if (selected) theme.cursor else theme.foreground.copy(alpha = 0.14f),
                shape = RoundedCornerShape(5.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) theme.foreground else theme.foreground.copy(alpha = 0.82f),
            fontSize = 11.sp,
            maxLines = 1,
        )
    }
}
