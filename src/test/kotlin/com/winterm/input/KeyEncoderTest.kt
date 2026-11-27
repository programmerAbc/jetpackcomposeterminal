package com.winterm.input

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.awt.Canvas
import java.awt.event.InputEvent
import java.awt.event.KeyEvent as AwtKeyEvent
import java.nio.charset.StandardCharsets

class KeyEncoderTest {
    private val dummyComponent = Canvas()

    private fun keyPressed(keyCode: Int, modifiers: Int = 0): AwtKeyEvent =
        AwtKeyEvent(dummyComponent, AwtKeyEvent.KEY_PRESSED, 0L, modifiers, keyCode, AwtKeyEvent.CHAR_UNDEFINED)

    private fun keyTyped(ch: Char, modifiers: Int = 0): AwtKeyEvent =
        AwtKeyEvent(dummyComponent, AwtKeyEvent.KEY_TYPED, 0L, modifiers, AwtKeyEvent.VK_UNDEFINED, ch)

    @Test
    fun `cursor keys respect application cursor mode DECCKM`() {
        val normalUp = KeyEncoder.encode(keyPressed(AwtKeyEvent.VK_UP), applicationCursorKeys = false)
        assertEquals("\u001B[A", String(normalUp!!, StandardCharsets.US_ASCII))

        val appUp = KeyEncoder.encode(keyPressed(AwtKeyEvent.VK_UP), applicationCursorKeys = true)
        assertEquals("\u001BOA", String(appUp!!, StandardCharsets.US_ASCII))
    }

    @Test
    fun `ctrl c sends ETX 0x03 while ctrl shift c is reserved for clipboard`() {
        val ctrlC = KeyEncoder.encode(keyPressed(AwtKeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK), false)
        assertEquals(listOf(0x03.toByte()), ctrlC?.toList())

        val ctrlShiftC = KeyEncoder.encode(
            keyPressed(AwtKeyEvent.VK_C, InputEvent.CTRL_DOWN_MASK or InputEvent.SHIFT_DOWN_MASK),
            false,
        )
        assertNull(ctrlShiftC)
    }

    @Test
    fun `key typed encodes unicode and ignores control chars`() {
        val cn = KeyEncoder.encode(keyTyped('中'), false)
        assertEquals("中", String(cn!!, StandardCharsets.UTF_8))

        val enterTyped = KeyEncoder.encode(keyTyped('\n'), false)
        assertNull(enterTyped)
    }
}
