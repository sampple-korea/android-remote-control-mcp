package com.danielealbano.androidremotecontrolmcp.privacy

import com.danielealbano.androidremotecontrolmcp.data.model.PrivacyModeConfig
import com.danielealbano.androidremotecontrolmcp.privacy.ner.NerEngine
import com.danielealbano.androidremotecontrolmcp.privacy.ner.NerSegment
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityNodeData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.BoundsData
import com.danielealbano.androidremotecontrolmcp.services.accessibility.MultiWindowResult
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure detection + rendering core: structural/deterministic detection plus (when the config requires
 * it) one batched model pass, category filter BEFORE merge, rendering via [Redactor], and the
 * accessibility-tree walk. Contains NO enable/readiness gating and NO MCP error mapping —
 * [PrivacyPipelineImpl] gates and maps
 * [com.danielealbano.androidremotecontrolmcp.privacy.ner.PrivacyModelException]; the effectiveness
 * benchmark drives this class directly so published numbers measure the production code path.
 */
@Singleton
class RedactionEngine
    @Inject
    constructor(
        private val deterministicEngine: DeterministicEngine,
        private val nerEngine: NerEngine,
        private val contextExtractor: ContextExtractor,
        private val redactor: Redactor,
    ) {
        /** Merged, category-filtered detections per item. Model errors propagate as PrivacyModelException. */
        suspend fun detect(
            items: List<TextItem>,
            config: PrivacyModeConfig,
        ): List<List<PiiDetection>> {
            val deterministic = items.map { deterministicEngine.detectAll(it.text, it.context) }
            val modelByIndex = if (config.modelRequired()) runModel(items) else emptyMap()
            return items.mapIndexed { index, _ ->
                // Filter by enabled category BEFORE merging so a disabled category can never suppress an
                // overlapping still-enabled detection (which would then leave that span redacted by nobody).
                val enabled =
                    (deterministic[index] + modelByIndex[index].orEmpty())
                        .filter { config.isCategoryEnabled(it.category) }
                DeterministicEngine.mergeOverlaps(enabled)
            }
        }

        suspend fun redactTexts(
            items: List<TextItem>,
            config: PrivacyModeConfig,
        ): List<String> {
            val detections = detect(items, config)
            return items.mapIndexed { index, item -> redactor.apply(item.text, detections[index], config) }
        }

        private suspend fun runModel(items: List<TextItem>): Map<Int, List<PiiDetection>> {
            val segments =
                items.mapIndexedNotNull { index, item ->
                    if (item.text.isBlank()) {
                        null
                    } else {
                        NerSegment(index.toString(), item.context.contextText(), item.text)
                    }
                }
            if (segments.isEmpty()) return emptyMap()
            val results = nerEngine.detect(segments)
            return segments.associate { it.key.toInt() to results[it.key].orEmpty() }
        }

        suspend fun redactTree(
            result: MultiWindowResult,
            config: PrivacyModeConfig,
        ): ProcessedTree {
            val items = mutableListOf<TextItem>()
            for (window in result.windows) {
                val nearestLabels = contextExtractor.computeNearestLabels(window.tree)
                collectFields(window.tree, nearestLabels, items)
            }
            val byNode = redactTexts(items, config).iterator()
            val flaggedBounds = mutableListOf<BoundsData>()
            val newWindows = result.windows.map { it.copy(tree = rebuild(it.tree, byNode, flaggedBounds)) }
            return ProcessedTree(result.copy(windows = newWindows), flaggedBounds)
        }

        private fun collectFields(
            node: AccessibilityNodeData,
            nearestLabels: Map<String, String>,
            items: MutableList<TextItem>,
        ) {
            val context = contextExtractor.extract(node, nearestLabels[node.id])
            node.redactableFields().filterNotNull().filter { it.isNotBlank() }.forEach {
                items += TextItem(it, context)
            }
            node.actions.forEach { items += TextItem(it, context) }
            node.children.forEach { collectFields(it, nearestLabels, items) }
        }

        private fun rebuild(
            node: AccessibilityNodeData,
            redacted: Iterator<String>,
            flaggedBounds: MutableList<BoundsData>,
        ): AccessibilityNodeData {
            // Consume by traversal position, never by ID: distinct nodes can share an ID.
            val fields =
                node.redactableFields().map { value ->
                    if (value.isNullOrBlank()) value else redacted.next()
                }
            val actions = node.actions.map { redacted.next() }
            if (fields != node.redactableFields() || actions != node.actions) flaggedBounds += node.bounds
            return node.copy(
                text = fields[0],
                contentDescription = fields[1],
                hintText = fields[2],
                stateDescription = fields[3],
                errorText = fields[4],
                actions = actions,
                children = node.children.map { rebuild(it, redacted, flaggedBounds) },
            )
        }

        private fun AccessibilityNodeData.redactableFields(): List<String?> =
            listOf(text, contentDescription, hintText, stateDescription, errorText)
    }
