package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.graphics.Bitmap
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotFormat
import com.danielealbano.androidremotecontrolmcp.mcp.McpCaller
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeCache
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityTreeParser
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.CompactTreeFormatter
import com.danielealbano.androidremotecontrolmcp.services.accessibility.PaginationTestTrees
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenInfo
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateDiffStoreImpl
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateFormatOptions
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateSnapshotCacheImpl
import com.danielealbano.androidremotecontrolmcp.services.accessibility.WebViewNodeMerger
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenCaptureProvider
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenshotAnnotator
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenshotEncoder
import com.danielealbano.androidremotecontrolmcp.testutil.PrivacyToolTestDoubles
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@DisplayName("Screen Introspection Tools")
class ScreenIntrospectionToolsTest {
    private lateinit var mockAccessibilityServiceProvider: AccessibilityServiceProvider
    private lateinit var mockScreenCaptureProvider: ScreenCaptureProvider
    private lateinit var mockTreeParser: AccessibilityTreeParser
    private lateinit var mockCompactTreeFormatter: CompactTreeFormatter
    private lateinit var mockScreenshotAnnotator: ScreenshotAnnotator
    private lateinit var mockScreenshotEncoder: ScreenshotEncoder
    private lateinit var mockNodeCache: AccessibilityNodeCache
    private lateinit var mockRootNode: AccessibilityNodeInfo
    private lateinit var mockWindowInfo: AccessibilityWindowInfo

