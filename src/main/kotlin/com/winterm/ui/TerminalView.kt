package com.winterm.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextInputService
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.winterm.core.buffer.MouseTrackingMode
import com.winterm.core.buffer.SearchMatch
import com.winterm.core.buffer.TerminalSearch
import com.winterm.input.FileDropFormatter
import com.winterm.input.ImeHandler
import com.winterm.input.KeyEncoder
import com.winterm.input.SelectionManager
import com.winterm.render.FontManager
import com.winterm.render.TerminalRenderer
import kotlinx.coroutines.delay
import java.awt.Desktop
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.Window as AwtWindow
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import kotlin.math.floor

/**
 * 终端主视图（单 Canvas 直调 Skia 原生渲染 + VSync 节流 + 中文 IME 跟随 + 鼠标上报/选区 + 搜索高亮 + Ctrl+Click URL）。
 */
@Suppress("DEPRECATION")
@Composable
fun TerminalView(
    session: TerminalSession,
    hostWindow: AwtWindow? = null,
    theme: TerminalTheme = TerminalTheme.OneDark,
    fontFamily: String = FontManager.DEFAULT_FONT_FAMILY,
    fontSizePx: Float = 15f,
    isInputEnabled: Boolean = true,
    searchMatches: List<SearchMatch> = emptyList(),
    currentMatchIndex: Int = -1,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val textInputService = LocalTextInputService.current
    val fontManager = remember(fontFamily, fontSizePx, density) {
        FontManager(familyName = fontFamily, fontSizePx = fontSizePx, density = density)
    }
    val renderer = remember(fontManager) {
        TerminalRenderer(fontManager, theme)
    }
    val selectionManager = remember(session) { SelectionManager() }
    val focusRequester = remember { FocusRequester() }

    val paddingLeft = 8f
    val paddingRight = 14f // 为右侧滚动条留出安全间距，避免遮挡末列字符
    val paddingTop = 6f

    var renderedGeneration by remember(session) { mutableLongStateOf(0L) }
    var selectionTick by remember { mutableLongStateOf(0L) }
    var cursorBlinkOn by remember { mutableStateOf(true) }
    var preeditText by remember { mutableStateOf("") }
    var viewOffsetInWindow by remember { mutableStateOf(Offset.Zero) }
    var lastCanvasSize by remember { mutableStateOf(IntSize.Zero) }
    var lastImeCommitTimeMs by remember { mutableLongStateOf(0L) }
    var hoveredUrl by remember(session) { mutableStateOf<String?>(null) }
    var snapshot by remember(session) { mutableStateOf(session.engine.captureViewportSnapshot()) }

    val imeHandler = remember(session, textInputService) {
        ImeHandler(
            textInputService = textInputService,
            onCommitText = { committed ->
                lastImeCommitTimeMs = System.currentTimeMillis()
                selectionManager.clear()
                selectionTick++
                session.sendInput(committed.toByteArray(StandardCharsets.UTF_8))
            },
            onPreeditChanged = { text ->
                preeditText = text
                selectionTick++
            },
        )
    }

    DisposableEffect(fontManager, renderer) {
        onDispose {
            renderer.close()
            fontManager.close()
        }
    }

    DisposableEffect(imeHandler, isInputEnabled) {
        if (isInputEnabled) {
            imeHandler.start()
        } else {
            imeHandler.stop()
        }
        onDispose {
            imeHandler.stop()
        }
    }

    LaunchedEffect(theme, session) {
        renderer.updateTheme(theme)
        session.engine.updateDefaultColors(theme.foregroundArgb, theme.backgroundArgb)
        selectionTick++
    }

    LaunchedEffect(isInputEnabled, session) {
        if (isInputEnabled) {
            focusRequester.requestFocus()
        }
    }

    // 字号或容器尺寸变化时，防抖 90ms 再同步 ResizePseudoConsole，避免拖拽窗口边框时
    // ConPTY 高频吐出数十份旧列宽重绘流导致画面剧烈抖动与拖影
    LaunchedEffect(lastCanvasSize, fontManager, density, session) {
        if (lastCanvasSize.width > 0 && lastCanvasSize.height > 0) {
            val usableW = (lastCanvasSize.width / density - paddingLeft - paddingRight).coerceAtLeast(fontManager.cellWidth * 2)
            val usableH = (lastCanvasSize.height / density - paddingTop * 2f).coerceAtLeast(fontManager.cellHeight)
            val newCols = floor(usableW / fontManager.cellWidth).toInt().coerceAtLeast(2)
            val newRows = floor(usableH / fontManager.cellHeight).toInt().coerceAtLeast(1)
            if (newCols != session.engine.cols || newRows != session.engine.rows) {
                delay(90L)
                session.resize(
                    newCols,
                    newRows,
                    (fontManager.cellWidth * density).roundToInt(),
                    (fontManager.cellHeight * density).roundToInt(),
                )
            }
        }
    }

    // 实时同步光标像素矩形给 Windows IME
    LaunchedEffect(snapshot.cursor.col, snapshot.cursor.row, viewOffsetInWindow, fontManager, density, isInputEnabled) {
        if (isInputEnabled) {
            val left = viewOffsetInWindow.x + (paddingLeft + snapshot.cursor.col * fontManager.cellWidth) * density
            val top = viewOffsetInWindow.y + (paddingTop + snapshot.cursor.row * fontManager.cellHeight) * density
            val right = left + fontManager.cellWidth * density
            val bottom = top + fontManager.cellHeight * density
            imeHandler.updateCursorRect(Rect(left, top, right, bottom))
        }
    }

    // VSync 节流循环
    LaunchedEffect(session) {
        var lastBlinkToggleNanos = System.nanoTime()
        while (true) {
            val now = withFrameNanos { it }
            val currentGen = session.engine.dirtyGeneration
            if (currentGen != renderedGeneration) {
                val nextSnap = session.engine.captureViewportSnapshot()
                snapshot = nextSnap
                renderedGeneration = nextSnap.generation
                cursorBlinkOn = true
                lastBlinkToggleNanos = now
            } else if (now - lastBlinkToggleNanos >= 530_000_000L) {
                cursorBlinkOn = !cursorBlinkOn
                lastBlinkToggleNanos = now
            }
        }
    }

    fun copySelectionToClipboard() {
        val sel = selectionManager.selection?.normalized() ?: return
        val text = session.engine.extractText(sel.startAbsRow, sel.startCol, sel.endAbsRow, sel.endCol)
        if (text.isNotEmpty()) {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.setContents(StringSelection(text), null)
        }
    }

    fun pasteFromClipboard(): Boolean {
        return try {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
                val text = clipboard.getData(DataFlavor.stringFlavor) as? String ?: return false
                if (text.isEmpty()) return false
                session.sendPaste(text)
                true
            } else {
                false
            }
        } catch (_: Exception) {
            // 剪贴板占用时静默忽略
            false
        }
    }

    fun openUrlInBrowser(rawUrl: String) {
        val url = if (rawUrl.startsWith("www.", ignoreCase = true)) "https://$rawUrl" else rawUrl
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
                return
            }
        } catch (_: Exception) {
            // 回退到 Windows 原生 url.dll 打开默认浏览器
        }
        try {
            ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
        } catch (_: Exception) {
            // 忽略非法 URI
        }
    }

    // 窗口级文件/文件夹拖拽接入：拖入后自动将绝对路径输入当前活动终端
    DisposableEffect(hostWindow, session, isInputEnabled) {
        if (!isInputEnabled || hostWindow == null) {
            return@DisposableEffect onDispose {}
        }
        val listener = object : DropTargetAdapter() {
            override fun dragEnter(dtde: DropTargetDragEvent) {
                if (dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY)
                } else {
                    dtde.rejectDrag()
                }
            }

            override fun dragOver(dtde: DropTargetDragEvent) {
                if (dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY)
                } else {
                    dtde.rejectDrag()
                }
            }

            override fun drop(dtde: DropTargetDropEvent) {
                if (!dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dtde.rejectDrop()
                    return
                }
                try {
                    dtde.acceptDrop(DnDConstants.ACTION_COPY)
                    val rawList = dtde.transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>
                    val files = rawList?.filterIsInstance<File>().orEmpty()
                    val formatted = FileDropFormatter.formatPaths(files)
                    if (formatted.isNotEmpty()) {
                        session.sendPaste(formatted)
                        hostWindow.toFront()
                        focusRequester.requestFocus()
                    }
                    dtde.dropComplete(true)
                } catch (_: Exception) {
                    dtde.dropComplete(false)
                }
            }
        }
        val dropTarget = DropTarget(hostWindow, DnDConstants.ACTION_COPY, listener, true)
        hostWindow.dropTarget = dropTarget
        onDispose {
            if (hostWindow.dropTarget === dropTarget) {
                hostWindow.dropTarget = null
            }
        }
    }

    // 窗口级 AWT 键盘拦截（仅当本标签激活且未打开搜索框时生效）
    DisposableEffect(session, hostWindow, imeHandler, isInputEnabled) {
        if (!isInputEnabled) {
            return@DisposableEffect onDispose {}
        }
        val kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager()
        val dispatcher = KeyEventDispatcher { awt ->
            if (hostWindow != null && !hostWindow.isActive) {
                return@KeyEventDispatcher false
            }
            if (imeHandler.isComposing) {
                return@KeyEventDispatcher false
            }
            if (awt.id == AwtKeyEvent.KEY_TYPED && awt.keyChar.code >= 0x80 &&
                System.currentTimeMillis() - lastImeCommitTimeMs < 80L
            ) {
                return@KeyEventDispatcher true
            }
            if (awt.id == AwtKeyEvent.KEY_PRESSED && awt.isControlDown && awt.isShiftDown) {
                when (awt.keyCode) {
                    AwtKeyEvent.VK_C -> {
                        copySelectionToClipboard()
                        selectionManager.clear()
                        selectionTick++
                        return@KeyEventDispatcher true
                    }
                    AwtKeyEvent.VK_V -> {
                        pasteFromClipboard()
                        return@KeyEventDispatcher true
                    }
                    // 多标签与搜索快捷键交由 MainWindow 顶层处理
                    AwtKeyEvent.VK_T, AwtKeyEvent.VK_W, AwtKeyEvent.VK_F, AwtKeyEvent.VK_TAB -> {
                        return@KeyEventDispatcher false
                    }
                }
            }
            // 智能 Ctrl+C / Ctrl+V（与 Windows Terminal 一致）：
            // - Ctrl+C：有选区时复制选中文本（中英文/Unicode 通用）并取消选区；无选区时正常发送 SIGINT (0x03)
            // - Ctrl+V：直接粘贴剪贴板文本（遵循 Bracketed Paste）
            if (awt.id == AwtKeyEvent.KEY_PRESSED && awt.isControlDown && !awt.isShiftDown && !awt.isAltDown) {
                if (awt.keyCode == AwtKeyEvent.VK_C && selectionManager.selection != null) {
                    copySelectionToClipboard()
                    selectionManager.clear()
                    selectionTick++
                    return@KeyEventDispatcher true
                }
                if (awt.keyCode == AwtKeyEvent.VK_V) {
                    selectionManager.clear()
                    selectionTick++
                    // 剪贴板有文本时直接走 Bracketed Paste；若剪贴板是图片（如截图），放行 0x16 让 Claude Code 自行读图
                    if (pasteFromClipboard()) {
                        return@KeyEventDispatcher true
                    }
                }
                // Ctrl+Tab、Ctrl+=/- /0、Ctrl+, 交由 MainWindow 处理
                when (awt.keyCode) {
                    AwtKeyEvent.VK_TAB,
                    AwtKeyEvent.VK_EQUALS, AwtKeyEvent.VK_PLUS, AwtKeyEvent.VK_ADD,
                    AwtKeyEvent.VK_MINUS, AwtKeyEvent.VK_SUBTRACT,
                    AwtKeyEvent.VK_0, AwtKeyEvent.VK_NUMPAD0,
                    AwtKeyEvent.VK_COMMA,
                    -> return@KeyEventDispatcher false
                }
            }

            val encoded = KeyEncoder.encode(awt, session.engine.applicationCursorKeys)
            if (encoded != null) {
                selectionManager.clear()
                selectionTick++
                session.sendInput(encoded)
                true
            } else {
                false
            }
        }
        kfm.addKeyEventDispatcher(dispatcher)
        onDispose {
            kfm.removeKeyEventDispatcher(dispatcher)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .focusable()
                .pointerHoverIcon(if (hoveredUrl != null) PointerIcon.Hand else PointerIcon.Text)
                .onGloballyPositioned { coords ->
                    viewOffsetInWindow = coords.positionInWindow()
                }
                .onSizeChanged { size ->
                    lastCanvasSize = size
                }
                .pointerInput(session, fontManager) {
                var lastPressTimeMs = 0L
                var clickCount = 0
                var lastMouseButton = 0
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        val posX = change.position.x / density
                        val posY = change.position.y / density
                        val col = floor((posX - paddingLeft) / fontManager.cellWidth).toInt()
                            .coerceIn(0, (snapshot.cols - 1).coerceAtLeast(0))
                        val row = floor((posY - paddingTop) / fontManager.cellHeight).toInt()
                            .coerceIn(0, (snapshot.rows - 1).coerceAtLeast(0))
                        val absRow = snapshot.topAbsRow + row
                        val shiftHeld = event.keyboardModifiers.isShiftPressed
                        val ctrlHeld = event.keyboardModifiers.isCtrlPressed
                        val mouseMode = session.engine.mouseTrackingMode
                        val reportMouse = mouseMode != MouseTrackingMode.NONE && !shiftHeld
                        val currentBtn = when {
                            event.buttons.isSecondaryPressed -> 2
                            event.buttons.isTertiaryPressed -> 1
                            else -> 0
                        }

                        when (event.type) {
                            PointerEventType.Press -> {
                                focusRequester.requestFocus()
                                if (ctrlHeld && event.buttons.isPrimaryPressed) {
                                    session.engine.findUrlAt(absRow, col)?.let { url ->
                                        openUrlInBrowser(url)
                                        continue
                                    }
                                }
                                if (reportMouse) {
                                    lastMouseButton = currentBtn
                                    session.sendMouseEvent(currentBtn, col, row, pressed = true)
                                } else if (event.buttons.isSecondaryPressed) {
                                    // 智能右键：有选区时复制并清除选区，无选区时粘贴剪贴板（TUI 鼠标上报模式下按住 Shift+右键 生效）
                                    if (selectionManager.selection != null) {
                                        copySelectionToClipboard()
                                        selectionManager.clear()
                                        selectionTick++
                                    } else {
                                        selectionManager.endDrag()
                                        pasteFromClipboard()
                                    }
                                } else if (event.buttons.isPrimaryPressed) {
                                    val nowMs = System.currentTimeMillis()
                                    clickCount = if (nowMs - lastPressTimeMs <= 350L) clickCount + 1 else 1
                                    lastPressTimeMs = nowMs
                                    when {
                                        clickCount >= 3 -> selectionManager.selectLine(absRow, snapshot.cols)
                                        clickCount == 2 -> {
                                            session.engine.findWordBounds(absRow, col)?.let { (s, e) ->
                                                selectionManager.selectWord(absRow, s, e)
                                            }
                                        }
                                        else -> selectionManager.startDrag(absRow, col)
                                    }
                                    selectionTick++
                                }
                            }
                            PointerEventType.Move -> {
                                hoveredUrl = if (ctrlHeld && !change.pressed) {
                                    session.engine.findUrlAt(absRow, col)
                                } else {
                                    null
                                }
                                if (reportMouse) {
                                    val shouldSend = mouseMode == MouseTrackingMode.ANY_EVENT ||
                                        (mouseMode == MouseTrackingMode.BUTTON_EVENT && change.pressed)
                                    if (shouldSend) {
                                        val code = if (change.pressed) (32 + lastMouseButton) else 35
                                        session.sendMouseEvent(code, col, row, pressed = true)
                                    }
                                } else if (change.pressed && event.buttons.isPrimaryPressed) {
                                    selectionManager.updateDrag(absRow, col)
                                    selectionTick++
                                }
                            }
                            PointerEventType.Exit -> {
                                hoveredUrl = null
                            }
                            PointerEventType.Release -> {
                                if (reportMouse) {
                                    session.sendMouseEvent(lastMouseButton, col, row, pressed = false)
                                } else {
                                    selectionManager.endDrag()
                                }
                            }
                            PointerEventType.Scroll -> {
                                val deltaY = change.scrollDelta.y
                                if (deltaY != 0f) {
                                    if (reportMouse) {
                                        val btn = if (deltaY < 0f) 64 else 65
                                        session.sendMouseEvent(btn, col, row, pressed = true)
                                    } else if (snapshot.isAlternateScreen) {
                                        val arrow = if (deltaY < 0f) {
                                            if (session.engine.applicationCursorKeys) "\u001BOA" else "\u001B[A"
                                        } else {
                                            if (session.engine.applicationCursorKeys) "\u001BOB" else "\u001B[B"
                                        }
                                        val bytes = (arrow + arrow + arrow).toByteArray(StandardCharsets.US_ASCII)
                                        session.sendInput(bytes)
                                    } else {
                                        val lines = if (deltaY < 0f) 3 else -3
                                        session.engine.scrollViewportBy(lines)
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
    ) {
        val currentSnap = snapshot
        val blink = cursorBlinkOn
        val currentPreedit = preeditText
        @Suppress("UNUSED_VARIABLE")
        val tick = selectionTick

        drawIntoCanvas { canvas ->
            val skiaCanvas = canvas.skiaCanvas
            val logicalW = size.width / density
            val logicalH = size.height / density
            skiaCanvas.save()
            skiaCanvas.scale(density, density)
            renderer.render(
                canvas = skiaCanvas,
                width = logicalW,
                height = logicalH,
                snapshot = currentSnap,
                selection = selectionManager.selection,
                paddingLeft = paddingLeft,
                paddingTop = paddingTop,
                cursorVisibleBlink = blink,
                preeditText = currentPreedit,
                searchMatches = searchMatches,
                currentMatchIndex = currentMatchIndex,
            )
            skiaCanvas.restore()
        }
        }

        // 右侧可拖拽滚动条（主屏存在历史 Scrollback 时显示，备用屏自动隐藏）
        if (!snapshot.isAlternateScreen && snapshot.scrollbackSize > 0) {
            TerminalScrollbar(
                scrollbackSize = snapshot.scrollbackSize,
                visibleRows = snapshot.rows,
                scrollOffset = snapshot.scrollOffset,
                theme = theme,
                onScrollOffsetChange = { newOffset -> session.engine.setScrollOffset(newOffset) },
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .width(12.dp)
                    .padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
    }
}

@Composable
private fun TerminalScrollbar(
    scrollbackSize: Int,
    visibleRows: Int,
    scrollOffset: Int,
    theme: TerminalTheme,
    onScrollOffsetChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    var trackHeightPx by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }

    val totalLines = (scrollbackSize + visibleRows).coerceAtLeast(1)
    val minThumbPx = 28f * density
    val thumbHeightPx = if (trackHeightPx > 0f) {
        val safeMin = minThumbPx.coerceAtMost(trackHeightPx)
        ((visibleRows.toFloat() / totalLines) * trackHeightPx).coerceIn(safeMin, trackHeightPx)
    } else {
        minThumbPx
    }
    val maxThumbTopPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(0f)
    // scrollOffset = 0 在底部，scrollOffset = scrollbackSize 在顶部
    val fractionFromTop = 1f - (scrollOffset.toFloat() / scrollbackSize.coerceAtLeast(1)).coerceIn(0f, 1f)
    val thumbTopPx = fractionFromTop * maxThumbTopPx

    fun updateFromPointerY(yPx: Float) {
        if (maxThumbTopPx <= 0f) return
        val desiredTop = (yPx - thumbHeightPx * 0.5f).coerceIn(0f, maxThumbTopPx)
        val frac = desiredTop / maxThumbTopPx
        val newOffset = ((1f - frac) * scrollbackSize).roundToInt().coerceIn(0, scrollbackSize)
        onScrollOffsetChange(newOffset)
    }

    Box(
        modifier = modifier
            .onSizeChanged { trackHeightPx = it.height.toFloat() }
            .pointerInput(scrollbackSize, trackHeightPx, thumbHeightPx) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        if (ev.type == PointerEventType.Press) {
                            val y = ev.changes.firstOrNull()?.position?.y ?: continue
                            updateFromPointerY(y)
                        }
                    }
                }
            }
            .pointerInput(scrollbackSize, trackHeightPx, thumbHeightPx) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        updateFromPointerY(offset.y)
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        updateFromPointerY(change.position.y)
                    },
                )
            },
    ) {
        val thumbHeightDp = (thumbHeightPx / density).dp
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset { IntOffset(0, thumbTopPx.roundToInt()) }
                .width(if (isDragging) 7.dp else 5.dp)
                .height(thumbHeightDp)
                .clip(RoundedCornerShape(4.dp))
                .background(theme.foreground.copy(alpha = if (isDragging) 0.65f else 0.35f)),
        )
    }
}
