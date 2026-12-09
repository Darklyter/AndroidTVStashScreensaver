package com.stash.screensaver

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.util.Log
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.palette.graphics.Palette
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.request.FutureTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.random.Random

/**
 * The dream itself. Fetches a pool of images from Stash, plans a scattered collage for the
 * screen, then runs one independent cycle per slot: load -> fade in -> dwell -> fade out ->
 * reposition -> repeat. Each slot carries its own tempo so transitions never fall into lockstep,
 * and prefetches its next image during the dwell so a swap never waits on the network.
 */
class ScreensaverService : DreamService() {

    private lateinit var config: AppConfig
    private lateinit var client: StashClient
    private lateinit var pool: ImagePool
    private lateinit var planner: LayoutPlanner

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val mainHandler = Handler(Looper.getMainLooper())

    private val imageViews = mutableListOf<ImageView>()
    private val imageJobs = mutableListOf<Job?>()
    private val kenBurnsAnimators = mutableListOf<ValueAnimator?>()
    private val framedBitmaps = mutableListOf<Bitmap?>()

    private var mainJob: Job? = null
    private var screenW = 0
    private var screenH = 0
    private var borderPx = 3

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        config = AppConfig.load(this)
        client = StashClient()
        isInteractive = false
        isFullscreen = true
        try {
            setContentView(R.layout.screensaver_layout)
            borderPx = max(1, (BORDER_SIZE_DP * resources.displayMetrics.density).toInt())
            applyBackgroundColor()
            setupSplashScreen()
        } catch (e: Exception) {
            Log.e(TAG, "Error in onAttachedToWindow", e)
        }
        Log.d(
            TAG,
            "Settings: res=${config.resMode} orientation=${config.imageOrientation} " +
                "autoFill=${config.autoFill} count=${config.displayCount} " +
                "coverage=${config.targetCoveragePercent}% weighted=${config.weightedCriteria.size}"
        )
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        val container = findViewById<FrameLayout>(R.id.screensaver_container) ?: return
        val splash = findViewById<View>(R.id.splash_container)
        val loadingText = findViewById<TextView>(R.id.tv_loading)

        clearSlots(container, splash)

        pool = ImagePool(POOL_LOW_WATER_MARK, scope) { fetchBatch() }
        planner = LayoutPlanner(config.scaleVariancePercent, config.targetCoveragePercent)

        mainJob?.cancel()
        mainJob = scope.launch {
            val startTime = System.currentTimeMillis()
            loadingText?.setText(R.string.status_retrieving)

            // A transient failure at startup must not be terminal: the saver may sit for hours,
            // so keep retrying with backoff until it answers or the dream is dismissed.
            var attempt = 0
            while (isActive) {
                if (pool.initialize()) break
                attempt++
                val waitSeconds = when (attempt) {
                    1 -> 5
                    2 -> 15
                    else -> 60
                }
                val reason = (client.lastError ?: "connection failed").take(120)
                loadingText?.text = getString(R.string.status_unreachable, reason, waitSeconds)
                delay(waitSeconds * 1000L)
                loadingText?.setText(R.string.status_retrieving)
            }

            while (container.width == 0 || container.height == 0) delay(50)
            screenW = container.width
            screenH = container.height
            val metrics = resources.displayMetrics
            Log.d(TAG, "Display: ${screenW}x$screenH density=${metrics.density} dpi=${metrics.densityDpi}")

            val planned = if (config.autoFill) {
                planner.planToFill(screenW, screenH, pool::getNext) { pool.release(it.id) }
            } else {
                planner.planFixed(screenW, screenH, config.displayCount.coerceIn(1, MAX_SLOTS), pool::getNext)
            }

            if (planned.isEmpty()) {
                loadingText?.setText(R.string.status_no_images)
                return@launch
            }
            Log.d(TAG, "Planned ${planned.size} slots for ${screenW}x$screenH")

            for (plan in planned) {
                val view = ImageView(this@ScreensaverService).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    alpha = 0f
                    elevation = SLOT_ELEVATION
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                }
                container.addView(view, 0)
                imageViews.add(view)
                imageJobs.add(null)
                kenBurnsAnimators.add(null)
                framedBitmaps.add(null)
                applyPlacement(view, plan.placement)
            }

            // Hold the splash for a moment so it never flickers past on a fast start.
            val elapsed = System.currentTimeMillis() - startTime
            if (elapsed < MIN_SPLASH_TIME_MS) delay(MIN_SPLASH_TIME_MS - elapsed)

