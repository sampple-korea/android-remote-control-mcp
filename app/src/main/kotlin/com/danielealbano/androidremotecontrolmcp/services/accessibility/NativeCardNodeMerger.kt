package com.danielealbano.androidremotecontrolmcp.services.accessibility

/** Folds read-only visible labels into their native action target, without changing target identity. */
internal object NativeCardNodeMerger {
    const val LABEL_SEPARATOR = " | "

    fun merge(result: MultiWindowResult): MultiWindowResult =
        result.copy(windows = result.windows.map { window -> window.copy(tree = transform(window.tree)) })

    private fun transform(node: AccessibilityNodeData): AccessibilityNodeData {
        if (node.webRole != null || node.isPassword) return node
        val children = node.children.map(::transform)
        val actionable = node.clickable || node.longClickable
        val eligible = node.visible && !node.editable && actionable
        return if (eligible) foldChildren(node, children) else node.copy(children = children)
    }

    private fun foldChildren(
        node: AccessibilityNodeData,
        children: List<AccessibilityNodeData>,
    ): AccessibilityNodeData {
        val labels = linkedSetOf<String>()
        node.text?.takeIf(String::isNotBlank)?.let(labels::add)
        node.contentDescription?.takeIf(String::isNotBlank)?.let(labels::add)
        val kept = children.mapNotNull { foldLabel(it, labels) }
        return if (kept == children) {
            node.copy(children = children)
        } else {
            node.copy(
                text = labels.joinToString(LABEL_SEPARATOR).takeIf(String::isNotEmpty),
                contentDescription = null,
                children = kept,
            )
        }
    }

    private fun foldLabel(
        node: AccessibilityNodeData,
        labels: MutableSet<String>,
    ): AccessibilityNodeData? {
        if (!isLabel(node)) return node
        val own = listOfNotNull(node.text, node.contentDescription).filter(String::isNotBlank)
        return if (own.isEmpty()) {
            node
        } else {
            labels.addAll(own)
            null
        }
    }

    private fun isLabel(node: AccessibilityNodeData): Boolean =
        node.visible && node.webRole == null && node.children.isEmpty() && !node.isPassword &&
            !node.clickable && !node.longClickable && !node.editable && !node.scrollable &&
            !node.focusable && node.actions.isEmpty() && node.targetUrl == null &&
            !node.hasSemanticState()
}
