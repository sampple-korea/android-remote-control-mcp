package com.danielealbano.androidremotecontrolmcp.services.accessibility

internal fun ScreenInfo.screenLine(imeOpen: Boolean = false): String =
    buildString {
        append("screen:${width}x$height density:$densityDpi orientation:$orientation")
        if (!screenOn) append(" screen_off:true")
        if (locked) append(" locked:true")
        if (imeOpen) append(" ime:open")
    }

internal fun MultiWindowResult.hasImeWindow(): Boolean = windows.any { it.windowType == "INPUT_METHOD" }

internal fun screenRowHeader(
    indexed: Boolean,
    includeNodeIds: Boolean,
): String =
    buildString {
        if (indexed) append("idx").append(CompactTreeFormatter.COLUMN_SEPARATOR)
        append(if (includeNodeIds) CompactTreeFormatter.HEADER else CompactTreeFormatter.IDLESS_HEADER)
    }

internal fun AccessibilityNodeData.rowReference(
    options: ScreenStateFormatOptions,
    indices: Map<String, Int>,
): String? = if (options.includeNodeIds) id else indices[id]?.let { "#$it" }

internal fun CompactTreeFormatter.renderNodeText(
    node: AccessibilityNodeData,
    truncate: Boolean,
): String {
    val primary =
        when {
            !node.text.isNullOrBlank() -> sanitizeText(node.text, truncate)
            else -> semanticText(node.hintText)?.let { "hint:$it" }
        }
    return listOfNotNull(
        primary,
        semanticText(node.stateDescription)?.let { "[state:$it]" },
        semanticText(node.errorText)?.let { "[err:$it]" },
        semanticText(node.rangeText)?.let { "[val:$it]" },
    ).joinToString(" ").ifEmpty { CompactTreeFormatter.NULL_VALUE }
}

private fun CompactTreeFormatter.semanticText(text: String?): String? =
    sanitizeText(text).takeUnless { it == CompactTreeFormatter.NULL_VALUE }

internal fun AccessibilityNodeData.hasSemanticState(): Boolean =
    !hintText.isNullOrBlank() || !stateDescription.isNullOrBlank() || !errorText.isNullOrBlank() ||
        rangeText != null || checkable || selected || focused
