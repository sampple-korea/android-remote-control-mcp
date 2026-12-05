package com.danielealbano.androidremotecontrolmcp.services.accessibility

import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ScreenStateDiffStoreImpl
    @Inject
    constructor() : ScreenStateDiffStore {
        @Volatile
        private var baseline: ScreenStateRows? = null

        override fun replace(rows: ScreenStateRows): ScreenStateRows? =
            synchronized(this) {
                val previous = baseline
                baseline = rows
                previous
            }

        private val scoped = LinkedHashMap<Pair<String, String>, ScreenStateRows>(32, 0.75f, true)

        @Synchronized
        override fun storeForCaller(
            caller: String,
            id: String,
            rows: ScreenStateRows,
        ) {
            scoped[caller to id] = rows
            if (scoped.size > MAX_SNAPSHOTS) scoped.remove(scoped.keys.first())
        }

        @Synchronized
        override fun getForCaller(
            caller: String,
            id: String,
        ): ScreenStateRows? = scoped[caller to id]

        private companion object {
            const val MAX_SNAPSHOTS = 32
        }

        @Synchronized
        override fun clear() {
            scoped.clear()
            synchronized(this) {
                baseline = null
            }
        }
    }
