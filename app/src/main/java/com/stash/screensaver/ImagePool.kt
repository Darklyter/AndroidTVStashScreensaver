package com.stash.screensaver

import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Endless image source shared by every slot. Hands out a shuffled queue so each batch is fully
 * seen before repeating, refills silently in the background before running dry, and tracks which
 * images are currently on screen so the same picture is never shown in two places at once.
 *
 * Threading: [getNext] and [release] are called from the UI thread; refills complete on an IO
 * thread. All mutable state is guarded by [lock].
 */
class ImagePool(
    lowWaterMark: Int,
    private val scope: CoroutineScope,
    private val fetchBatch: suspend () -> List<ImageData>
) {
    private val lock = Any()
    private val lowWater = lowWaterMark.coerceAtLeast(1)

    private var master: List<ImageData> = emptyList()
    private var queue: MutableList<ImageData> = mutableListOf()
    private var pending: List<ImageData> = emptyList()
    private val onScreen = HashSet<String>()
    private var refilling = false
    private var lastRefillFailure = -1L

    /** Fetches the first batch. Returns false if the server yielded nothing. */
    suspend fun initialize(): Boolean {
        val batch = fetchBatch()
        synchronized(lock) {
            master = batch
            queue = batch.shuffled().toMutableList()
        }
        return batch.isNotEmpty()
    }

    /**
     * Returns the next image that is not already on screen, or null if the pool is empty. The
     * caller owns the returned image until it passes the id back to [release].
     */
    fun getNext(): ImageData? {
        synchronized(lock) {
            // The guard bounds the scan so a small, fully-displayed pool cannot spin forever.
            val guard = master.size + queue.size + pending.size + 16
            for (i in 0 until guard) {
                if (queue.isEmpty()) {
                    if (pending.isNotEmpty()) {
                        master = pending
                        pending = emptyList()
                    }
                    if (master.isEmpty()) return null
                    queue = master.shuffled().toMutableList()
                }

                val candidate = queue.removeAt(0)
                maybeRefill()

                if (onScreen.add(candidate.id)) return candidate
                // Otherwise it is already showing somewhere — skip it and try the next.
            }
            return null
        }
    }

    /** Marks an image as no longer displayed, freeing it to be shown again. */
    fun release(id: String) {
        synchronized(lock) { onScreen.remove(id) }
    }

    // Must be called while holding lock.
    private fun maybeRefill() {
        if (refilling || pending.isNotEmpty()) return
        if (queue.size >= lowWater) return
        // Back off after a failed refill so a server that is down is not hammered on every call.
        if (lastRefillFailure >= 0 &&
            SystemClock.elapsedRealtime() - lastRefillFailure < REFILL_BACKOFF_MS
        ) return

        refilling = true
        scope.launch(Dispatchers.IO) {
            try {
                val batch = fetchBatch()
                synchronized(lock) {
                    if (batch.isNotEmpty()) {
                        pending = batch
                        lastRefillFailure = -1L
                    } else {
                        lastRefillFailure = SystemClock.elapsedRealtime()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Pool refill failed: ${e.message}")
                synchronized(lock) { lastRefillFailure = SystemClock.elapsedRealtime() }
            } finally {
                synchronized(lock) { refilling = false }
            }
        }
    }

    companion object {
        private const val TAG = "StashScreensaver"
        private const val REFILL_BACKOFF_MS = 30_000L
    }
}
