package com.danielealbano.androidremotecontrolmcp.services.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NodePressPointTest {
    @Test
    fun `highest overlapping window is identified without its title`() {
        mockkConstructor(Rect::class)
        try {
            every { anyConstructed<Rect>().contains(10, 10) } returns true
            val app = window(1, AccessibilityWindowInfo.TYPE_APPLICATION)
            val system = window(2, AccessibilityWindowInfo.TYPE_SYSTEM)
            val ime = window(3, AccessibilityWindowInfo.TYPE_INPUT_METHOD)
            val point = NodePressPoint(10f, 10f)
            val keyboard = inspectWindowCenter(listOf(app, system, ime), 1, point) as NodeTouchCheck.Blocked
            assertTrue(keyboard.reason.contains("INPUT_METHOD"))
            assertTrue(keyboard.reason.contains("dismiss the keyboard"))
            assertFalse(keyboard.reason.contains("Private title"))
            val blocker = inspectWindowCenter(listOf(app, system), 1, point) as NodeTouchCheck.Blocked
            assertTrue(blocker.reason.contains("SYSTEM (example.blocker)"))
            assertFalse(blocker.reason.contains("Private title"))
        } finally {
            unmockkConstructor(Rect::class)
        }
    }

    private fun window(
        layer: Int,
        type: Int,
    ): AccessibilityWindowInfo {
        val root = mockk<AccessibilityNodeInfo>()
        every { root.packageName } returns "example.blocker"
        val window = mockk<AccessibilityWindowInfo>(relaxed = true)
        every { window.id } returns layer
        every { window.layer } returns layer
        every { window.type } returns type
        every { window.title } returns "Private title"
        every { window.root } returns root
        return window
    }
}
