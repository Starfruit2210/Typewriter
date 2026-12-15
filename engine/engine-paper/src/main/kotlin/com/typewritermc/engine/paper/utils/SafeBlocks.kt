package com.typewritermc.engine.paper.utils

import com.typewritermc.engine.paper.plugin
import org.bukkit.Bukkit
import org.bukkit.ChunkSnapshot
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.data.BlockData
import org.bukkit.util.VoxelShape
import java.util.*
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Use to skip work that is only safe on Paper's single main thread. */
val isFolia: Boolean = runCatching { Class.forName("io.papermc.paper.threadedregions.RegionizedServer") }.isSuccess

/**
 * A block that is safe to use from any thread.
 *
 * Reads go to the live [Block] when the current thread may touch it, and otherwise to snapshotted [BlockData].
 */
class BlockView private constructor(
    val world: World,
    val x: Int,
    val y: Int,
    val z: Int,
    private val live: Block?,
    private val snapshot: BlockData?,
) {
    internal constructor(live: Block) : this(live.world, live.x, live.y, live.z, live, null)
    internal constructor(world: World, x: Int, y: Int, z: Int, snapshot: BlockData) :
            this(world, x, y, z, null, snapshot)

    val blockData: BlockData get() = live?.blockData ?: snapshot!!
    val type: Material get() = live?.type ?: snapshot!!.material
    val isSolid: Boolean get() = live?.isSolid ?: type.isSolid
    val isLiquid: Boolean get() = live?.isLiquid ?: (type == Material.WATER || type == Material.LAVA)
    val isPassable: Boolean get() = live?.isPassable ?: collisionShape.boundingBoxes.isEmpty()
    val location: Location get() = Location(world, x.toDouble(), y.toDouble(), z.toDouble())

    val collisionShape: VoxelShape by lazy(LazyThreadSafetyMode.NONE) {
        live?.collisionShape ?: snapshotShape(snapshot!!)
    }

    // shortcut: shapes that read a block entity (shulker box, moving piston) become a full or empty block off-region.
    private fun snapshotShape(data: BlockData): VoxelShape =
        runCatching { data.getCollisionShape(location) }.getOrElse {
            (if (data.material.isSolid) FULL_BLOCK else AIR).getCollisionShape(location)
        }

    fun getRelative(dx: Int, dy: Int, dz: Int): BlockView = world.safeBlockAt(x + dx, y + dy, z + dz)
}

private val AIR: BlockData by lazy { Material.AIR.createBlockData() }
private val FULL_BLOCK: BlockData by lazy { Material.STONE.createBlockData() }

/**
 * Reads a block from any thread.
 *
 * Paper, and the thread that owns the chunk on Folia, read the world directly. Other Folia threads read a
 * chunk snapshot taken on the owning region, because touching the world there throws.
 */
fun World.safeBlockAt(x: Int, y: Int, z: Int): BlockView {
    if (!isFolia || Bukkit.isOwnedByCurrentRegion(this, x shr 4, z shr 4)) {
        return BlockView(getBlockAt(x, y, z))
    }
    val data = if (y < minHeight || y >= maxHeight) AIR
    // Unknown counts as solid so walkers stop instead of falling through the floor.
    else ChunkSnapshots.get(this, x shr 4, z shr 4)?.getBlockData(x and 15, y, z and 15) ?: FULL_BLOCK
    return BlockView(this, x, y, z, data)
}

val Location.safeBlock: BlockView
    get() = requireNotNull(world) { "Location has no world" }.safeBlockAt(blockX, blockY, blockZ)

/** Chunk snapshots shared by every off-region reader, so walkers and the pathfinder don't hop per block. */
private object ChunkSnapshots {
    private val REFRESH_NANOS = TimeUnit.SECONDS.toNanos(1)
    private val EXPIRE_NANOS = TimeUnit.SECONDS.toNanos(10)
    private val WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(250)
    private const val CLEANUP_SIZE = 256

    private data class Key(val world: UUID, val chunkX: Int, val chunkZ: Int)

    private class Entry(val snapshot: CompletableFuture<ChunkSnapshot?>, val created: Long, val previous: ChunkSnapshot?) {
        fun current(): ChunkSnapshot? = if (snapshot.isDone) snapshot.getNow(null) else previous
    }

    private val entries = ConcurrentHashMap<Key, Entry>()

    fun get(world: World, chunkX: Int, chunkZ: Int): ChunkSnapshot? {
        val key = Key(world.uid, chunkX, chunkZ)
        val now = System.nanoTime()
        var entry = entries[key]
        // Refreshing also replaces a fetch that never finished, so a dropped region task cannot stick.
        if (entry == null || now - entry.created > REFRESH_NANOS) {
            entry = entries.compute(key) { _, old ->
                if (old != null && now - old.created <= REFRESH_NANOS) old
                else Entry(fetch(world, chunkX, chunkZ), now, old?.current())
            }!!
            if (entries.size > CLEANUP_SIZE) entries.values.removeIf { now - it.created > EXPIRE_NANOS }
        }

        entry.current()?.let { return it }
        // A tick thread never waits on another region: that is how two regions deadlock.
        if (entry.snapshot.isDone || Bukkit.isPrimaryThread() || Bukkit.isGlobalTickThread()) return null
        val wait = WAIT_NANOS - (now - entry.created)
        if (wait <= 0) return null
        return runCatching { entry.snapshot.get(wait, TimeUnit.NANOSECONDS) }.getOrNull()
    }

    private fun fetch(world: World, chunkX: Int, chunkZ: Int): CompletableFuture<ChunkSnapshot?> {
        val future = CompletableFuture<ChunkSnapshot?>()
        try {
            // Never load chunks just to read them.
            if (!world.isChunkLoaded(chunkX, chunkZ)) return future.apply { complete(null) }
            Bukkit.getRegionScheduler().execute(plugin, world, chunkX, chunkZ) {
                future.complete(runCatching {
                    if (world.isChunkLoaded(chunkX, chunkZ)) {
                        world.getChunkAt(chunkX, chunkZ).getChunkSnapshot(false, false, false, false)
                    } else null
                }.getOrNull())
            }
        } catch (e: Exception) {
            future.complete(null)
        }
        return future
    }
}
