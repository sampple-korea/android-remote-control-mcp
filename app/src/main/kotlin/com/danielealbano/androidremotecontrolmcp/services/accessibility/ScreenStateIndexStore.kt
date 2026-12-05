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
        private val snapshots = LinkedHashMap<Pair<String, String>, IndexedSnapshot>(MAX_SNAPSHOTS, LOAD_FACTOR, true)

        @Synchronized
        internal fun store(
            callerId: String,
            snapshot: IndexedSnapshot,
        ) {
            snapshots[callerId to snapshot.snapId] = snapshot
            if (snapshots.size > MAX_SNAPSHOTS) snapshots.remove(snapshots.keys.first())
        }

        @Synchronized
        internal fun get(
            callerId: String,
            snapId: String,
        ): IndexedSnapshot? = snapshots[callerId to snapId]

        @Synchronized
        fun clear() {
            snapshots.clear()
        }

        private companion object {
            const val MAX_SNAPSHOTS = 32
            const val LOAD_FACTOR = 0.75f
        }
    }
