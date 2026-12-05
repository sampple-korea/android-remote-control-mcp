package com.danielealbano.androidremotecontrolmcp.services.accessibility

import com.danielealbano.androidremotecontrolmcp.privacy.SCREEN_POLICY_OFF
import javax.inject.Inject
import javax.inject.Singleton

internal data class IndexedNode(
    val nodeId: String,
    val windowId: Int,
    val bounds: BoundsData,
)

internal data class IndexedSnapshot(
    val snapId: String,
    val uiStructureVersion: Long,
    val screenInfo: ScreenInfo,
    val packageName: String?,
    val activityName: String?,
    val entries: Map<Int, IndexedNode>,
    val policySignature: String = SCREEN_POLICY_OFF,
) {
    val byNodeId: Map<String, Int> = entries.entries.associate { (index, node) -> node.nodeId to index }
}

/** A numeric target is meaningful only with its explicit snapshot and caller credential scope. */
@Singleton
class ScreenStateIndexStore
    @Inject
    constructor() {
        private data class StoredSnapshot(
            val snapshot: IndexedSnapshot,
            val order: Long,
        )

        private val snapshots = LinkedHashMap<Pair<String, String>, StoredSnapshot>(MAX_SNAPSHOTS, LOAD_FACTOR, true)

        private var sequence = 0L

        @Synchronized
        internal fun store(
            callerId: String,
            snapshot: IndexedSnapshot,
        ) {
            snapshots[callerId to snapshot.snapId] = StoredSnapshot(snapshot, ++sequence)
            if (snapshots.size > MAX_SNAPSHOTS) snapshots.remove(snapshots.keys.first())
        }

        @Synchronized
        internal fun get(
            callerId: String,
            snapId: String,
        ): IndexedSnapshot? = snapshots[callerId to snapId]?.snapshot

        @Synchronized
        internal fun latestMatching(
            callerId: String,
            matches: (IndexedSnapshot) -> Boolean,
        ): IndexedSnapshot? =
            snapshots.entries
                .asSequence()
                .filter { (key, snapshot) -> key.first == callerId && matches(snapshot.snapshot) }
                .map { it.value }
                .maxByOrNull { it.order }
                ?.snapshot

        @Synchronized
        fun clear() {
            snapshots.clear()
        }

        private companion object {
            const val MAX_SNAPSHOTS = 32
            const val LOAD_FACTOR = 0.75f
        }
    }
