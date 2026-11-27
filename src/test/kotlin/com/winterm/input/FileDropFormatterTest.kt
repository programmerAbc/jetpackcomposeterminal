package com.winterm.input

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

class FileDropFormatterTest {

    @Test
    fun `simple path without spaces is not quoted`() {
        assertEquals(
            "E:\\develop\\workspace\\app.exe",
            FileDropFormatter.quotePathIfNeeded("E:\\develop\\workspace\\app.exe")
        )
    }

    @Test
    fun `path with spaces or shell special chars is double quoted`() {
        assertEquals(
            "\"C:\\Program Files\\My App\\run.ps1\"",
            FileDropFormatter.quotePathIfNeeded("C:\\Program Files\\My App\\run.ps1")
        )
        assertEquals(
            "\"D:\\work\\a&b(1)\\test.txt\"",
            FileDropFormatter.quotePathIfNeeded("D:\\work\\a&b(1)\\test.txt")
        )
    }

    @Test
    fun `multiple dropped files are joined with spaces`() {
        val f1 = File("E:\\temp\\plain.txt")
        val f2 = File("E:\\temp\\my folder\\demo.kt")
        val formatted = FileDropFormatter.formatPaths(listOf(f1, f2))
        assertEquals("${f1.absolutePath} \"${f2.absolutePath}\"", formatted)
    }
}
