package com.exchip.offzone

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
