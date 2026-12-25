package dev.droidive.core.domain

import java.time.Instant

fun interface WallClock {
    fun nowUtc(): Instant
}

fun interface MonotonicClock {
    fun elapsedMs(): Long
}

class SystemWallClock : WallClock {
    override fun nowUtc(): Instant = Instant.now()
}

class SystemMonotonicClock : MonotonicClock {
    override fun elapsedMs(): Long = System.nanoTime() / 1_000_000L
}

fun interface IdGenerator {
    fun next(prefix: String): String
}

class SequentialIdGenerator(private var counter: Long = 0) : IdGenerator {
    override fun next(prefix: String): String {
        counter += 1
        return "$prefix-$counter"
    }
}
