package com.danielealbano.androidremotecontrolmcp.services.accessibility

import javax.inject.Inject

/**
 * Formats an [AccessibilityNodeData] tree into a compact flat TSV representation
 * optimized for LLM token efficiency.
 *
 * Output format:
 * - Line 1: `note:structural-only nodes are omitted from the tree`
 * - Line 2: `note:certain elements are custom and will not be properly reported, ...`
 * - Line 3: `note:flags: on=onscreen off=offscreen clk=clickable lclk=longClickable
 *   foc=focusable scr=scrollable edt=editable ena=enabled pwd=password`
 * - Line 4: `note:offscreen items require scroll (mode=until) before interaction`
 * - Line 5: `app:<package> activity:<activity>`
 * - Line 6: `screen:<w>x<h> density:<dpi> orientation:<orientation>`
 * - Line 7: TSV header: `node_id\tclass\ttext\tdesc\tres_id\tbounds\tflags`
 * - Lines 8+: one TSV row per kept node (flat, no depth)
 * - When a kept node has labelled actions: `Nodes with actions:`, a blank line, then `* <node_id>: <label>¦<label>`
 *   per such node (see [NodeActionLabels])
 * - Line N: `hierarchy:`
 * - Lines N+1+: one line per kept node, indented by 2 spaces per nesting depth
 *
 * Nodes are filtered: a node is KEPT if ANY of:
 * - has non-null, non-empty text
 * - has non-null, non-empty contentDescription
 * - has non-null, non-empty resourceId
 * - is clickable
 * - is longClickable
 * - is scrollable
 * - is editable
 * - has labelled actions
 *
 * Filtered nodes are skipped in output, but their children are still
 * walked and may appear if they independently pass the filter.
 */
