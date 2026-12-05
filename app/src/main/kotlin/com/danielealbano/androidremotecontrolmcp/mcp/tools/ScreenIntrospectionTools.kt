@file:Suppress("MatchingDeclarationName")

package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.graphics.Bitmap
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotFormat
import com.danielealbano.androidremotecontrolmcp.data.model.ScreenshotResolution
import com.danielealbano.androidremotecontrolmcp.data.model.ToolPermissionsConfig
import com.danielealbano.androidremotecontrolmcp.mcp.McpCaller
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.privacy.PrivacyToolGate
import com.danielealbano.androidremotecontrolmcp.privacy.SCREEN_POLICY_OFF
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeCache
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityTreeParser
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ActionExecutor
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.CompactTreeFormatter
import com.danielealbano.androidremotecontrolmcp.services.accessibility.IndexedNode
import com.danielealbano.androidremotecontrolmcp.services.accessibility.IndexedSnapshot
import com.danielealbano.androidremotecontrolmcp.services.accessibility.MultiWindowResult
import com.danielealbano.androidremotecontrolmcp.services.accessibility.NativeCardNodeMerger
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenInfo
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateDiffStore
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateFormatOptions
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateIndexStore
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateRows
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateSnapshot
import com.danielealbano.androidremotecontrolmcp.services.accessibility.ScreenStateSnapshotCache
import com.danielealbano.androidremotecontrolmcp.services.accessibility.WebViewNodeMerger
import com.danielealbano.androidremotecontrolmcp.services.accessibility.WindowData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.collectScreenStateRows
import com.danielealbano.androidremotecontrolmcp.services.accessibility.computeScreenStateDiff
import com.danielealbano.androidremotecontrolmcp.services.accessibility.countKeptNodes
import com.danielealbano.androidremotecontrolmcp.services.accessibility.formatMultiWindowPage
import com.danielealbano.androidremotecontrolmcp.services.accessibility.formatScreenStateDiff
import com.danielealbano.androidremotecontrolmcp.services.accessibility.isListed
import com.danielealbano.androidremotecontrolmcp.services.root.RootInputInjector
import com.danielealbano.androidremotecontrolmcp.services.screencapture.NodeImageCropper
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenCaptureProvider
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenshotAnnotator
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenshotEncoder
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenshotFrameHashStore
import com.danielealbano.androidremotecontrolmcp.services.screencapture.ScreenshotRedactor
import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.math.ceil
import kotlin.math.floor

// ─────────────────────────────────────────────────────────────────────────────
// get_screen_state
// ─────────────────────────────────────────────────────────────────────────────

/**
 * MCP tool handler for `get_screen_state`.
 *
 * Returns consolidated screen state: app metadata, screen info, and a compact
 * flat TSV-formatted list of UI elements. Optionally includes a low-resolution screenshot.
 *
 * Replaces: get_accessibility_tree, capture_screenshot, get_current_app, get_screen_info.
 */
