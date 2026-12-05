package com.danielealbano.androidremotecontrolmcp.services.screencapture

import com.danielealbano.androidremotecontrolmcp.privacy.SCREEN_POLICY_OFF
import javax.inject.Inject
import javax.inject.Singleton

/** Holds only digests of delivered images; no bitmap, raw pixels, or credentials are retained. */
@Singleton
class ScreenshotFrameHashStore
    @Inject
    constructor() {
        private data class Key(
            val callerId: String,
            val snapshot: String,
        )

        private data class Entry(
            val fingerprint: String,
            val policySignature: String,
        )

        private val hashes = LinkedHashMap<Key, Entry>(MAX_SNAPSHOTS, LOAD_FACTOR, true)

        @Synchronized
        fun get(
            callerId: String,
            snapshot: String,
            policySignature: String = SCREEN_POLICY_OFF,
        ): String? = hashes[Key(callerId, snapshot)]?.takeIf { it.policySignature == policySignature }?.fingerprint

        @Synchronized
        fun store(
            callerId: String,
            snapshot: String,
            fingerprint: String,
            policySignature: String = SCREEN_POLICY_OFF,
        ) {
            hashes[Key(callerId, snapshot)] = Entry(fingerprint, policySignature)
            if (hashes.size > MAX_SNAPSHOTS) hashes.remove(hashes.keys.first())
        }

        @Synchronized
        fun clear() {
            hashes.clear()
        }

        private companion object {
            const val MAX_SNAPSHOTS = 32
            const val LOAD_FACTOR = 0.75f
        }
    }
