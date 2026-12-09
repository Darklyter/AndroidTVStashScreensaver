package com.stash.screensaver

import android.graphics.Rect
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** A computed slot placement: where to put the image and how far to tilt it. */
data class Placement(val index: Int, val rect: Rect, val rotationDegrees: Float)

/** An image chosen for a slot during the initial plan, with its placement. */
data class PlannedImage(val placement: Placement, val image: ImageData)

/**
 * Scatter layout for one screen. Holds the current rectangle of every slot so repositions can
 * steer around their neighbours.
 *
 * Two initial-plan modes:
 *  - [planFixed] keeps a user-chosen number of images and searches for a strictly
 *    non-overlapping arrangement, backing the coverage off until one is found.
 *  - [planToFill] packs images at a baseline size until the screen reaches the target coverage,
 *    so the image count is emergent and adapts to each picture's aspect and the screen's shape.
 *
 * In both modes the per-image size is the baseline jittered by the configured scale variance.
 */
class LayoutPlanner(
    scaleVariancePercent: Int,
    targetCoveragePercent: Int,
    private val random: Random = Random.Default
) {
    private val scaleVariance = (scaleVariancePercent / 100.0).coerceIn(0.0, 0.9)
    private val targetCoverage = (targetCoveragePercent / 100.0).coerceIn(0.1, 0.95)

    /** On-screen area of one image as a fraction of the screen; set per plan mode. */
    private var baselineAreaFraction = FILL_BASELINE_AREA_FRACTION

    private val rects = HashMap<Int, Rect>()

    fun current(index: Int): Rect? = rects[index]

    /**
     * Places exactly [count] images (or as many as the pool yields) without overlap, retrying at
     * progressively lower coverage until an arrangement fits. If even the lowest coverage cannot
     * be packed cleanly, falls back to a least-overlap arrangement so the screen is never empty.
     */
    fun planFixed(
        screenW: Int,
        screenH: Int,
        count: Int,
        nextImage: () -> ImageData?
    ): List<PlannedImage> {
        rects.clear()
        if (screenW <= 0 || screenH <= 0 || count <= 0) return emptyList()

        val images = ArrayList<ImageData>(count)
        for (i in 0 until count) {
            images.add(nextImage() ?: break)
        }
        if (images.isEmpty()) return emptyList()

        val screenArea = screenW.toLong() * screenH
        val buffer = (screenW * SEPARATION_BUFFER_FRACTION).toInt()
        var coverage = targetCoverage
        var placed: HashMap<Int, Rect>? = null

        while (coverage > MIN_COVERAGE) {
            baselineAreaFraction = coverage / images.size
            val attempt = HashMap<Int, Rect>()
            var allPlaced = true

            for (i in images.indices) {
                val (w, h) = sizeFor(images[i], screenArea, screenW, screenH)
                var slotPlaced = false
                for (tries in 0 until INITIAL_PLACEMENT_ATTEMPTS) {
                    val candidate = randomRect(w, h, screenW, screenH)
                    val padded = Rect(
                        candidate.left - buffer, candidate.top - buffer,
                        candidate.right + buffer, candidate.bottom + buffer
                    )
                    if (attempt.values.none { Rect.intersects(padded, it) }) {
                        attempt[i] = candidate
                        slotPlaced = true
                        break
                    }
                }
                if (!slotPlaced) {
                    allPlaced = false
                    break
                }
            }

            if (allPlaced) {
                placed = attempt
                break
            }
            coverage -= COVERAGE_STEP
        }

        if (placed == null) {
            // Nothing packed cleanly (a very small screen, or a very large minimum image size).
            // Fall back to least-overlap placement rather than showing fewer images than asked.
            baselineAreaFraction = MIN_COVERAGE / images.size
            val fallback = HashMap<Int, Rect>()
            for (i in images.indices) {
                val (w, h) = sizeFor(images[i], screenArea, screenW, screenH)
                fallback[i] = placeLeastOverlap(w, h, screenW, screenH, fallback.values).first
            }
            placed = fallback
        }

        rects.putAll(placed)
        return images.mapIndexed { index, image ->
            PlannedImage(Placement(index, rects.getValue(index), randomTilt(INITIAL_TILT_DEGREES)), image)
        }
    }

    /**
     * Pulls images from [nextImage] and packs them at baseline size until roughly the target
     * coverage is reached without major overlap. Images that cannot be placed are handed to
     * [discard] so the caller can return them to the pool.
     */
    fun planToFill(
        screenW: Int,
        screenH: Int,
        nextImage: () -> ImageData?,
        discard: (ImageData) -> Unit
    ): List<PlannedImage> {
        rects.clear()
        baselineAreaFraction = FILL_BASELINE_AREA_FRACTION
        val result = ArrayList<PlannedImage>()
        if (screenW <= 0 || screenH <= 0) return result

        val screenArea = screenW.toLong() * screenH
        val targetArea = (screenArea * targetCoverage).toLong()
        var coveredArea = 0L
        var consecutiveFailures = 0
        var index = 0

        while (coveredArea < targetArea &&
            result.size < MAX_SLOTS &&
            consecutiveFailures < MAX_CONSECUTIVE_FAILURES
        ) {
            val image = nextImage() ?: break
            val (w, h) = sizeFor(image, screenArea, screenW, screenH)
            if (w <= 0 || h <= 0) {
                discard(image)
                consecutiveFailures++ // must advance a loop-exit guard or a degenerate size spins
                continue
            }

            val imageArea = w.toLong() * h
            val allowedOverlap = (imageArea * MAJOR_OVERLAP_FRACTION).toLong()
            val (candidate, overlap) = placeLeastOverlap(w, h, screenW, screenH, rects.values)

            if (overlap > allowedOverlap) {
                discard(image) // could not fit acceptably — hand it back to the pool
                consecutiveFailures++
                continue
            }

            rects[index] = candidate
            result.add(PlannedImage(Placement(index, candidate, randomTilt(INITIAL_TILT_DEGREES)), image))
            coveredArea += imageArea - overlap // union approximation
            index++
            consecutiveFailures = 0
        }

        return result
    }

    /**
     * Relocates one slot to a fresh, well-scoring spot (area minus an overlap penalty), sized at
     * baseline ± variance. Leaves the slot count unchanged.
     */
    fun reposition(index: Int, screenW: Int, screenH: Int, image: ImageData): Placement? {
        if (screenW <= 0 || screenH <= 0) return null
        val screenArea = screenW.toLong() * screenH

        var bestScore = Double.NEGATIVE_INFINITY
        var best: Rect? = null
        var bestRotation = 0f

        for (attempt in 0 until REPOSITION_ATTEMPTS) {
            val (w, h) = sizeFor(image, screenArea, screenW, screenH)
            if (w <= 0 || h <= 0) continue

            val candidate = randomRect(w, h, screenW, screenH)
            val overlap = totalOverlap(candidate, rects, index)
            val score = w.toDouble() * h - overlap * OVERLAP_PENALTY
            if (score > bestScore) {
                bestScore = score
                best = candidate
                bestRotation = randomTilt(REPOSITION_TILT_DEGREES)
            }
        }

        val chosen = best ?: return null
        rects[index] = chosen
        return Placement(index, chosen, bestRotation)
    }

    /** Baseline-area sizing for an image, jittered by the configured scale variance. */
    private fun sizeFor(image: ImageData, screenArea: Long, screenW: Int, screenH: Int): Pair<Int, Int> {
        val ratio = aspectRatio(image)
        val baseHeight = sqrt(baselineAreaFraction * screenArea / ratio)
        val factor = 1.0 + (random.nextDouble() * 2 - 1) * scaleVariance

        // On a normal TV panel the floor keeps images from shrinking to postage stamps; on a
        // screen shorter than the floor the screen wins, or the image would hang off the bottom.
        val maxHeight = max(1, (screenH * MAX_DIMENSION_FRACTION).toInt())
        val minHeight = min(MIN_IMAGE_HEIGHT, maxHeight)
        var h = (baseHeight * factor).toInt().coerceIn(minHeight, maxHeight)
        var w = (h * ratio).toInt()

        // A panorama can exceed the screen width, which would pin it at left=0 with its right
        // edge cropped off-screen; rescale to fit instead.
        val maxWidth = max(1, (screenW * MAX_DIMENSION_FRACTION).toInt())
        if (w > maxWidth) {
            w = maxWidth
            h = max(1, (w / ratio).toInt())
        }
        return Pair(max(1, w), max(1, h))
    }

    /**
     * Tries many random positions and returns the one overlapping the existing rectangles least,
     * which naturally steers new images into gaps and toward the screen edges.
     */
    private fun placeLeastOverlap(
        w: Int,
        h: Int,
        screenW: Int,
        screenH: Int,
        existing: Collection<Rect>
    ): Pair<Rect, Long> {
        var bestOverlap = Long.MAX_VALUE
        var best = randomRect(w, h, screenW, screenH)

        for (attempt in 0 until INITIAL_PLACEMENT_ATTEMPTS) {
            val candidate = randomRect(w, h, screenW, screenH)
            var overlap = 0L
            for (rect in existing) {
                overlap += intersectArea(candidate, rect)
                if (overlap >= bestOverlap) break // cannot beat the current best
            }
            if (overlap < bestOverlap) {
                bestOverlap = overlap
                best = candidate
                if (overlap == 0L) break // perfect gap found
            }
        }
        return Pair(best, if (bestOverlap == Long.MAX_VALUE) 0L else bestOverlap)
    }

    private fun totalOverlap(candidate: Rect, others: Map<Int, Rect>, ignoredIndex: Int): Long {
        var total = 0L
        for ((key, rect) in others) {
            if (key == ignoredIndex) continue
            total += intersectArea(candidate, rect)
        }
        return total
    }

    private fun randomRect(w: Int, h: Int, screenW: Int, screenH: Int): Rect {
        // +1 because nextInt's bound is exclusive: without it an image can never sit flush
        // against the right or bottom edge of the screen.
        val left = random.nextInt(0, max(1, screenW - w + 1))
        val top = random.nextInt(0, max(1, screenH - h + 1))
        return Rect(left, top, left + w, top + h)
    }

    private fun randomTilt(maxDegrees: Float): Float =
        (random.nextDouble() * maxDegrees * 2 - maxDegrees).toFloat()

    private fun aspectRatio(image: ImageData): Double =
        if (image.width > 0 && image.height > 0) image.width.toDouble() / image.height
        else DEFAULT_ASPECT_RATIO

    companion object {
        /** Baseline on-screen size per image in fill mode, as a fraction of screen area. */
        private const val FILL_BASELINE_AREA_FRACTION = 0.11

        private const val MAJOR_OVERLAP_FRACTION = 0.20 // max overlap allowed vs. the new image's area
        private const val MAX_SLOTS = 24                // safety cap in fill mode
        private const val MAX_CONSECUTIVE_FAILURES = 40 // the screen is considered full after this many misses
        private const val MIN_IMAGE_HEIGHT = 250
        private const val MAX_DIMENSION_FRACTION = 0.95
        private const val INITIAL_PLACEMENT_ATTEMPTS = 400
        private const val REPOSITION_ATTEMPTS = 150
        private const val OVERLAP_PENALTY = 30.0
        private const val INITIAL_TILT_DEGREES = 8f
        private const val REPOSITION_TILT_DEGREES = 12f
        private const val DEFAULT_ASPECT_RATIO = 0.66
        private const val SEPARATION_BUFFER_FRACTION = 0.02
        private const val MIN_COVERAGE = 0.2
        private const val COVERAGE_STEP = 0.05

        fun intersectArea(a: Rect, b: Rect): Long {
            val left = max(a.left, b.left)
            val top = max(a.top, b.top)
            val right = min(a.right, b.right)
            val bottom = min(a.bottom, b.bottom)
            if (right <= left || bottom <= top) return 0L
            return (right - left).toLong() * (bottom - top)
        }
    }
}
