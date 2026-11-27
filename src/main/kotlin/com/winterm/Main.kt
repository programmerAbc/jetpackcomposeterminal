package com.winterm

import androidx.compose.ui.window.application
import com.winterm.ui.MainWindow

fun main() = application {
    MainWindow(onCloseRequest = ::exitApplication)
}
