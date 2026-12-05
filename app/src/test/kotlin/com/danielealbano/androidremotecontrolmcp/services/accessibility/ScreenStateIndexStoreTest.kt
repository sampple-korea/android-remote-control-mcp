package com.danielealbano.androidremotecontrolmcp.services.accessibility

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ScreenStateIndexStoreTest {
    @Test
    fun `snapshot lookup requires both caller and exact token`() {
        val store = ScreenStateIndexStore()
        val snapshot = snapshot("first")
        store.store("credential-a", snapshot)

        assertEquals(snapshot, store.get("credential-a", "first"))
        assertNull(store.get("credential-b", "first"))
        assertNull(store.get("credential-a", "other"))
        assertEquals(1, snapshot.byNodeId["node_button"])
    }

    @Test
    fun `baseline follows capture order and stays caller scoped`() {
        val store = ScreenStateIndexStore()
        store.store("a", snapshot("older"))
        store.store("a", snapshot("newer"))
        store.store("b", snapshot("unrelated"))
        store.get("a", "older")
        assertEquals("newer", store.latestMatching("a") { true }?.snapId)
        assertEquals("older", store.latestMatching("a") { it.snapId != "newer" }?.snapId)
        assertNull(store.latestMatching("c") { true })
    }

    @Test
    fun `evicts least recently used snapshot and clears on teardown`() {
        val store = ScreenStateIndexStore()
        repeat(32) { store.store("credential", snapshot("$it")) }
        store.get("credential", "0")
        store.store("credential", snapshot("last"))

        assertNull(store.get("credential", "1"))
        assertEquals("0", store.get("credential", "0")?.snapId)
        store.clear()
        assertNull(store.get("credential", "last"))
    }

    private fun snapshot(id: String): IndexedSnapshot =
        IndexedSnapshot(
            snapId = id,
            uiStructureVersion = 1L,
            screenInfo = ScreenInfo(700, 1280, 320, ScreenInfo.ORIENTATION_PORTRAIT),
            packageName = "example.app",
            activityName = "MainActivity",
            entries = mapOf(1 to IndexedNode("node_button", 1, BoundsData(0, 0, 50, 60))),
        )
}