    @BeforeEach
    fun setUp() {
        mockAccessibilityServiceProvider = mockk<AccessibilityServiceProvider>(relaxed = true)
        mockScreenCaptureProvider = mockk<ScreenCaptureProvider>()
        mockTreeParser = mockk<AccessibilityTreeParser>()
        mockCompactTreeFormatter = mockk<CompactTreeFormatter>()
        mockScreenshotAnnotator = mockk(relaxed = true)
        mockScreenshotEncoder = mockk(relaxed = true)
        every { mockScreenshotEncoder.resizeBitmapProportional(any(), any(), any()) } answers { firstArg() }
        every { mockScreenshotEncoder.encodeToBase64(any()) } answers { firstArg<ByteArray>().decodeToString() }
        mockNodeCache = mockk<AccessibilityNodeCache>(relaxed = true)
        mockRootNode = mockk<AccessibilityNodeInfo>(relaxed = true)
        mockWindowInfo = mockk<AccessibilityWindowInfo>(relaxed = true)
        // countKeptNodes (an extension fn) walks the tree via shouldKeepNode; stub it on the strict
        // formatter mock so every existing test's small tree counts as <=200 nodes and stays on the
        // single-page (formatMultiWindow) path. Pagination tests below use a real CompactTreeFormatter.
        every { mockCompactTreeFormatter.shouldKeepNode(any()) } returns true
        // collectScreenStateRows (an extension fn, runs on every fresh capture to maintain the diff
        // baseline) renders each row via appendElementRow and tags it with the window's
        // buildWindowHeader; on the strict mock the row appends nothing and the header is empty,
        // which is fine — the existing tests never ask for a diff.
        every { mockCompactTreeFormatter.appendElementRow(any(), any(), any(), any(), any(), any()) } returns Unit
        every { mockCompactTreeFormatter.buildWindowHeader(any()) } returns ""
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    private val sampleTree =
        AccessibilityNodeData(
            id = "node_root",
            className = "android.widget.FrameLayout",
            bounds = BoundsData(0, 0, 1080, 2400),
            visible = true,
            enabled = true,
            children =
                listOf(
                    AccessibilityNodeData(
                        id = "node_btn",
                        className = "android.widget.Button",
                        text = "OK",
                        bounds = BoundsData(100, 200, 300, 260),
                        clickable = true,
                        visible = true,
                        enabled = true,
                    ),
                ),
        )

    private val sampleScreenInfo =
        ScreenInfo(
            width = 1080,
            height = 2400,
            densityDpi = 420,
            orientation = "portrait",
        )

    private val sampleCompactOutput =
        "screen:1080x2400 density:420 orientation:portrait\n" +
            "--- window:0 type:APPLICATION pkg:com.example title:Test activity:.Main " +
            "layer:0 focused:true ---\n" +
            "node_id\tclass\ttext\tdesc\tres_id\tbounds\tflags\n" +
            "node_btn\tButton\tOK\t-\t-\t100,200,300,260\tclk\n" +
            "hierarchy:\nnode_btn"

    @Suppress("LongMethod")
    private fun setupReadyService() {
        every { mockAccessibilityServiceProvider.isReady() } returns true
        every { mockWindowInfo.id } returns 0
        every { mockWindowInfo.root } returns mockRootNode
        every { mockWindowInfo.type } returns AccessibilityWindowInfo.TYPE_APPLICATION
        every { mockWindowInfo.title } returns "Test"
        every { mockWindowInfo.layer } returns 0
        every { mockWindowInfo.isFocused } returns true
        every { mockRootNode.refresh() } returns true
        every { mockRootNode.packageName } returns "com.example"
        every {
            mockAccessibilityServiceProvider.getAccessibilityWindows()
        } returns listOf(mockWindowInfo)
        every { mockAccessibilityServiceProvider.getCurrentPackageName() } returns "com.example"
        every { mockAccessibilityServiceProvider.getCurrentActivityName() } returns ".Main"
        every { mockAccessibilityServiceProvider.getScreenInfo() } returns sampleScreenInfo
        every { mockTreeParser.parseTree(mockRootNode, "root_w0", any()) } returns sampleTree
        every {
            mockCompactTreeFormatter.formatMultiWindow(any(), eq(sampleScreenInfo), any(), any())
        } returns sampleCompactOutput
        every { mockCompactTreeFormatter.shouldKeepNode(any()) } returns true
    }

    // ─────────────────────────────────────────────────────────────────────
    // get_screen_state
    // ─────────────────────────────────────────────────────────────────────

    @Nested
    @DisplayName("GetScreenStateHandler")
    inner class GetScreenStateTests {
        private lateinit var handler: GetScreenStateHandler

        @BeforeEach
        fun setUp() {
            handler =
                GetScreenStateHandler(
                    mockTreeParser,
                    mockAccessibilityServiceProvider,
                    mockScreenCaptureProvider,
                    mockCompactTreeFormatter,
                    mockScreenshotAnnotator,
                    mockScreenshotEncoder,
                    mockNodeCache,
                    ScreenStateSnapshotCacheImpl(),
                    WebViewNodeMerger(),
                    PrivacyToolTestDoubles.passthroughGate(),
                    PrivacyToolTestDoubles.screenshotRedactor(),
                    ScreenStateDiffStoreImpl(),
                )
        }

        @Test
        @DisplayName("returns compact tree when service is ready")
        fun returnsCompactTreeWhenServiceIsReady() =
            runTest {
                setupReadyService()

                val result = handler.execute(null)

                assertEquals(1, result.content.size)
                val textContent = result.content[0] as TextContent
                assertEquals(sampleCompactOutput, stripUntrustedWarning(textContent.text).substringAfter('\n'))
            }

        @Test
        @DisplayName("clears the framework node cache before reading windows on a fresh request")
        fun clearsFrameworkNodeCacheBeforeFreshRead() =
            runTest {
                setupReadyService()

                handler.execute(null)

                // The cache clear MUST precede the tree read, otherwise the read still serves stale
                // WebView nodes from the framework cache (the whole point of the fix).
                verifyOrder {
                    mockAccessibilityServiceProvider.clearFrameworkNodeCache()
                    mockAccessibilityServiceProvider.getAccessibilityWindows()
                }
            }

        @Test
        @DisplayName("does not clear the framework node cache on a paged (cursor) request")
        fun doesNotClearFrameworkNodeCacheOnPagedRequest() =
            runTest {
                setupReadyService()

                // A cursor request is served from the snapshot cache and performs no fresh tree
                // read, so there is nothing to un-stale — clearing the framework cache would be
                // pointless work.
                handler.execute(buildJsonObject { put("cursor", "missing.2") })

                verify(exactly = 0) { mockAccessibilityServiceProvider.clearFrameworkNodeCache() }
            }

        @Test
        @DisplayName("includes screenshot when include_screenshot is true")
        fun includesScreenshotWhenIncludeScreenshotIsTrue() =
            runTest {
                setupReadyService()
                every { mockScreenCaptureProvider.isScreenCaptureAvailable() } returns true
                val mockBitmap = mockk<Bitmap>(relaxed = true)
                val mockAnnotatedBitmap = mockk<Bitmap>(relaxed = true)
                coEvery {
                    mockScreenCaptureProvider.captureRawBitmap()
                } returns Result.success(mockBitmap)
                every {
                    mockScreenshotAnnotator.annotate(any(), any(), any(), any(), any())
                } returns mockAnnotatedBitmap
                every {
                    mockScreenshotEncoder.encodeBitmap(any(), any(), any())
                } returns "base64data".encodeToByteArray()

                val params = buildJsonObject { put("include_screenshot", true) }
                val result = handler.execute(params)

                assertEquals(2, result.content.size)
                val textContent = result.content[0] as TextContent
                assertEquals(sampleCompactOutput, stripUntrustedWarning(textContent.text).substringAfter('\n'))
                val imageContent = result.content[1] as ImageContent
                assertEquals("base64data", imageContent.data)
                assertEquals("image/webp", imageContent.mimeType)
            }

        @Test
        @DisplayName("screenshot uses 700px max size")
        fun screenshotUses700pxMaxSize() =
            runTest {
                setupReadyService()
                every { mockScreenCaptureProvider.isScreenCaptureAvailable() } returns true
                val mockBitmap = mockk<Bitmap>(relaxed = true)
                val mockAnnotatedBitmap = mockk<Bitmap>(relaxed = true)
                coEvery {
                    mockScreenCaptureProvider.captureRawBitmap()
                } returns Result.success(mockBitmap)
                every {
                    mockScreenshotAnnotator.annotate(any(), any(), any(), any(), any())
                } returns mockAnnotatedBitmap
                every {
                    mockScreenshotEncoder.encodeBitmap(any(), any(), any())
                } returns "base64data".encodeToByteArray()

                val params = buildJsonObject { put("include_screenshot", true) }
                handler.execute(params)
                verify(exactly = 1) { mockScreenshotEncoder.resizeBitmapProportional(mockBitmap, 700, 700) }

                coVerify(exactly = 1) {
                    mockScreenCaptureProvider.captureRawBitmap()
                }
            }

        @Test
        @DisplayName("does not include screenshot by default")
        fun doesNotIncludeScreenshotByDefault() =
            runTest {
                setupReadyService()

                val result = handler.execute(null)

                assertEquals(1, result.content.size)
                assertTrue(result.content[0] is TextContent)
                coVerify(exactly = 0) {
                    mockScreenCaptureProvider.captureRawBitmap()
                }
            }

        @Test
        @DisplayName("does not include screenshot when false")
        fun doesNotIncludeScreenshotWhenFalse() =
            runTest {
                setupReadyService()

                val params = buildJsonObject { put("include_screenshot", false) }
                val result = handler.execute(params)

                assertEquals(1, result.content.size)
                assertTrue(result.content[0] is TextContent)
                coVerify(exactly = 0) {
                    mockScreenCaptureProvider.captureRawBitmap()
                }
            }

        @Test
        @DisplayName("throws PermissionDenied when accessibility service not ready")
        fun throwsPermissionDeniedWhenAccessibilityServiceNotReady() =
            runTest {
                every { mockAccessibilityServiceProvider.isReady() } returns false

                val exception =
                    assertThrows<McpToolException.PermissionDenied> {
                        handler.execute(null)
                    }
                assertTrue(exception.message!!.contains("Accessibility service not enabled"))
            }

        @Test
        @DisplayName("throws ActionFailed when no windows and no root node available")
        fun throwsActionFailedWhenNoWindowsAndNoRootNode() =
            runTest {
                every { mockAccessibilityServiceProvider.isReady() } returns true
                every {
                    mockAccessibilityServiceProvider.getAccessibilityWindows()
                } returns emptyList()
                every { mockAccessibilityServiceProvider.getRootNode() } returns null

                assertThrows<McpToolException.ActionFailed> {
                    handler.execute(null)
                }
            }

        @Test
        @DisplayName("throws PermissionDenied when screenshot requested but capture not available")
        fun throwsPermissionDeniedWhenScreenshotRequestedButCaptureNotAvailable() =
            runTest {
                setupReadyService()
                coEvery { mockScreenCaptureProvider.captureRawBitmap() } returns
                    Result.failure(McpToolException.PermissionDenied("Screen capture not available"))

                val params = buildJsonObject { put("include_screenshot", true) }
                val exception =
                    assertThrows<McpToolException.PermissionDenied> {
                        handler.execute(params)
                    }
                assertTrue(exception.message!!.contains("Screen capture not available"))
            }

        @Test
        @DisplayName("throws ActionFailed when screenshot capture fails")
        fun throwsActionFailedWhenScreenshotCaptureFails() =
            runTest {
                setupReadyService()
                every { mockScreenCaptureProvider.isScreenCaptureAvailable() } returns true
                coEvery {
                    mockScreenCaptureProvider.captureRawBitmap()
                } returns Result.failure(RuntimeException("Screenshot capture failed"))

                val params = buildJsonObject { put("include_screenshot", true) }
                val exception =
                    assertThrows<McpToolException.ActionFailed> {
                        handler.execute(params)
                    }
                assertTrue(exception.message!!.contains("Screenshot capture failed"))
            }

        @Test
        @DisplayName("populates cache and recycles window info but not root node after parsing")
        fun populatesCacheAndRecyclesWindowInfoButNotRootNodeAfterParsing() =
            runTest {
                setupReadyService()

                handler.execute(null)

                @Suppress("DEPRECATION")
                verify(exactly = 0) { mockRootNode.recycle() }
                verify(exactly = 1) { mockNodeCache.populate(any()) }
                @Suppress("DEPRECATION")
                verify(exactly = 1) { mockWindowInfo.recycle() }
            }

        @Test
        @DisplayName("getFreshWindows fallback path returns degraded output")
        fun getFreshWindowsFallbackPathReturnsDegradedOutput() =
            runTest {
                every { mockAccessibilityServiceProvider.isReady() } returns true
                every {
                    mockAccessibilityServiceProvider.getAccessibilityWindows()
                } returns emptyList()
                val fallbackRootNode = mockk<AccessibilityNodeInfo>(relaxed = true)
                every { mockAccessibilityServiceProvider.getRootNode() } returns fallbackRootNode
                every { fallbackRootNode.windowId } returns 42
                every { fallbackRootNode.packageName } returns "com.fallback"
                every { mockTreeParser.parseTree(fallbackRootNode, "root_w42", any()) } returns sampleTree
                every { mockAccessibilityServiceProvider.getScreenInfo() } returns sampleScreenInfo
                val degradedOutput = "degraded output"
                every {
                    mockCompactTreeFormatter.formatMultiWindow(
                        match { it.degraded },
                        eq(sampleScreenInfo),
                        any(),
                        any(),
                    )
                } returns degradedOutput

                val result = handler.execute(null)

                assertEquals(1, result.content.size)
                val textContent = result.content[0] as TextContent
                assertEquals(degradedOutput, stripUntrustedWarning(textContent.text).substringAfter('\n'))

                @Suppress("DEPRECATION")
                verify(exactly = 0) { fallbackRootNode.recycle() }
                verify(exactly = 1) { mockNodeCache.populate(any()) }
            }

        @Test
        @DisplayName("getFreshWindows throws ActionFailed when all windows have null roots")
        fun throwsActionFailedWhenAllWindowsHaveNullRoots() =
            runTest {
                every { mockAccessibilityServiceProvider.isReady() } returns true
                val mockNullRootWindow = mockk<AccessibilityWindowInfo>(relaxed = true)
                every { mockNullRootWindow.root } returns null
                every {
                    mockAccessibilityServiceProvider.getAccessibilityWindows()
                } returns listOf(mockNullRootWindow)

                val exception =
                    assertThrows<McpToolException.ActionFailed> {
                        handler.execute(null)
                    }
                assertTrue(exception.message!!.contains("All windows returned null root nodes"))

                @Suppress("DEPRECATION")
                verify(exactly = 1) { mockNullRootWindow.recycle() }
            }

        @Test
        @DisplayName("getFreshWindows throws ActionFailed when no windows and no root node")
        fun throwsActionFailedWhenNoWindowsAndNoRoot() =
            runTest {
                every { mockAccessibilityServiceProvider.isReady() } returns true
                every {
                    mockAccessibilityServiceProvider.getAccessibilityWindows()
                } returns emptyList()
                every { mockAccessibilityServiceProvider.getRootNode() } returns null

                val exception =
                    assertThrows<McpToolException.ActionFailed> {
                        handler.execute(null)
                    }
                assertTrue(exception.message!!.contains("No windows available"))
            }

        private fun stubScreenshot(): Pair<Bitmap, Bitmap> {
            every { mockScreenCaptureProvider.isScreenCaptureAvailable() } returns true
            val captured = mockk<Bitmap>(relaxed = true)
            val annotated = mockk<Bitmap>(relaxed = true)
            coEvery { mockScreenCaptureProvider.captureRawBitmap() } returns Result.success(captured)
            every { mockScreenshotAnnotator.annotate(any(), any(), any(), any(), any()) } returns annotated
            every {
                mockScreenshotEncoder.encodeBitmap(any(), any(), any())
            } returns "base64data".encodeToByteArray()
            return captured to annotated
        }

        @Test
        @DisplayName("annotate=false encodes the plain screenshot without annotating it")
        fun annotateFalseEncodesThePlainScreenshot() =
            runTest {
                setupReadyService()
                val (captured, _) = stubScreenshot()

                val result =
                    handler.execute(
                        buildJsonObject {
                            put("include_screenshot", true)
                            put("annotate", false)
                        },
                    )

                assertEquals(2, result.content.size)
                verify(exactly = 0) { mockScreenshotAnnotator.annotate(any(), any(), any(), any(), any()) }
                verify {
                    mockScreenshotEncoder.encodeBitmap(
                        captured,
                        ScreenshotFormat.WEBP.defaultQuality,
                        ScreenshotFormat.WEBP,
                    )
                }
            }

        @Test
        @DisplayName("a visible node listed only for its labelled actions is annotated on the screenshot")
        fun actionOnlyNodeIsAnnotated() =
            runTest {
                setupReadyService()
                stubScreenshot()
                val voteBar =
                    AccessibilityNodeData(
                        id = "node_bar",
                        bounds = BoundsData(0, 500, 1080, 600),
                        visible = true,
                        actions = listOf("Upvote", "Downvote"),
                    )
                every {
                    mockTreeParser.parseTree(mockRootNode, "root_w0", any())
                } returns sampleTree.copy(children = sampleTree.children + voteBar)
                val realFormatter = CompactTreeFormatter()
                every { mockCompactTreeFormatter.shouldKeepNode(any()) } answers {
                    realFormatter.shouldKeepNode(firstArg())
                }
                val annotated = slot<List<AccessibilityNodeData>>()
                every {
                    mockScreenshotAnnotator.annotate(any(), capture(annotated), any(), any(), any())
                } returns mockk(relaxed = true)

                handler.execute(buildJsonObject { put("include_screenshot", true) })

                assertEquals(listOf("node_btn", "node_bar"), annotated.captured.map { it.id })
            }

        @Test
        @DisplayName("elements of a SYSTEM window (status/navigation bars) are not annotated")
        fun systemWindowElementsAreNotAnnotated() =
            runTest {
                setupReadyService()
                stubScreenshot()
                every { mockWindowInfo.type } returns AccessibilityWindowInfo.TYPE_SYSTEM
                val annotated = slot<List<AccessibilityNodeData>>()
                every {
                    mockScreenshotAnnotator.annotate(any(), capture(annotated), any(), any(), any())
                } returns mockk(relaxed = true)

                handler.execute(buildJsonObject { put("include_screenshot", true) })

                assertEquals(emptyList<AccessibilityNodeData>(), annotated.captured)
            }

        @Test
        @DisplayName("elements of an INPUT_METHOD window (soft keyboard) are not annotated")
        fun inputMethodWindowElementsAreNotAnnotated() =
            runTest {
                setupReadyService()
                stubScreenshot()
                every { mockWindowInfo.type } returns AccessibilityWindowInfo.TYPE_INPUT_METHOD
                val annotated = slot<List<AccessibilityNodeData>>()
                every {
                    mockScreenshotAnnotator.annotate(any(), capture(annotated), any(), any(), any())
                } returns mockk(relaxed = true)

                handler.execute(buildJsonObject { put("include_screenshot", true) })

                assertEquals(emptyList<AccessibilityNodeData>(), annotated.captured)
            }

        @Test
        @DisplayName("annotate defaults to true and encodes the annotated screenshot")
        fun annotateDefaultsToTrue() =
            runTest {
                setupReadyService()
                val (_, annotated) = stubScreenshot()

                handler.execute(buildJsonObject { put("include_screenshot", true) })

                verify {
                    mockScreenshotEncoder.encodeBitmap(
                        annotated,
                        ScreenshotFormat.WEBP.defaultQuality,
                        ScreenshotFormat.WEBP,
                    )
                }
            }

        @Test
        @DisplayName("rejects non-boolean annotate, include_offscreen and include_hierarchy")
        fun rejectsNonBooleanOutputParameters() =
            runTest {
                setupReadyService()

                for (name in listOf("annotate", "include_offscreen", "include_hierarchy")) {
                    assertThrows<McpToolException.InvalidParams> {
                        handler.execute(buildJsonObject { put(name, "false") })
                    }
                    assertThrows<McpToolException.InvalidParams> {
                        handler.execute(buildJsonObject { put(name, 0) })
                    }
                    assertThrows<McpToolException.InvalidParams> {
                        handler.execute(buildJsonObject { putJsonObject(name) { put("value", false) } })
                    }
                }
            }

        @Test
        @DisplayName("rejects non-boolean annotate, include_offscreen and include_hierarchy with a cursor too")
        fun rejectsNonBooleanOutputParametersWithACursor() =
            runTest {
                setupReadyService()

                for (name in listOf("annotate", "include_offscreen", "include_hierarchy")) {
                    assertThrows<McpToolException.InvalidParams> {
                        handler.execute(
                            buildJsonObject {
                                put("cursor", "snap.2")
                                put(name, "no")
                            },
                        )
                    }
                }
            }

        @Test
        @DisplayName("passes include_offscreen and include_hierarchy to the formatter")
        fun passesOutputOptionsToTheFormatter() =
            runTest {
                setupReadyService()
                val options =
                    ScreenStateFormatOptions(
                        includeOffscreen = false,
                        includeHierarchy = false,
                        includeNodeIds = false,
                    )
                every {
                    mockCompactTreeFormatter.formatMultiWindow(any(), eq(sampleScreenInfo), eq(options), any())
                } returns "filtered output"

                val result =
                    handler.execute(
                        buildJsonObject {
                            put("include_offscreen", false)
                            put("include_hierarchy", false)
                        },
                    )

                val text = (result.content[0] as TextContent).text
                assertEquals("filtered output", stripUntrustedWarning(text).substringAfter('\n'))
            }
    }

    @Nested
    @DisplayName("get_screen_state pagination")
    inner class PaginationTests {
        private val realFormatter = CompactTreeFormatter()
        private lateinit var realCache: ScreenStateSnapshotCacheImpl
        private lateinit var handler: GetScreenStateHandler

        @BeforeEach
        fun setUp() {
            realCache = ScreenStateSnapshotCacheImpl()
            handler =
                GetScreenStateHandler(
                    mockTreeParser,
                    mockAccessibilityServiceProvider,
                    mockScreenCaptureProvider,
                    realFormatter,
                    mockScreenshotAnnotator,
                    mockScreenshotEncoder,
                    mockNodeCache,
                    realCache,
                    WebViewNodeMerger(),
                    PrivacyToolTestDoubles.passthroughGate(),
                    PrivacyToolTestDoubles.screenshotRedactor(),
                    ScreenStateDiffStoreImpl(),
                )
        }

        // 252 kept (anc 2 + 250 leaves) -> 2 pages; 12 kept -> single page.
        private fun largeTree() = PaginationTestTrees.keptNodeWindow(250).tree

        private fun smallTree() = PaginationTestTrees.keptNodeWindow(10).tree

        private fun stubCaptureWithTree(tree: AccessibilityNodeData) {
            every { mockAccessibilityServiceProvider.isReady() } returns true
            every { mockWindowInfo.id } returns 0
            every { mockWindowInfo.root } returns mockRootNode
            every { mockWindowInfo.type } returns AccessibilityWindowInfo.TYPE_APPLICATION
            every { mockWindowInfo.title } returns "Test"
            every { mockWindowInfo.layer } returns 0
            every { mockWindowInfo.isFocused } returns true
            every { mockRootNode.refresh() } returns true
            every { mockRootNode.packageName } returns "com.example"
            every {
                mockAccessibilityServiceProvider.getAccessibilityWindows()
            } returns listOf(mockWindowInfo)
            every { mockAccessibilityServiceProvider.getCurrentPackageName() } returns "com.example"
            every { mockAccessibilityServiceProvider.getCurrentActivityName() } returns ".Main"
            every { mockAccessibilityServiceProvider.getScreenInfo() } returns sampleScreenInfo
            every { mockTreeParser.parseTree(mockRootNode, "root_w0", any()) } returns tree
        }

        private suspend fun freshText(): String = (handler.execute(null).content[0] as TextContent).text

        private suspend fun pagedText(cursor: String): String {
            val params = buildJsonObject { put("cursor", cursor) }
            return (handler.execute(params).content[0] as TextContent).text
        }

        private fun snapshotId(text: String): String = Regex("snap:(\\S+)").find(text)!!.groupValues[1]

        @Test
        @DisplayName("include_offscreen=false counts pages over the listed nodes only")
        fun includeOffscreenFalseCountsPagesOverListedNodesOnly() =
            runTest {
                // 150 on-screen + 150 off-screen leaves under a listed box: 301 nodes (2 pages) by default,
                // 151 (a single page, no cursor) on screen only.
                val leaves =
                    (0 until MIXED_LEAF_COUNT).map { i ->
                        AccessibilityNodeData(
                            id = "node_leaf_$i",
                            className = "android.widget.TextView",
                            text = "leaf$i",
                            bounds = BoundsData(0, i, 100, i + 1),
                            enabled = true,
                            visible = i % 2 == 0,
                        )
                    }
                val box =
                    AccessibilityNodeData(
                        id = "node_box",
                        className = "android.widget.FrameLayout",
                        resourceId = "com.example.app:id/box",
                        bounds = BoundsData(0, 0, 100, 100),
                        enabled = true,
                        visible = true,
                        children = leaves,
                    )
                stubCaptureWithTree(box)

                val allCapture = handler.execute(buildJsonObject { put("include_offscreen", true) })
                val all = (allCapture.content[0] as TextContent).text
                val onScreen =
                    (handler.execute(buildJsonObject { put("include_offscreen", false) }).content[0] as TextContent)
                        .text

                assertTrue(all.contains("page:1/2"), all)
                assertFalse(onScreen.contains("page:"), onScreen)
                assertNotNull(realCache.getForCaller(McpCaller.OPEN, snapshotId(all)))
                assertNull(realCache.getForCaller(McpCaller.OPEN, snapshotId(onScreen)))
                val onScreenRows = onScreen.lines().count { '\t' in it && !it.startsWith("idx\tclass\t") }
                assertEquals(MIXED_LEAF_COUNT / 2 + 1, onScreenRows)
            }

        @Test
        @DisplayName("cursor pages keep the output options of the fresh capture")
        fun cursorPagesKeepTheOutputOptionsOfTheFreshCapture() =
            runTest {
                stubCaptureWithTree(largeTree())
                val fresh =
                    (
                        handler
                            .execute(
                                buildJsonObject {
                                    put("include_offscreen", false)
                                    put("include_hierarchy", false)
                                },
                            ).content[0] as TextContent
                    ).text
                val id = snapshotId(fresh)

                val page2 =
                    (
                        handler
                            .execute(
                                buildJsonObject {
                                    put("cursor", "$id.2")
                                    put("include_offscreen", true)
                                    put("include_hierarchy", true)
                                },
                            ).content[0] as TextContent
                    ).text

                for (text in listOf(fresh, page2)) {
                    assertFalse(text.contains("note:offscreen"), text)
                    assertFalse(text.lines().contains(CompactTreeFormatter.HIERARCHY_HEADER), text)
                }
            }

        @Test
        @DisplayName("cursorless small screen returns single page no cursor and retains the earlier snapshot")
        fun cursorlessSmallScreenReturnsSinglePageNoCursorAndRetainsEarlierSnapshot() =
            runTest {
                stubCaptureWithTree(largeTree())
                val id = snapshotId(freshText())
                assertNotNull(realCache.getForCaller(McpCaller.OPEN, id))

                stubCaptureWithTree(smallTree())
                val text = freshText()
                assertFalse(text.contains("page:"))
                assertNull(realCache.getForCaller(McpCaller.OPEN, snapshotId(text)))
                assertNotNull(realCache.getForCaller(McpCaller.OPEN, id))
            }

        @Test
        @DisplayName("cursorless large screen returns page 1 and stores snapshot")
        fun cursorlessLargeScreenReturnsPage1AndStoresSnapshot() =
            runTest {
                stubCaptureWithTree(largeTree())
                val text = freshText()
                assertTrue(text.contains("page:1/2"))
                assertNotNull(realCache.getForCaller(McpCaller.OPEN, snapshotId(text)))
            }

        @Test
        @DisplayName("cursor returns requested page without re-capturing")
        fun cursorReturnsRequestedPageWithoutRecapturing() =
            runTest {
                stubCaptureWithTree(largeTree())
                val id = snapshotId(freshText())

                val text = pagedText("$id.2")
                assertTrue(text.contains("page:2/2"))
                // cursor path must NOT re-capture: getAccessibilityWindows called only by the fresh call
                verify(exactly = 1) { mockAccessibilityServiceProvider.getAccessibilityWindows() }
                // ...and it must NOT clear the framework cache: serving a stored page performs no
                // fresh read, so the only clear is the one from the initial fresh capture.
                verify(exactly = 1) { mockAccessibilityServiceProvider.clearFrameworkNodeCache() }
            }

        @Test
        @DisplayName("malformed cursor returns invalid-cursor guidance")
        fun malformedCursorReturnsInvalidCursorGuidance() =
            runTest {
                val text = pagedText("garbage")
                assertTrue(text.contains("invalid cursor"))
            }

        @Test
        @DisplayName("non-primitive cursor returns invalid-cursor guidance")
        fun nonPrimitiveCursorReturnsInvalidCursorGuidance() =
            runTest {
                val params = buildJsonObject { putJsonObject("cursor") { put("nested", "x") } }
                val result = handler.execute(params)
                assertEquals(1, result.content.size)
                assertTrue((result.content[0] as TextContent).text.contains("invalid cursor"))
            }

        @Test
        @DisplayName("stale snapshot id returns snapshot-gone guidance")
        fun staleSnapshotIdReturnsSnapshotGoneGuidance() =
            runTest {
                assertTrue(pagedText("nonexistent.1").contains("no longer available"))
            }

        @Test
        @DisplayName("out of range page returns no-such-page guidance")
        fun outOfRangePageReturnsNoSuchPageGuidance() =
            runTest {
                stubCaptureWithTree(largeTree())
                val id = snapshotId(freshText())

                val tooHigh = pagedText("$id.999")
                assertTrue(tooHigh.contains("does not exist"))
                assertTrue(tooHigh.contains("2 page(s)"))
                assertTrue(pagedText("$id.0").contains("does not exist"))
            }

        @Test
        @DisplayName("screenshot honored on cursorless page 1")
        fun screenshotHonoredOnCursorlessPage1() =
            runTest {
                stubCaptureWithTree(largeTree())
                every { mockScreenCaptureProvider.isScreenCaptureAvailable() } returns true
                val mockBitmap = mockk<Bitmap>(relaxed = true)
                coEvery {
                    mockScreenCaptureProvider.captureRawBitmap()
                } returns Result.success(mockBitmap)
                every {
                    mockScreenshotAnnotator.annotate(any(), any(), any(), any(), any())
                } returns mockBitmap
                every {
                    mockScreenshotEncoder.encodeBitmap(any(), any(), any())
                } returns "imgdata".encodeToByteArray()

                val params = buildJsonObject { put("include_screenshot", true) }
                val result = handler.execute(params)

                assertEquals(2, result.content.size)
                assertTrue(result.content[1] is ImageContent)
                assertTrue((result.content[0] as TextContent).text.contains("page:1/2"))
            }

        @Test
        @DisplayName("screenshot ignored with cursor and note appended")
        fun screenshotIgnoredWithCursorAndNoteAppended() =
            runTest {
                stubCaptureWithTree(largeTree())
                val id = snapshotId(freshText())

                val params =
                    buildJsonObject {
                        put("cursor", "$id.2")
                        put("include_screenshot", true)
                    }
                val result = handler.execute(params)

                assertEquals(1, result.content.size)
                val text = (result.content[0] as TextContent).text
                assertTrue(text.contains("page:2/2"))
                assertTrue(text.contains("screenshot can only be requested on page 1"))
            }

        @Test
        @DisplayName("screenshot note appended on cursor guidance paths")
        fun screenshotNoteAppendedOnCursorGuidancePaths() =
            runTest {
                val params =
                    buildJsonObject {
                        put("cursor", "garbage")
                        put("include_screenshot", true)
                    }
                val result = handler.execute(params)

                assertEquals(1, result.content.size)
                val text = (result.content[0] as TextContent).text
                assertTrue(text.contains("invalid cursor"))
                assertTrue(text.contains("screenshot can only be requested on page 1"))
            }
    }

    @Nested
    @DisplayName("get_screen_state diff and settle")
    inner class DiffAndSettleTests {
        private lateinit var handler: GetScreenStateHandler

        @BeforeEach
        fun setUp() {
            handler =
                GetScreenStateHandler(
                    mockTreeParser,
                    mockAccessibilityServiceProvider,
                    mockScreenCaptureProvider,
                    CompactTreeFormatter(),
                    mockScreenshotAnnotator,
                    mockScreenshotEncoder,
                    mockNodeCache,
                    ScreenStateSnapshotCacheImpl(),
                    WebViewNodeMerger(),
                    PrivacyToolTestDoubles.passthroughGate(),
                    PrivacyToolTestDoubles.screenshotRedactor(),
                    ScreenStateDiffStoreImpl(),
                )
        }

        private fun labelNode(
            id: String,
            text: String,
        ) = AccessibilityNodeData(
            id = id,
            className = "android.widget.TextView",
            text = text,
            bounds = BoundsData(0, 0, 100, 50),
            enabled = true,
            visible = true,
        )

        private fun screenTree(children: List<AccessibilityNodeData>) =
            AccessibilityNodeData(
                id = "node_root",
                className = "android.widget.FrameLayout",
                resourceId = "com.example:id/root",
                bounds = BoundsData(0, 0, 1080, 2400),
                enabled = true,
                visible = true,
                children = children,
            )

        /** Root + 6 unchanged labels + 1 label = 8 listed nodes. */
        private fun baseTree(): AccessibilityNodeData {
            val labels = (1..6).map { labelNode("node_same_$it", "same$it") }
            return screenTree(labels + labelNode("node_label", "Hello"))
        }

        private fun stubCaptureWithTree(tree: AccessibilityNodeData) {
            every { mockAccessibilityServiceProvider.isReady() } returns true
            every { mockWindowInfo.id } returns 0
            every { mockWindowInfo.root } returns mockRootNode
            every { mockWindowInfo.type } returns AccessibilityWindowInfo.TYPE_APPLICATION
            every { mockWindowInfo.title } returns "Test"
            every { mockWindowInfo.layer } returns 0
            every { mockWindowInfo.isFocused } returns true
            every { mockRootNode.refresh() } returns true
            every { mockRootNode.packageName } returns "com.example"
            every {
                mockAccessibilityServiceProvider.getAccessibilityWindows()
            } returns listOf(mockWindowInfo)
            every { mockAccessibilityServiceProvider.getCurrentPackageName() } returns "com.example"
            every { mockAccessibilityServiceProvider.getCurrentActivityName() } returns ".Main"
            every { mockAccessibilityServiceProvider.getScreenInfo() } returns sampleScreenInfo
            every { mockTreeParser.parseTree(mockRootNode, "root_w0", any()) } returns tree
        }

        private suspend fun executeText(params: JsonObject?): String {
            val args =
                buildJsonObject {
                    params.orEmpty().forEach { (key, value) -> put(key, value) }
                    put("include_node_ids", true)
                }
            val content = handler.execute(args).content[0] as TextContent
            return content.text
        }

        @Test
        @DisplayName("first diff call returns the full state (no baseline yet)")
        fun firstDiffCallReturnsFullState() =
            runTest {
                stubCaptureWithTree(baseTree())

                val text = executeText(buildJsonObject { put("diff", true) })

                assertFalse(text.contains("diff against the previous"), text)
                assertTrue(text.contains("node_id\tclass\t"), text)
            }

        @Test
        @DisplayName("diff call returns only the added and changed rows")
        fun diffCallReturnsOnlyAddedAndChangedRows() =
            runTest {
                stubCaptureWithTree(baseTree())
                val baseline = snapId(executeText(null))

                stubCaptureWithTree(
                    screenTree(
                        (1..6).map { labelNode("node_same_$it", "same$it") } +
                            listOf(labelNode("node_label", "World"), labelNode("node_new", "New")),
                    ),
                )
                val text =
                    executeText(
                        buildJsonObject {
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                assertTrue(text.contains("+1 added, ~1 changed, -0 removed (nodes 8 -> 9)"), text)
                assertTrue(
                    text.lines().any { it.matches(Regex("^~(?:[0-9]+\t|-\t)?node_label\t.*")) && it.contains("World") },
                    text,
                )
                assertTrue(
                    text.lines().any { it.matches(Regex("^\\+(?:[0-9]+\t|-\t)?node_new\t.*")) && it.contains("New") },
                    text,
                )
                assertFalse(text.lines().any { it.contains("node_same_1") }, text)
                assertFalse(text.contains("hierarchy:"), text)
            }

        @Test
        @DisplayName("diff call lists removed rows as they were")
        fun diffCallListsRemovedRows() =
            runTest {
                stubCaptureWithTree(baseTree())
                val baseline = snapId(executeText(null))

                stubCaptureWithTree(screenTree((1..6).map { labelNode("node_same_$it", "same$it") }))
                val text =
                    executeText(
                        buildJsonObject {
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                assertTrue(text.contains("+0 added, ~0 changed, -1 removed"), text)
                assertTrue(
                    text.lines().any { it.matches(Regex("^-(?:[0-9]+\t|-\t)?node_label\t.*")) && it.contains("Hello") },
                    text,
                )
            }

        @Test
        @DisplayName("diff call with an unchanged screen returns the no-changes note")
        fun diffCallWithUnchangedScreenReturnsNoChangesNote() =
            runTest {
                stubCaptureWithTree(baseTree())
                val baseline = snapId(executeText(null))

                val text =
                    executeText(
                        buildJsonObject {
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                assertTrue(text.contains("note:no changes since the previous get_screen_state capture (8 nodes)"), text)
            }

        @Test
        @DisplayName("diff falls back to the full state when most of the screen changed")
        fun diffFallsBackToFullStateWhenMostChanged() =
            runTest {
                stubCaptureWithTree(baseTree())
                val baseline = snapId(executeText(null))

                val otherRoot =
                    AccessibilityNodeData(
                        id = "node_other_root",
                        className = "android.widget.FrameLayout",
                        resourceId = "com.other:id/root",
                        bounds = BoundsData(0, 0, 1080, 2400),
                        enabled = true,
                        visible = true,
                        children = (1..5).map { labelNode("node_other_$it", "other$it") },
                    )
                stubCaptureWithTree(otherRoot)
                val text =
                    executeText(
                        buildJsonObject {
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                assertFalse(text.contains("diff against the previous"), text)
                assertTrue(text.contains("node_id\tclass\t"), text)
            }

        @Test
        @DisplayName("diff falls back to the full state when the output options changed")
        fun diffFallsBackWhenOutputOptionsChanged() =
            runTest {
                stubCaptureWithTree(baseTree())
                val baseline = snapId(executeText(null))

                val text =
                    executeText(
                        buildJsonObject {
                            put("diff", true)
                            put("baseline_snap", baseline)
                            put("include_hierarchy", true)
                        },
                    )

                assertFalse(text.contains("diff against the previous"), text)
            }

        @Test
        @DisplayName("settle=true still returns the captured state")
        fun settleReturnsCapturedState() =
            runTest {
                stubCaptureWithTree(baseTree())

                val text = executeText(buildJsonObject { put("settle", true) })

                assertTrue(text.contains("node_label"), text)
            }

        @Test
        @DisplayName("settle_timeout_ms out of range is rejected")
        fun settleTimeoutOutOfRangeRejected() =
            runTest {
                stubCaptureWithTree(baseTree())

                assertThrows<McpToolException.InvalidParams> {
                    handler.execute(buildJsonObject { put("settle_timeout_ms", 99999) })
                }
            }
    }

    @Nested
    @DisplayName("get_screen_state interactive_only")
    inner class InteractiveOnlyTests {
        private lateinit var handler: GetScreenStateHandler

        @BeforeEach
        fun setUp() {
            handler =
                GetScreenStateHandler(
                    mockTreeParser,
                    mockAccessibilityServiceProvider,
                    mockScreenCaptureProvider,
                    CompactTreeFormatter(),
                    mockScreenshotAnnotator,
                    mockScreenshotEncoder,
                    mockNodeCache,
                    ScreenStateSnapshotCacheImpl(),
                    WebViewNodeMerger(),
                    PrivacyToolTestDoubles.passthroughGate(),
                    PrivacyToolTestDoubles.screenshotRedactor(),
                    ScreenStateDiffStoreImpl(),
                )
        }

        private fun labelNode(
            id: String,
            text: String,
        ) = AccessibilityNodeData(
            id = id,
            className = "android.widget.TextView",
            text = text,
            bounds = BoundsData(0, 0, 100, 50),
            enabled = true,
            visible = true,
        )

        private fun buttonNode(
            id: String,
            text: String,
        ) = AccessibilityNodeData(
            id = id,
            className = "android.widget.Button",
            text = text,
            bounds = BoundsData(0, 60, 100, 110),
            clickable = true,
            enabled = true,
            visible = true,
        )

        private fun screenTree(children: List<AccessibilityNodeData>) =
            AccessibilityNodeData(
                id = "node_root",
                className = "android.widget.FrameLayout",
                resourceId = "com.example:id/root",
                bounds = BoundsData(0, 0, 1080, 2400),
                enabled = true,
                visible = true,
                children = children,
            )

        private fun stubCaptureWithTree(tree: AccessibilityNodeData) {
            every { mockAccessibilityServiceProvider.isReady() } returns true
            every { mockWindowInfo.id } returns 0
            every { mockWindowInfo.root } returns mockRootNode
            every { mockWindowInfo.type } returns AccessibilityWindowInfo.TYPE_APPLICATION
            every { mockWindowInfo.title } returns "Test"
            every { mockWindowInfo.layer } returns 0
            every { mockWindowInfo.isFocused } returns true
            every { mockRootNode.refresh() } returns true
            every { mockRootNode.packageName } returns "com.example"
            every {
                mockAccessibilityServiceProvider.getAccessibilityWindows()
            } returns listOf(mockWindowInfo)
            every { mockAccessibilityServiceProvider.getCurrentPackageName() } returns "com.example"
            every { mockAccessibilityServiceProvider.getCurrentActivityName() } returns ".Main"
            every { mockAccessibilityServiceProvider.getScreenInfo() } returns sampleScreenInfo
            every { mockTreeParser.parseTree(mockRootNode, "root_w0", any()) } returns tree
        }

        private suspend fun executeText(params: JsonObject?): String {
            val args =
                buildJsonObject {
                    params.orEmpty().forEach { (key, value) -> put(key, value) }
                    put("include_node_ids", true)
                }
            val content = handler.execute(args).content[0] as TextContent
            return content.text
        }

        @Test
        @DisplayName("interactive_only lists the button but not the label or the root")
        fun interactiveOnlyFiltersNonInteractiveNodes() =
            runTest {
                stubCaptureWithTree(
                    screenTree(listOf(labelNode("node_label", "Hello"), buttonNode("node_button", "Save"))),
                )

                val full = executeText(null)
                assertTrue(full.lines().any { it.matches(Regex("^(?:[0-9]+\t|-\t)?node_label\t.*")) }, full)
                assertTrue(full.lines().any { it.matches(Regex("^(?:[0-9]+\t|-\t)?node_button\t.*")) }, full)

                val filtered = executeText(buildJsonObject { put("interactive_only", true) })
                assertTrue(filtered.lines().any { it.matches(Regex("^(?:[0-9]+\t|-\t)?node_button\t.*")) }, filtered)
                assertFalse(filtered.lines().any { it.contains("node_label") }, filtered)
                assertFalse(filtered.lines().any { it.contains("node_root") }, filtered)
            }

        @Test
        @DisplayName("interactive_only defaults to false")
        fun interactiveOnlyDefaultsToFalse() =
            runTest {
                stubCaptureWithTree(screenTree(listOf(labelNode("node_label", "Hello"))))

                val text = executeText(buildJsonObject { put("interactive_only", false) })

                assertTrue(text.lines().any { it.matches(Regex("^(?:[0-9]+\t|-\t)?node_label\t.*")) }, text)
            }

        @Test
        @DisplayName("diff under interactive_only ignores changes to non-interactive nodes")
        fun diffUnderInteractiveOnlyIgnoresLabelChanges() =
            runTest {
                stubCaptureWithTree(
                    screenTree(listOf(labelNode("node_label", "Hello"), buttonNode("node_button", "Save"))),
                )
                val baseline = snapId(executeText(buildJsonObject { put("interactive_only", true) }))

                stubCaptureWithTree(
                    screenTree(listOf(labelNode("node_label", "Changed"), buttonNode("node_button", "Save"))),
                )
                val text =
                    executeText(
                        buildJsonObject {
                            put("interactive_only", true)
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                // Only the button is in the interactive baseline: 1 node, unchanged.
                assertTrue(text.contains("note:no changes since the previous get_screen_state capture (1 nodes)"), text)
            }

        @Test
        @DisplayName("diff under interactive_only reports a changed interactive node")
        fun diffUnderInteractiveOnlyReportsButtonChange() =
            runTest {
                // Three buttons so the single change stays under the covers-most-of-tree fallback.
                val buttons = listOf("node_button_1", "node_button_2", "node_button_3")
                stubCaptureWithTree(
                    screenTree(listOf(labelNode("node_label", "Hello")) + buttons.map { buttonNode(it, "Save") }),
                )
                val baseline = snapId(executeText(buildJsonObject { put("interactive_only", true) }))

                stubCaptureWithTree(
                    screenTree(
                        listOf(labelNode("node_label", "Hello"), buttonNode("node_button_1", "Send")) +
                            buttons.drop(1).map { buttonNode(it, "Save") },
                    ),
                )
                val text =
                    executeText(
                        buildJsonObject {
                            put("interactive_only", true)
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                assertTrue(text.contains("+0 added, ~1 changed, -0 removed"), text)
                val changedButton = Regex("^~(?:[0-9]+\t|-\t)?node_button_1\t.*")
                assertTrue(
                    text.lines().any { changedButton.matches(it) && it.contains("Send") },
                    text,
                )
            }

        @Test
        @DisplayName("diff falls back to the full state when interactive_only differs from the baseline")
        fun diffFallsBackWhenInteractiveOnlyDiffers() =
            runTest {
                stubCaptureWithTree(
                    screenTree(listOf(labelNode("node_label", "Hello"), buttonNode("node_button", "Save"))),
                )
                val baseline = snapId(executeText(buildJsonObject { put("interactive_only", true) }))

                val text =
                    executeText(
                        buildJsonObject {
                            put("diff", true)
                            put("baseline_snap", baseline)
                        },
                    )

                assertFalse(text.contains("diff against the previous"), text)
                assertTrue(text.contains("node_id\tclass\t"), text)
            }
    }

    private fun snapId(text: String): String = Regex("snap:(\\S+)").find(text)!!.groupValues[1]

    private companion object {
        const val MIXED_LEAF_COUNT = 300
    }
}
