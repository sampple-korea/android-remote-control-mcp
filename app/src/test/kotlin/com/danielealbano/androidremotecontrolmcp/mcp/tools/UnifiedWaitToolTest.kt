package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.danielealbano.androidremotecontrolmcp.mcp.InFlightToolCalls
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ElementInfo
import com.danielealbano.androidremotecontrolmcp.services.accessibility.FindBy
import com.danielealbano.androidremotecontrolmcp.testutil.RecordingServerLogRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.server.ServerOptions
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequest
import io.modelcontextprotocol.kotlin.sdk.types.CallToolRequestParams
import io.modelcontextprotocol.kotlin.sdk.types.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.ServerCapabilities
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class UnifiedWaitToolTest {
    private val device = FakeDevice(screen())
    private val resolver = mockk<NodeTargetResolver>()
    private val server =
        Server(
            Implementation(name = "test", version = "test"),
            ServerOptions(capabilities = ServerCapabilities(tools = ServerCapabilities.Tools(listChanged = false))),
        )
    private val registrar =
        LoggedToolRegistrar(
            server,
            RecordingServerLogRepository(),
            inFlightToolCalls = InFlightToolCalls(),
        )

    @BeforeEach
    fun setup() {
        mockkStatic(SystemClock::class)
        var now = 0L
        every { SystemClock.elapsedRealtime() } answers { now.also { now += 100 } }
        UnifiedWaitTool(
            device.accessibilityServiceProvider,
            device.treeParser,
            device.deps.nodeCache,
            resolver,
            device.privacyToolGate,
        ).register(registrar, "test_")
    }

    @AfterEach
    fun teardown() = unmockkStatic(SystemClock::class)

    @Test
    fun `package wait uses foreground root rather than event package`() =
        runTest {
            val service = device.accessibilityServiceProvider
            val root = mockk<AccessibilityNodeInfo>()
            every { service.getRootNode() } returns root
            every { service.getCurrentPackageName() } returns "example.target"
            every { root.packageName } returns "example.other"
            assertEquals(true, waitFor("package_is").isError)
            every { root.packageName } returns "example.target"
            assertNotEquals(true, waitFor("package_is").isError)
        }

    @Test
    fun `text disappearance waits for no visible match`() =
        runTest {
            val selector = NodeSelector(FindBy.TEXT, "text", "Loading", false)
            val match = ElementInfo("label", bounds = BoundsData(0, 0, 10, 10), visible = true)
            every { resolver.parse(any()) } returns NodeTarget.BySelector(selector)
            every { resolver.matches(selector, any(), true) } returns listOf(match)
            assertEquals(true, waitFor("text_disappears").isError)
            every { resolver.matches(selector, any(), true) } returnsMany listOf(listOf(match), emptyList())
            assertNotEquals(true, waitFor("text_disappears").isError)
        }

    private suspend fun waitFor(condition: String) =
        checkNotNull(registrar.handlerFor("wait"))(
            CallToolRequest(
                CallToolRequestParams(
                    name = "test_wait",
                    arguments =
                        buildJsonObject {
                            put("condition", condition)
                            put("text", "Loading")
                            put("package_id", "example.target")
                            put("timeout", 250)
                        },
                ),
            ),
        )
}
