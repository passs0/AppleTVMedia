package com.appletvmedia.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

object ImageLoader {
    private val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val executor = Executors.newFixedThreadPool(4)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun load(iv: ImageView, url: String, cacheDir: File, fallbackView: View? = null) {
        iv.tag = url
        if (url.isEmpty()) {
            iv.setImageDrawable(null)
            fallbackView?.visibility = View.VISIBLE
            return
        }
        cache.get(url)?.let { bmp ->
            iv.setImageBitmap(bmp)
            if ((fallbackView?.parent as? View)?.hasFocus() != true) {
                fallbackView?.visibility = View.GONE
            }
            return
        }
        iv.setImageDrawable(null)
        fallbackView?.visibility = View.VISIBLE
        executor.execute {
            val bmp = fetchBitmap(url, cacheDir)
            if (bmp != null) {
                cache.put(url, bmp)
                mainHandler.post {
                    if (iv.tag == url) {
                        iv.setImageBitmap(bmp)
                        if ((fallbackView?.parent as? View)?.hasFocus() != true) {
                            fallbackView?.visibility = View.GONE
                        }
                    }
                }
            }
        }
    }

    private fun decodeCrisp(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 1280) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun fetchBitmap(urlStr: String, cacheDir: File): Bitmap? {
        val dir = File(cacheDir, "img_cache").apply { mkdirs() }
        val key = MessageDigest.getInstance("MD5").digest(urlStr.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val file = File(dir, "$key.jpg")
        try {
            if (file.exists() && file.length() > 0L) {
                return decodeCrisp(file)
            }
            val req = Request.Builder().url(urlStr).header("User-Agent", "Mozilla/5.0").build()
            val bytes = SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.bytes() ?: return null
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val maxW = 1440
            val scaled = if (bmp.width > maxW) {
                val h = (bmp.height * maxW) / bmp.width
                Bitmap.createScaledBitmap(bmp, maxW, h, true).also { bmp.recycle() }
            } else bmp
            file.outputStream().use { out -> scaled.compress(Bitmap.CompressFormat.JPEG, 92, out) }
            return scaled
        } catch (_: Exception) {
            return null
        }
    }
}

fun applyRoundedClip(view: View, radiusDp: Float) {
    val px = radiusDp * view.resources.displayMetrics.density
    view.outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(v: View, outline: Outline) {
            outline.setRoundRect(0, 0, v.width, v.height, px)
        }
    }
    view.clipToOutline = true
}

class PosterAdapter(
    private val typography: Typography,
    private val cacheDir: File,
    private val onFocused: (MediaItem) -> Unit,
    private val onClicked: (MediaItem) -> Unit,
    private val onLongClicked: ((MediaItem) -> Unit)? = null
) : RecyclerView.Adapter<PosterAdapter.VH>() {

    private var items: List<MediaItem> = emptyList()

    fun submit(newItems: List<MediaItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun refreshItem(id: String) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) notifyItemChanged(idx, Unit)
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ivPoster: ImageView = v.findViewById(R.id.ivPoster)
        val tvFallback: TextView = v.findViewById(R.id.tvFallbackTitle)
        val tvWatchedBadge: ImageView = v.findViewById(R.id.tvWatchedBadge)
        val posterProgress: ProgressBar = v.findViewById(R.id.posterProgress)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_poster_card, parent, false)
        applyRoundedClip(v, 12f)
        applyRoundedClip(v.findViewById(R.id.ivPoster), 12f)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvFallback.typeface = typography.medium
        holder.tvFallback.maxLines = if (item.posterUrl.isEmpty()) 4 else 2
        holder.tvFallback.text = if (item.posterUrl.isEmpty()) item.rawName.ifEmpty { item.title } else item.title
        ImageLoader.load(holder.ivPoster, item.posterUrl, cacheDir, holder.tvFallback)
        holder.tvFallback.visibility = if (holder.itemView.hasFocus() || item.posterUrl.isEmpty()) View.VISIBLE else View.GONE
        holder.tvWatchedBadge.visibility = if (item.isWatched) View.VISIBLE else View.GONE
        holder.ivPoster.alpha = if (item.isWatched && !holder.itemView.hasFocus()) 0.72f else 1.0f
        if (item.progressPct > 0 && !item.isWatched) {
            holder.posterProgress.visibility = View.VISIBLE
            holder.posterProgress.progress = item.progressPct
        } else {
            holder.posterProgress.visibility = View.GONE
        }

        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.07f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
            v.z = if (hasFocus) 8f else 0f
            holder.tvFallback.maxLines = if (item.posterUrl.isEmpty()) 4 else 2
            holder.tvFallback.visibility = if (hasFocus || item.posterUrl.isEmpty()) View.VISIBLE else View.GONE
            holder.ivPoster.alpha = if (hasFocus || !item.isWatched) 1.0f else 0.72f
            if (hasFocus) onFocused(item)
        }
        holder.itemView.setOnClickListener { onClicked(item) }
        holder.itemView.setOnLongClickListener {
            onLongClicked?.invoke(item)
            onLongClicked != null
        }
    }
}

class ContinueAdapter(
    private val typography: Typography,
    private val cacheDir: File,
    private val onFocused: (MediaItem) -> Unit,
    private val onClicked: (MediaItem) -> Unit,
    private val onLongClicked: ((MediaItem) -> Unit)? = null
) : RecyclerView.Adapter<ContinueAdapter.VH>() {

    private var items: List<MediaItem> = emptyList()

    fun submit(newItems: List<MediaItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    fun refreshItem(id: String) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) notifyItemChanged(idx, Unit)
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val ivBackdrop: ImageView = v.findViewById(R.id.ivBackdrop)
        val tvTitle: TextView = v.findViewById(R.id.tvTitle)
        val tvSubtitle: TextView = v.findViewById(R.id.tvSubtitle)
        val progress: ProgressBar = v.findViewById(R.id.progressBar)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_continue_card, parent, false)
        applyRoundedClip(v.findViewById(R.id.ivBackdrop), 12f)
        return VH(v)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        holder.tvTitle.typeface = typography.semibold
        holder.tvSubtitle.typeface = typography.regular
        holder.tvTitle.text = item.title
        val leftMin = if (item.durationMs > item.positionMs) ((item.durationMs - item.positionMs) / 60000L) else 0L
        val leftStr = if (leftMin > 0) "${leftMin}m left" else if (item.isSeries) "TV Show" else "Movie"
        holder.tvSubtitle.text = listOfNotNull(
            item.lastEpisodeLabel.takeIf { it.isNotEmpty() },
            leftStr
        ).joinToString(" · ")
        val pct = if (item.durationMs > 0L) ((item.positionMs * 100L) / item.durationMs).toInt().coerceIn(2, 100) else 15
        holder.progress.progress = pct
        val imgUrl = item.backdropUrl.ifEmpty { item.posterUrl }
        ImageLoader.load(holder.ivBackdrop, imgUrl, cacheDir)

        holder.itemView.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.06f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
            v.z = if (hasFocus) 8f else 0f
            if (hasFocus) onFocused(item)
        }
        holder.itemView.setOnClickListener { onClicked(item) }
        holder.itemView.setOnLongClickListener {
            onLongClicked?.invoke(item)
            onLongClicked != null
        }
    }
}