@Suppress("TooManyFunctions")
class GetScreenStateHandler
    @Suppress("LongParameterList")
    @Inject
    constructor(
        private val treeParser: AccessibilityTreeParser,
        private val accessibilityServiceProvider: AccessibilityServiceProvider,
        private val screenCaptureProvider: ScreenCaptureProvider,
        private val compactTreeFormatter: CompactTreeFormatter,
        private val screenshotAnnotator: ScreenshotAnnotator,
        private val screenshotEncoder: ScreenshotEncoder,
        private val nodeCache: AccessibilityNodeCache,
        private val screenStateSnapshotCache: ScreenStateSnapshotCache,
        private val webViewNodeMerger: WebViewNodeMerger,
        private val privacyToolGate: PrivacyToolGate,
        private val screenshotRedactor: ScreenshotRedactor,
        private val screenStateDiffStore: ScreenStateDiffStore,
        private val indexStore: ScreenStateIndexStore = ScreenStateIndexStore(),
        rootInput: RootInputInjector? = null,
        private val hashes: ScreenshotFrameHashStore = ScreenshotFrameHashStore(),
        private val imageDefaults: suspend () -> Pair<ScreenshotFormat, ScreenshotResolution> = {
            ScreenshotFormat.WEBP to ScreenshotResolution.MEDIUM
        },
    ) {
        @Volatile private var includeScreenshotEnabled: Boolean = true

        private val screenSettler = ScreenSettler(accessibilityServiceProvider) { rootInput?.isActive() == true }

        /** A screenshot crop region in real device pixels (right/bottom exclusive). */
        internal data class CropRegion(
            val left: Int,
            val top: Int,
            val right: Int,
            val bottom: Int,
        ) {
            val width: Int get() = right - left
            val height: Int get() = bottom - top
        }

        suspend fun execute(arguments: JsonObject?): CallToolResult {
            val includeScreenshot = parseIncludeScreenshot(arguments)
            // Validated with a cursor too, although the cursor's page keeps the options of its fresh capture
            val annotate = parseAnnotate(arguments)
            val crop = parseCropRegion(arguments)
            val image = if (includeScreenshot) parseImageOptions(arguments, annotate, crop) else null
            val formatOptions = parseFormatOptions(arguments)
            // Validated with a cursor too, although both only take effect on a fresh capture
            val diff = McpToolUtils.optionalBoolean(arguments, PARAM_DIFF, false)
            val settle = McpToolUtils.optionalBoolean(arguments, PARAM_SETTLE, false)
            val settleTimeoutMs = parseSettleTimeoutMs(arguments)
            val caller = currentCoroutineContext()[McpCaller]?.id ?: McpCaller.OPEN
            val baseline = McpToolUtils.optionalString(arguments, "baseline_snap", "")
            val policySignature = privacyToolGate.policySignature()
            val cursorElement = arguments?.get("cursor")
            // Absent, JSON null, or a blank string ⇒ fresh cursorless capture (settled behavior 1).
            // A present, non-blank value (INCLUDING a non-primitive object/array) ⇒ paged path,
            // where an unusable value yields INVALID_CURSOR_MESSAGE guidance rather than throwing.
            val isFresh =
                cursorElement == null ||
                    cursorElement is JsonNull ||
                    ((cursorElement as? JsonPrimitive)?.contentOrNull?.isBlank() == true)
            return if (isFresh) {
                handleFreshRequest(
                    image,
                    formatOptions,
                    diff,
                    settle,
                    settleTimeoutMs,
                    SnapshotRequest(caller, baseline, policySignature),
                )
            } else {
                McpToolUtils.untrustedTextResult(
                    buildPagedText(cursorElement, includeScreenshot, caller, policySignature),
                )
            }
        }

        /** The settle budget: 0 disables the wait even with settle=true; capped so a capture stays responsive. */
        private fun parseSettleTimeoutMs(arguments: JsonObject?): Long {
            val value = McpToolUtils.optionalLong(arguments, PARAM_SETTLE_TIMEOUT_MS, DEFAULT_SETTLE_TIMEOUT_MS)
            if (value < 0 || value > MAX_SETTLE_TIMEOUT_MS) {
                throw McpToolException.InvalidParams(
                    "Parameter '$PARAM_SETTLE_TIMEOUT_MS' must be between 0 and " +
                        "$MAX_SETTLE_TIMEOUT_MS, got: $value",
                )
            }
            return value
        }

        private fun parseIncludeScreenshot(arguments: JsonObject?): Boolean =
            if (includeScreenshotEnabled) {
                arguments?.get("include_screenshot")?.jsonPrimitive?.booleanOrNull ?: false
            } else {
                false
            }

        /** `annotate` only exists while `include_screenshot` does; it defaults to the annotated screenshot. */
        private fun parseAnnotate(arguments: JsonObject?): Boolean =
            !includeScreenshotEnabled || McpToolUtils.optionalBoolean(arguments, PARAM_ANNOTATE, true)

        /**
         * The crop region: all four bounds together or none of them; only exists while
         * `include_screenshot` does. Bounds are validated for shape here (non-negative,
         * right > left, bottom > top) and clamped to the actual screen at capture time.
         */
        @Suppress("ThrowsCount", "ReturnCount")
        private fun parseCropRegion(arguments: JsonObject?): CropRegion? {
            if (!includeScreenshotEnabled) return null
            val names = listOf(PARAM_CROP_LEFT, PARAM_CROP_TOP, PARAM_CROP_RIGHT, PARAM_CROP_BOTTOM)
            val present = names.filter { name -> arguments?.get(name)?.let { it !is JsonNull } == true }
            if (present.isEmpty()) return null
            if (present.size != names.size) {
                throw McpToolException.InvalidParams(
                    "Crop parameters must be given together (${names.joinToString(", ")}); " +
                        "missing: ${(names - present.toSet()).joinToString(", ")}",
                )
            }
            val region =
                CropRegion(
                    left = McpToolUtils.optionalInt(arguments, PARAM_CROP_LEFT, 0),
                    top = McpToolUtils.optionalInt(arguments, PARAM_CROP_TOP, 0),
                    right = McpToolUtils.optionalInt(arguments, PARAM_CROP_RIGHT, 0),
                    bottom = McpToolUtils.optionalInt(arguments, PARAM_CROP_BOTTOM, 0),
                )
            if (listOf(region.left, region.top, region.right, region.bottom).any { it < 0 }) {
                throw McpToolException.InvalidParams(
                    "Crop bounds must not be negative, got " +
                        "(${region.left}, ${region.top})-(${region.right}, ${region.bottom})",
                )
            }
            if (region.right <= region.left) {
                throw McpToolException.InvalidParams(
                    "'$PARAM_CROP_RIGHT' (${region.right}) must be greater than '$PARAM_CROP_LEFT' (${region.left})",
                )
            }
            if (region.bottom <= region.top) {
                throw McpToolException.InvalidParams(
                    "'$PARAM_CROP_BOTTOM' (${region.bottom}) must be greater than '$PARAM_CROP_TOP' (${region.top})",
                )
            }
            return region
        }

        private suspend fun latestBaseline(arguments: JsonObject?): String? {
            if (!accessibilityServiceProvider.isReady()) return null
            val options = parseFormatOptions(arguments)
            val service = accessibilityServiceProvider
            val policy = privacyToolGate.policySignature()
            val version = service.uiStructureVersion()
            val screen = service.getScreenInfo()
            val pkg = service.getCurrentPackageName()
            val activity = service.getCurrentActivityName()
            val caller = currentCoroutineContext()[McpCaller]?.id ?: McpCaller.OPEN
            return indexStore
                .latestMatching(caller) {
                    it.uiStructureVersion == version && it.screenInfo == screen && it.packageName == pkg &&
                        it.activityName == activity && it.policySignature == policy &&
                        screenStateDiffStore.getForCaller(caller, it.snapId)?.options == options
                }?.snapId
        }

        private fun parseFormatOptions(arguments: JsonObject?): ScreenStateFormatOptions {
            val hierarchy = McpToolUtils.optionalBoolean(arguments, PARAM_INCLUDE_HIERARCHY, false)
            return ScreenStateFormatOptions(
                includeOffscreen = McpToolUtils.optionalBoolean(arguments, PARAM_INCLUDE_OFFSCREEN, false),
                includeHierarchy = hierarchy,
                includeNodeIds = McpToolUtils.optionalBoolean(arguments, PARAM_INCLUDE_NODE_IDS, hierarchy),
                interactiveOnly = McpToolUtils.optionalBoolean(arguments, PARAM_INTERACTIVE_ONLY, false),
            )
        }

        private data class SnapshotRequest(
            val caller: String,
            val baseline: String,
            val policySignature: String,
        )

        private data class ImageOptions(
            val format: ScreenshotFormat,
            val resolution: ScreenshotResolution,
            val annotate: Boolean,
            val crop: CropRegion?,
            val skipUnchanged: Boolean,
        )

        private suspend fun parseImageOptions(
            arguments: JsonObject?,
            annotate: Boolean,
            crop: CropRegion?,
        ): ImageOptions {
            val (defaultFormat, defaultResolution) = imageDefaults()
            val format = McpToolUtils.optionalString(arguments, "format", defaultFormat.name.lowercase())
            val resolution = McpToolUtils.optionalString(arguments, "resolution", defaultResolution.name.lowercase())
            return ImageOptions(
                ScreenshotFormat.entries.firstOrNull { it.name.equals(format, ignoreCase = true) }
                    ?: throw McpToolException.InvalidParams("format must be webp or jpeg"),
                ScreenshotResolution.entries.firstOrNull { it.name.equals(resolution, ignoreCase = true) }
                    ?: throw McpToolException.InvalidParams("resolution must be low, medium or high"),
                annotate,
                crop,
                McpToolUtils.optionalBoolean(arguments, "skip_unchanged_screenshot", true),
            )
        }

        private suspend fun handleFreshRequest(
            image: ImageOptions?,
            options: ScreenStateFormatOptions,
            diff: Boolean,
            settle: Boolean,
            settleTimeoutMs: Long,
            request: SnapshotRequest,
        ): CallToolResult {
            if (settle) screenSettler.awaitIdle(settleTimeoutMs)
            val ownedFrame = AtomicReference<Bitmap?>(null)
            try {
                return coroutineScope {
                    val start = accessibilityServiceProvider.lastUiChangeMs()
                    val pending =
                        if (image != null && request.policySignature == SCREEN_POLICY_OFF) {
                            async(Dispatchers.IO) { captureFrame().also { ownedFrame.getAndSet(it)?.recycle() } }
                        } else {
                            null
                        }
                    val capture = readScreen(options, diff, request)
                    if (image == null) {
                        McpToolUtils.untrustedTextResult(capture.text)
                    } else {
                        val bitmap = pending?.await() ?: captureFrame().also { ownedFrame.getAndSet(it)?.recycle() }
                        ensureCompatibleFrame(start, capture, request)
                        buildScreenshotResult(bitmap, capture, image, request)
                    }
                }
            } finally {
                ownedFrame.getAndSet(null)?.recycle()
            }
        }

        private data class ScreenRead(
            val snapshot: ScreenStateSnapshot,
            val text: String,
            val flaggedBounds: List<BoundsData>,
            val version: Long,
        )

        private suspend fun readScreen(
            options: ScreenStateFormatOptions,
            diff: Boolean,
            request: SnapshotRequest,
        ): ScreenRead {
            val version = accessibilityServiceProvider.uiStructureVersion()
            val windows = getFreshWindows(treeParser, accessibilityServiceProvider, nodeCache)
            val rawResult = webViewNodeMerger.merge(windows)
            val packageName = accessibilityServiceProvider.getCurrentPackageName()
            screenSettler.recordTreeWebContent(packageName, rawResult.windows.any { hasWebContent(it.tree) })
            // Redact the tree BEFORE anything downstream: the snapshot stores the REDACTED tree so paged
            // output and pseudonym mappings stay consistent. Fail-closed errors propagate as a tool error.
            val processed = privacyToolGate.tree(rawResult)
            requireCurrentPolicy(request.policySignature)
            val result = NativeCardNodeMerger.merge(processed.result)
            val screenInfo = accessibilityServiceProvider.getScreenInfo()
            val id = UUID.randomUUID().toString()
            val indexed =
                IndexedSnapshot(
                    id,
                    version,
                    screenInfo,
                    packageName,
                    accessibilityServiceProvider.getCurrentActivityName(),
                    collectIndexedNodes(result, options),
                    request.policySignature,
                )
            indexStore.store(request.caller, indexed)
            val currentRows =
                compactTreeFormatter.collectScreenStateRows(
                    result,
                    options,
                    indexed.byNodeId,
                    request.policySignature,
                )
            val previousRows =
                if (diff && request.baseline.isNotBlank()) {
                    screenStateDiffStore
                        .getForCaller(request.caller, request.baseline)
                        ?.takeIf { it.policySignature == request.policySignature }
                } else {
                    null
                }
            screenStateDiffStore.storeForCaller(request.caller, id, currentRows)
            val diffText = if (diff) buildDiffText(previousRows, currentRows, screenInfo, options) else null
            val totalKept = compactTreeFormatter.countKeptNodes(result, options)
            val snapshot =
                ScreenStateSnapshot(
                    id,
                    result,
                    screenInfo,
                    totalKept,
                    ceilDiv(totalKept, CompactTreeFormatter.PAGE_SIZE),
                    options,
                    indexed.byNodeId,
                    request.policySignature,
                )
            val compactOutput = "snap:$id\n" + (diffText ?: buildFreshPageText(snapshot, request.caller))
            return ScreenRead(snapshot, compactOutput, processed.flaggedBounds, version)
        }

        private suspend fun captureFrame(): Bitmap =
            screenCaptureProvider.captureRawBitmap().getOrElse { exception ->
                when (exception) {
                    is CancellationException -> throw exception
                    is McpToolException -> throw exception
                    else -> throw McpToolException.ActionFailed("Screenshot capture failed", exception)
                }
            }

        private suspend fun ensureCompatibleFrame(
            start: Long,
            capture: ScreenRead,
            request: SnapshotRequest,
        ) {
            requireCurrentPolicy(request.policySignature)
            if (capture.version != accessibilityServiceProvider.uiStructureVersion() ||
                (request.policySignature != SCREEN_POLICY_OFF && start != accessibilityServiceProvider.lastUiChangeMs())
            ) {
                throw McpToolException.ActionFailed("Screen changed during capture; please retry")
            }
        }

        private suspend fun requireCurrentPolicy(expected: String) {
            if (privacyToolGate.policySignature() != expected) {
                throw McpToolException.ActionFailed("Privacy mode changed during capture; please retry")
            }
        }

        private fun hasWebContent(node: AccessibilityNodeData): Boolean =
            node.webRole != null || node.className == "android.webkit.WebView" || node.children.any(::hasWebContent)

        private fun collectIndexedNodes(
            result: MultiWindowResult,
            options: ScreenStateFormatOptions,
        ): Map<Int, IndexedNode> =
            buildMap {
                val slots = HashMap<String, Int>()
                val ambiguous = HashSet<String>()
                var position = 0

                fun collect(
                    windowId: Int,
                    node: AccessibilityNodeData,
                ) {
                    if (compactTreeFormatter.isListed(node, options)) {
                        position++
                        if (node.id !in ambiguous) {
                            val previous = slots.putIfAbsent(node.id, position)
                            if (previous == null) {
                                put(position, IndexedNode(node.id, windowId, node.bounds))
                            } else {
                                ambiguous.add(node.id)
                                remove(previous)
                            }
                        }
                    }
                    for (child in node.children) collect(windowId, child)
                }
                for (window in result.windows) collect(window.windowId, window.tree)
            }

        /**
         * The diff rendering of this capture against [previousRows], or null when the full state must
         * be returned instead: no baseline yet (first fresh capture), a baseline taken under different
         * output options (its listed nodes are not comparable), or a change covering most of the tree
         * (a diff listing would be no smaller than the full state).
         */
        @Suppress("ReturnCount")
        private fun buildDiffText(
            previousRows: ScreenStateRows?,
            currentRows: ScreenStateRows,
            screenInfo: ScreenInfo,
            options: ScreenStateFormatOptions,
        ): String? {
            if (previousRows == null || previousRows.options != options) return null
            val diff = computeScreenStateDiff(previousRows, currentRows)
            if (diff.coversMostOfTree) return null
            return formatScreenStateDiff(diff, screenInfo)
        }

        private fun buildFreshPageText(
            snapshot: ScreenStateSnapshot,
            caller: String,
        ): String =
            if (snapshot.totalPages <= 1) {
                compactTreeFormatter.formatMultiWindow(
                    snapshot.result,
                    snapshot.screenInfo,
                    snapshot.options,
                    snapshot.indices,
                )
            } else {
                screenStateSnapshotCache.storeForCaller(caller, snapshot.id, snapshot)
                compactTreeFormatter.formatMultiWindowPage(snapshot, 1)
            }

        private fun buildPagedText(
            cursorElement: JsonElement?,
            includeScreenshot: Boolean,
            caller: String,
            policySignature: String,
        ): String {
            // Non-primitive (object/array) ⇒ contentOrNull is null ⇒ parsed is null ⇒ invalid-cursor guidance.
            val parsed = (cursorElement as? JsonPrimitive)?.contentOrNull?.let { parseCursor(it) }
            val snapshot =
                parsed
                    ?.let { screenStateSnapshotCache.getForCaller(caller, it.first) }
                    ?.takeIf { it.policySignature == policySignature }
            val body =
                when {
                    parsed == null -> {
                        INVALID_CURSOR_MESSAGE
                    }

                    snapshot == null -> {
                        SNAPSHOT_GONE_MESSAGE
                    }

                    parsed.second < 1 || parsed.second > snapshot.totalPages -> {
                        noSuchPageMessage(parsed.first, parsed.second, snapshot.totalPages)
                    }

                    else -> {
                        "snap:${snapshot.id}\n" + compactTreeFormatter.formatMultiWindowPage(snapshot, parsed.second)
                    }
                }
            // include_screenshot is ignored on ANY cursor call; when it was requested, append the
            // note to EVERY cursor response — valid page OR guidance — per agreed design point 9.
            return if (includeScreenshot) "$body\n$SCREENSHOT_ONLY_PAGE1_NOTE" else body
        }

        private suspend fun buildScreenshotResult(
            raw: Bitmap,
            capture: ScreenRead,
            options: ImageOptions,
            request: SnapshotRequest,
        ): CallToolResult {
            val snapshot = capture.snapshot
            val screen = snapshot.screenInfo
            val crop = options.crop?.let { clampCropToScreen(it, screen.width, screen.height) }
            val intermediates = ArrayList<Bitmap>()

            fun own(bitmap: Bitmap): Bitmap {
                if (bitmap !== raw && intermediates.none { it === bitmap }) intermediates.add(bitmap)
                return bitmap
            }
            try {
                val masked = own(screenshotRedactor.mask(raw, capture.flaggedBounds, screen.width, screen.height))
                val cropped = if (crop == null) masked else own(cropNative(masked, crop, screen))
                val size = options.resolution.maxDimensionPx
                val resized = own(screenshotEncoder.resizeBitmapProportional(cropped, size, size))
                val finalFrame =
                    if (options.annotate) {
                        own(screenshotStage("annotation") { annotateFrame(resized, snapshot, crop) })
                    } else {
                        resized
                    }
                val encoded =
                    screenshotStage("encoding") {
                        screenshotEncoder.encodeBitmap(finalFrame, options.format.defaultQuality, options.format)
                    }
                requireCurrentPolicy(request.policySignature)
                val cropDescription = crop?.let { "\n" + cropNote(it, screen.width, screen.height) }.orEmpty()
                val text = capture.text + cropDescription
                return deliverScreenshot(text, encoded, snapshot.id, options, request)
            } finally {
                intermediates.asReversed().forEach(Bitmap::recycle)
            }
        }

        private inline fun <T> screenshotStage(
            stage: String,
            block: () -> T,
        ): T =
            runCatching(block).getOrElse { error ->
                when (error) {
                    is CancellationException, is Error -> throw error
                    is McpToolException -> throw error
                    else -> throw McpToolException.InternalError("Screenshot $stage failed", error)
                }
            }

        private fun annotateFrame(
            bitmap: Bitmap,
            snapshot: ScreenStateSnapshot,
            crop: CropRegion?,
        ): Bitmap {
            val elements = collectOnScreenElements(snapshot.result.windows)
            return if (crop == null) {
                val screen = snapshot.screenInfo
                screenshotAnnotator.annotate(bitmap, elements, screen.width, screen.height, snapshot.indices)
            } else {
                screenshotAnnotator.annotateRegion(
                    bitmap,
                    elements,
                    crop.left,
                    crop.top,
                    crop.width,
                    crop.height,
                    snapshot.indices,
                )
            }
        }

        private fun deliverScreenshot(
            text: String,
            bytes: ByteArray,
            id: String,
            options: ImageOptions,
            request: SnapshotRequest,
        ): CallToolResult {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(options.copy(skipUnchanged = false).toString().encodeToByteArray())
            val fingerprint = digest.digest(bytes).joinToString("") { "%02x".format(it) }
            val previous =
                if (options.skipUnchanged && request.baseline.isNotBlank()) {
                    hashes.get(request.caller, request.baseline, request.policySignature)
                } else {
                    null
                }
            hashes.store(request.caller, id, fingerprint, request.policySignature)
            return if (previous == fingerprint) {
                McpToolUtils.untrustedTextResult("$text\nimage:unchanged from baseline")
            } else {
                McpToolUtils.untrustedTextAndImageResult(
                    text,
                    screenshotEncoder.encodeToBase64(bytes),
                    options.format.mimeType,
                )
            }
        }

        /** Clamps [region] to the screen; a region lying fully outside the screen is rejected. */
        private fun clampCropToScreen(
            region: CropRegion,
            screenWidth: Int,
            screenHeight: Int,
        ): CropRegion {
            val clamped =
                CropRegion(
                    left = region.left.coerceIn(0, screenWidth),
                    top = region.top.coerceIn(0, screenHeight),
                    right = region.right.coerceIn(0, screenWidth),
                    bottom = region.bottom.coerceIn(0, screenHeight),
                )
            if (clamped.width <= 0 || clamped.height <= 0) {
                throw McpToolException.InvalidParams(
                    "Crop region (${region.left}, ${region.top})-(${region.right}, ${region.bottom}) " +
                        "lies outside the ${screenWidth}x$screenHeight screen",
                )
            }
            return clamped
        }

        private fun cropNative(
            source: Bitmap,
            region: CropRegion,
            screen: ScreenInfo,
        ): Bitmap {
            val scaleX = source.width.toFloat() / screen.width.toFloat()
            val scaleY = source.height.toFloat() / screen.height.toFloat()
            val bx = floor(region.left * scaleX).toInt().coerceIn(0, source.width - 1)
            val by = floor(region.top * scaleY).toInt().coerceIn(0, source.height - 1)
            val br = ceil(region.right * scaleX).toInt().coerceIn(bx + 1, source.width)
            val bb = ceil(region.bottom * scaleY).toInt().coerceIn(by + 1, source.height)
            return Bitmap.createBitmap(source, bx, by, br - bx, bb - by)
        }

        /** The note appended to the text output when the screenshot shows a cropped region. */
        private fun cropNote(
            region: CropRegion,
            screenWidth: Int,
            screenHeight: Int,
        ): String =
            "note:the screenshot shows only region (${region.left}, ${region.top})-" +
                "(${region.right}, ${region.bottom}) " +
                "of the full ${screenWidth}x$screenHeight screen, enlarged; grid lines and coordinate " +
                "chips keep real device coordinates."

        /**
         * Collects elements from all windows that should be annotated on the screenshot:
         * nodes that pass the formatter's keep filter AND are visible (on-screen).
         * Elements of the system bars (status bar, navigation bar, taskbar — SYSTEM
         * windows) and of the soft keyboard (INPUT_METHOD windows) are never annotated:
         * they are not interaction targets and their labels only clutter the bars.
         */
        private fun collectOnScreenElements(windows: List<WindowData>): List<AccessibilityNodeData> {
            val result = mutableListOf<AccessibilityNodeData>()
            for (windowData in windows) {
                if (windowData.windowType == "SYSTEM" || windowData.windowType == "INPUT_METHOD") {
                    continue
                }
                collectOnScreenElementsFromTree(windowData.tree, result)
            }
            return result
        }

        private fun collectOnScreenElementsFromTree(
            node: AccessibilityNodeData,
            result: MutableList<AccessibilityNodeData>,
        ) {
            if (compactTreeFormatter.shouldKeepNode(node) && node.visible) {
                result.add(node)
            }
            for (child in node.children) {
                collectOnScreenElementsFromTree(child, result)
            }
        }

        fun register(
            registrar: LoggedToolRegistrar,
            toolNamePrefix: String,
            includeScreenshotParamEnabled: Boolean = true,
        ) {
            includeScreenshotEnabled = includeScreenshotParamEnabled
            registrar.screenBaseline = ::latestBaseline
            registrar.addTool(
                toolName = TOOL_NAME,
                name = "$toolNamePrefix$TOOL_NAME",
                description =
                    "Returns the current screen state: app info, screen dimensions, " +
                        "and a compact UI node list (text/desc truncated to 100 chars, use " +
                        "${toolNamePrefix}get_node_details to retrieve full values). Optionally includes a " +
                        "low-resolution screenshot (only request the screenshot when the node " +
                        "list alone is not sufficient to understand the screen layout). " +
                        "Includes a hierarchy section showing node nesting via indentation " +
                        "(leave it out with include_hierarchy=false). " +
                        "Nodes whose controls the app exposes as labelled accessibility actions (e.g. a vote " +
                        "bar's Upvote) are listed under 'Nodes with actions'; perform one with " +
                        "${toolNamePrefix}perform_node_action. " +
                        "For a close look at given nodes, use ${toolNamePrefix}get_node_screenshots. " +
                        "Large screens are split into pages of 200 nodes: the response includes a " +
                        "'page:N/total' line and a cursor; call again with that cursor to fetch the " +
                        "next page. You do NOT need to fetch every page — stop once you have found " +
                        "what you need. A screenshot can only be requested on page 1 (without a cursor). " +
                        "Set include_offscreen=false to list on-screen nodes only. " +
                        "Set interactive_only=true to list only interactive nodes (clickable, " +
                        "long-clickable, editable, scrollable, or exposing accessibility actions), " +
                        "dropping pure labels and containers for a much smaller node list. " +
                        "Set diff=true to receive only what changed since the previous fresh " +
                        "get_screen_state capture — added/changed/removed node rows with a " +
                        "'+', '~' or '-' prefix — instead of the full state; the first diff call, " +
                        "or a change covering most of the screen, returns the full state. " +
                        "Set settle=true to wait for the UI to stop changing (up to " +
                        "settle_timeout_ms) before capturing, e.g. right after an action; a " +
                        "settle timeout still returns the current state. " +
                        "With a screenshot, set crop_left, crop_top, crop_right and crop_bottom " +
                        "(real device pixels, all four together) to receive only that screen " +
                        "region, enlarged to full screenshot size — for densely packed areas " +
                        "where labels would overlap; grid and boxes keep real coordinates.",
                inputSchema =
                    ToolSchema(
                        properties = getScreenStateProperties(includeScreenshotParamEnabled),
                        required = emptyList(),
                    ),
            ) { request -> execute(request.arguments) }
        }

        companion object {
            const val TOOL_NAME = "get_screen_state"
            internal const val SCREENSHOT_MAX_SIZE = 700
            internal const val CURSOR_RADIX = 36
            internal const val PARAM_ANNOTATE = "annotate"
            internal const val PARAM_CROP_LEFT = "crop_left"
            internal const val PARAM_CROP_TOP = "crop_top"
            internal const val PARAM_CROP_RIGHT = "crop_right"
            internal const val PARAM_CROP_BOTTOM = "crop_bottom"
            internal const val PARAM_INCLUDE_OFFSCREEN = "include_offscreen"
            internal const val PARAM_INCLUDE_NODE_IDS = "include_node_ids"
            internal const val PARAM_INCLUDE_HIERARCHY = "include_hierarchy"
            internal const val PARAM_INTERACTIVE_ONLY = "interactive_only"
            internal const val PARAM_DIFF = "diff"
            internal const val PARAM_SETTLE = "settle"
            internal const val PARAM_SETTLE_TIMEOUT_MS = "settle_timeout_ms"
            internal const val DEFAULT_SETTLE_TIMEOUT_MS = 2500L
            internal const val MAX_SETTLE_TIMEOUT_MS = 10000L
            internal const val INVALID_CURSOR_MESSAGE =
                "note:invalid cursor. Call get_screen_state without a cursor to get a fresh " +
                    "screen-state snapshot starting at page 1."
            internal const val SNAPSHOT_GONE_MESSAGE =
                "note:this screen-state snapshot is no longer available (the screen state was " +
                    "refreshed since this cursor was issued). Call get_screen_state without a " +
                    "cursor to get a fresh snapshot."
            internal const val SCREENSHOT_ONLY_PAGE1_NOTE =
                "note:a screenshot can only be requested on page 1 (call get_screen_state without " +
                    "a cursor / without specifying a page)."

            internal fun noSuchPageMessage(
                id: String,
                page: Int,
                totalPages: Int,
            ): String =
                "note:page $page does not exist — snapshot $id has $totalPages page(s). Call " +
                    "get_screen_state without a cursor for a fresh snapshot, or request a valid page."
        }
    }

