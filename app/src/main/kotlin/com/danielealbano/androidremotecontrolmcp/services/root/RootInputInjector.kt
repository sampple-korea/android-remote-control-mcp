package com.danielealbano.androidremotecontrolmcp.services.root

import javax.inject.Inject
import javax.inject.Singleton

/** Optional input backend for devices whose owner has granted this app root in the root manager. */
@Singleton
class RootInputInjector
    @Inject
    constructor(
        private val session: PersistentRootSession,
    ) {
        fun setEnabled(enabled: Boolean) = session.setEnabled(enabled)

        internal fun isEnabled(): Boolean = session.isEnabled()

        internal fun isActive(): Boolean = session.isActive()

        internal suspend fun tap(
            x: Float,
            y: Float,
        ): Result<Unit>? =
            if (validCoordinate(x) && validCoordinate(y)) {
                execute(RootInputCommand.Tap(x.toInt(), y.toInt()))
            } else {
                Result.failure(IllegalArgumentException("Root tap coordinates must be finite and non-negative"))
            }

        internal suspend fun swipe(
            from: InputPoint,
            to: InputPoint,
            duration: Long,
        ): Result<Unit>? =
            if (from.isNonNegative && to.isNonNegative && duration > 0L) {
                execute(RootInputCommand.Swipe(from, to, duration))
            } else {
                Result.failure(IllegalArgumentException("Root swipe needs non-negative points and a positive duration"))
            }

        private fun validCoordinate(value: Float): Boolean = value.isFinite() && value >= 0f

        internal suspend fun key(keyCode: Int): Result<Unit>? = execute(RootInputCommand.Key(keyCode))

        private suspend fun execute(command: RootInputCommand): Result<Unit>? =
            when (session.execute(command)) {
                RootInputOutcome.UNAVAILABLE -> {
                    null
                }

                RootInputOutcome.DELIVERED -> {
                    Result.success(Unit)
                }

                RootInputOutcome.UNKNOWN -> {
                    Result.failure(IllegalStateException("Root input outcome unknown; read screen"))
                }
            }
    }

internal data class InputPoint(
    val x: Int,
    val y: Int,
) {
    val isNonNegative: Boolean get() = x >= 0 && y >= 0
}

internal sealed interface RootInputCommand {
    val shellLine: String
    val timeoutMs: Long
        get() = BASE_TIMEOUT_MS

    data class Tap(
        val x: Int,
        val y: Int,
    ) : RootInputCommand {
        override val shellLine: String = "cmd input tap $x $y"
    }

    data class Swipe(
        val from: InputPoint,
        val to: InputPoint,
        val duration: Long,
    ) : RootInputCommand {
        override val shellLine: String = "cmd input swipe ${from.x} ${from.y} ${to.x} ${to.y} $duration"
        override val timeoutMs: Long = BASE_TIMEOUT_MS + duration
    }

    data class Key(
        val code: Int,
    ) : RootInputCommand {
        override val shellLine: String = "cmd input keyevent $code"
    }

    companion object {
        private const val BASE_TIMEOUT_MS = 3_000L
    }
}
