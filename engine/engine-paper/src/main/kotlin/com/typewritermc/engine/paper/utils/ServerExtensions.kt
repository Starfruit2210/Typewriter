package com.typewritermc.engine.paper.utils

import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.manager.server.ServerVersion
import org.bukkit.Bukkit

private const val DEFAULT_TICK_MS = 50L

/**
 * Milliseconds per server tick. Folia and its forks (e.g. Canvas) reject tick-manager access off the global
 * region thread, so they assume the default 20 TPS.
 */
val TICK_MS: Long
    get() {
        if (isFolia) return DEFAULT_TICK_MS
        val tickRate = try {
            Bukkit.getServer().serverTickManager.tickRate
        } catch (e: UnsupportedOperationException) {
            return DEFAULT_TICK_MS
        }
        return tickRateToMs(tickRate)
    }

internal fun tickRateToMs(tickRate: Float): Long =
    if (tickRate > 0f) (1000 / tickRate).toLong().coerceAtLeast(1) else DEFAULT_TICK_MS

// This is the most magic value I have ever seen.
internal const val AVERAGE_SCHEDULING_DELAY_MS = 5L

val server get() = Bukkit.getServer()

val serverVersion: ServerVersion get() = PacketEvents.getAPI().serverManager.version