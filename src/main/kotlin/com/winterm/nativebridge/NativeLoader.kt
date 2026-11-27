package com.winterm.nativebridge

import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 原生 DLL 加载器：按依赖顺序从 classpath 解压并加载 `ghostty-vt.dll` 与 `winterm_native.dll`。
 * 兼容 `./gradlew run`、`./gradlew test` 以及 ProGuard + jlink 打包后的独立 `WinTermCompose.exe`。
 */
object NativeLoader {
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val tempDir = Files.createTempDirectory("winterm-native-")
            tempDir.toFile().deleteOnExit()

            // 解压微软官方 OpenConsole.exe + conpty.dll（同一目录，conpty.dll 自动拉起同目录 OpenConsole.exe）
            extractResource("/win32-x86-64/OpenConsole.exe", tempDir.resolve("OpenConsole.exe"))
            val conptyDll = extractResource("/win32-x86-64/conpty.dll", tempDir.resolve("conpty.dll"))
            val ghosttyDll = extractResource("/win32-x86-64/ghostty-vt.dll", tempDir.resolve("ghostty-vt.dll"))
            val jniDll = extractResource("/win32-x86-64/winterm_native.dll", tempDir.resolve("winterm_native.dll"))

            // 按依赖顺序加载：conpty.dll → ghostty-vt.dll → winterm_native.dll
            System.load(conptyDll.toAbsolutePath().toString())
            System.load(ghosttyDll.toAbsolutePath().toString())
            System.load(jniDll.toAbsolutePath().toString())
            loaded = true
        }
    }

    private fun extractResource(resourcePath: String, target: java.nio.file.Path): java.nio.file.Path {
        val stream = NativeLoader::class.java.getResourceAsStream(resourcePath)
            ?: error("Missing native library resource: $resourcePath")
        stream.use { input ->
            Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING)
        }
        target.toFile().deleteOnExit()
        return target
    }
}
