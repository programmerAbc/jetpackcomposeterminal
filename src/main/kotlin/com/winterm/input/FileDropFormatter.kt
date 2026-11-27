package com.winterm.input

import java.io.File

/**
 * 拖拽文件/文件夹路径格式化器：
 * - 将拖入终端窗口的一个或多个文件/文件夹转为绝对路径；
 * - 路径包含空格或 PowerShell/CMD 敏感字符时自动加双引号包裹；
 * - 多文件以单个空格分隔。
 */
object FileDropFormatter {

    private val SHELL_SPECIAL_CHARS = charArrayOf(
        '"', '\'', '&', '(', ')', ';', '$', '`', '#', '[', ']', '{', '}', '!', '@', '^', '%', ','
    )

    fun formatPaths(files: List<File>): String =
        files.mapNotNull { file ->
            val path = file.absolutePath.trim()
            if (path.isEmpty()) null else quotePathIfNeeded(path)
        }.joinToString(" ")

    fun quotePathIfNeeded(path: String): String {
        val needsQuotes = path.any { ch -> ch.isWhitespace() || ch in SHELL_SPECIAL_CHARS }
        if (!needsQuotes) return path
        val escaped = path.replace("\"", "\\\"")
        return "\"$escaped\""
    }
}
