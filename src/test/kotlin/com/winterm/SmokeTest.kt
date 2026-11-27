package com.winterm

import com.winterm.core.model.TerminalColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmokeTest {
    @Test
    fun `terminal color packs default indexed and rgb without loss`() {
        assertTrue(TerminalColor.DEFAULT.isDefault)

        val indexed = TerminalColor.indexed(196)
        assertFalse(indexed.isDefault)
        assertEquals(TerminalColor.TYPE_INDEXED, indexed.type)
        assertEquals(196, indexed.index)

        val rgb = TerminalColor.rgb(0x52, 0x8B, 0xFF)
        assertFalse(rgb.isDefault)
        assertEquals(TerminalColor.TYPE_RGB, rgb.type)
        assertEquals(0x528BFF, rgb.rgb)
    }
}
