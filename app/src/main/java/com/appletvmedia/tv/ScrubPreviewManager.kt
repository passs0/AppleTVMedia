package com.appletvmedia.tv

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.TreeMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Preloads a dense, low-resolution thumbnail strip in parallel (outward from the current
 * playback position) once playback is ready, and refines exact scrub positions on demand.
 */
class ScrubPreviewManager {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scrubExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ScrubPreviewWorker").apply { isDaemon = true }
    }
    private val preloadPool = Executors.newFixedThreadPool(PRELOAD_WORKERS) { r ->
        Thread(r, "ScrubPreloadWorker").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private val httpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    // Exact 5s-bucket cache for on-demand scrub positions
    private val exactCache = LruCache<Long, Bitmap>(32)
    // Dense preloaded low-res keyframes (timestampMs -> Bitmap)
    private val stripCache = TreeMap<Long, Bitmap>()
    private val stripLock = Any()

    private val latestRequestSeq = AtomicLong(0L)
    private val sourceGeneration = AtomicLong(0L)

    @Volatile
    private var currentUrl: String = ""

    @Volatile
    private var currentAuthHeader: String = ""

    @Volatile
    private var resolvedUrl: String = ""

    @Volatile
    private var scrubRetriever: MediaMetadataRetriever? = null

    @Volatile
    private var initFailures = 0

    fun setSource(url: String, authHeader: String) {
        if (url == currentUrl && authHeader == currentAuthHeader) return
        currentUrl = url
        currentAuthHeader = authHeader
        resolvedUrl = ""
        initFailures = 0
        val gen = sourceGeneration.incrementAndGet()
        latestRequestSeq.incrementAndGet()
        exactCache.evictAll()
        synchronized(stripLock) {
            stripCache.clear()
        }
        scrubExecutor.execute {
            if (gen == sourceGeneration.get()) {
                releaseRetrieverInternal()
            }
        }
    }

    /**
     * Called once ExoPlayer reaches STATE_READY with a known duration.
     * Resolves redirects and preloads dense (every ~10s, up to 180) low-res keyframes
     * in parallel, prioritizing timestamps outward from currentPosMs.
     */
    fun preload(durationMs: Long, currentPosMs: Long = 0L) {
        if (durationMs <= 0L || currentUrl.isEmpty()) return
        val gen = sourceGeneration.get()
        val urlSnapshot = currentUrl
        val authSnapshot = currentAuthHeader

        preloadPool.execute {
            if (gen != sourceGeneration.get() || urlSnapshot != currentUrl) return@execute
            val targetUrl = resolveFinalUrl(urlSnapshot, authSnapshot)
            if (gen != sourceGeneration.get()) return@execute
            resolvedUrl = targetUrl

            // Warm up the interactive scrub retriever immediately
            scrubExecutor.execute {
                if (gen == sourceGeneration.get()) {
                    ensureScrubRetriever(targetUrl, authSnapshot)
                }
            }

            val stepMs = (durationMs / MAX_PRELOAD_SAMPLES).coerceAtLeast(TARGET_STEP_MS)
            val allPoints = buildList {
                var t = stepMs / 2L
                while (t < durationMs) {
                    add(t)
                    t += stepMs
                }
            }
            if (allPoints.isEmpty()) return@execute

            // Order outward from currentPosMs so nearby scrub positions load first
            val pivot = currentPosMs.coerceIn(0L, durationMs)
            val ordered = allPoints.sortedBy { kotlin.math.abs(it - pivot) }
            val queue = ConcurrentLinkedQueue(ordered)

            repeat(PRELOAD_WORKERS) {
                preloadPool.execute {
                    var workerRetriever: MediaMetadataRetriever? = null
                    try {
                        workerRetriever = openRetriever(targetUrl, authSnapshot) ?: return@execute
                        while (gen == sourceGeneration.get()) {
                            val posMs = queue.poll() ?: break
                            val bmp = extractScaled(workerRetriever, posMs * 1000L, PRELOAD_W, PRELOAD_H)
                            if (bmp != null) {
                                synchronized(stripLock) {
                                    if (gen == sourceGeneration.get()) {
                                        stripCache[posMs] = bmp
                                    }
                                }
                            }
                            Thread.yield()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Preload worker stopped: ${e.message}")
                    } finally {
                        try {
                            workerRetriever?.release()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
    }

    fun requestFrame(positionMs: Long, onFrame: (Bitmap?) -> Unit) {
        val clampedMs = positionMs.coerceAtLeast(0L)
        val bucket = clampedMs / BUCKET_MS

        // 1. Exact cached frame
        exactCache.get(bucket)?.let { cached ->
            onFrame(cached)
            return
        }

        // 2. Immediate nearest preloaded low-res frame while exact frame refines
        findNearestStripFrame(clampedMs)?.let { approx ->
            onFrame(approx)
        }

        if (initFailures >= 3 || currentUrl.isEmpty()) return

        val seq = latestRequestSeq.incrementAndGet()
        val gen = sourceGeneration.get()
        val urlSnapshot = currentUrl
        val authSnapshot = currentAuthHeader
        val targetUs = (bucket * BUCKET_MS) * 1000L

        scrubExecutor.execute {
            if (seq != latestRequestSeq.get() || gen != sourceGeneration.get()) return@execute
            val targetUrl = resolvedUrl.ifEmpty {
                resolveFinalUrl(urlSnapshot, authSnapshot).also { resolvedUrl = it }
            }
            val mmr = ensureScrubRetriever(targetUrl, authSnapshot) ?: return@execute
            val bmp = extractScaled(mmr, targetUs, THUMB_W, THUMB_H)
            if (bmp != null) {
                exactCache.put(bucket, bmp)
                if (seq == latestRequestSeq.get() && gen == sourceGeneration.get()) {
                    mainHandler.post { onFrame(bmp) }
                }
            }
        }
    }

    private fun findNearestStripFrame(positionMs: Long): Bitmap? {
        synchronized(stripLock) {
            if (stripCache.isEmpty()) return null
            val floor = stripCache.floorEntry(positionMs)
            val ceil = stripCache.ceilingEntry(positionMs)
            return when {
                floor == null -> ceil?.value
                ceil == null -> floor.value
                (positionMs - floor.key) <= (ceil.key - positionMs) -> floor.value
                else -> ceil.value
            }
        }
    }

    private fun resolveFinalUrl(url: String, authHeader: String): String {
        if (!url.startsWith("http", ignoreCase = true)) return url
        return try {
            val req = Request.Builder()
                .url(url)
                .head()
                .apply {
                    if (authHeader.isNotEmpty()) header("Authorization", authHeader)
                }
                .build()
            httpClient.newCall(req).execute().use { resp ->
                resp.request.url.toString()
            }
        } catch (_: Exception) {
            url
        }
    }

    private fun openRetriever(url: String, authHeader: String): MediaMetadataRetriever? {
        return try {
            MediaMetadataRetriever().apply {
                val headers = if (authHeader.isNotEmpty() && url == currentUrl) {
                    mapOf("Authorization" to authHeader)
                } else {
                    emptyMap()
                }
                setDataSource(url, headers)
            }
        } catch (e: Exception) {
            Log.w(TAG, "setDataSource failed for $url: ${e.message}")
            null
        }
    }

    private fun ensureScrubRetriever(url: String, authHeader: String): MediaMetadataRetriever? {
        scrubRetriever?.let { return it }
        if (initFailures >= 3) return null
        val mmr = openRetriever(url, authHeader)
        if (mmr == null) {
            initFailures++
        } else {
            initFailures = 0
            scrubRetriever = mmr
        }
        return mmr
    }

    private fun extractScaled(mmr: MediaMetadataRetriever, timeUs: Long, maxW: Int, maxH: Int): Bitmap? {
        return try {
            val raw = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            if (raw.width <= maxW && raw.height <= maxH) {
                raw
            } else {
                val scaled = Bitmap.createScaledBitmap(raw, maxW, maxH, true)
                if (scaled != raw) raw.recycle()
                scaled
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseRetrieverInternal() {
        try {
            scrubRetriever?.release()
        } catch (_: Exception) {
        }
        scrubRetriever = null
    }

    fun release() {
        sourceGeneration.incrementAndGet()
        latestRequestSeq.incrementAndGet()
        exactCache.evictAll()
        synchronized(stripLock) {
            stripCache.clear()
        }
        scrubExecutor.execute { releaseRetrieverInternal() }
        scrubExecutor.shutdown()
        preloadPool.shutdownNow()
    }

    companion object {
        private const val TAG = "ScrubPreview"
        private const val BUCKET_MS = 5_000L
        private const val TARGET_STEP_MS = 10_000L
        private const val MAX_PRELOAD_SAMPLES = 180
        private const val PRELOAD_WORKERS = 3
        private const val PRELOAD_W = 200
        private const val PRELOAD_H = 112
        private const val THUMB_W = 320
        private const val THUMB_H = 180
    }
}