class CompactTreeFormatter
    @Inject
    constructor() {
        /**
         * Formats the full screen state as a compact string.
         */
        fun format(
            tree: AccessibilityNodeData,
            packageName: String,
            activityName: String,
            screenInfo: ScreenInfo,
        ): String {
            val sb = StringBuilder()

            sb.appendLine("app:$packageName activity:$activityName")

            // Line 6: screen info
            sb.appendLine(screenInfo.screenLine())

            // Line 7: header
            sb.appendLine(HEADER)

            // Lines 8+: walk tree and append kept nodes
            val hierarchySb = StringBuilder()
            val listed = mutableListOf<AccessibilityNodeData>()
            walkTree(
                tree,
                visitors =
                    listOf(
                        { node, _ ->
                            appendElementRow(sb, node, packageName)
                            listed.add(node)
                        },
                        { node, depth ->
                            repeat(depth) { hierarchySb.append(HIERARCHY_INDENT) }
                            hierarchySb.appendLine(node.id)
                        },
                    ),
            )
            appendActionsSection(sb, listed)
            sb.appendLine(HIERARCHY_HEADER)
            sb.append(hierarchySb)

            return sb.toString().trimEnd('\n')
        }

        private fun walkTree(
            node: AccessibilityNodeData,
            depth: Int = 0,
            visitors: List<(node: AccessibilityNodeData, depth: Int) -> Unit>,
            options: ScreenStateFormatOptions = ScreenStateFormatOptions(),
        ) {
            val isListed = isListed(node, options)
            if (isListed) {
                for (visitor in visitors) {
                    visitor(node, depth)
                }
            }
            val childDepth = if (isListed) depth + 1 else depth
            for (child in node.children) {
                walkTree(child, childDepth, visitors, options)
            }
        }

        internal fun appendElementRow(
            sb: StringBuilder,
            node: AccessibilityNodeData,
            packageName: String? = null,
            index: Int? = null,
            indexed: Boolean = false,
            includeNodeIds: Boolean = true,
        ) {
            val className = simplifyClassName(node.className)
            // Merged WebView nodes carry content collapsed from many DOM nodes that exists ONLY in
            // this output (get_node_details reads the original, un-merged node cache). Truncating it
            // would lose text, so web nodes are never truncated.
            val truncate = node.webRole == null && node.text?.contains(NativeCardNodeMerger.LABEL_SEPARATOR) != true
            val text = renderNodeText(node, truncate)
            val desc = sanitizeText(node.contentDescription, truncate)
            val resourceId = packageName?.let { node.resourceId?.removePrefix("$it:id/") } ?: node.resourceId
            val resId = sanitizeResourceId(resourceId)
            val bounds =
                "${node.bounds.left},${node.bounds.top}," +
                    "${node.bounds.right},${node.bounds.bottom}"
            val flags = buildFlags(node)
            if (indexed) sb.append(index?.toString() ?: NULL_VALUE).append(SEP)
            if (includeNodeIds) sb.append(node.id).append(SEP)
            sb.appendLine("$className$SEP$text$SEP$desc$SEP$resId$SEP$bounds$SEP$flags")
        }

        /**
         * Formats multi-window screen state as a compact string.
         *
         * Each window gets its own section with a header line containing window metadata,
         * followed by a TSV column header and element rows, its actions section when a listed node
         * has labelled actions, then its `hierarchy:` block unless [options] leaves it out. The
         * default [options] give the full output.
         */
        fun formatMultiWindow(
            result: MultiWindowResult,
            screenInfo: ScreenInfo,
            options: ScreenStateFormatOptions = ScreenStateFormatOptions(),
            indices: Map<String, Int> = emptyMap(),
        ): String {
            val sb = StringBuilder()

            // Degradation note (if applicable)
            if (result.degraded) {
                sb.appendLine(DEGRADATION_NOTE)
            }

            // Screen info (global)
            sb.appendLine(screenInfo.screenLine(result.hasImeWindow()))

            val indexed = indices.isNotEmpty() || !options.includeNodeIds
            val header = screenRowHeader(indexed, options.includeNodeIds)
            // Per-window sections
            for (windowData in result.windows) {
                sb.appendLine(buildWindowHeader(windowData))
                sb.appendLine(header)
                val hierarchySb = StringBuilder()
                val listed = mutableListOf<AccessibilityNodeData>()
                val rowVisitor: (AccessibilityNodeData, Int) -> Unit = { node, _ ->
                    appendElementRow(
                        sb,
                        node,
                        windowData.packageName,
                        indices[node.id],
                        indexed,
                        options.includeNodeIds,
                    )
                    listed.add(node)
                }
                val hierarchyVisitor: (AccessibilityNodeData, Int) -> Unit = { node, depth ->
                    repeat(depth) { hierarchySb.append(HIERARCHY_INDENT) }
                    hierarchySb.appendLine(node.rowReference(options, indices) ?: NULL_VALUE)
                }
                val visitors =
                    if (options.includeHierarchy) listOf(rowVisitor, hierarchyVisitor) else listOf(rowVisitor)
                walkTree(windowData.tree, visitors = visitors, options = options)
                appendActionsSection(sb, listed, options, indices)
                if (options.includeHierarchy) {
                    sb.appendLine(HIERARCHY_HEADER)
                    sb.append(hierarchySb)
                }
            }

            return sb.toString().trimEnd('\n')
        }

        /**
         * Builds the window header line for a single window.
         *
         * Format: `--- window:N type:TYPE pkg:PKG title:TITLE [activity:ACT] layer:N focused:BOOL ---`
         *
         * The `activity:` field is omitted when [WindowData.activityName] is null.
         */
        internal fun buildWindowHeader(windowData: WindowData): String =
            buildString {
                append("--- ")
                append("window:${windowData.windowId} ")
                append("type:${windowData.windowType} ")
                append("pkg:${windowData.packageName ?: "unknown"} ")
                append("title:${windowData.title ?: "unknown"} ")
                if (windowData.activityName != null) {
                    append("activity:${windowData.activityName} ")
                }
                append("layer:${windowData.layer} ")
                append("focused:${windowData.focused}")
                append(" ---")
            }

        /**
         * Determines whether a node should be included in the compact output.
         */
        internal fun shouldKeepNode(node: AccessibilityNodeData): Boolean =
            !node.text.isNullOrEmpty() ||
                !node.contentDescription.isNullOrEmpty() ||
                !node.resourceId.isNullOrEmpty() ||
                node.clickable ||
                node.longClickable ||
                node.scrollable ||
                node.editable ||
                node.actions.isNotEmpty() ||
                node.hasSemanticState()

        /**
         * Strips a fully-qualified class name to its simple name.
         * e.g., "android.widget.Button" → "Button"
         * Returns "-" if null or empty.
         */
        internal fun simplifyClassName(className: String?): String {
            if (className.isNullOrEmpty()) return NULL_VALUE
            val lastDot = className.lastIndexOf('.')
            return if (lastDot >= 0) className.substring(lastDot + 1) else className
        }

        /**
         * Sanitizes and truncates text for TSV output.
         * 1. Replaces tabs, newlines, carriage returns with spaces.
         * 2. Trims whitespace.
         * 3. Returns "-" if null, empty, or whitespace-only after sanitization.
         * 4. Truncates to [MAX_TEXT_LENGTH] characters with [TRUNCATION_SUFFIX] if exceeded,
         *    UNLESS [truncate] is false (used for merged WebView nodes whose collapsed content
         *    exists only in this output and must not be lost).
         */
        internal fun sanitizeText(
            text: String?,
            truncate: Boolean = true,
        ): String {
            val sanitized =
                text
                    ?.replace('\t', ' ')
                    ?.replace('\n', ' ')
                    ?.replace('\r', ' ')
                    ?.trim()
                    ?.ifEmpty { null }
            return when {
                sanitized == null -> {
                    NULL_VALUE
                }

                truncate && sanitized.length > MAX_TEXT_LENGTH -> {
                    sanitized.substring(0, MAX_TEXT_LENGTH) + TRUNCATION_SUFFIX
                }

                else -> {
                    sanitized
                }
            }
        }

        /**
         * Sanitizes resourceId for TSV output.
         * Returns "-" if null or empty. Does NOT truncate (resourceIds are short).
         * Replaces tabs/newlines with spaces (defensive).
         */
        internal fun sanitizeResourceId(resourceId: String?): String {
            if (resourceId.isNullOrEmpty()) return NULL_VALUE
            val sanitized =
                resourceId
                    .replace('\t', ' ')
                    .replace('\n', ' ')
                    .replace('\r', ' ')
                    .trim()
            return if (sanitized.isEmpty()) NULL_VALUE else sanitized
        }

        /** Visible and enabled are implicit; only exceptional states and capabilities carry flags. */
        internal fun buildFlags(node: AccessibilityNodeData): String =
            buildList {
                if (!node.visible) add(FLAG_OFFSCREEN)
                if (node.clickable) add(FLAG_CLICKABLE)
                if (node.longClickable) add(FLAG_LONG_CLICKABLE)
                if (node.focusable) add(FLAG_FOCUSABLE)
                if (node.scrollable) add(FLAG_SCROLLABLE)
                if (node.editable) add(FLAG_EDITABLE)
                if (!node.enabled) add(FLAG_DISABLED)
                if (node.isPassword) add(FLAG_PASSWORD)
                if (node.checkable) add(if (node.checked) "chk" else "unchk")
                if (node.selected) add("sel")
                if (node.focused) add("cur")
            }.joinToString(FLAG_SEPARATOR).ifEmpty { NULL_VALUE }

        companion object {
            const val PAGE_SIZE = 200
            private const val SEP = "\t"
            const val COLUMN_SEPARATOR = "\t"
            const val DEGRADATION_NOTE =
                "note:DEGRADED — multi-window unavailable, only active window reported"
            const val NULL_VALUE = "-"
            const val MAX_TEXT_LENGTH = 100
            const val TRUNCATION_SUFFIX = "...truncated"
            const val NOTE_LINE = "note:structural-only nodes are omitted from the tree"
            const val NOTE_LINE_CUSTOM_ELEMENTS =
                "note:certain elements are custom and will not be properly reported, " +
                    "if needed or if tools are not working as expected set " +
                    "include_screenshot=true to see the screen and take what you see into account"
            const val NOTE_LINE_FLAGS_LEGEND =
                "note:flags: on=onscreen off=offscreen clk=clickable lclk=longClickable " +
                    "foc=focusable scr=scrollable edt=editable ena=enabled pwd=password " +
                    "chk=checked unchk=unchecked sel=selected cur=focused"
            const val NOTE_LINE_OFFSCREEN_HINT =
                "note:offscreen items require scroll (mode=until) before interaction"
            const val NOTE_LINE_OFFSCREEN_OMITTED =
                "note:offscreen nodes are not listed (include_offscreen=false); " +
                    "call without it, or scroll, to see them"
            const val FLAG_ONSCREEN = "on"
            const val FLAG_OFFSCREEN = "off"
            const val FLAG_CLICKABLE = "clk"
            const val FLAG_LONG_CLICKABLE = "lclk"
            const val FLAG_FOCUSABLE = "foc"
            const val FLAG_SCROLLABLE = "scr"
            const val FLAG_EDITABLE = "edt"
            const val FLAG_ENABLED = "ena"
            const val FLAG_DISABLED = "dis"
            const val FLAG_PASSWORD = "pwd"
            const val HIERARCHY_HEADER = "hierarchy:"
            const val ACTIONS_HEADER = "Nodes with actions:"
            internal const val ACTIONS_ITEM_PREFIX = "* "
            internal const val HIERARCHY_INDENT = "  "
            private const val FLAG_SEPARATOR = ","
            internal const val IDLESS_HEADER =
                "class${COLUMN_SEPARATOR}text${COLUMN_SEPARATOR}" +
                    "desc${COLUMN_SEPARATOR}res_id${COLUMN_SEPARATOR}bounds${COLUMN_SEPARATOR}flags"
            const val HEADER =
                "node_id$COLUMN_SEPARATOR$IDLESS_HEADER"
            const val INDEXED_HEADER = "idx$COLUMN_SEPARATOR$HEADER"
        }
    }

