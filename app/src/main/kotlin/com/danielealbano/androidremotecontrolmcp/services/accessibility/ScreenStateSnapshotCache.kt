package com.danielealbano.androidremotecontrolmcp.services.accessibility

import com.danielealbano.androidremotecontrolmcp.privacy.SCREEN_POLICY_OFF

/**
 * Immutable snapshot of a captured screen state, retained for cursor-based pagination of
 * get_screen_state. Holds only serializable data (no live AccessibilityNodeInfo references),
 * so it is safe to retain across calls.
 *
 * @property id Opaque capture identifier.
 * @property result Parsed multi-window accessibility data captured at snapshot time.
 * @property screenInfo Screen dimensions/orientation captured at snapshot time.
 * @property totalKeptNodes Total number of kept TSV nodes across all windows.
 * @property totalPages Number of pages (ceil(totalKeptNodes / PAGE_SIZE)).
 * @property options Output options of the capture, applied to every page of it.
 */
data class ScreenStateSnapshot(
    val id: String,
    val result: MultiWindowResult,
    val screenInfo: ScreenInfo,
    val totalKeptNodes: Int,
    val totalPages: Int,
    val options: ScreenStateFormatOptions = ScreenStateFormatOptions(),
    val indices: Map<String, Int> = emptyMap(),
    val policySignature: String = SCREEN_POLICY_OFF,
)

/**
 * Single-slot, thread-safe cache holding the most recent paginated screen-state snapshot.
 *
 * A new [store] replaces any previous snapshot. [get] returns the snapshot ONLY when its [id]
 * matches the currently stored snapshot; otherwise null (stale/replaced cursor). There is NO
 * change detection: a snapshot is invalidated only by a replacing [store] or by [clear].
 */
interface ScreenStateSnapshotCache {
    fun store(snapshot: ScreenStateSnapshot)

    fun get(id: String): ScreenStateSnapshot?

    fun storeForCaller(
        caller: String,
        id: String,
        snapshot: ScreenStateSnapshot,
    )

    fun getForCaller(
        caller: String,
        id: String,
    ): ScreenStateSnapshot?

    fun clear()
}
