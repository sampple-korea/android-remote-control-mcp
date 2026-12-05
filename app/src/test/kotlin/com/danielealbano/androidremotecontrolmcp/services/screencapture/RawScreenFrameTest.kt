package com.danielealbano.androidremotecontrolmcp.services.screencapture

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RawScreenFrameTest {
    @Test
    fun `parses both supported RGBA header layouts`() {
        for (headerSize in listOf(12, 16)) {
            assertEquals(RawScreenFrame(2, 3, headerSize), rawScreenFrame(frame(headerSize)))
        }
    }

    @Test
    fun `rejects unsupported formats and mismatched payloads`() {
        assertNull(rawScreenFrame(frame(headerSize = 12, format = 4)))
        assertNull(rawScreenFrame(frame(headerSize = 12).copyOf(17)))
        assertNull(rawScreenFrame(ByteArray(11)))
    }

    private fun frame(
        headerSize: Int,
        format: Int = 1,
    ): ByteArray =
        ByteBuffer
            .allocate(headerSize + 2 * 3 * 4)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(2)
            .putInt(3)
            .putInt(format)
            .array()
}