// ─────────────────────────────────────────────────────────────────────────────
// Registration function
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Registers all screen introspection tools with the given [Server].
 *
 * Called from [McpServerService.startServer] during server startup.
 */
@Suppress("LongParameterList")
fun registerScreenIntrospectionTools(
    registrar: LoggedToolRegistrar,
    treeParser: AccessibilityTreeParser,
    accessibilityServiceProvider: AccessibilityServiceProvider,
    screenCaptureProvider: ScreenCaptureProvider,
    compactTreeFormatter: CompactTreeFormatter,
    screenshotAnnotator: ScreenshotAnnotator,
    screenshotEncoder: ScreenshotEncoder,
    nodeCache: AccessibilityNodeCache,
    screenStateSnapshotCache: ScreenStateSnapshotCache,
    screenStateDiffStore: ScreenStateDiffStore,
    webViewNodeMerger: WebViewNodeMerger,
    privacyToolGate: PrivacyToolGate,
    screenshotRedactor: ScreenshotRedactor,
    actionExecutor: ActionExecutor,
    nodeImageCropper: NodeImageCropper,
    toolNamePrefix: String,
    perms: ToolPermissionsConfig,
    indexStore: ScreenStateIndexStore = ScreenStateIndexStore(),
    rootInput: RootInputInjector? = null,
    hashes: ScreenshotFrameHashStore = ScreenshotFrameHashStore(),
    imageDefaults: suspend () -> Pair<ScreenshotFormat, ScreenshotResolution> = {
        ScreenshotFormat.WEBP to ScreenshotResolution.MEDIUM
    },
) {
    if (perms.isToolEnabled(GetScreenStateHandler.TOOL_NAME)) {
        GetScreenStateHandler(
            treeParser,
            accessibilityServiceProvider,
            screenCaptureProvider,
            compactTreeFormatter,
            screenshotAnnotator,
            screenshotEncoder,
            nodeCache,
            screenStateSnapshotCache,
            webViewNodeMerger,
            privacyToolGate,
            screenshotRedactor,
            screenStateDiffStore,
            indexStore,
            rootInput,
            hashes,
            imageDefaults,
        ).register(
            registrar,
            toolNamePrefix,
            includeScreenshotParamEnabled = perms.isParamEnabled(GetScreenStateHandler.TOOL_NAME, "include_screenshot"),
        )
    }
    if (perms.isToolEnabled(GetNodeScreenshotsTool.TOOL_NAME)) {
        GetNodeScreenshotsTool(
            NodeScreenshotDeps(
                treeParser,
                accessibilityServiceProvider,
                nodeCache,
                actionExecutor,
                screenCaptureProvider,
                screenshotRedactor,
                nodeImageCropper,
                webViewNodeMerger,
                privacyToolGate,
            ),
            imageDefaults,
        ).register(
            registrar,
            toolNamePrefix,
            SnapshotTargetResolver(indexStore, accessibilityServiceProvider, privacyToolGate, treeParser, nodeCache),
        )
    }
}

