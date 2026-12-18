package com.appletvmedia.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : Activity() {

    private lateinit var typography: Typography
    private lateinit var repo: WebDavRepository
    private lateinit var trakt: TraktClient

    private lateinit var homeScroll: ScrollView
    private lateinit var gridContainer: LinearLayout
    private lateinit var tvGridTitle: TextView
    private lateinit var etSearch: EditText
    private lateinit var rvGrid: RecyclerView

    private lateinit var ivHeroBackdrop: ImageView
    private lateinit var tvHeroTitle: TextView
    private lateinit var tvHeroMeta: TextView
    private lateinit var tvHeroOverview: TextView
    private lateinit var tvHeroPlay: TextView
    private lateinit var btnHeroPlay: LinearLayout
    private lateinit var btnHeroMatch: ImageView
    private lateinit var btnHeroRescan: ImageView

    private lateinit var sectionContinue: LinearLayout
    private lateinit var rvContinue: RecyclerView
    private lateinit var rvMovies: RecyclerView
    private lateinit var rvSeries: RecyclerView
    private var lastTraktSyncMs = 0L
    private val sessionSeed = System.currentTimeMillis()

    private lateinit var continueAdapter: ContinueAdapter
    private lateinit var moviesAdapter: PosterAdapter
    private lateinit var seriesAdapter: PosterAdapter
    private lateinit var gridAdapter: PosterAdapter

    private var moviesList: List<MediaItem> = emptyList()
    private var seriesList: List<MediaItem> = emptyList()
    private var heroItem: MediaItem? = null
    private var pendingDeepLinkUri: android.net.Uri? = null

    private enum class Section { HOME, RECENT, MOVIES, SERIES, SEARCH }
    private var currentSection = Section.HOME

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        typography = Typography(this)
        repo = WebDavRepository(this)
        trakt = TraktClient(this)
        pendingDeepLinkUri = extractDeepLinkUri(intent)

        bindViews()
        setupTypography()
        setupLists()
        loadInitialData()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingDeepLinkUri = extractDeepLinkUri(intent)
        resolvePendingDeepLink()
    }

    override fun onResume() {
        super.onResume()
        if (moviesList.isNotEmpty() || seriesList.isNotEmpty()) {
            repo.applyProgress(moviesList)
            repo.applyProgress(seriesList)
            refreshContinueRow()
            moviesAdapter.notifyItemRangeChanged(0, moviesAdapter.itemCount, Unit)
            seriesAdapter.notifyItemRangeChanged(0, seriesAdapter.itemCount, Unit)
            gridAdapter.notifyItemRangeChanged(0, gridAdapter.itemCount, Unit)
            heroItem?.let { updateHero(it) }
            val now = System.currentTimeMillis()
            if (trakt.isSignedIn && now - lastTraktSyncMs > 15_000L) {
                lastTraktSyncMs = now
                Thread {
                    trakt.syncWithLibrary(repo, moviesList, seriesList)
                    runOnUiThread {
                        refreshContinueRow()
                        moviesAdapter.notifyItemRangeChanged(0, moviesAdapter.itemCount, Unit)
                        seriesAdapter.notifyItemRangeChanged(0, seriesAdapter.itemCount, Unit)
                        gridAdapter.notifyItemRangeChanged(0, gridAdapter.itemCount, Unit)
                    }
                }.start()
            }
        }
    }

    private fun bindViews() {
        homeScroll = findViewById(R.id.homeScroll)
        gridContainer = findViewById(R.id.gridContainer)
        tvGridTitle = findViewById(R.id.tvGridTitle)
        etSearch = findViewById(R.id.etSearch)
        rvGrid = findViewById(R.id.rvGrid)

        ivHeroBackdrop = findViewById(R.id.ivHeroBackdrop)
        tvHeroTitle = findViewById(R.id.tvHeroTitle)
        tvHeroMeta = findViewById(R.id.tvHeroMeta)
        tvHeroOverview = findViewById(R.id.tvHeroOverview)
        tvHeroPlay = findViewById(R.id.tvHeroPlay)
        btnHeroPlay = findViewById(R.id.btnHeroPlay)
        btnHeroMatch = findViewById(R.id.btnHeroMatch)
        btnHeroRescan = findViewById(R.id.btnHeroRescan)

        sectionContinue = findViewById(R.id.sectionContinue)
        rvContinue = findViewById(R.id.rvContinue)
        rvMovies = findViewById(R.id.rvMovies)
        rvSeries = findViewById(R.id.rvSeries)

        val navHome = findViewById<View>(R.id.navHome)
        val navSearch = findViewById<View>(R.id.navSearch)
        val navRecent = findViewById<View>(R.id.navRecent)
        val navMovies = findViewById<View>(R.id.navMovies)
        val navSeries = findViewById<View>(R.id.navSeries)
        val navSettings = findViewById<View>(R.id.navSettings)

        val navItems = listOf(navHome, navSearch, navRecent, navMovies, navSeries, navSettings)
        for (item in navItems) {
            item.setOnFocusChangeListener { v, hasFocus ->
                val vg = v as? android.view.ViewGroup ?: return@setOnFocusChangeListener
                val fg = if (hasFocus) 0xFF000000.toInt() else 0xE6FFFFFF.toInt()
                for (i in 0 until vg.childCount) {
                    when (val child = vg.getChildAt(i)) {
                        is ImageView -> child.setColorFilter(fg)
                        is TextView -> child.setTextColor(fg)
                    }
                }
            }
        }
        updateSidebarNextFocusRight(R.id.btnHeroPlay)

        navHome.isSelected = true
        navHome.requestFocus()
        navHome.setOnClickListener { switchSection(Section.HOME, navHome) }
        navSearch.setOnClickListener { switchSection(Section.SEARCH, navSearch) }
        navRecent.setOnClickListener { switchSection(Section.RECENT, navRecent) }
        navMovies.setOnClickListener { switchSection(Section.MOVIES, navMovies) }
        navSeries.setOnClickListener { switchSection(Section.SERIES, navSeries) }
        navSettings.setOnClickListener { showSyncDialog() }

        btnHeroPlay.setOnClickListener { heroItem?.let { openMedia(it) } }
        btnHeroPlay.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.10f else 1.0f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }
        btnHeroMatch.setOnClickListener { heroItem?.let { showEditMatchDialog(it) } }
        btnHeroMatch.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.12f else 1.0f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }
        btnHeroRescan.setOnClickListener { triggerRescan() }
        btnHeroRescan.setOnFocusChangeListener { v, hasFocus ->
            val s = if (hasFocus) 1.12f else 1.0f
            v.animate().scaleX(s).scaleY(s).setDuration(120).start()
        }

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim().orEmpty()
                val all = moviesList + seriesList
                gridAdapter.submit(if (q.isEmpty()) all else all.filter { it.title.contains(q, ignoreCase = true) })
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun setupTypography() {
        findViewById<TextView>(R.id.tvNavSearch).typeface = typography.medium
        findViewById<TextView>(R.id.tvNavHome).typeface = typography.semibold
        findViewById<TextView>(R.id.tvSidebarLibraryHeader).typeface = typography.semibold
        findViewById<TextView>(R.id.tvNavRecent).typeface = typography.medium
        findViewById<TextView>(R.id.tvNavMovies).typeface = typography.medium
        findViewById<TextView>(R.id.tvNavSeries).typeface = typography.medium
        findViewById<TextView>(R.id.tvNavSettings).typeface = typography.medium

        tvHeroTitle.typeface = typography.displayBold
        tvHeroMeta.typeface = typography.medium
        tvHeroOverview.typeface = typography.regular
        tvHeroPlay.typeface = typography.semibold

        findViewById<TextView>(R.id.tvHeaderContinue).typeface = typography.displaySemibold
        findViewById<TextView>(R.id.tvHeaderMovies).typeface = typography.displaySemibold
        findViewById<TextView>(R.id.tvHeaderSeries).typeface = typography.displaySemibold
        tvGridTitle.typeface = typography.displayBold
    }

    private fun setupLists() {
        continueAdapter = ContinueAdapter(typography, cacheDir, ::updateHero, ::resumeMedia, ::showEditMatchDialog)
        moviesAdapter = PosterAdapter(typography, cacheDir, ::updateHero, ::openMedia, ::showEditMatchDialog)
        seriesAdapter = PosterAdapter(typography, cacheDir, ::updateHero, ::openMedia, ::showEditMatchDialog)
        gridAdapter = PosterAdapter(typography, cacheDir, ::updateHero, ::openMedia, ::showEditMatchDialog)

        rvContinue.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvContinue.adapter = continueAdapter

        rvMovies.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvMovies.adapter = moviesAdapter

        rvSeries.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvSeries.adapter = seriesAdapter

        rvGrid.layoutManager = GridLayoutManager(this, 5)
        rvGrid.adapter = gridAdapter
    }

    private fun loadInitialData() {
        val (cachedMovies, cachedSeries) = repo.loadCachedLibrary()
        if (cachedMovies.isNotEmpty() || cachedSeries.isNotEmpty()) {
            applyLibrary(cachedMovies, cachedSeries)
            Thread {
                repo.backfillMissingMetadata(moviesList, seriesList) { m, s ->
                    runOnUiThread { applyLibrary(m, s) }
                }
            }.start()
            if (trakt.isSignedIn) {
                lastTraktSyncMs = System.currentTimeMillis()
                Thread {
                    trakt.syncWithLibrary(repo, moviesList, seriesList)
                    runOnUiThread {
                        refreshContinueRow()
                        moviesAdapter.notifyDataSetChanged()
                        seriesAdapter.notifyDataSetChanged()
                    }
                }.start()
            }
        } else {
            triggerRescan()
        }
    }

    private fun triggerRescan() {
        android.widget.Toast.makeText(this, "Scanning WebDAV…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            repo.scanLibrary { movies, series ->
                runOnUiThread {
                    applyLibrary(movies, series)
                    android.widget.Toast.makeText(
                        this,
                        "Library updated: ${movies.size} movies · ${series.size} shows",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }.start()
    }

    private fun applyLibrary(movies: List<MediaItem>, series: List<MediaItem>) {
        moviesList = movies
        seriesList = series
        val homeMovies = movies.filter { !it.isWatched }.shuffled(java.util.Random(sessionSeed)) +
            movies.filter { it.isWatched }.shuffled(java.util.Random(sessionSeed + 1))
        val homeSeries = series.filter { !it.isWatched }.shuffled(java.util.Random(sessionSeed + 2)) +
            series.filter { it.isWatched }.shuffled(java.util.Random(sessionSeed + 3))
        moviesAdapter.submit(homeMovies)
        seriesAdapter.submit(homeSeries)
        refreshContinueRow()
        val curHero = heroItem
        val updated = curHero?.let { cur -> (movies + series).firstOrNull { it.id == cur.id } }
        val heroPool = (homeMovies + homeSeries)
            .filter { !it.isWatched && it.backdropUrl.isNotEmpty() && it.overview.isNotEmpty() }
            .ifEmpty { (homeMovies + homeSeries).filter { it.backdropUrl.isNotEmpty() } }
            .ifEmpty { homeMovies + homeSeries }
            .shuffled(java.util.Random(sessionSeed + 7))
        val pick = updated ?: heroPool.firstOrNull()
        pick?.let { updateHero(it) }
        if (currentSection != Section.HOME) {
            refreshGrid()
        }
        resolvePendingDeepLink()
    }

    private fun extractDeepLinkUri(intent: Intent?): android.net.Uri? =
        intent?.data?.takeIf { it.scheme == "appletvmedia" && it.host == "continue" }

    private fun resolvePendingDeepLink() {
        val uri = pendingDeepLinkUri ?: return
        val all = moviesList + seriesList
        if (all.isEmpty()) return
        val targetId = uri.getQueryParameter("id")?.trim().orEmpty()
        val rawTitle = uri.getQueryParameter("title")?.trim().orEmpty()
        val targetTitle = rawTitle.substringBefore(" · ").trim().ifEmpty { rawTitle }
        val match = (if (targetId.isNotEmpty()) all.firstOrNull { it.id == targetId } else null)
            ?: if (targetTitle.isNotEmpty()) {
                all.firstOrNull { it.title.equals(targetTitle, ignoreCase = true) }
                    ?: all.firstOrNull { it.title.contains(targetTitle, ignoreCase = true) }
            } else null
        pendingDeepLinkUri = null
        if (match != null) {
            resumeMedia(match)
        }
    }

    private fun refreshContinueRow() {
        val cw = (moviesList + seriesList)
            .filter { !it.isWatched && it.positionMs > 1000L }
            .sortedByDescending { it.lastPlayedAt }
        sectionContinue.visibility = if (cw.isEmpty()) View.GONE else View.VISIBLE
        continueAdapter.submit(cw)
        for (item in cw.take(3).reversed()) {
            val leftMin = if (item.durationMs > item.positionMs) (item.durationMs - item.positionMs) / 60000L else 0L
            val sub = listOfNotNull(
                item.lastEpisodeLabel.takeIf { it.isNotEmpty() },
                if (leftMin > 0L) "${leftMin}m left" else null,
                "Media"
            ).joinToString(" · ")
            sendBroadcast(
                Intent("com.appletvlauncher.tv.UPDATE_CONTINUE")
                    .setPackage("com.appletvlauncher.tv")
                    .putExtra("packageName", packageName)
                    .putExtra("title", item.title)
                    .putExtra("subtitle", sub)
                    .putExtra("artUrl", item.backdropUrl.ifEmpty { item.posterUrl })
                    .putExtra("intentUri", buildContinueIntentUri(this, item.id, item.title))
            )
        }
    }

    private fun updateHero(item: MediaItem) {
        heroItem = item
        tvHeroTitle.text = item.title
        val typeStr = if (item.isSeries) "TV Show" else "Movie"
        tvHeroMeta.text = listOfNotNull(
            typeStr,
            item.genre.takeIf { it.isNotEmpty() },
            item.year.takeIf { it.isNotEmpty() },
            item.runtime.takeIf { it.isNotEmpty() }
        ).joinToString(" · ")
        tvHeroOverview.text = item.overview.ifEmpty {
            if (item.posterUrl.isEmpty() && item.rawName.isNotEmpty()) item.rawName
            else "PikPak WebDAV · Ready to stream"
        }
        tvHeroPlay.text = if (item.positionMs > 5000L) "Resume" else "Play"
        tvHeroPlay.requestLayout()
        btnHeroPlay.requestLayout()
        val bg = item.backdropUrl.ifEmpty { item.posterUrl }
        ImageLoader.load(ivHeroBackdrop, bg, cacheDir)
    }

    private fun switchSection(sec: Section, activeView: View) {
        currentSection = sec
        listOf(R.id.navHome, R.id.navSearch, R.id.navRecent, R.id.navMovies, R.id.navSeries).forEach { id ->
            findViewById<View>(id).isSelected = (findViewById<View>(id) == activeView)
        }
        if (sec == Section.HOME) {
            homeScroll.visibility = View.VISIBLE
            gridContainer.visibility = View.GONE
            updateSidebarNextFocusRight(R.id.btnHeroPlay)
        } else {
            homeScroll.visibility = View.GONE
            gridContainer.visibility = View.VISIBLE
            etSearch.visibility = if (sec == Section.SEARCH) View.VISIBLE else View.GONE
            updateSidebarNextFocusRight(R.id.rvGrid)
            refreshGrid()
            if (sec == Section.SEARCH) etSearch.requestFocus() else rvGrid.requestFocus()
        }
    }

    private fun updateSidebarNextFocusRight(targetId: Int) {
        listOf(R.id.navHome, R.id.navSearch, R.id.navRecent, R.id.navMovies, R.id.navSeries, R.id.navSettings).forEach { id ->
            findViewById<View>(id).nextFocusRightId = targetId
        }
    }

    private fun refreshGrid() {
        when (currentSection) {
            Section.RECENT -> {
                tvGridTitle.text = "Recently Added"
                gridAdapter.submit((moviesList + seriesList).sortedByDescending { it.year.toIntOrNull() ?: 0 }.take(40))
            }
            Section.MOVIES -> {
                tvGridTitle.text = "Movies"
                gridAdapter.submit(moviesList)
            }
            Section.SERIES -> {
                tvGridTitle.text = "TV Shows"
                gridAdapter.submit(seriesList)
            }
            Section.SEARCH -> {
                tvGridTitle.text = "Search"
                val q = etSearch.text?.toString()?.trim().orEmpty()
                val all = moviesList + seriesList
                gridAdapter.submit(if (q.isEmpty()) all else all.filter { it.title.contains(q, ignoreCase = true) })
            }
            Section.HOME -> {}
        }
    }

    private fun resumeMedia(item: MediaItem) {
        val (epUrl, epTitle) = repo.lastEpisode(item.id)
        val art = item.backdropUrl.ifEmpty { item.posterUrl }
        if (item.isSeries && epUrl.isNotEmpty() && item.positionMs > 1000L) {
            PlaybackQueue.episodes = item.episodes.map { EpisodeItem("${item.title} · ${it.title}", it.url) }
            PlaybackQueue.index = item.episodes.indexOfFirst { it.url == epUrl }
            launchPlayer(item.id, epTitle.ifEmpty { item.title }, epUrl, item.positionMs, true, art)
        } else if (epUrl.isNotEmpty() && item.positionMs > 1000L) {
            PlaybackQueue.episodes = emptyList()
            PlaybackQueue.index = -1
            launchPlayer(item.id, epTitle.ifEmpty { item.title }, epUrl, item.positionMs, item.isSeries, art)
        } else {
            openMedia(item)
        }
    }

    private fun openMedia(item: MediaItem) {
        val art = item.backdropUrl.ifEmpty { item.posterUrl }
        if (item.isSeries) {
            SelectedMediaHolder.item = item
            startActivity(Intent(this, DetailActivity::class.java))
        } else if (item.episodes.size > 1) {
            PlaybackQueue.episodes = emptyList()
            PlaybackQueue.index = -1
            val labels = item.episodes.map { it.title }
            TvMenuDialog.showOptions(this, "${item.title} · Choose Format", labels) { which ->
                val ep = item.episodes[which]
                launchPlayer(item.id, "${item.title} · ${ep.title}", ep.url, item.positionMs, false, art)
            }
        } else {
            PlaybackQueue.episodes = emptyList()
            PlaybackQueue.index = -1
            launchPlayer(item.id, item.title, item.streamUrl, item.positionMs, false, art)
        }
    }

    private fun launchPlayer(id: String, title: String, url: String, posMs: Long, isSeries: Boolean = false, artUrl: String = "") {
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("id", id)
                .putExtra("title", title)
                .putExtra("url", url)
                .putExtra("pos", posMs)
                .putExtra("isSeries", isSeries)
                .putExtra("art", artUrl)
        )
    }

    private fun showSyncDialog() {
        when {
            !trakt.isConfigured -> showTraktSetupQrDialog()
            !trakt.isSignedIn -> showTraktDeviceQrDialog()
            else -> {
                TvMenuDialog.showOptions(
                    this,
                    "Trakt & Sync · ${moviesList.size} Movies · ${seriesList.size} Shows",
                    listOf("Sync Trakt Now", "Rescan Library (${repo.host})", "Sign Out Trakt")
                ) { which ->
                    when (which) {
                        0 -> Thread {
                            val res = trakt.syncWithLibrary(repo, moviesList, seriesList)
                            runOnUiThread {
                                refreshContinueRow()
                                moviesAdapter.notifyDataSetChanged()
                                seriesAdapter.notifyDataSetChanged()
                                if (currentSection != Section.HOME) refreshGrid()
                                TvMenuDialog.showMessage(
                                    this,
                                    "Trakt Synced",
                                    "Watched synced: ${res.watchedMatched}\nContinue Watching synced: ${res.continueMatched}",
                                    "OK"
                                )
                            }
                        }.start()
                        1 -> triggerRescan()
                        2 -> trakt.signOut()
                    }
                }
            }
        }
    }

    private fun showTraktSetupQrDialog() {
        val setupUrl = "http://${TraktClient.getLocalIpAddress()}:8765"
        val qrBmp = TraktClient.makeQrBitmap(setupUrl, 340)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding(40, 24, 40, 16)
        }
        val iv = ImageView(this).apply {
            setImageBitmap(qrBmp)
            layoutParams = LinearLayout.LayoutParams(340, 340)
        }
        val tv = TextView(this).apply {
            text = "Scan QR on your phone (same Wi-Fi) or open:\n$setupUrl\n\nPaste your Trakt Client ID & Secret once, then you'll get the Trakt login QR."
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            setPadding(0, 18, 0, 0)
        }
        container.addView(iv)
        container.addView(tv)

        var dialog: AlertDialog? = null
        val server = trakt.startSetupServer {
            runOnUiThread {
                dialog?.dismiss()
                showTraktDeviceQrDialog()
            }
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Connect Trakt · Step 1 of 2")
            .setView(container)
            .setNeutralButton("Rescan WebDAV") { _, _ -> triggerRescan() }
            .setNegativeButton("Close", null)
            .setOnDismissListener { try { server?.close() } catch (_: Exception) {} }
            .show()
    }

    private fun showTraktDeviceQrDialog() {
        val loading = AlertDialog.Builder(this)
            .setTitle("Trakt Sign-In")
            .setMessage("Requesting Trakt QR code...")
            .setNegativeButton("Cancel", null)
            .show()

        Thread {
            val info = trakt.requestDeviceCode()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loading.dismiss()
                if (info == null) {
                    AlertDialog.Builder(this)
                        .setTitle("Trakt Error")
                        .setMessage("Could not get Trakt device code. Check your Client ID & Secret.")
                        .setPositiveButton("Reconfigure") { _, _ ->
                            trakt.clientId = ""
                            trakt.clientSecret = ""
                            showTraktSetupQrDialog()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                    return@runOnUiThread
                }

                val activateUrl = "${info.verificationUrl}?code=${info.userCode}"
                val qrBmp = TraktClient.makeQrBitmap(activateUrl, 340)
                val container = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                    setPadding(40, 24, 40, 16)
                }
                val iv = ImageView(this).apply {
                    setImageBitmap(qrBmp)
                    layoutParams = LinearLayout.LayoutParams(340, 340)
                }
                val tv = TextView(this).apply {
                    text = "Scan QR to authorize Trakt\nCode: ${info.userCode}\n(${info.verificationUrl})"
                    textSize = 15f
                    gravity = android.view.Gravity.CENTER
                    setPadding(0, 18, 0, 0)
                }
                container.addView(iv)
                container.addView(tv)

                var cancelled = false
                val dialog = AlertDialog.Builder(this)
                    .setTitle("Sign In to Trakt")
                    .setView(container)
                    .setNegativeButton("Cancel") { _, _ -> cancelled = true }
                    .setOnDismissListener { cancelled = true }
                    .show()

                Thread {
                    val deadline = System.currentTimeMillis() + info.expiresIn * 1000L
                    while (!cancelled && System.currentTimeMillis() < deadline) {
                        Thread.sleep((info.interval.coerceAtLeast(5)) * 1000L)
                        if (cancelled) break
                        if (trakt.pollDeviceToken(info.deviceCode)) {
                            val res = trakt.syncWithLibrary(repo, moviesList, seriesList)
                            runOnUiThread {
                                dialog.dismiss()
                                refreshContinueRow()
                                moviesAdapter.notifyDataSetChanged()
                                seriesAdapter.notifyDataSetChanged()
                                AlertDialog.Builder(this)
                                    .setTitle("Trakt Connected!")
                                    .setMessage("Watched synced: ${res.watchedMatched}\nContinue Watching synced: ${res.continueMatched}")
                                    .setPositiveButton("OK", null)
                                    .show()
                            }
                            break
                        }
                    }
                }.start()
            }
        }.start()
    }

    private fun TextView.textSize(sp: Float) { textSize = sp }
    private fun spToPx(): Float = 14f

    private fun showEditMatchDialog(item: MediaItem, searchQuery: String = item.title) {
        val loadingDialog = TvMenuDialog.showMessage(
            this,
            "Match Metadata · ${item.title}",
            "Searching matches for \"$searchQuery\"...",
            "Cancel"
        )

        Thread {
            val candidates = repo.searchCandidates(searchQuery, item.isSeries)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                loadingDialog.dismiss()
                if (candidates.isEmpty()) {
                    showCustomMatchQueryDialog(item, searchQuery, "No matches found for \"$searchQuery\".")
                    return@runOnUiThread
                }
                val watchedLabel = if (item.isWatched) "Mark as Unwatched" else "Mark as Watched"
                val labels = candidates.map { c ->
                    val yr = if (c.year.isNotEmpty()) " (${c.year})" else ""
                    val info = if (c.subtitle.isNotEmpty()) "\n${c.subtitle}" else ""
                    "${c.title}$yr$info"
                } + listOf(
                    "Search Different Title…",
                    "Use Local Metadata · Keep filename",
                    watchedLabel
                )

                TvMenuDialog.showOptions(this, "Choose Match · ${item.rawName}", labels) { which ->
                    when (which) {
                        candidates.size -> {
                            showCustomMatchQueryDialog(item, searchQuery)
                            return@showOptions
                        }
                        candidates.size + 1 -> repo.useLocalMetadata(item, moviesList, seriesList)
                        candidates.size + 2 -> {
                            val next = !item.isWatched
                            repo.setWatched(item.id, next)
                            item.isWatched = next
                            if (next) item.positionMs = 0L
                            refreshContinueRow()
                        }
                        else -> repo.applyCandidate(item, candidates[which], moviesList, seriesList)
                    }
                    refreshItemInPlace(item)
                }
            }
        }.start()
    }

    private fun refreshItemInPlace(item: MediaItem) {
        continueAdapter.refreshItem(item.id)
        moviesAdapter.refreshItem(item.id)
        seriesAdapter.refreshItem(item.id)
        gridAdapter.refreshItem(item.id)
        if (heroItem?.id == item.id) updateHero(item)
    }

    private fun showCustomMatchQueryDialog(item: MediaItem, currentQuery: String, hintMessage: String? = null) {
        val input = EditText(this).apply {
            setText(currentQuery)
            setSelection(text.length)
            hint = "Enter title (e.g. Crashing 2016)"
        }
        val builder = AlertDialog.Builder(this)
            .setTitle("Search Metadata · ${item.rawName}")
            .setView(input)
            .setPositiveButton("Search") { _, _ ->
                val q = input.text?.toString()?.trim().orEmpty()
                if (q.isNotEmpty()) showEditMatchDialog(item, q)
            }
            .setNeutralButton("Use Local Info") { _, _ ->
                repo.useLocalMetadata(item, moviesList, seriesList)
                refreshItemInPlace(item)
            }
            .setNegativeButton("Cancel", null)
        if (hintMessage != null) builder.setMessage(hintMessage)
        builder.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val focused = currentFocus
            val sidebar = findViewById<LinearLayout>(R.id.sidebar)
            val inSidebar = focused != null && focused.parent === sidebar

            if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && inSidebar) {
                val moved = if (currentSection == Section.HOME) {
                    btnHeroPlay.requestFocus() ||
                        (rvContinue.getChildAt(0)?.requestFocus() == true) ||
                        (rvMovies.getChildAt(0)?.requestFocus() == true)
                } else {
                    (rvGrid.getChildAt(0)?.requestFocus() == true) ||
                        (etSearch.visibility == View.VISIBLE && etSearch.requestFocus())
                }
                if (moved) return true
            }

            if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !inSidebar && focused != null) {
                val atLeftEdge = when {
                    focused === btnHeroPlay || focused === etSearch -> true
                    focused.parent === rvContinue -> rvContinue.getChildAdapterPosition(focused) == 0
                    focused.parent === rvMovies -> rvMovies.getChildAdapterPosition(focused) == 0
                    focused.parent === rvSeries -> rvSeries.getChildAdapterPosition(focused) == 0
                    focused.parent === rvGrid -> rvGrid.getChildAdapterPosition(focused) % 4 == 0
                    else -> false
                }
                if (atLeftEdge) {
                    val activeId = when (currentSection) {
                        Section.HOME -> R.id.navHome
                        Section.RECENT -> R.id.navRecent
                        Section.MOVIES -> R.id.navMovies
                        Section.SERIES -> R.id.navSeries
                        Section.SEARCH -> R.id.navSearch
                    }
                    findViewById<View>(activeId).requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU && heroItem != null) {
            heroItem?.let { showEditMatchDialog(it) }
            return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && currentSection != Section.HOME) {
            switchSection(Section.HOME, findViewById(R.id.navHome))
            findViewById<View>(R.id.navHome).requestFocus()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

fun buildContinueIntentUri(context: android.content.Context, id: String, title: String): String {
    val uri = android.net.Uri.Builder()
        .scheme("appletvmedia")
        .authority("continue")
        .appendQueryParameter("id", id)
        .appendQueryParameter("title", title)
        .build()
    return Intent(Intent.ACTION_VIEW, uri)
        .setPackage(context.packageName)
        .toUri(Intent.URI_INTENT_SCHEME)
}
