package com.winterm.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import com.winterm.core.buffer.SearchMatch
import com.winterm.core.buffer.TerminalSearch
import com.winterm.pty.ConPtyProcess
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent as AwtKeyEvent
import javax.swing.SwingUtilities

private class TabEntry(
    val id: Int,
    initialTitle: String,
    val session: TerminalSession,
) {
    var title by mutableStateOf(initialTitle)
}

@Composable
fun MainWindow(
    onCloseRequest: () -> Unit,
) {
    val tabs = remember { mutableStateListOf<TabEntry>() }
    var activeTabIndex by remember { mutableIntStateOf(0) }
    var nextTabId by remember { mutableIntStateOf(1) }

    var settings by remember { mutableStateOf(AppSettingsStore.load()) }
    val theme = remember(settings) { settings.resolveTheme() }
    var settingsOpen by remember { mutableStateOf(false) }

    fun updateSettings(next: AppSettings) {
        settings = next
        AppSettingsStore.save(next)
    }

    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchMatches by remember { mutableStateOf<List<SearchMatch>>(emptyList()) }
    var currentMatchIndex by remember { mutableIntStateOf(-1) }
    val searchFocusRequester = remember { FocusRequester() }

    fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        removed.session.close()
        if (tabs.isEmpty()) {
            onCloseRequest()
        } else {
            activeTabIndex = activeTabIndex.coerceIn(0, tabs.lastIndex)
        }
    }

    fun openTab(commandLine: String = ConPtyProcess.defaultShellCommand(), label: String = "PowerShell") {
        val tabId = nextTabId++
        lateinit var entry: TabEntry
        val session = TerminalSession(
            commandLine = commandLine,
            onTitleChanged = { newTitle ->
                if (newTitle.isNotBlank()) {
                    SwingUtilities.invokeLater { entry.title = newTitle }
                }
            },
            onProcessExit = {
                SwingUtilities.invokeLater {
                    val idx = tabs.indexOfFirst { it.id == tabId }
                    if (idx >= 0) closeTab(idx)
                }
            },
        )
        entry = TabEntry(id = tabId, initialTitle = label, session = session)
        tabs.add(entry)
        activeTabIndex = tabs.lastIndex
    }

    // 启动自动创建首个标签页
    LaunchedEffect(Unit) {
        if (tabs.isEmpty()) {
            openTab()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            for (t in tabs) t.session.close()
            tabs.clear()
        }
    }

    val activeTab = tabs.getOrNull(activeTabIndex)

    fun refreshSearch(query: String, jumpToLatest: Boolean = true) {
        searchQuery = query
        val tab = tabs.getOrNull(activeTabIndex)
        if (tab == null || query.isEmpty()) {
            searchMatches = emptyList()
            currentMatchIndex = -1
            return
        }
        val matches = tab.session.engine.searchViewport(query)
        searchMatches = matches
        if (matches.isEmpty()) {
            currentMatchIndex = -1
        } else {
            currentMatchIndex = if (jumpToLatest) matches.lastIndex else 0
            tab.session.engine.scrollToAbsoluteRow(matches[currentMatchIndex].absRow)
        }
    }

    fun jumpSearch(delta: Int) {
        val tab = tabs.getOrNull(activeTabIndex) ?: return
        if (searchMatches.isEmpty()) return
        currentMatchIndex = (currentMatchIndex + delta + searchMatches.size) % searchMatches.size
        tab.session.engine.scrollToAbsoluteRow(searchMatches[currentMatchIndex].absRow)
    }

    // 切标签时重置搜索高亮
    LaunchedEffect(activeTabIndex) {
        if (searchOpen && searchQuery.isNotEmpty()) {
            refreshSearch(searchQuery)
        } else {
            searchMatches = emptyList()
            currentMatchIndex = -1
        }
    }

    val windowState = rememberWindowState(width = 1180.dp, height = 740.dp)

    Window(
        onCloseRequest = {
            for (t in tabs) t.session.close()
            tabs.clear()
            onCloseRequest()
        },
        title = activeTab?.title ?: "WinTerm Compose",
        state = windowState,
    ) {
        // 全局窗口级快捷键：多标签、历史搜索、字号缩放
        DisposableEffect(window) {
            val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
            val dispatcher = KeyEventDispatcher { awt ->
                if (!window.isActive || awt.id != AwtKeyEvent.KEY_PRESSED) {
                    return@KeyEventDispatcher false
                }
                if (awt.isControlDown && awt.isShiftDown) {
                    when (awt.keyCode) {
                        AwtKeyEvent.VK_T -> {
                            SwingUtilities.invokeLater { openTab() }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_W -> {
                            SwingUtilities.invokeLater { closeTab(activeTabIndex) }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_F -> {
                            SwingUtilities.invokeLater {
                                searchOpen = !searchOpen
                                if (!searchOpen) {
                                    searchMatches = emptyList()
                                    currentMatchIndex = -1
                                }
                            }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_TAB -> {
                            if (tabs.size > 1) {
                                SwingUtilities.invokeLater {
                                    activeTabIndex = (activeTabIndex - 1 + tabs.size) % tabs.size
                                }
                            }
                            return@KeyEventDispatcher true
                        }
                    }
                }
                if (awt.isControlDown && !awt.isShiftDown && !awt.isAltDown) {
                    when (awt.keyCode) {
                        AwtKeyEvent.VK_TAB -> {
                            if (tabs.size > 1) {
                                SwingUtilities.invokeLater {
                                    activeTabIndex = (activeTabIndex + 1) % tabs.size
                                }
                            }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_EQUALS, AwtKeyEvent.VK_PLUS, AwtKeyEvent.VK_ADD -> {
                            SwingUtilities.invokeLater {
                                updateSettings(
                                    settings.copy(fontSizePx = (settings.fontSizePx + 1f).coerceAtMost(AppSettings.MAX_FONT_SIZE_PX))
                                )
                            }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_MINUS, AwtKeyEvent.VK_SUBTRACT -> {
                            SwingUtilities.invokeLater {
                                updateSettings(
                                    settings.copy(fontSizePx = (settings.fontSizePx - 1f).coerceAtLeast(AppSettings.MIN_FONT_SIZE_PX))
                                )
                            }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_0, AwtKeyEvent.VK_NUMPAD0 -> {
                            SwingUtilities.invokeLater {
                                updateSettings(settings.copy(fontSizePx = AppSettings.DEFAULT_FONT_SIZE_PX))
                            }
                            return@KeyEventDispatcher true
                        }
                        AwtKeyEvent.VK_COMMA -> {
                            SwingUtilities.invokeLater {
                                settingsOpen = !settingsOpen
                                if (settingsOpen) searchOpen = false
                            }
                            return@KeyEventDispatcher true
                        }
                    }
                }
                false
            }
            kfm.addKeyEventDispatcher(dispatcher)
            onDispose { kfm.removeKeyEventDispatcher(dispatcher) }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(theme.background)
        ) {
            // 顶部紧凑标签栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp)
                    .background(theme.tabBarBackground)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                tabs.forEachIndexed { idx, tab ->
                    val selected = idx == activeTabIndex
                    Row(
                        modifier = Modifier
                            .height(26.dp)
                            .widthIn(min = 96.dp, max = 200.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (selected) theme.activeTabBackground else Color.Transparent)
                            .clickable { activeTabIndex = idx }
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = tab.title,
                            color = if (selected) theme.foreground else theme.foreground.copy(alpha = 0.6f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "×",
                            color = theme.foreground.copy(alpha = 0.55f),
                            fontSize = 13.sp,
                            modifier = Modifier.clickable { closeTab(idx) },
                        )
                    }
                }

                // 新建默认 Shell 标签
                TopBarChip("+", theme) { openTab() }
                TopBarChip("CMD", theme) { openTab("cmd.exe", "CMD") }
                TopBarChip("WSL", theme) { openTab("wsl.exe", "WSL") }

                Spacer(Modifier.weight(1f))

                // 主题切换、字号、搜索与外观设置
                TopBarChip(theme.name, theme) {
                    val nextIdx = (settings.themeIndex + 1) % TerminalTheme.BuiltInThemes.size
                    updateSettings(settings.copy(themeIndex = nextIdx, customBackgroundHex = null))
                }
                TopBarChip("${settings.fontSizePx.toInt()}px", theme) {
                    settingsOpen = !settingsOpen
                    if (settingsOpen) searchOpen = false
                }
                TopBarChip("🔍", theme) {
                    searchOpen = !searchOpen
                    if (searchOpen) settingsOpen = false
                }
                TopBarChip("⚙", theme) {
                    settingsOpen = !settingsOpen
                    if (settingsOpen) searchOpen = false
                }
            }

            // 终端内容区 + 悬浮历史搜索条 + 外观设置面板
            Box(modifier = Modifier.fillMaxSize()) {
                if (activeTab != null) {
                    TerminalView(
                        session = activeTab.session,
                        hostWindow = window,
                        theme = theme,
                        fontFamily = settings.fontFamily,
                        fontSizePx = settings.fontSizePx,
                        isInputEnabled = !searchOpen && !settingsOpen,
                        searchMatches = searchMatches,
                        currentMatchIndex = currentMatchIndex,
                    )
                }

                if (settingsOpen) {
                    SettingsPanel(
                        settings = settings,
                        theme = theme,
                        onSettingsChange = { updateSettings(it) },
                        onDismiss = { settingsOpen = false },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 12.dp),
                    )
                }

                if (searchOpen) {
                    LaunchedEffect(Unit) {
                        searchFocusRequester.requestFocus()
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 12.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(theme.activeTabBackground)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { refreshSearch(it) },
                            singleLine = true,
                            textStyle = TextStyle(color = theme.foreground, fontSize = 13.sp),
                            cursorBrush = SolidColor(theme.cursor),
                            modifier = Modifier
                                .width(200.dp)
                                .focusRequester(searchFocusRequester)
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown) {
                                        when (ev.key) {
                                            Key.Escape -> {
                                                searchOpen = false
                                                searchMatches = emptyList()
                                                currentMatchIndex = -1
                                                return@onPreviewKeyEvent true
                                            }
                                            Key.Enter -> {
                                                jumpSearch(if (ev.isShiftPressed) -1 else 1)
                                                return@onPreviewKeyEvent true
                                            }
                                        }
                                    }
                                    false
                                },
                        )
                        val counterText = if (searchMatches.isEmpty()) {
                            "0/0"
                        } else {
                            "${currentMatchIndex + 1}/${searchMatches.size}"
                        }
                        Text(counterText, color = theme.foreground.copy(alpha = 0.7f), fontSize = 12.sp)
                        TopBarChip("↑", theme) { jumpSearch(-1) }
                        TopBarChip("↓", theme) { jumpSearch(1) }
                        TopBarChip("×", theme) {
                            searchOpen = false
                            searchMatches = emptyList()
                            currentMatchIndex = -1
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBarChip(
    label: String,
    theme: TerminalTheme,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .height(24.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(theme.activeTabBackground.copy(alpha = 0.65f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = theme.foreground.copy(alpha = 0.85f),
            fontSize = 11.sp,
        )
    }
}