// ─────────────────────────────────────────────────────────────────────────────
// Pagination (Plan 47)
//
// Implemented as top-level/extension functions to keep CompactTreeFormatter within detekt's
// per-class function-count threshold while reusing its internal rendering helpers
// (shouldKeepNode, buildWindowHeader, appendElementRow) and companion constants.
// ─────────────────────────────────────────────────────────────────────────────

/** True when [node] gets a TSV row (and a hierarchy line) under [options]. */
internal fun CompactTreeFormatter.isListed(
    node: AccessibilityNodeData,
    options: ScreenStateFormatOptions,
): Boolean =
    shouldKeepNode(node) &&
        (options.includeOffscreen || node.visible) &&
        (!options.interactiveOnly || isInteractive(node))

/**
 * True when the user can interact with [node]: it is clickable, long-clickable, editable or
 * scrollable, or it exposes accessibility actions (the target of the `interactive_only` filter).
 */
internal fun CompactTreeFormatter.isInteractive(node: AccessibilityNodeData): Boolean =
    node.clickable ||
        node.longClickable ||
        node.editable ||
        node.scrollable ||
        node.actions.isNotEmpty()

/** Total number of listed nodes across all windows under [options] (equals the number of TSV rows emitted). */
internal fun CompactTreeFormatter.countKeptNodes(
    result: MultiWindowResult,
    options: ScreenStateFormatOptions = ScreenStateFormatOptions(),
): Int {
    fun count(node: AccessibilityNodeData): Int {
        var c = if (isListed(node, options)) 1 else 0
        for (child in node.children) c += count(child)
        return c
    }
    return result.windows.sumOf { count(it.tree) }
}