/**
 * The `get_screen_state` input properties. `include_screenshot` and `annotate` are listed only while the
 * `include_screenshot` parameter is enabled in the tool permissions.
 */
@Suppress("LongMethod")
private fun getScreenStateProperties(includeScreenshotParamEnabled: Boolean): JsonObject =
    buildJsonObject {
        if (includeScreenshotParamEnabled) {
            putJsonObject("format") {
                put("type", "string")
                put("description", "Image format: webp or jpeg. Defaults to server settings.")
            }
            putJsonObject("resolution") {
                put("type", "string")
                put("description", "Image long edge: low (480 px), medium (700 px), high (1280 px).")
            }
            putJsonObject("skip_unchanged_screenshot") {
                put("type", "boolean")
                put("description", "With baseline_snap, omit an identical rendered screenshot.")
                put("default", true)
            }
            putJsonObject("include_screenshot") {
                put("type", "boolean")
                put(
                    "description",
                    "Include a low-resolution screenshot. " +
                        "Only request when the UI node list is not sufficient.",
                )
                put("default", false)
            }
            putJsonObject(GetScreenStateHandler.PARAM_ANNOTATE) {
                put("type", "boolean")
                put(
                    "description",
                    "With include_screenshot=true: overlay a real-coordinate grid (200 px steps, " +
                        "coordinate numbers along the top/left edges) and the node bounding boxes " +
                        "(red family = clickable, amber = other) with text/description labels on the " +
                        "screenshot. Grid, boxes and labels adapt their colors to the sampled " +
                        "background luminance, so they stay readable on dark, light and mixed " +
                        "backgrounds. Set false for the plain screenshot.",
                )
                put("default", true)
            }
            putJsonObject(GetScreenStateHandler.PARAM_CROP_LEFT) {
                put("type", "integer")
                put(
                    "description",
                    "With include_screenshot=true: return only this screen region, enlarged to full " +
                        "screenshot size, instead of the whole screen. Give all four bounds " +
                        "(crop_left, crop_top, crop_right, crop_bottom) in real device pixels; the " +
                        "grid and boxes keep real device coordinates. Use it where elements are " +
                        "densely packed and labels would overlap in the full-screen view. " +
                        "This property is the region's left edge (x).",
                )
            }
            putJsonObject(GetScreenStateHandler.PARAM_CROP_TOP) {
                put("type", "integer")
                put("description", "Crop region top edge (y), in real device pixels. See crop_left.")
            }
            putJsonObject(GetScreenStateHandler.PARAM_CROP_RIGHT) {
                put("type", "integer")
                put("description", "Crop region right edge (x, exclusive), in real device pixels. See crop_left.")
            }
            putJsonObject(GetScreenStateHandler.PARAM_CROP_BOTTOM) {
                put("type", "integer")
                put("description", "Crop region bottom edge (y, exclusive), in real device pixels. See crop_left.")
            }
        }
        putJsonObject("baseline_snap") {
            put("type", "string")
            put("description", "Explicit snapshot ID for a diff or unchanged-image comparison.")
        }
        putJsonObject("cursor") {
            put("type", "string")
            put(
                "description",
                "Pagination cursor from a previous response (format " +
                    "\"<id>.<page>\"). Omit to capture a fresh screen state " +
                    "starting at page 1. A cursor is tied to one screen " +
                    "snapshot; if the screen changed you will be told to " +
                    "request a fresh one.",
            )
        }
        putJsonObject(GetScreenStateHandler.PARAM_INCLUDE_OFFSCREEN) {
            put("type", "boolean")
            put(
                "description",
                "List nodes that are not on screen (flag 'off'). Set false for on-screen nodes only. " +
                    "Applies to a fresh capture; its cursor pages keep the same value.",
            )
            put("default", false)
        }
        putJsonObject(GetScreenStateHandler.PARAM_INCLUDE_HIERARCHY) {
            put("type", "boolean")
            put(
                "description",
                "Include the 'hierarchy:' section (node nesting by indentation) of each window. " +
                    "Set false for a smaller response. Applies to a fresh capture; its cursor pages keep the " +
                    "same value.",
            )
            put("default", false)
        }
        putJsonObject(GetScreenStateHandler.PARAM_INCLUDE_NODE_IDS) {
            put("type", "boolean")
            put("description", "Include raw node IDs. Defaults to the value of include_hierarchy; indices remain.")
        }
        putJsonObject(GetScreenStateHandler.PARAM_INTERACTIVE_ONLY) {
            put("type", "boolean")
            put(
                "description",
                "List only interactive nodes: clickable, long-clickable, editable or scrollable " +
                    "nodes, and nodes exposing accessibility actions. Pure labels, images and " +
                    "containers are omitted (their interactive descendants are still listed), " +
                    "shrinking the node list when only actionable elements matter. Applies to a " +
                    "fresh capture; its cursor pages keep the same value.",
            )
            put("default", false)
        }
        putJsonObject(GetScreenStateHandler.PARAM_DIFF) {
            put("type", "boolean")
            put(
                "description",
                "Return only the nodes that changed since the previous fresh get_screen_state " +
                    "capture: added and changed rows prefixed with '+' and '~', removed rows " +
                    "prefixed with '-' and shown as they were. Much smaller than the full state " +
                    "after an action. The first diff call (no previous capture), a capture taken " +
                    "with different listing options or a change " +
                    "covering most of the screen returns the full state instead. Applies to a " +
                    "fresh capture only (ignored with a cursor).",
            )
            put("default", false)
        }
        putJsonObject(GetScreenStateHandler.PARAM_SETTLE) {
            put("type", "boolean")
            put(
                "description",
                "Wait for the UI to stop changing before capturing (fingerprint-based idle " +
                    "detection, the same mechanism as wait_for_idle). Useful right after an " +
                    "action, so the capture shows the settled screen instead of an animation " +
                    "frame. A timeout does not fail the call: the current state is returned. " +
                    "Applies to a fresh capture only (ignored with a cursor).",
            )
            put("default", false)
        }
        putJsonObject(GetScreenStateHandler.PARAM_SETTLE_TIMEOUT_MS) {
            put("type", "integer")
            put(
                "description",
                "Maximum time to wait for the UI to settle when settle=true, in milliseconds " +
                    "(0-${GetScreenStateHandler.MAX_SETTLE_TIMEOUT_MS}). 0 captures immediately.",
            )
            put("default", GetScreenStateHandler.DEFAULT_SETTLE_TIMEOUT_MS)
        }
    }

/**
 * Parses a pagination cursor "<id>.<page>" into (id, page). Validates FORMAT only (id present, page
 * parses as an integer); the page RANGE (1..totalPages) is validated by the caller, so that page < 1
 * yields the no-such-page guidance — NOT the invalid-cursor guidance. Returns null if malformed.
 */
private fun parseCursor(cursor: String): Pair<String, Int>? {
    val dot = cursor.lastIndexOf('.')
    val page = cursor.substringAfterLast('.', "").toIntOrNull()
    return if (dot <= 0 || dot == cursor.length - 1 || page == null) {
        null
    } else {
        cursor.substring(0, dot) to page
    }
}

private fun ceilDiv(
    a: Int,
    b: Int,
): Int = if (a <= 0) 1 else (a + b - 1) / b
