package com.danielealbano.androidremotecontrolmcp.services.root

import android.os.SystemClock
import com.danielealbano.androidremotecontrolmcp.services.shell.SuProbeResult
import com.danielealbano.androidremotecontrolmcp.services.shell.SuShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One serialized, service-owned process. Accepts only commands assembled from typed input operations. */
@Singleton
class PersistentRootSession
    @Inject
    constructor(
        private val su: SuShell,
    ) {
        private val commands = Mutex()
        private val lifecycle = Any()
        private var channel: InputChannel? = null
        private var enabled = false
        private var generation = 0L
        private var probe: Pair<Boolean, Long>? = null

        fun setEnabled(value: Boolean) =
            synchronized(lifecycle) {
                if (enabled != value) {
                    enabled = value
                    invalidateChannel()
                }
            }

        internal fun isEnabled(): Boolean = synchronized(lifecycle) { enabled }

        internal fun isActive(): Boolean =
            synchronized(lifecycle) {
                val grant = probe
                enabled && grant?.first == true && SystemClock.elapsedRealtime() < grant.second
            }

        internal suspend fun execute(command: RootInputCommand): RootInputOutcome =
            commands.withLock {
                val epoch =
                    synchronized(lifecycle) { if (enabled) generation else null }
                        ?: return@withLock RootInputOutcome.UNAVAILABLE
                val open = openChannel(epoch) ?: return@withLock RootInputOutcome.UNAVAILABLE
                dispatch(open, command)
            }

        private suspend fun openChannel(epoch: Long): InputChannel? {
            val previous = synchronized(lifecycle) { probe }
            val granted =
                if (previous != null && SystemClock.elapsedRealtime() < previous.second) {
                    previous.first
                } else {
                    val allowed = su.probe() is SuProbeResult.Works
                    val ttl = if (allowed) POSITIVE_TTL_MS else NEGATIVE_TTL_MS
                    synchronized(lifecycle) {
                        if (enabled && epoch == generation) {
                            probe = allowed to (SystemClock.elapsedRealtime() + ttl)
                        }
                    }
                    allowed
                }
            if (!granted) {
                synchronized(lifecycle) {
                    if (epoch == generation) {
                        channel?.close()
                        channel = null
                    }
                }
                return null
            }
            return withContext(Dispatchers.IO) {
                synchronized(lifecycle) {
                    if (!enabled || generation != epoch) null else channel ?: startChannel()
                }
            }
        }

        private fun startChannel(): InputChannel? {
            val path = su.locate() ?: return null
            return try {
                InputChannel(ProcessBuilder(path).redirectErrorStream(true).start()).also { channel = it }
            } catch (_: IOException) {
                null
            }
        }

        private suspend fun dispatch(
            open: InputChannel,
            command: RootInputCommand,
        ): RootInputOutcome =
            coroutineScope {
                val pending = async(Dispatchers.IO) { open.send(command) }
                var success = false
                try {
                    success = withTimeoutOrNull(command.timeoutMs) { pending.await() } == true
                    if (success) RootInputOutcome.DELIVERED else RootInputOutcome.UNKNOWN
                } finally {
                    if (!success) {
                        synchronized(lifecycle) {
                            if (channel === open) invalidateChannel()
                        }
                    }
                }
            }

        private fun invalidateChannel() {
            generation++
            channel?.close()
            channel = null
            probe = null
        }

        private companion object {
            const val POSITIVE_TTL_MS = 60_000L
            const val NEGATIVE_TTL_MS = 5_000L
        }
    }

internal enum class RootInputOutcome { UNAVAILABLE, DELIVERED, UNKNOWN }

private class InputChannel(
    private val process: Process,
) {
    private val input = process.outputStream.bufferedWriter()
    private val output = process.inputStream.bufferedReader()
    private var sequence = 0L

    fun send(command: RootInputCommand): Boolean =
        try {
            val marker = "MCP_INPUT_${++sequence}:"
            input.write("${command.shellLine} >/dev/null 2>&1; printf '$marker%s\\n' \"\$?\"\n")
            input.flush()
            readStatus(marker)
        } catch (_: IOException) {
            false
        }

    private fun readStatus(marker: String): Boolean {
        for (attempt in 0 until MAX_RESPONSE_LINES) {
            val line = output.readLine() ?: break
            if (line.startsWith(marker)) return line == "${marker}0"
        }
        return false
    }

    fun close() {
        process.destroyForcibly()
    }

    private companion object {
        const val MAX_RESPONSE_LINES = 16
    }
}