/**
 * Formats a single page (1-based [page]) of [snapshot] as a compact string.
 *
 * The header/notes/window-header/TSV-row/hierarchy formats are IDENTICAL to
 * [CompactTreeFormatter.formatMultiWindow]; the only additions are the `page:` line and the
 * trailing cursor note. A window section is emitted only when it contributes at least one row to
 * this page. Each window's `hierarchy:` block lists the page's rows for that window PLUS their
 * listed ancestors (listed-ancestor closure), preserving the listed-depth indentation. The snapshot's
 * [ScreenStateSnapshot.options] apply, so every page of a capture is rendered the same way.
 *
 * [page] MUST be within 1..[ScreenStateSnapshot.totalPages] (validated by the caller).
 */
internal fun CompactTreeFormatter.formatMultiWindowPage(
    snapshot: ScreenStateSnapshot,
    page: Int,
): String {
    val result = snapshot.result
    val screenInfo = snapshot.screenInfo
    val startIndex = (page - 1) * CompactTreeFormatter.PAGE_SIZE
    val endIndexExclusive = minOf(page * CompactTreeFormatter.PAGE_SIZE, snapshot.totalKeptNodes)
    val options = snapshot.options
    val perWindowKept = result.windows.map { collectKeptNodes(this, it.tree, options) }

    val sb = StringBuilder()
    if (result.degraded) sb.appendLine(CompactTreeFormatter.DEGRADATION_NOTE)
    sb.appendLine(screenInfo.screenLine(result.hasImeWindow()))
    sb.appendLine(
        "page:$page/${snapshot.totalPages} snapshot:${snapshot.id} " +
            "nodes:${startIndex + 1}-$endIndexExclusive/${snapshot.totalKeptNodes}",
    )

    var windowGlobalStart = 0
    for ((wIdx, windowData) in result.windows.withIndex()) {
        val kept = perWindowKept[wIdx]
        val windowEnd = windowGlobalStart + kept.size
        val overlapStart = maxOf(startIndex, windowGlobalStart)
        val overlapEnd = minOf(endIndexExclusive, windowEnd)
        if (overlapStart < overlapEnd) {
            val pageNodes = kept.subList(overlapStart - windowGlobalStart, overlapEnd - windowGlobalStart)
            appendWindowPageSection(this, sb, windowData, pageNodes, snapshot)
        }
        windowGlobalStart = windowEnd
    }

    sb.appendLine(buildPaginationNote(snapshot, page))
    return sb.toString().trimEnd('\n')
}

