package com.danielealbano.androidremotecontrolmcp.mcp.tools

import com.danielealbano.androidremotecontrolmcp.mcp.McpCaller
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.privacy.SCREEN_POLICY_OFF
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.IndexedNode
import com.danielealbano.androidremotecontrolmcp.services.accessibility.IndexedSnapshot
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateIndexStore
import io.mockk.coEvery
import io.mockk.every
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SnapshotTargetResolverTest {
    private val bounds = BoundsData(0, 0, 50, 60)
    private val args =
        buildJsonObject {
            put("snap", "old")
            put("index", 1)
        }

    @Test
    fun `unrelated change preserves verified live target`() =
        runTest {
            val device = FakeDevice(screen(FakeNode("target", bounds)))
            assertEquals(JsonPrimitive("target"), resolver(device).singular(args)?.get("node_id"))
        }

    @Test
    fun `moved ambiguous or disabled target expires`() =
        runTest {
            val moved = FakeNode("target", bounds.copy(top = 1))
            val target = FakeNode("target", bounds)
            val movedDevice = FakeDevice(screen(moved))
            val duplicateDevice = FakeDevice(screen(target, target))
            val disabledDevice = FakeDevice(screen(target))
            val devices = listOf(movedDevice, duplicateDevice, disabledDevice)
            val resolvers = devices.map(::resolver)
            every { disabledDevice.live("target").isEnabled } returns false
            for (resolver in resolvers) {
                assertThrows<McpToolException.SnapshotExpired> { resolver.singular(args) }
            }
        }

    private fun resolver(device: FakeDevice): SnapshotTargetResolver {
        val service = device.accessibilityServiceProvider
        val windowId = FakeDevice.WINDOW_ID
        every { service.getCurrentPackageName() } returns "example.app"
        every { service.getCurrentActivityName() } returns "Example"
        every { service.uiStructureVersion() } returns 2L
        every { device.live("target").windowId } returns windowId
        every { device.live("target").isVisibleToUser } returns true
        every { device.live("target").isEnabled } returns true
        every { device.treeParser.generateNodeId(any(), bounds, 1, 0, "root") } returns "target"
        coEvery { device.privacyToolGate.policySignature() } returns SCREEN_POLICY_OFF
        val store = ScreenStateIndexStore()
        val targets = mapOf(1 to IndexedNode("target", windowId, bounds))
        store.store(McpCaller.OPEN, IndexedSnapshot("old", 1, FAKE_SCREEN, "example.app", "Example", targets))
        return SnapshotTargetResolver(store, service, device.privacyToolGate, device.treeParser, device.deps.nodeCache)
    }
}
