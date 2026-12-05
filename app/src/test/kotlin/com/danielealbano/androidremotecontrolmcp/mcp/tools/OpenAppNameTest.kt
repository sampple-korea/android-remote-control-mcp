package com.danielealbano.androidremotecontrolmcp.mcp.tools

import com.danielealbano.androidremotecontrolmcp.data.model.AppInfo
import com.danielealbano.androidremotecontrolmcp.integration.McpIntegrationTestHelper
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.apps.AppManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class OpenAppNameTest {
    private val apps = mockk<AppManager>()
    private val handler = OpenAppHandler(apps)

    @Test
    fun `exact name takes priority over substring and a unique substring also launches`() =
        runTest {
            McpIntegrationTestHelper.mockAndroidLog()
            val helloMatches = listOf(app(1, "Hello World"), app(2, "HELLO"))
            coEvery { apps.listInstalledApps(nameQuery = "hello") } returns helloMatches
            coEvery { apps.listInstalledApps(nameQuery = "world") } returns listOf(app(1, "Hello World"))
            coEvery { apps.openApp(any()) } returns Result.success(Unit)
            handler.execute(name("hello"))
            handler.execute(name("world"))
            coVerify(exactly = 1) { apps.openApp("example.app2") }
            coVerify(exactly = 1) { apps.openApp("example.app1") }
        }

    @Test
    fun `no match or ambiguous name never launches`() =
        runTest {
            coEvery { apps.listInstalledApps(nameQuery = "missing") } returns emptyList()
            coEvery { apps.listInstalledApps(nameQuery = "item") } returns (1..12).map { app(it, "Item $it") }
            assertEquals(true, handler.execute(name("missing")).isError)
            val result = handler.execute(name("item"))
            assertEquals(true, result.isError)
            val text = (result.content.single() as TextContent).text
            assertTrue(text.startsWith(McpToolUtils.UNTRUSTED_CONTENT_WARNING))
            assertEquals(10, Regex("example\\.app[0-9]+").findAll(text).count())
            coVerify(exactly = 0) { apps.openApp(any()) }
        }

    @Test
    fun `both app selectors are rejected`() =
        runTest {
            assertThrows<McpToolException.InvalidParams> {
                handler.execute(
                    buildJsonObject {
                        put("app_name", "Hello")
                        put("package_id", "example.app1")
                    },
                )
            }
        }

    private fun name(value: String) = buildJsonObject { put("app_name", value) }

    private fun app(
        index: Int,
        label: String,
    ) = AppInfo("example.app$index", label, null, 1L, false)
}