private fun buildPaginationNote(
    snapshot: ScreenStateSnapshot,
    page: Int,
): String =
    if (page < snapshot.totalPages) {
        "note:more nodes available — call get_screen_state with cursor " +
            "\"${snapshot.id}.${page + 1}\" to continue. You do NOT need to fetch every page; " +
            "stop once you have found what you need. This cursor is tied to this screen " +
            "snapshot; if the screen changed, call without a cursor for a fresh one."
    } else {
        "note:end of snapshot (page $page/${snapshot.totalPages}). You do NOT need to have " +
            "fetched every page; stop once you have found what you need."
    }

/** Pre-order list of listed nodes (same order/filter as walkTree's TSV emission). */
private fun collectKeptNodes(
    formatter: CompactTreeFormatter,
    root: AccessibilityNodeData,
    options: ScreenStateFormatOptions,
): List<AccessibilityNodeData> {
    val out = ArrayList<AccessibilityNodeData>()

    fun walk(node: AccessibilityNodeData) {
        if (formatter.isListed(node, options)) out.add(node)
        for (child in node.children) walk(child)
    }
    walk(root)
    return out
}

/**
 * Emits a window section for [pageNodes]: window header, TSV rows, the actions section of those rows,
 * and (unless [options] leaves it out) a `hierarchy:` block holding those rows PLUS their listed
 * ancestors (listed-ancestor closure), at the same listed-depth indentation as
 * [CompactTreeFormatter.formatMultiWindow].
 */
