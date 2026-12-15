package com.typewritermc.engine.paper.utils

import com.typewritermc.engine.paper.plugin
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.entity.Entity
import kotlin.coroutines.CoroutineContext

private class SchedulerDispatcher(
    private val ownsThread: () -> Boolean,
    private val schedule: (Runnable, Runnable) -> Boolean,
) : CoroutineDispatcher() {
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = !ownsThread()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        // Schedulers reject tasks once the plugin is disabled, so shutdown cleanup (item restores) runs inline.
        if (!plugin.isEnabled) return block.run()
        val rejected = Runnable {
            context.cancel()
            Dispatchers.Default.dispatch(context, block)
        }
        if (!schedule(block, rejected)) rejected.run()
    }
}

private val globalDispatcher = SchedulerDispatcher(Bukkit::isGlobalTickThread) { task, _ ->
    Bukkit.getGlobalRegionScheduler().execute(plugin, task)
    true
}

/** Runs server-wide operations such as console commands and command registration. */
val Dispatchers.Global: CoroutineDispatcher get() = globalDispatcher

/** Use [Global] for server-wide work or an entity or region dispatcher for game state. */
@Deprecated(
    message = "Choose Dispatchers.Global, Dispatchers.entity(entity), or Dispatchers.region(location)",
    replaceWith = ReplaceWith("Dispatchers.Global"),
    level = DeprecationLevel.ERROR,
)
val Dispatchers.Sync: CoroutineDispatcher get() = globalDispatcher

private val asyncDispatcher = SchedulerDispatcher({ false }) { task, _ ->
    Bukkit.getAsyncScheduler().runNow(plugin) { task.run() }
    true
}

/** Runs work that does not access region-owned game state. */
val Dispatchers.TickedAsync: CoroutineDispatcher get() = asyncDispatcher

/** Follows the entity if it moves to a different region and cancels work when it retires. */
fun Dispatchers.entity(entity: Entity): CoroutineDispatcher =
    SchedulerDispatcher({ Bukkit.isOwnedByCurrentRegion(entity) }) { task, retired ->
        entity.scheduler.execute(plugin, task, retired, 1)
    }

/** Runs block and chunk access in the region that owns the location. */
fun Dispatchers.region(location: Location): CoroutineDispatcher {
    val world = requireNotNull(location.world)
    val chunkX = location.blockX shr 4
    val chunkZ = location.blockZ shr 4
    return SchedulerDispatcher({ Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ) }) { task, _ ->
        Bukkit.getRegionScheduler().execute(plugin, world, chunkX, chunkZ, task)
        true
    }
}

/**
 * Runs immediately on the entity's owner, or schedules work if called from another thread.
 * Once the plugin is disabled the schedulers reject tasks, so shutdown cleanup runs inline like [Dispatchers.entity].
 */
fun Entity.onEntity(block: () -> Unit) {
    if (!plugin.isEnabled || Bukkit.isOwnedByCurrentRegion(this)) block()
    else scheduler.execute(plugin, block, null, 1)
}

/** Clears the caller's ownership assumptions before handling an asynchronous event. */
fun runAsync(block: () -> Unit) {
    Bukkit.getAsyncScheduler().runNow(plugin) { block() }
}
