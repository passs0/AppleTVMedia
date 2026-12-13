package com.appletvmedia.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

class DetailActivity : Activity() {

    data class EnrichedEpisode(
        val ep: EpisodeItem,
        val season: Int,
        val number: Int,
        var name: String,
        var summary: String = "",
        var imageUrl: String = ""
    )

    private lateinit var repo: WebDavRepository
    private lateinit var typography: Typography
    private lateinit var item: MediaItem

    private lateinit var ivBackdrop: ImageView
    private lateinit var tvTitle: TextView
    private lateinit var tvSubEpisode: TextView
    private lateinit var tvMeta: TextView
    private lateinit var tvOverview: TextView
    private lateinit var btnPlay: LinearLayout
    private lateinit var tvPlay: TextView
    private lateinit var btnWatched: TextView
    private lateinit var seasonRow: LinearLayout
    private lateinit var rvEpisodes: RecyclerView

    private var allEpisodes: List<EnrichedEpisode> = emptyList()
    private var seasons: List<Int> = emptyList()
    private var selectedSeason: Int = 1
    private var focusedEp: EnrichedEpisode? = null
    private lateinit var epAdapter: EpisodeCardAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val passed = SelectedMediaHolder.item ?: run { finish(); return }
        item = passed
        repo = WebDavRepository(this)
        typography = Typography(this)