private fun appendWindowPageSection(
    formatter: CompactTreeFormatter,
    sb: StringBuilder,
    windowData: WindowData,
    pageNodes: List<AccessibilityNodeData>,
    snapshot: ScreenStateSnapshot,
) {
    sb.appendLine(formatter.buildWindowHeader(windowData))
    val indices = snapshot.indices
    val options = snapshot.options
    val indexed = indices.isNotEmpty() || !options.includeNodeIds
    sb.appendLine(screenRowHeader(indexed, options.includeNodeIds))
    for (node in pageNodes) {
        formatter.appendElementRow(sb, node, windowData.packageName, indices[node.id], indexed, options.includeNodeIds)
    }
    appendActionsSection(sb, pageNodes, options, indices)
    if (options.includeHierarchy) appendPageHierarchy(formatter, sb, windowData, pageNodes, snapshot)
}

/** The `hierarchy:` block of a page: [pageNodes] plus their listed ancestors, by listed depth. */
private fun appendPageHierarchy(
    formatter: CompactTreeFormatter,
    sb: StringBuilder,
    windowData: WindowData,
    pageNodes: List<AccessibilityNodeData>,
    snapshot: ScreenStateSnapshot,
) {
    val options = snapshot.options
    val pageNodeIds = pageNodes.mapTo(HashSet()) { it.id }
    val closure = HashSet<String>()

    fun covers(node: AccessibilityNodeData): Boolean {
        var subtreeCovers = node.id in pageNodeIds
        for (child in node.children) {
            if (covers(child)) subtreeCovers = true
        }
        if (subtreeCovers && formatter.isListed(node, options)) closure.add(node.id)
        return subtreeCovers
    }
    covers(windowData.tree)

    sb.appendLine(CompactTreeFormatter.HIERARCHY_HEADER)

    fun appendHierarchy(
        node: AccessibilityNodeData,
        depth: Int,
    ) {
        val isListed = formatter.isListed(node, options)
        if (isListed && node.id in closure) {
            repeat(depth) { sb.append(CompactTreeFormatter.HIERARCHY_INDENT) }
            sb.appendLine(node.rowReference(options, snapshot.indices) ?: CompactTreeFormatter.NULL_VALUE)
        }
        val childDepth = if (isListed) depth + 1 else depth
        for (child in node.children) appendHierarchy(child, childDepth)
    }
    appendHierarchy(windowData.tree, 0)
}

/**
 * Appends the actions section of [listed], the nodes one window section lists: [CompactTreeFormatter.ACTIONS_HEADER],
 * a blank line, then `* <node_id>: <label>¦<label>` for each of them with labelled actions, in order. Nothing when
 * none has any.
 */
internal fun appendActionsSection(
    sb: StringBuilder,
    listed: List<AccessibilityNodeData>,
    options: ScreenStateFormatOptions = ScreenStateFormatOptions(),
    indices: Map<String, Int> = emptyMap(),
) {
    if (listed.none { it.actions.isNotEmpty() && it.rowReference(options, indices) != null }) return
    sb.appendLine(CompactTreeFormatter.ACTIONS_HEADER)
    sb.appendLine()
    for (node in listed) {
        val reference = if (node.actions.isEmpty()) null else node.rowReference(options, indices)
        if (reference == null) continue
        sb.append(CompactTreeFormatter.ACTIONS_ITEM_PREFIX).append(reference).append(": ")
        sb.appendLine(node.actions.joinToString(NodeActionLabels.SEPARATOR))
    }
}