            splash?.animate()?.alpha(0f)?.setDuration(SPLASH_FADE_MS)
                ?.withEndAction { splash.visibility = View.GONE }?.start()

            planned.forEachIndexed { index, plan -> startImageCycle(index, imageViews[index], plan.image) }
        }
    }

    // ---------------------------------------------------------------- slot lifecycle

    private fun startImageCycle(index: Int, view: ImageView, firstImage: ImageData?) {
        // A persistent per-slot tempo on top of the per-cycle jitter, so slots cycle at
        // different rates and can never drift into synchronized swaps.
        val periodScale = MIN_PERIOD_SCALE + Random.nextDouble() * (MAX_PERIOD_SCALE - MIN_PERIOD_SCALE)

        imageJobs[index]?.cancel()
        imageJobs[index] = scope.launch {
            var current: ImageData? = firstImage
            var next: ImageData? = null
            var displayedId: String? = null
            var isFirst = true

            try {
                // A random entrance rather than an index-based one, so the slots do not cascade.
                delay(Random.nextLong(0L, MAX_ENTRANCE_STAGGER_MS))

                while (isActive) {
                    if (current == null) current = pool.getNext()
                    val image = current
                    if (image == null) {
                        delay(2000)
                        continue
                    }

                    if (!isFirst) {
                        fade(view, 0f)
                        cancelKenBurns(index, view)
                        val placement = planner.reposition(index, screenW, screenH, image)
                        if (placement == null) {
                            if (image.id != displayedId) pool.release(image.id)
                            current = null
                            delay(500)
                            continue
                        }
                        applyPlacement(view, placement)
                    }

                    val rect = planner.current(index)
                    if (rect == null) {
                        delay(500)
                        continue
                    }

                    val (targetW, targetH) = targetDisplayDimensions(rect.width(), rect.height())
                    Log.d(
                        TAG,
                        "slot#$index id=${image.id} source=${image.width}x${image.height} " +
                            "slot=${rect.width()}x${rect.height()} decode=${targetW}x$targetH"
                    )

                    val framed = loadFramedBitmap(image.url, targetW, targetH)
                    if (framed == null) {
                        // Failed or slow load: drop this image and try a fresh one shortly rather
                        // than leaving the slot blank for a whole refresh cycle.
                        if (image.id != displayedId) pool.release(image.id)
                        current = null
                        delay(2000)
                        continue
                    }

                    val previous = framedBitmaps[index]
                    view.setImageBitmap(framed)
                    framedBitmaps[index] = framed
                    view.bringToFront() // a freshly-shown image sits above anything it overlaps

                    val previousId = displayedId
                    if (previousId != null && previousId != image.id) pool.release(previousId)
                    displayedId = image.id

                    fade(view, 1f)
                    // Only now is the outgoing bitmap certainly off screen and unreferenced.
                    previous?.recycle()

                    isFirst = false
                    current = null

                    val dwell = nextDelay(periodScale)
                    startKenBurns(index, view, dwell)

                    // Warm the next image's bytes during the dwell so the swap decodes locally.
                    next = pool.getNext()
                    next?.let { prefetch(it) }

                    delay(dwell)
                    current = next
                    next = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "slot #$index failed", e)
            } finally {
                val finalDisplayed = displayedId
                if (finalDisplayed != null) pool.release(finalDisplayed)
                current?.let { if (it.id != finalDisplayed) pool.release(it.id) }
                next?.let { if (it.id != finalDisplayed) pool.release(it.id) }
            }
        }
    }

    private suspend fun fetchBatch(): List<ImageData> =
        if (config.hasWeightedCriteria) PoolComposer(client, config).compose(config.retrieveCount)
        else client.fetchImages(config)

    // ---------------------------------------------------------------- image loading

    /**
     * Downloads and decodes one image at the slot's pixel size, then draws it onto a slightly
     * larger canvas with a palette-matched border and a transparent margin. The margin is what
     * keeps the tilted edges smooth: the hardware layer samples inside the bitmap, so without
     * it the rotated border would alias into a staircase.
     */
    private suspend fun loadFramedBitmap(url: String, targetW: Int, targetH: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            var target: FutureTarget<Bitmap>? = null
            try {
                val request = Glide.with(applicationContext)
                    .asBitmap()
                    .load(glideModel(url))
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .centerCrop()
                    .submit(max(1, targetW), max(1, targetH))
                target = request
                frameBitmap(request.get())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Image load failed for $url: ${e.message}")
                null
            } finally {
                // Hand the decoded source back to Glide's bitmap pool. clear() must run on the
                // main thread, and only after frameBitmap has copied the pixels out.
                val finished = target
                if (finished != null) {
                    mainHandler.post {
                        try {
                            Glide.with(applicationContext).clear(finished)
                        } catch (e: Exception) {
                            Log.w(TAG, "Glide clear failed: ${e.message}")
                        }
                    }
                }
            }
        }

    private fun frameBitmap(source: Bitmap): Bitmap {
        val borderColor = try {
            val palette = Palette.from(source).generate()
            palette.getVibrantColor(palette.getMutedColor(palette.getDominantColor(Color.LTGRAY)))
        } catch (e: Exception) {
            Color.LTGRAY
        }

        val output = Bitmap.createBitmap(
            source.width + (borderPx + AA_MARGIN_PX) * 2,
            source.height + (borderPx + AA_MARGIN_PX) * 2,
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        paint.color = borderColor
        canvas.drawRect(
            RectF(
                AA_MARGIN_PX.toFloat(),
                AA_MARGIN_PX.toFloat(),
                output.width - AA_MARGIN_PX.toFloat(),
                output.height - AA_MARGIN_PX.toFloat()
            ),
            paint
        )
        val inset = (borderPx + AA_MARGIN_PX).toFloat()
        canvas.drawBitmap(source, inset, inset, paint)
        return output
    }

    /**
     * Warms Glide's disk cache with the original file. The slot's own load then decodes from
     * disk with no network wait; if this fails, that load simply downloads as usual.
     */
    private fun prefetch(image: ImageData) {
        scope.launch(Dispatchers.IO) {
            try {
                Glide.with(applicationContext).download(glideModel(image.url)).submit().get()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Prefetch is best-effort by design.
            }
        }
    }

    /** Attaches the API key to image requests; Glide keys its cache on the URL, not the headers. */
    private fun glideModel(url: String): Any {
        val key = config.apiKey.trim()
        if (key.isEmpty()) return url
        return GlideUrl(url, LazyHeaders.Builder().addHeader("ApiKey", key).build())
    }

    /**
     * Maps a slot's on-screen size to the pixel size the bitmap should be decoded at. Android TV
     * boxes commonly report a 1080p logical display while scanning out at 4K, so "high" multiplies
     * by the display density to recover the real panel resolution.
     */
    private fun targetDisplayDimensions(logicalW: Int, logicalH: Int): Pair<Int, Int> {
        val metrics = resources.displayMetrics
        return when (config.resMode) {
            "high" -> Pair((logicalW * metrics.density).toInt(), (logicalH * metrics.density).toInt())
            "4k" -> {
                val scale = 3840.0 / max(1, metrics.widthPixels)
                Pair((logicalW * scale).toInt(), (logicalH * scale).toInt())
            }
            "1080p" -> {
                val scale = 1920.0 / max(1, metrics.widthPixels)
                Pair((logicalW * scale).toInt(), (logicalH * scale).toInt())
            }
            else -> Pair(logicalW, logicalH)
        }
    }

    // ---------------------------------------------------------------- animation helpers

    private fun applyPlacement(view: ImageView, placement: Placement) {
        val params = FrameLayout.LayoutParams(
            max(1, placement.rect.width()),
            max(1, placement.rect.height())
        )
        params.leftMargin = placement.rect.left
        params.topMargin = placement.rect.top
        view.layoutParams = params
        view.rotation = placement.rotationDegrees
        view.scaleX = 1f
        view.scaleY = 1f
    }

    private suspend fun fade(view: View, to: Float) {
        view.animate().alpha(to).setDuration(FADE_MS).start()
        delay(FADE_MS)
    }

    /** Slow drift-zoom across the dwell, alternating in and out — the classic photo-saver feel. */
    private fun startKenBurns(index: Int, view: View, dwellMs: Long) {
        kenBurnsAnimators[index]?.cancel()
        if (!config.kenBurnsEnabled) return

        val zoomIn = Random.nextBoolean()
        val from = if (zoomIn) 1f else KEN_BURNS_SCALE
        val to = if (zoomIn) KEN_BURNS_SCALE else 1f

        val animator = ValueAnimator.ofFloat(from, to).apply {
            duration = dwellMs + FADE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { animation ->
                val value = animation.animatedValue as Float
                view.scaleX = value
                view.scaleY = value
            }
        }
        kenBurnsAnimators[index] = animator
        animator.start()
    }

    private fun cancelKenBurns(index: Int, view: View) {
        kenBurnsAnimators[index]?.cancel()
        kenBurnsAnimators[index] = null
        view.scaleX = 1f
        view.scaleY = 1f
    }

    private fun nextDelay(periodScale: Double): Long {
        val baseMs = config.refreshDelaySeconds * 1000.0
        val variance = config.delayVariancePercent.coerceIn(0, 100) / 100.0
        val jitter = 1.0 + (Random.nextDouble() * 2 - 1) * variance
        return (baseMs * periodScale * jitter).toLong().coerceAtLeast(MIN_REFRESH_DELAY_MS)
    }

    // ---------------------------------------------------------------- setup + teardown

    private fun applyBackgroundColor() {
        val container = findViewById<FrameLayout>(R.id.screensaver_container)
        val color = when (config.bgColorType) {
            "grey" -> Color.DKGRAY
            "white" -> Color.WHITE
            "other" -> try {
                Color.parseColor(config.bgCustomHex.trim())
            } catch (e: Exception) {
                Color.BLACK
            }
            else -> Color.BLACK
        }
        container?.setBackgroundColor(color)
    }

    private fun setupSplashScreen() {
        val splashContainer = findViewById<View>(R.id.splash_container)
        val splashBackground = findViewById<ImageView>(R.id.splash_background)
        val loadingText = findViewById<TextView>(R.id.tv_loading)

        splashContainer?.visibility = View.VISIBLE
        splashContainer?.alpha = 1.0f
        splashContainer?.bringToFront()
        loadingText?.setText(R.string.status_loading)

        val matrix = ColorMatrix()
        matrix.setSaturation(0f)
        splashBackground?.colorFilter = ColorMatrixColorFilter(matrix)

        val splashUrl = if (config.splashGender == "male") SPLASH_MALE_URL else SPLASH_FEMALE_URL
        if (splashBackground != null) {
            Glide.with(applicationContext)
                .load(splashUrl)
                .diskCacheStrategy(DiskCacheStrategy.ALL)
                .centerCrop()
                .into(splashBackground)
        }
    }

    private fun clearSlots(container: FrameLayout, splash: View?) {
        imageJobs.forEach { it?.cancel() }
        kenBurnsAnimators.forEach { it?.cancel() }
        imageViews.forEach { it.setImageDrawable(null) }
        framedBitmaps.forEach { it?.recycle() }

        imageJobs.clear()
        kenBurnsAnimators.clear()
        framedBitmaps.clear()
        imageViews.clear()

        val toRemove = mutableListOf<View>()
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            if (child !== splash) toRemove.add(child)
        }
        toRemove.forEach { container.removeView(it) }
    }

    override fun onDreamingStopped() {
        mainJob?.cancel()
        imageJobs.forEach { it?.cancel() }
        kenBurnsAnimators.forEach { it?.cancel() }
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        scope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        imageViews.forEach { it.setImageDrawable(null) }
        findViewById<ImageView>(R.id.splash_background)?.let {
            Glide.with(applicationContext).clear(it)
        }
        framedBitmaps.forEach { it?.recycle() }
        framedBitmaps.clear()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val TAG = "StashScreensaver"

        private const val SPLASH_FEMALE_URL =
            "https://images.unsplash.com/photo-1594616091765-92c6f3f7b91a?q=80&w=1740&auto=format&fit=crop&ixlib=rb-4.1.0&ixid=M3wxMjA3fDB8MHxwaG90by1wYWdlfHx8fGVufDB8fHx8fA%3D%3D"
        private const val SPLASH_MALE_URL =
            "https://images.unsplash.com/photo-1683449155666-7531f07a9b68?q=80&w=1744&auto=format&fit=crop&ixlib=rb-4.1.0&ixid=M3wxMjA3fDB8MHxwaG90by1wYWdlfHx8fGVufDB8fHx8fA%3D%3D"

        private const val FADE_MS = 1000L
        private const val SPLASH_FADE_MS = 1500L
        private const val MIN_SPLASH_TIME_MS = 5000L
        private const val MIN_REFRESH_DELAY_MS = 2000L
        private const val MAX_ENTRANCE_STAGGER_MS = 4000L

        private const val BORDER_SIZE_DP = 3
        private const val AA_MARGIN_PX = 2      // transparent margin for sub-pixel smoothing
        private const val SLOT_ELEVATION = 20f
        private const val KEN_BURNS_SCALE = 1.05f

        private const val MIN_PERIOD_SCALE = 0.6
        private const val MAX_PERIOD_SCALE = 1.5

        private const val MAX_SLOTS = 24
        private const val POOL_LOW_WATER_MARK = 48
    }
}