        buildUi()
        parseEpisodes()
        fetchTvMazeEpisodes()
    }

    override fun onResume() {
        super.onResume()
        repo.applyProgress(listOf(item))
        updateWatchedBtn()
        if (::epAdapter.isInitialized) epAdapter.notifyDataSetChanged()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0F0F11.toInt())
            isVerticalScrollBarEnabled = false
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, 48)
        }

        // Hero container
        val hero = FrameLayout(this).apply {
            minimumHeight = 540
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        ivBackdrop = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        val scrimBottom = View(this).apply {
            setBackgroundResource(R.drawable.bg_hero_scrim_bottom)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        val scrimLeft = View(this).apply {
            setBackgroundResource(R.drawable.bg_hero_scrim_left)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        }
        hero.addView(ivBackdrop)
        hero.addView(scrimBottom)
        hero.addView(scrimLeft)

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(56, 40, 56, 28)
            layoutParams = FrameLayout.LayoutParams(980, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START)
        }
        tvTitle = TextView(this).apply {
            text = item.title
            typeface = typography.displayBold
            textSize = 34f
            setTextColor(Color.WHITE)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        tvSubEpisode = TextView(this).apply {
            typeface = typography.semibold
            textSize = 16f
            setTextColor(Color.argb(235, 255, 255, 255))
            setPadding(0, 4, 0, 0)
        }
        tvMeta = TextView(this).apply {
            text = listOfNotNull("TV Show", item.genre.takeIf { it.isNotEmpty() }, item.year.takeIf { it.isNotEmpty() }).joinToString(" · ")
            typeface = typography.medium
            textSize = 13f
            setTextColor(Color.argb(185, 235, 235, 245))
            setPadding(0, 6, 0, 0)
        }
        tvOverview = TextView(this).apply {
            text = item.overview
            typeface = typography.regular
            textSize = 13f
            setTextColor(Color.argb(210, 235, 235, 245))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 10, 0, 0)
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(0, 18, 8, 6)
        }
        btnPlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isFocusable = true
            setBackgroundResource(R.drawable.bg_pill_white)
            setPadding(36, 16, 40, 16)
            setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.08f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
            }
            setOnClickListener {
                val target = focusedEp ?: allEpisodes.firstOrNull() ?: return@setOnClickListener
                playEpisode(target)
            }
        }
        val ivPlayIcon = ImageView(this).apply {
            setImageResource(R.drawable.sf_play_fill)
            layoutParams = LinearLayout.LayoutParams(24, 24)
        }
        tvPlay = TextView(this).apply {
            text = "Play"
            typeface = typography.semibold
            textSize = 14f
            setTextColor(Color.BLACK)
            setPadding(12, 0, 0, 0)
        }
        btnPlay.addView(ivPlayIcon)
        btnPlay.addView(tvPlay)

        btnWatched = TextView(this).apply {
            textSize = 13f
            typeface = typography.semibold
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 40f
                setColor(Color.argb(46, 255, 255, 255))
            }
            isFocusable = true
            setPadding(28, 16, 28, 16)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = 16 }
            setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.08f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(120).start()
                (v.background as? GradientDrawable)?.setColor(
                    if (hasFocus) Color.WHITE else Color.argb(46, 255, 255, 255)
                )
                setTextColor(if (hasFocus) Color.BLACK else Color.WHITE)
            }
            setOnClickListener {
                val next = !item.isWatched
                repo.setWatched(item.id, next)
                item.isWatched = next
                updateWatchedBtn()
            }
        }
        updateWatchedBtn()

        btnRow.addView(btnPlay)
        btnRow.addView(btnWatched)

        info.addView(tvTitle)
        info.addView(tvSubEpisode)
        info.addView(tvMeta)
        info.addView(tvOverview)
        info.addView(btnRow)
        hero.addView(info)

        // Seasons row
        seasonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(56, 22, 56, 10)
        }

        // Episodes RecyclerView
        rvEpisodes = RecyclerView(this).apply {
            clipToPadding = false
            clipChildren = false
            setPadding(56, 8, 56, 24)
            layoutManager = LinearLayoutManager(this@DetailActivity, LinearLayoutManager.HORIZONTAL, false)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 310)
        }
        epAdapter = EpisodeCardAdapter(
            onFocus = { ep -> updateFocusedEpisode(ep) },
            onClick = { ep -> playEpisode(ep) }
        )
        rvEpisodes.adapter = epAdapter

        root.addView(hero)
        root.addView(seasonRow)
        root.addView(rvEpisodes)
        scroll.addView(root)
        setContentView(scroll)

        ImageLoader.load(ivBackdrop, item.backdropUrl.ifEmpty { item.posterUrl }, cacheDir)
        btnPlay.requestFocus()
    }

    private fun updateWatchedBtn() {
        btnWatched.text = if (item.isWatched) "✓ Watched" else "Mark Watched"
    }

    private fun parseEpisodes() {
        val rawEps = if (item.episodes.isNotEmpty()) item.episodes else listOf(EpisodeItem(item.title, item.streamUrl))
        allEpisodes = rawEps.mapIndexed { idx, ep ->
            val m = Regex("[Ss](\\d{1,2})[Ee](\\d{1,3})").find(ep.title)
            val s = m?.groupValues?.get(1)?.toIntOrNull() ?: 1
            val e = m?.groupValues?.get(2)?.toIntOrNull() ?: (idx + 1)
            val cleanName = if (ep.title.contains("Special", true)) "Special" else "Episode $e"
            EnrichedEpisode(ep, s, e, cleanName)
        }.sortedWith(compareBy({ it.season }, { it.number }))

        seasons = allEpisodes.map { it.season }.distinct().sorted()
        selectedSeason = seasons.firstOrNull() ?: 1
        renderSeasonTabs()
        showSeason(selectedSeason)
    }

    private fun renderSeasonTabs() {
        seasonRow.removeAllViews()
        for (s in seasons) {
            val pill = TextView(this).apply {
                text = "Season $s"
                typeface = typography.semibold
                textSize = 14f
                isFocusable = true
                setPadding(28, 12, 28, 12)
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = 14
                }
                layoutParams = lp
                setOnClickListener {
                    selectedSeason = s
                    renderSeasonTabs()
                    showSeason(s)
                }
                setOnFocusChangeListener { v, hasFocus ->
                    val scale = if (hasFocus) 1.07f else 1.0f
                    v.animate().scaleX(scale).scaleY(scale).setDuration(110).start()
                    styleSeasonPill(this, s == selectedSeason, hasFocus)
                }
                styleSeasonPill(this, s == selectedSeason, hasFocus())
            }
            seasonRow.addView(pill)
        }
    }

    private fun styleSeasonPill(tv: TextView, active: Boolean, focused: Boolean) {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 40f
            when {
                focused -> setColor(Color.WHITE)
                active -> setColor(Color.argb(65, 255, 255, 255))
                else -> setColor(Color.argb(26, 255, 255, 255))
            }
        }
        tv.background = bg
        tv.setTextColor(if (focused) Color.BLACK else Color.WHITE)
    }

    private fun showSeason(season: Int) {
        val list = allEpisodes.filter { it.season == season }
        epAdapter.submit(list, item.backdropUrl.ifEmpty { item.posterUrl })
        list.firstOrNull()?.let { updateFocusedEpisode(it) }
    }

    private fun updateFocusedEpisode(ep: EnrichedEpisode) {
        focusedEp = ep
        tvSubEpisode.text = "S${ep.season} · E${ep.number} - ${ep.name}"
        val text = ep.summary.takeIf { it.isNotEmpty() && !it.equals("null", true) }
            ?: item.overview.takeIf { it.isNotEmpty() && !it.equals("null", true) }
            ?: ""
        tvOverview.text = text
        tvOverview.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        val bg = ep.imageUrl.ifEmpty { item.backdropUrl.ifEmpty { item.posterUrl } }
        if (bg.isNotEmpty()) ImageLoader.load(ivBackdrop, bg, cacheDir)
    }

    private fun playEpisode(ep: EnrichedEpisode) {
        val sortedEps = allEpisodes.map {
            EpisodeItem("${item.title} · S%02dE%02d ${it.name}".format(it.season, it.number), it.ep.url)
        }
        PlaybackQueue.episodes = sortedEps
        PlaybackQueue.index = allEpisodes.indexOfFirst { it.ep.url == ep.ep.url }
        val (lastUrl, _) = repo.lastEpisode(item.id)
        val pos = if (lastUrl == ep.ep.url) item.positionMs else 0L
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("id", item.id)
                .putExtra("title", "${item.title} · S%02dE%02d ${ep.name}".format(ep.season, ep.number))
                .putExtra("url", ep.ep.url)
                .putExtra("pos", pos)
                .putExtra("isSeries", true)
                .putExtra("art", ep.imageUrl.ifEmpty { item.backdropUrl.ifEmpty { item.posterUrl } })
        )
    }

    private fun fetchTvMazeEpisodes() {
        Thread {
            try {
                val q = URLEncoder.encode(item.title, "UTF-8").replace("+", "%20")
                val req = Request.Builder().url("https://api.tvmaze.com/singlesearch/shows?q=$q&embed=episodes").build()
                SharedHttp.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@Thread
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val epsArr = root.optJSONObject("_embedded")?.optJSONArray("episodes") ?: return@Thread
                    val map = HashMap<Pair<Int, Int>, Triple<String, String, String>>()
                    for (i in 0 until epsArr.length()) {
                        val o = epsArr.getJSONObject(i)
                        val s = o.optInt("season", 1)
                        val n = o.optInt("number", 0)
                        val name = if (o.isNull("name")) "" else o.optString("name").trim()
                        val sum = if (o.isNull("summary")) "" else o.optString("summary").replace(Regex("<[^>]*>"), "").trim()
                        val imgObj = o.optJSONObject("image")
                        val img = imgObj?.optString("original").orEmpty().ifEmpty { imgObj?.optString("medium").orEmpty() }
                        if (n > 0 && name.isNotEmpty()) map[Pair(s, n)] = Triple(name, sum, img)
                    }
                    for (e in allEpisodes) {
                        val hit = map[Pair(e.season, e.number)] ?: continue
                        e.name = hit.first
                        e.summary = hit.second
                        if (hit.third.isNotEmpty()) e.imageUrl = hit.third
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            epAdapter.notifyDataSetChanged()
                            focusedEp?.let { updateFocusedEpisode(it) }
                        }
                    }
                }
            } catch (_: Exception) {}
        }.start()
    }

    inner class EpisodeCardAdapter(
        private val onFocus: (EnrichedEpisode) -> Unit,
        private val onClick: (EnrichedEpisode) -> Unit
    ) : RecyclerView.Adapter<EpisodeCardAdapter.VH>() {

        private var list: List<EnrichedEpisode> = emptyList()
        private var fallbackBg: String = ""

        fun submit(items: List<EnrichedEpisode>, bg: String) {
            list = items
            fallbackBg = bg
            notifyDataSetChanged()
        }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val ivThumb: ImageView = v.findViewById(R.id.ivBackdrop)
            val tvTitle: TextView = v.findViewById(R.id.tvTitle)
            val tvSub: TextView = v.findViewById(R.id.tvSubtitle)
            val progress: View = v.findViewById(R.id.progressBar)
            val tvWatched: ImageView = v.findViewById(R.id.tvWatchedBadge)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_continue_card, parent, false)
            applyRoundedClip(v.findViewById(R.id.ivBackdrop), 12f)
            return VH(v)
        }

        override fun getItemCount(): Int = list.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val ep = list[position]
            holder.tvTitle.typeface = typography.semibold
            holder.tvSub.typeface = typography.regular
            holder.tvTitle.text = "${ep.number}. ${ep.name}"
            holder.tvSub.text = "Season ${ep.season}"
            holder.progress.visibility = View.GONE
            val epWatched = repo.isEpisodeWatched(ep.ep.url)
            holder.tvWatched.visibility = if (epWatched) View.VISIBLE else View.GONE
            holder.ivThumb.alpha = if (epWatched) 0.72f else 1.0f
            ImageLoader.load(holder.ivThumb, ep.imageUrl.ifEmpty { fallbackBg }, cacheDir)

            holder.itemView.setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.06f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(130).start()
                v.z = if (hasFocus) 8f else 0f
                if (hasFocus) onFocus(ep)
            }
            holder.itemView.setOnClickListener { onClick(ep) }
        }
    }
}
