package com.exchip.offzone

import java.util.UUID

/** Uses monotonic time so changing the wall clock cannot extend a session. */
data class FocusSession(
    val packages: Set<String>,
    val startedAt: Long,
    val endsAt: Long,
    val lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
) {
    fun remaining(now: Long): Long = if (now < startedAt) 0 else (endsAt - now).coerceAtLeast(0)
    fun progress(now: Long): Float {
        val total = (endsAt - startedAt).coerceAtLeast(1L)
        val elapsed = (now - startedAt).coerceIn(0L, total)
        return elapsed.toFloat() / total.toFloat()
    }
    fun blocks(packageName: String, now: Long, protected: Set<String>): Boolean =
        remaining(now) > 0 && packageName in packages && packageName !in protected

    companion object {
        val durations = listOf(15, 25, 50, 90)
        fun start(
            packages: Set<String>,
            minutes: Int,
            now: Long,
            lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
        ): FocusSession {
            require(packages.isNotEmpty() && packages.none { it.isBlank() })
            require(minutes in durations && now >= 0 && now <= Long.MAX_VALUE - minutes * 60_000L)
            return FocusSession(packages.toSet(), now, now + minutes * 60_000L, lockMode)
        }
    }
}

enum class IntervalPreset(
    val wire: String,
    val focusMinutes: Int,
    val breakMinutes: Int,
    val defaultRounds: Int,
    val minRounds: Int = 1,
    val maxRounds: Int,
) {
    POMO_25("pomo25", focusMinutes = 25, breakMinutes = 5, defaultRounds = 4, maxRounds = 6),
    POMO_50("pomo50", focusMinutes = 50, breakMinutes = 10, defaultRounds = 2, maxRounds = 4),
    POMO_90("pomo90", focusMinutes = 90, breakMinutes = 15, defaultRounds = 2, maxRounds = 3);

    companion object {
        fun fromWire(value: String?): IntervalPreset =
            entries.firstOrNull { it.wire == value } ?: POMO_25
    }
}

enum class IntervalPhase {
    FOCUS,
    REST,
}

data class IntervalCycleState(
    val cycleId: String = UUID.randomUUID().toString(),
    val preset: IntervalPreset,
    val currentRound: Int,
    val totalRounds: Int,
    val phase: IntervalPhase,
    val phaseStartedAt: Long,
    val phaseEndsAt: Long,
    val packages: Set<String>,
    val lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
) {
    init {
        require(totalRounds in preset.minRounds..preset.maxRounds)
        require(currentRound in 1..totalRounds)
        require(packages.isNotEmpty() && packages.none { it.isBlank() })
    }

    val isBlocking: Boolean
        get() = phase == IntervalPhase.FOCUS

    fun remaining(nowElapsed: Long): Long =
        if (nowElapsed < phaseStartedAt) 0L else (phaseEndsAt - nowElapsed).coerceAtLeast(0L)

    fun progress(nowElapsed: Long): Float {
        val total = (phaseEndsAt - phaseStartedAt).coerceAtLeast(1L)
        val elapsed = (nowElapsed - phaseStartedAt).coerceIn(0L, total)
        return elapsed.toFloat() / total.toFloat()
    }

    fun toFocusSession(): FocusSession? =
        if (phase == IntervalPhase.FOCUS) {
            FocusSession(
                packages = packages,
                startedAt = phaseStartedAt,
                endsAt = phaseEndsAt,
                lockMode = lockMode,
            )
        } else {
            null
        }

    /**
     * Advances through any phases completed by [nowElapsed], returning the updated state (or null
     * when the full cycle finishes) and the 1-based round indices that completed naturally.
     */
    fun advance(nowElapsed: Long): Pair<IntervalCycleState?, List<Int>> {
        var cursor = this
        val completedRounds = mutableListOf<Int>()
        while (cursor.remaining(nowElapsed) == 0L) {
            when (cursor.phase) {
                IntervalPhase.FOCUS -> {
                    completedRounds.add(cursor.currentRound)
                    if (cursor.currentRound >= cursor.totalRounds) {
                        return null to completedRounds
                    }
                    val restStart = cursor.phaseEndsAt
                    val restEnd = restStart + cursor.preset.breakMinutes * 60_000L
                    cursor = cursor.copy(
                        phase = IntervalPhase.REST,
                        phaseStartedAt = restStart,
                        phaseEndsAt = restEnd,
                    )
                }
                IntervalPhase.REST -> {
                    val focusStart = cursor.phaseEndsAt
                    val focusEnd = focusStart + cursor.preset.focusMinutes * 60_000L
                    cursor = cursor.copy(
                        currentRound = cursor.currentRound + 1,
                        phase = IntervalPhase.FOCUS,
                        phaseStartedAt = focusStart,
                        phaseEndsAt = focusEnd,
                    )
                }
            }
        }
        return cursor to completedRounds
    }

    fun skipBreak(nowElapsed: Long): IntervalCycleState {
        check(phase == IntervalPhase.REST)
        val nextRound = (currentRound + 1).coerceAtMost(totalRounds)
        return copy(
            currentRound = nextRound,
            phase = IntervalPhase.FOCUS,
            phaseStartedAt = nowElapsed,
            phaseEndsAt = nowElapsed + preset.focusMinutes * 60_000L,
        )
    }

    companion object {
        fun start(
            preset: IntervalPreset,
            rounds: Int = preset.defaultRounds,
            packages: Set<String>,
            nowElapsed: Long,
            lockMode: FocusLockMode = FocusLockMode.DEEP_LOCK,
            cycleId: String = UUID.randomUUID().toString(),
        ): IntervalCycleState {
            require(rounds in preset.minRounds..preset.maxRounds)
            require(packages.isNotEmpty() && packages.none { it.isBlank() })
            val durationMs = preset.focusMinutes * 60_000L
            require(nowElapsed >= 0L && nowElapsed <= Long.MAX_VALUE - durationMs)
            return IntervalCycleState(
                cycleId = cycleId,
                preset = preset,
                currentRound = 1,
                totalRounds = rounds,
                phase = IntervalPhase.FOCUS,
                phaseStartedAt = nowElapsed,
                phaseEndsAt = nowElapsed + durationMs,
                packages = packages.toSet(),
                lockMode = lockMode,
            )
        }
    }
}
