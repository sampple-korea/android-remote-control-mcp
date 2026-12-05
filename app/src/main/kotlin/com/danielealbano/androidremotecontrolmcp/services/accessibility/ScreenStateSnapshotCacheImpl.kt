package com.danielealbano.androidremotecontrolmcp.services.accessibility

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScreenStateSnapshotCacheImpl
    @Inject
    constructor() : ScreenStateSnapshotCache {
        @Volatile
        private var snapshot: ScreenStateSnapshot? = null

        override fun store(snapshot: ScreenStateSnapshot) {
            this.snapshot = snapshot
        }

        override fun get(id: String): ScreenStateSnapshot? {
            val current = snapshot
            return if (current != null && current.id == id) current else null
        }

        private val scoped = LinkedHashMap<Pair<String, String>, ScreenStateSnapshot>(32, 0.75f, true)

        @Synchronized
        override fun storeForCaller(
            caller: String,
            id: String,
            snapshot: ScreenStateSnapshot,
        ) {
            scoped[caller to id] = snapshot
            if (scoped.size > MAX_SNAPSHOTS) scoped.remove(scoped.keys.first())
        }

        @Synchronized
        override fun getForCaller(
            caller: String,
            id: String,
        ): ScreenStateSnapshot? = scoped[caller to id]

        private companion object {
            const val MAX_SNAPSHOTS = 32
        }

        @Synchronized
        override fun clear() {
            scoped.clear()
            snapshot = null
        }
    }
