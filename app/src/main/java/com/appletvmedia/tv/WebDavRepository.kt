package com.appletvmedia.tv

import android.content.Context
import android.net.Uri
import android.util.Base64
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object SharedHttp {
    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val all = InetAddress.getAllByName(hostname).toList()
                val v4 = all.filterIsInstance<Inet4Address>()
                return v4.ifEmpty { all }
            }
        })
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()
}

class WebDavRepository(private val context: Context) {

    private val prefs = context.getSharedPreferences("appletvmedia_prefs", Context.MODE_PRIVATE)
    private val cacheFile = File(context.cacheDir, "library_v1.json")
    private val scraperPool = Executors.newFixedThreadPool(8)
    private val httpClient = SharedHttp.client

    companion object {
        private const val TMDB_API_KEY = "3f703d70b6fbebc91c2ce9d303c8d73a"
        private const val TMDB_IMG = "https://image.tmdb.org/t/p"
    }

    data class MatchCandidate(
        val title: String,
        val year: String,
        val subtitle: String,
        val posterUrl: String,
        val backdropUrl: String,
        val overview: String,
        val genre: String,
        val runtime: String = ""
    )

    fun searchCandidates(query: String, isSeries: Boolean): List<MatchCandidate> {
        val out = mutableListOf<MatchCandidate>()
        val seen = HashSet<String>()
        val q = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
        if (q.isEmpty()) return out

        fun addCandidate(c: MatchCandidate) {
            val key = "${c.title.lowercase().trim()}|${c.year}"
            if (c.title.isNotBlank() && seen.add(key)) out.add(c)
        }

        try {
            val kind = if (isSeries) "tv" else "movie"
            val tmdbReq = Request.Builder()
                .url("https://api.themoviedb.org/3/search/$kind?api_key=$TMDB_API_KEY&query=$q&include_adult=false")
                .build()
            httpClient.newCall(tmdbReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results")
                    if (arr != null) {
                        for (i in 0 until minOf(8, arr.length())) {
                            val o = arr.getJSONObject(i)
                            val title = (if (isSeries) o.optString("name") else o.optString("title")).trim()
                            val posterPath = o.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" } ?: continue
                            val backdropPath = o.optString("backdrop_path").takeIf { it.isNotEmpty() && it != "null" }
                            val date = if (isSeries) o.optString("first_air_date") else o.optString("release_date")
                            val year = date.take(4)
                            val poster = "$TMDB_IMG/w500$posterPath"
                            val backdrop = if (backdropPath != null) "$TMDB_IMG/w1280$backdropPath" else poster
                            val overview = o.optString("overview").trim()
                            val sub = listOfNotNull(year.ifEmpty { null }, "TMDB").joinToString(" · ")
                            addCandidate(MatchCandidate(title, year, sub, poster, backdrop, overview, ""))
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        if (isSeries) {
            try {
                val req = Request.Builder().url("https://api.tvmaze.com/search/shows?q=$q").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONArray(resp.body?.string().orEmpty())
                        for (i in 0 until minOf(8, arr.length())) {
                            val obj = arr.getJSONObject(i).optJSONObject("show") ?: continue
                            val name = obj.optString("name").trim()
                            val year = obj.optString("premiered").take(4)
                            val img = obj.optJSONObject("image")
                            val poster = img?.optString("original").orEmpty().ifEmpty { img?.optString("medium").orEmpty() }
                            val genresArr = obj.optJSONArray("genres")
                            val genre = if (genresArr != null && genresArr.length() > 0) {
                                (0 until minOf(2, genresArr.length())).joinToString(" · ") { genresArr.getString(it) }
                            } else ""
                            val overview = obj.optString("summary").replace(Regex("<[^>]*>"), "").trim()
                            val sub = listOfNotNull(
                                year.ifEmpty { null },
                                "TVMaze",
                                genre.ifEmpty { null }
                            ).joinToString(" · ")
                            addCandidate(MatchCandidate(name, year, sub, poster, poster, overview, genre))
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        try {
            val imdbReq = Request.Builder().url("https://v3.sg.media-imdb.com/suggestion/x/$q.json").build()
            httpClient.newCall(imdbReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("d")
                    if (arr != null) {
                        for (i in 0 until minOf(8, arr.length())) {
                            val o = arr.getJSONObject(i)
                            val title = o.optString("l").trim()
                            val imgUrl = o.optJSONObject("i")?.optString("imageUrl").orEmpty()
                            if (title.isEmpty() || imgUrl.isEmpty()) continue
                            val year = o.optInt("y", 0).takeIf { it > 0 }?.toString() ?: ""
                            val kind = o.optString("q").ifEmpty { if (isSeries) "TV" else "Movie" }
                            val cast = o.optString("s")
                            val overview = ""
                            val sub = listOfNotNull(
                                year.ifEmpty { null },
                                "IMDb ($kind)",
                                cast.takeIf { it.isNotEmpty() }
                            ).joinToString(" · ")
                            addCandidate(
                                MatchCandidate(
                                    title = title,
                                    year = year,
                                    subtitle = sub,
                                    posterUrl = imgUrl.replace("._V1_.", "._V1_UX600."),
                                    backdropUrl = imgUrl.replace("._V1_.", "._V1_UX1080."),
                                    overview = overview,
                                    genre = ""
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        try {
            val entity = if (isSeries) "tvSeason" else "movie"
            val itunesReq = Request.Builder().url("https://itunes.apple.com/search?term=$q&entity=$entity&limit=6").build()
            httpClient.newCall(itunesReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val title = o.optString("collectionName").ifEmpty { o.optString("trackName") }.trim()
                            val art = o.optString("artworkUrl100")
                            if (title.isEmpty() || art.isEmpty()) continue
                            val year = o.optString("releaseDate").take(4)
                            val genre = o.optString("primaryGenreName")
                            val desc = o.optString("longDescription").ifEmpty { o.optString("shortDescription") }
                            val ms = o.optLong("trackTimeMillis", 0L)
                            val runtime = if (ms > 0L) "${(ms / 60000L) / 60}h ${(ms / 60000L) % 60}m" else ""
                            val sub = listOfNotNull(year.ifEmpty { null }, "Apple TV", genre.ifEmpty { null }).joinToString(" · ")
                            addCandidate(
                                MatchCandidate(
                                    title = title,
                                    year = year,
                                    subtitle = sub,
                                    posterUrl = art.replace("100x100bb", "600x900bb"),
                                    backdropUrl = art.replace("100x100bb", "1280x720bb"),
                                    overview = desc,
                                    genre = genre,
                                    runtime = runtime
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        for (concertEntity in listOf("musicVideo", "album")) {
            try {
                val cReq = Request.Builder().url("https://itunes.apple.com/search?term=$q&entity=$concertEntity&limit=5").build()
                httpClient.newCall(cReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val title = o.optString("collectionName").ifEmpty { o.optString("trackName") }.trim()
                                val artist = o.optString("artistName").trim()
                                val art = o.optString("artworkUrl100")
                                if (title.isEmpty() || art.isEmpty()) continue
                                val year = o.optString("releaseDate").take(4)
                                val genre = o.optString("primaryGenreName").ifEmpty { "Concert" }
                                val displayTitle = if (artist.isNotEmpty() && !title.contains(artist, ignoreCase = true)) "$artist: $title" else title
                                val sub = listOfNotNull(year.ifEmpty { null }, "Apple Music", genre, artist.takeIf { it.isNotEmpty() }).joinToString(" · ")
                                addCandidate(
                                    MatchCandidate(
                                        title = displayTitle,
                                        year = year,
                                        subtitle = sub,
                                        posterUrl = art.replace("100x100bb", "600x900bb"),
                                        backdropUrl = art.replace("100x100bb", "1280x720bb"),
                                        overview = if (artist.isNotEmpty()) "$artist · $title" else title,
                                        genre = genre
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        try {
            val mbReq = Request.Builder()
                .url("https://musicbrainz.org/ws/2/release-group/?query=$q&limit=5&fmt=json")
                .header("User-Agent", "AppleTVMedia/1.0 (https://github.com)")
                .build()
            httpClient.newCall(mbReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("release-groups")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val mbid = o.optString("id")
                            val title = o.optString("title").trim()
                            if (mbid.isEmpty() || title.isEmpty()) continue
                            val year = o.optString("first-release-date").take(4)
                            val artistArr = o.optJSONArray("artist-credit")
                            val artist = if (artistArr != null && artistArr.length() > 0) {
                                artistArr.getJSONObject(0).optString("name")
                            } else ""
                            val type = o.optString("primary-type").ifEmpty { "Concert" }
                            val cover = "https://coverartarchive.org/release-group/$mbid/front-500"
                            val displayTitle = if (artist.isNotEmpty() && !title.contains(artist, ignoreCase = true)) "$artist: $title" else title
                            val sub = listOfNotNull(year.ifEmpty { null }, "MusicBrainz ($type)", artist.takeIf { it.isNotEmpty() }).joinToString(" · ")
                            addCandidate(
                                MatchCandidate(
                                    title = displayTitle,
                                    year = year,
                                    subtitle = sub,
                                    posterUrl = cover,
                                    backdropUrl = cover,
                                    overview = if (artist.isNotEmpty()) "$artist · $title ($type)" else "$title ($type)",
                                    genre = "Concert"
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        try {
            val wikiReq = Request.Builder()
                .url("https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$q&gsrlimit=5&prop=pageimages|extracts&pithumbsize=800&exintro=1&explaintext=1&exchars=240&format=json")
                .header("User-Agent", "AppleTVMedia/1.0 (https://github.com)")
                .build()
            httpClient.newCall(wikiReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val pages = JSONObject(resp.body?.string().orEmpty())
                        .optJSONObject("query")
                        ?.optJSONObject("pages")
                    if (pages != null) {
                        val keys = pages.keys()
                        while (keys.hasNext()) {
                            val o = pages.getJSONObject(keys.next())
                            val title = o.optString("title").trim()
                            val thumb = o.optJSONObject("thumbnail")?.optString("source").orEmpty()
                            val extract = o.optString("extract").trim()
                            if (title.isEmpty()) continue
                            val yearMatch = Regex("\\b(19\\d{2}|20\\d{2})\\b").find(extract)?.value ?: ""
                            addCandidate(
                                MatchCandidate(
                                    title = title,
                                    year = yearMatch,
                                    subtitle = listOfNotNull(yearMatch.ifEmpty { null }, "Wikipedia").joinToString(" · "),
                                    posterUrl = thumb,
                                    backdropUrl = thumb,
                                    overview = extract,
                                    genre = "Concert"
                                )
                            )
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        return out
    }

    fun applyCandidate(item: MediaItem, c: MatchCandidate, movies: List<MediaItem>, series: List<MediaItem>) {
        prefs.edit()
            .remove("local_${item.id}")
            .putString("override_${item.id}", c.title)
            .apply()
        item.title = c.title
        item.year = c.year
        item.posterUrl = c.posterUrl
        item.backdropUrl = c.backdropUrl
        if (c.overview.isNotEmpty()) item.overview = c.overview
        if (c.genre.isNotEmpty()) item.genre = c.genre
        if (c.runtime.isNotEmpty()) item.runtime = c.runtime
        saveLibraryCache(movies, series)
    }

    fun useLocalMetadata(item: MediaItem, movies: List<MediaItem>, series: List<MediaItem>) {
        prefs.edit()
            .putBoolean("local_${item.id}", true)
            .remove("override_${item.id}")
            .apply()
        val (cleanName, year) = cleanTitleAndYear(item.rawName)
        item.title = cleanName.ifEmpty { item.rawName }
        item.year = year
        item.posterUrl = ""
        item.backdropUrl = ""
        item.overview = ""
        item.genre = if (item.isSeries) "Series" else "Video"
        item.runtime = ""
        saveLibraryCache(movies, series)
    }

    fun fixMatch(item: MediaItem, query: String, movies: List<MediaItem>, series: List<MediaItem>) {
        prefs.edit().putString("override_${item.id}", query).apply()
        item.title = query
        item.posterUrl = ""
        item.backdropUrl = ""
        item.overview = ""
        item.genre = ""
        item.year = ""
        scrapeMetadata(item)
        saveLibraryCache(movies, series)
    }

    private val defaultHost: String by lazy { context.getString(R.string.default_dav_host) }
    private val defaultUser: String by lazy { context.getString(R.string.default_dav_user) }
    private val defaultPass: String by lazy { context.getString(R.string.default_dav_pass) }

    val host: String get() = prefs.getString("dav_host", defaultHost) ?: defaultHost
    val username: String get() = prefs.getString("dav_user", defaultUser) ?: defaultUser
    val password: String get() = prefs.getString("dav_pass", defaultPass) ?: defaultPass

    fun authHeader(): String {
        val raw = "$username:$password"
        return "Basic " + Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    }

    fun loadCachedLibrary(): Pair<List<MediaItem>, List<MediaItem>> {
        val raw = try {
            if (cacheFile.exists()) cacheFile.readText() else return Pair(emptyList(), emptyList())
        } catch (_: Exception) {
            return Pair(emptyList(), emptyList())
        }
        return try {
            val root = JSONObject(raw)
            val movies = parseJsonList(root.optJSONArray("movies"))
            val series = parseJsonList(root.optJSONArray("series"))
            applyProgress(movies)
            applyProgress(series)
            Pair(smartSort(groupDuplicateMovies(movies)), smartSort(mergeDuplicateSeries(series)))
        } catch (_: Exception) {
            Pair(emptyList(), emptyList())
        }
    }

    fun saveProgress(id: String, positionMs: Long, durationMs: Long, epUrl: String = "", epTitle: String = "") {
        val ed = prefs.edit()
            .remove("watched_$id")
            .putLong("pos_$id", positionMs)
            .putLong("dur_$id", durationMs)
            .putLong("ts_$id", System.currentTimeMillis())
        if (epUrl.isNotEmpty()) ed.putString("ep_url_$id", epUrl)
        if (epTitle.isNotEmpty()) ed.putString("ep_title_$id", epTitle)
        ed.apply()
    }

    fun lastEpisode(id: String): Pair<String, String> = Pair(
        prefs.getString("ep_url_$id", "") ?: "",
        prefs.getString("ep_title_$id", "") ?: ""
    )

    fun setEpisodeWatched(epUrl: String, watched: Boolean) {
        if (epUrl.isEmpty()) return
        prefs.edit().putBoolean("ep_watched_${epUrl.hashCode()}", watched).apply()
    }

    fun isEpisodeWatched(epUrl: String): Boolean =
        epUrl.isNotEmpty() && prefs.getBoolean("ep_watched_${epUrl.hashCode()}", false)

    fun setWatched(id: String, watched: Boolean) {
        val ed = prefs.edit().putBoolean("watched_$id", watched)
        if (watched) {
            ed.remove("pos_$id")
        } else {
            ed.remove("pos_$id").remove("dur_$id")
        }
        ed.apply()
    }

    private fun formatEpisodeLabel(raw: String): String {
        if (raw.isEmpty()) return ""
        val (s, e) = OpenSubtitlesClient.parseSeasonEpisode(raw)
        return if (s > 0 && e > 0) "S$s · E$e" else ""
    }

    fun applyProgress(items: List<MediaItem>) {
        for (item in items) {
            item.positionMs = prefs.getLong("pos_${item.id}", 0L)
            item.durationMs = prefs.getLong("dur_${item.id}", 0L)
            item.lastPlayedAt = prefs.getLong("ts_${item.id}", 0L)
            item.lastEpisodeLabel = if (item.isSeries) {
                val epRaw = prefs.getString("ep_title_${item.id}", "").orEmpty()
                    .ifEmpty { prefs.getString("ep_url_${item.id}", "").orEmpty() }
                formatEpisodeLabel(epRaw)
            } else ""
            val watchedEps = if (item.isSeries && item.episodes.isNotEmpty()) {
                item.episodes.count { isEpisodeWatched(it.url) }
            } else 0
            item.isWatched = prefs.getBoolean("watched_${item.id}", false) ||
                (!item.isSeries && item.durationMs > 0L && item.positionMs >= (item.durationMs * 9L) / 10L) ||
                (item.isSeries && item.episodes.isNotEmpty() && watchedEps >= item.episodes.size)
            item.progressPct = if (item.isSeries && item.episodes.isNotEmpty()) {
                if (watchedEps > 0) {
                    ((watchedEps * 100) / item.episodes.size).coerceIn(3, 100)
                } else if (item.positionMs > 1000L && item.durationMs > 0L) {
                    ((item.positionMs * 100L) / item.durationMs / item.episodes.size).toInt().coerceAtLeast(4)
                } else if (item.positionMs > 1000L) {
                    5
                } else 0
            } else if (item.positionMs > 1000L && item.durationMs > 0L) {
                ((item.positionMs * 100L) / item.durationMs).toInt().coerceIn(3, 100)
            } else 0
        }
    }

    fun scanLibrary(onPartialReady: (List<MediaItem>, List<MediaItem>) -> Unit) {
        val (oldM, oldS) = loadCachedLibrary()
        val oldById = (oldM + oldS).associateBy { it.id }

        val movieEntries = propfind("$host/Movies/").filter { !isSkippedDir(it.name) && !isJunkName(it.name) }
        val seriesEntries = propfind("$host/Series/").filter { !isSkippedDir(it.name) && !isJunkName(it.name) }

        val movies = java.util.Collections.synchronizedList(mutableListOf<MediaItem>())
        val series = java.util.Collections.synchronizedList(mutableListOf<MediaItem>())
        val latch = CountDownLatch(movieEntries.size + seriesEntries.size)

        for (entry in movieEntries) {
            scraperPool.execute {
                try {
                    val id = "m_${entry.name.hashCode()}"
                    val cached = oldById[id]
                    if (cached != null && cached.streamUrl.isNotEmpty()) {
                        movies.add(cached)
                    } else if (entry.isDir) {
                        val mainFile = findMainVideoInDir(entry.url)
                        if (mainFile != null) {
                            val (clean, year) = cleanTitleAndYear(entry.name)
                            movies.add(MediaItem(id, clean, entry.name, year, false, mainFile.url))
                        }
                    } else if (isVideoFile(entry.name)) {
                        val (clean, year) = cleanTitleAndYear(entry.name)
                        movies.add(MediaItem(id, clean, entry.name, year, false, entry.url))
                    }
                } finally {
                    latch.countDown()
                }
            }
        }

        for (entry in seriesEntries) {
            scraperPool.execute {
                try {
                    if (entry.isDir) {
                        val eps = collectEpisodes(entry.url)
                        if (eps.isNotEmpty()) {
                            val (clean, year) = cleanTitleAndYear(entry.name)
                            series.add(MediaItem("s_${entry.name.hashCode()}", clean, entry.name, year, true, eps.first().url, eps))
                        }
                    } else if (isVideoFile(entry.name)) {
                        val (clean, year) = cleanTitleAndYear(entry.name)
                        series.add(MediaItem("s_${entry.name.hashCode()}", clean, entry.name, year, true, entry.url, listOf(EpisodeItem(entry.name, entry.url))))
                    }
                } finally {
                    latch.countDown()
                }
            }
        }

        latch.await(90, TimeUnit.SECONDS)

        for (item in movies + series) {
            val prev = oldById[item.id]
            if (prev != null) {
                if (prev.title.isNotEmpty()) item.title = prev.title
                if (prev.posterUrl.isNotEmpty()) item.posterUrl = prev.posterUrl
                if (prev.backdropUrl.isNotEmpty()) item.backdropUrl = prev.backdropUrl
                if (prev.overview.isNotEmpty()) item.overview = prev.overview
                if (prev.genre.isNotEmpty()) item.genre = prev.genre
                if (prev.year.isNotEmpty()) item.year = prev.year
            }
            val ov = prefs.getString("override_${item.id}", null)
            if (!ov.isNullOrEmpty()) item.title = ov
        }

        val sortedMovies = smartSort(groupDuplicateMovies(movies))
        val sortedSeries = smartSort(mergeDuplicateSeries(series))
        for (item in sortedMovies + sortedSeries) {
            val prev = oldById[item.id]
            if (prev != null) {
                if (prefs.getBoolean("tmdb_en_${item.id}", false) && prev.title.isNotEmpty()) {
                    item.title = prev.title
                }
                if (prev.posterUrl.isNotEmpty()) item.posterUrl = prev.posterUrl
                if (prev.backdropUrl.isNotEmpty()) item.backdropUrl = prev.backdropUrl
                if (prev.genre.isNotEmpty()) item.genre = prev.genre
                if (prev.overview.isNotEmpty()) item.overview = prev.overview
                if (prev.runtime.isNotEmpty()) item.runtime = prev.runtime
                if (prev.year.isNotEmpty()) item.year = prev.year
            }
            val ov = prefs.getString("override_${item.id}", null)
            if (!ov.isNullOrEmpty()) item.title = ov
        }
        applyProgress(sortedMovies)
        applyProgress(sortedSeries)
        onPartialReady(sortedMovies, sortedSeries)

        val all = sortedMovies + sortedSeries
        val toScrape = all.filter {
            !prefs.getBoolean("local_${it.id}", false) &&
                (it.posterUrl.isEmpty() || it.overview.isEmpty() || it.overview.startsWith("Starring "))
        }
        if (toScrape.isEmpty()) {
            saveLibraryCache(sortedMovies, sortedSeries)
            return
        }
        scrapeBatch(toScrape, sortedMovies, sortedSeries, onPartialReady)
    }

    fun backfillMissingMetadata(
        movies: List<MediaItem>,
        series: List<MediaItem>,
        onUpdated: (List<MediaItem>, List<MediaItem>) -> Unit
    ) {
        val toScrape = (movies + series).filter {
            !prefs.getBoolean("local_${it.id}", false) &&
                (it.posterUrl.isEmpty() || it.overview.isEmpty() || it.overview.startsWith("Starring ") ||
                    !it.backdropUrl.contains("image.tmdb.org") ||
                    (!prefs.getBoolean("tmdb_en_${it.id}", false) && !prefs.contains("override_${it.id}")))
        }
        if (toScrape.isEmpty()) return
        scrapeBatch(toScrape, movies, series, onUpdated)
    }

    private fun scrapeBatch(
        toScrape: List<MediaItem>,
        movies: List<MediaItem>,
        series: List<MediaItem>,
        onPartialReady: (List<MediaItem>, List<MediaItem>) -> Unit
    ) {
        var completed = 0
        for (item in toScrape) {
            scraperPool.execute {
                scrapeMetadata(item)
                synchronized(this) {
                    completed++
                    if (completed == toScrape.size) {
                        saveLibraryCache(movies, series)
                        onPartialReady(movies, series)
                    } else if (completed == 1 || completed % 5 == 0) {
                        onPartialReady(movies, series)
                    }
                }
            }
        }
    }

    private data class DavEntry(val name: String, val url: String, val isDir: Boolean, val size: Long)

    private fun propfind(dirUrl: String): List<DavEntry> {
        return try {
            val normalized = if (dirUrl.endsWith("/")) dirUrl else "$dirUrl/"
            val body = """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/></d:prop></d:propfind>"""
                .toRequestBody("application/xml; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(normalized)
                .method("PROPFIND", body)
                .header("Authorization", authHeader())
                .header("Depth", "1")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val xml = resp.body?.string().orEmpty()
                parsePropfindXml(xml, normalized)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parsePropfindXml(xml: String, baseUrl: String): List<DavEntry> {
        val out = mutableListOf<DavEntry>()
        val basePath = Uri.parse(baseUrl).path?.trimEnd('/') ?: ""
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser().apply { setInput(StringReader(xml)) }

        var inResponse = false
        var href = ""
        var isDir = false
        var size = 0L
        var tag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name ?: ""
                    if (tag.equals("response", true)) {
                        inResponse = true; href = ""; isDir = false; size = 0L
                    } else if (inResponse && tag.equals("collection", true)) {
                        isDir = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inResponse) {
                        val txt = parser.text?.trim().orEmpty()
                        if (tag.equals("href", true) && txt.isNotEmpty()) href = txt
                        else if (tag.equals("getcontentlength", true) && txt.isNotEmpty()) {
                            size = txt.toLongOrNull() ?: 0L
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if ((parser.name ?: "").equals("response", true) && inResponse) {
                        inResponse = false
                        val fullUrl = if (href.startsWith("http")) href else "$host$href"
                        val entryPath = Uri.parse(fullUrl).path?.trimEnd('/') ?: ""
                        if (entryPath != basePath && entryPath.isNotEmpty()) {
                            val name = Uri.decode(entryPath.substringAfterLast('/'))
                            out.add(DavEntry(name, fullUrl, isDir, size))
                        }
                    }
                    tag = ""
                }
            }
            event = parser.next()
        }
        return out
    }

    private fun findMainVideoInDir(dirUrl: String): DavEntry? {
        val entries = propfind(dirUrl)
        val directVideos = entries.filter { !it.isDir && isVideoFile(it.name) && !isJunkName(it.name) }
        if (directVideos.isNotEmpty()) return directVideos.maxByOrNull { it.size }
        // Handle BDMV Blu-ray folder cleanly by picking only the single largest m2ts stream
        val bdmv = entries.firstOrNull { it.isDir && it.name.equals("BDMV", true) } ?: return null
        val streamDir = propfind(bdmv.url).firstOrNull { it.isDir && it.name.equals("STREAM", true) } ?: return null
        return propfind(streamDir.url).filter { !it.isDir && it.name.endsWith(".m2ts", true) }.maxByOrNull { it.size }
    }

    private fun collectEpisodes(seriesDirUrl: String): List<EpisodeItem> {
        val eps = mutableListOf<EpisodeItem>()
        for (e in propfind(seriesDirUrl)) {
            if (!e.isDir && isVideoFile(e.name) && !isJunkName(e.name)) {
                eps.add(EpisodeItem(e.name.substringBeforeLast('.'), e.url))
            } else if (e.isDir && !isSkippedDir(e.name)) {
                for (sub in propfind(e.url)) {
                    if (!sub.isDir && isVideoFile(sub.name) && !isJunkName(sub.name)) {
                        eps.add(EpisodeItem(sub.name.substringBeforeLast('.'), sub.url))
                    }
                }
            }
        }
        return eps.sortedBy { it.title }
    }

    private fun isVideoFile(name: String): Boolean {
        val l = name.lowercase()
        return l.endsWith(".mkv") || l.endsWith(".mp4") || l.endsWith(".m4v") ||
            l.endsWith(".avi") || l.endsWith(".mov") || l.endsWith(".m2ts") || l.endsWith(".ts")
    }

    private fun isSkippedDir(name: String): Boolean {
        val l = name.lowercase()
        return l in setOf("extras", "extra", "featurettes", "featurette", "bonus", "sample", "samples", "trailer", "trailers", "bdmv", "stream", "playlist", "interviews", "deleted scenes", "behind the scenes") ||
            l.contains("featurette") || l.contains("extras") || l.contains("behind the scenes") || l.contains("deleted scene")
    }

    private fun isJunkName(name: String): Boolean {
        val l = name.lowercase()
        return l.contains("sample.") || l.contains("-sample") || l.contains("trailer.") ||
            l.contains("featurette") || l.contains("deleted scene") || l.contains("behind the scenes") ||
            l.startsWith("extra") || l.contains(".extra.")
    }

    private fun mergeDuplicateSeries(series: List<MediaItem>): List<MediaItem> {
        return series.groupBy { it.title.lowercase().trim() }.values.map { group ->
            val primary = group.maxByOrNull {
                (if (it.posterUrl.isNotEmpty()) 4 else 0) +
                    (if (it.overview.isNotEmpty()) 2 else 0) +
                    (if (it.year.isNotEmpty()) 1 else 0)
            } ?: group.first()
            val allEps = group.flatMap { it.episodes }.distinctBy { it.url }.sortedBy { it.title }
            val latest = group.maxByOrNull { it.lastPlayedAt }
            primary.copy(
                id = "s_${primary.title.lowercase().trim().hashCode()}",
                streamUrl = allEps.firstOrNull()?.url ?: primary.streamUrl,
                episodes = allEps,
                positionMs = latest?.positionMs ?: primary.positionMs,
                durationMs = latest?.durationMs ?: primary.durationMs,
                lastPlayedAt = latest?.lastPlayedAt ?: primary.lastPlayedAt,
                isWatched = group.any { it.isWatched }
            )
        }
    }

    private fun groupDuplicateMovies(movies: List<MediaItem>): List<MediaItem> {
        return movies.groupBy { m ->
            val t = m.title.lowercase().trim()
            val y = m.year.trim()
            if (y.isNotEmpty()) "$t|$y" else t
        }.values.map { group ->
            if (group.size == 1) {
                group.first()
            } else {
                val primary = group.maxByOrNull {
                    (if (it.posterUrl.isNotEmpty()) 4 else 0) +
                        (if (it.overview.isNotEmpty()) 2 else 0) +
                        (if (it.year.isNotEmpty()) 1 else 0)
                } ?: group.first()
                val versions = group.flatMap { m ->
                    if (m.episodes.isNotEmpty()) m.episodes
                    else listOf(EpisodeItem(m.rawName.ifEmpty { m.streamUrl.substringAfterLast('/') }, m.streamUrl))
                }.distinctBy { it.url }
                val latest = group.maxByOrNull { it.lastPlayedAt }
                primary.copy(
                    episodes = versions,
                    positionMs = latest?.positionMs ?: primary.positionMs,
                    durationMs = latest?.durationMs ?: primary.durationMs,
                    lastPlayedAt = latest?.lastPlayedAt ?: primary.lastPlayedAt
                )
            }
        }
    }

    fun smartSort(items: List<MediaItem>): List<MediaItem> {
        return items.sortedWith(
            compareBy<MediaItem>(
                { franchiseKey(it.title) },
                { it.year.toIntOrNull() ?: 9999 },
                { it.title.lowercase() }
            )
        )
    }

    private fun franchiseKey(title: String): String {
        var s = title.lowercase().trim()
        s = s.replace(Regex("^(the|a|an)\\s+"), "")
        // Strip ": Subtitle" or " - Subtitle" to group sequels (e.g. "Dune" & "Dune: Part Two")
        s = s.replace(Regex("\\s*[:\\-]\\s+.*$"), "")
        // Strip trailing "Part 2", "Vol. 2", "Chapter 2", Roman numerals, or trailing numbers
        s = s.replace(Regex("\\s+(part|vol\\.?|volume|chapter|episode)\\s+([ivx]+|\\d+)$"), "")
        s = s.replace(Regex("\\s+(i{1,3}|iv|vi{0,3}|ix|x)$"), "")
        s = s.replace(Regex("\\s+\\d+$"), "")
        return s.trim()
    }

    private fun cleanTitleAndYear(raw: String): Pair<String, String> {
        var s = raw.substringBeforeLast('.')
        s = s.replace(Regex("^(\\[[^\\]]*\\]\\s*|www\\.[^\\s-]+\\s*-?\\s*)+", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\[[^\\]]*\\]"), " ")
        val spaced = s.replace(Regex("[._]+"), " ")
        val yearMatch = Regex("\\b(19\\d{2}|20\\d{2})\\b").findAll(spaced).lastOrNull { it.range.first > 0 }
        val year = yearMatch?.groupValues?.get(1) ?: ""
        var titlePart = if (yearMatch != null) spaced.substring(0, yearMatch.range.first) else spaced
        titlePart = titlePart
            .replace(Regex("\\b(S\\d{1,2}(?:E\\d{1,2})?|Season\\s*\\d{1,2}|Complete|1080p|2160p|720p|4k|uhd|bdrip|bd|bluray|blu-ray|web-dl|webrip|remux|x264|x265|hevc|hdr|dv|criterion|proper|limited|french|dual|multi).*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*-\\s*Movie\\b.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[()\\[\\]]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return Pair(titlePart.ifEmpty { raw }, year)
    }

    private fun scrapeMetadata(item: MediaItem) {
        if (prefs.getBoolean("local_${item.id}", false)) return
        if (item.overview.startsWith("Starring ")) item.overview = ""
        val hasTmdb = item.backdropUrl.contains("image.tmdb.org")
        val hasTmdbTitle = prefs.getBoolean("tmdb_en_${item.id}", false) || prefs.contains("override_${item.id}")
        if (hasTmdb && hasTmdbTitle && item.posterUrl.isNotEmpty() && item.overview.isNotEmpty()) return
        try {
            val cleanQueryTitle = item.title
                .replace(Regex("\\b(bd|bdrip|movie)\\b", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("\\s*-\\s*$"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
                .ifEmpty { item.title }
            val q = URLEncoder.encode(cleanQueryTitle, "UTF-8").replace("+", "%20")

            // Primary metadata & 16:9 backdrop source: TMDB
            val tmdbKind = if (item.isSeries) "tv" else "movie"
            val yearParam = if (item.year.length == 4) {
                if (item.isSeries) "&first_air_date_year=${item.year}" else "&year=${item.year}"
            } else ""
            val tmdbReq = Request.Builder()
                .url("https://api.themoviedb.org/3/search/$tmdbKind?api_key=$TMDB_API_KEY&query=$q$yearParam&include_adult=false")
                .build()
            var tmdbId = 0
            httpClient.newCall(tmdbReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results")
                    if (arr != null && arr.length() > 0) {
                        val o = arr.getJSONObject(0)
                        tmdbId = o.optInt("id", 0)
                        val tmdbTitle = (if (item.isSeries) o.optString("name") else o.optString("title")).trim()
                        if (tmdbTitle.isNotEmpty() && !prefs.contains("override_${item.id}")) {
                            item.title = tmdbTitle
                        }
                        prefs.edit().putBoolean("tmdb_en_${item.id}", true).apply()
                        val posterPath = o.optString("poster_path").takeIf { it.isNotEmpty() && it != "null" }
                        val backdropPath = o.optString("backdrop_path").takeIf { it.isNotEmpty() && it != "null" }
                        if (posterPath != null) item.posterUrl = "$TMDB_IMG/w500$posterPath"
                        if (backdropPath != null) {
                            item.backdropUrl = "$TMDB_IMG/w1280$backdropPath"
                        } else if (item.posterUrl.isNotEmpty() && item.backdropUrl.isEmpty()) {
                            item.backdropUrl = item.posterUrl
                        }
                        val ov = o.optString("overview").trim()
                        if (ov.isNotEmpty()) item.overview = ov
                        val date = if (item.isSeries) o.optString("first_air_date") else o.optString("release_date")
                        if (date.length >= 4) item.year = date.take(4)
                    }
                }
            }
            if (tmdbId > 0) {
                val detailReq = Request.Builder()
                    .url("https://api.themoviedb.org/3/$tmdbKind/$tmdbId?api_key=$TMDB_API_KEY")
                    .build()
                httpClient.newCall(detailReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val d = JSONObject(resp.body?.string().orEmpty())
                        val genres = d.optJSONArray("genres")
                        if (genres != null && genres.length() > 0) {
                            item.genre = (0 until minOf(2, genres.length()))
                                .mapNotNull { genres.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotEmpty() } }
                                .joinToString(" · ")
                        }
                        val mins = if (item.isSeries) {
                            d.optJSONArray("episode_run_time")?.optInt(0, 0) ?: 0
                        } else {
                            d.optInt("runtime", 0)
                        }
                        if (mins > 0) {
                            item.runtime = if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
                        }
                    }
                }
                if (item.posterUrl.isNotEmpty() && item.overview.isNotEmpty()) return
            }

            if (item.isSeries) {
                val req = Request.Builder().url("https://api.tvmaze.com/singlesearch/shows?q=$q").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val obj = JSONObject(resp.body?.string().orEmpty())
                        val img = obj.optJSONObject("image")
                        if (item.posterUrl.isEmpty()) {
                            item.posterUrl = img?.optString("original").orEmpty().ifEmpty { img?.optString("medium").orEmpty() }
                            item.backdropUrl = item.posterUrl
                        }
                        if (item.overview.isEmpty()) {
                            item.overview = obj.optString("summary").replace(Regex("<[^>]*>"), "").trim()
                        }
                        val genres = obj.optJSONArray("genres")
                        if (item.genre.isEmpty() && genres != null && genres.length() > 0) {
                            item.genre = (0 until minOf(2, genres.length())).joinToString(" · ") { genres.getString(it) }
                        }
                        if (item.year.isEmpty()) item.year = obj.optString("premiered").take(4)
                        if (item.posterUrl.isNotEmpty() && item.overview.isNotEmpty()) return
                    }
                }
            }

            // Primary poster source: IMDb public suggestion JSON (works for all languages/years, no key needed)
            if (item.posterUrl.isEmpty() || item.year.isEmpty()) {
                val imdbReq = Request.Builder().url("https://v3.sg.media-imdb.com/suggestion/x/$q.json").build()
                httpClient.newCall(imdbReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("d")
                        if (arr != null && arr.length() > 0) {
                            for (i in 0 until arr.length()) {
                                val o = arr.getJSONObject(i)
                                val imgUrl = o.optJSONObject("i")?.optString("imageUrl").orEmpty()
                                if (imgUrl.isNotEmpty()) {
                                    if (item.posterUrl.isEmpty()) {
                                        item.posterUrl = imgUrl.replace("._V1_.", "._V1_UX600.")
                                        item.backdropUrl = imgUrl.replace("._V1_.", "._V1_UX1080.")
                                    }
                                    if (item.year.isEmpty()) item.year = o.optInt("y", 0).takeIf { it > 0 }?.toString() ?: ""
                                    break
                                }
                            }
                        }
                    }
                }
            }

            // Apple iTunes lookup for synopsis/genre/runtime
            val entity = if (item.isSeries) "tvSeason" else "movie"
            val itunesReq = Request.Builder().url("https://itunes.apple.com/search?term=$q&entity=$entity&limit=5").build()
            httpClient.newCall(itunesReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results")
                    if (arr != null && arr.length() > 0) {
                        var chosen: JSONObject? = null
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val desc = o.optString("longDescription").ifEmpty { o.optString("shortDescription") }
                            val t = o.optString("trackName").ifEmpty { o.optString("collectionName") }
                            if (desc.isNotEmpty() && t.contains(item.title, ignoreCase = true)) {
                                chosen = o
                                break
                            }
                            if (chosen == null && desc.isNotEmpty()) chosen = o
                        }
                        val o = chosen ?: arr.getJSONObject(0)
                        if (item.posterUrl.isEmpty()) {
                            val art = o.optString("artworkUrl100")
                            if (art.isNotEmpty()) {
                                item.posterUrl = art.replace("100x100bb", "600x900bb")
                                item.backdropUrl = art.replace("100x100bb", "1280x720bb")
                            }
                        }
                        if (item.genre.isEmpty()) item.genre = o.optString("primaryGenreName")
                        if (item.overview.isEmpty()) {
                            val desc = o.optString("longDescription").ifEmpty { o.optString("shortDescription") }.trim()
                            if (desc.isNotEmpty()) item.overview = desc
                        }
                        if (item.year.isEmpty()) item.year = o.optString("releaseDate").take(4)
                        val ms = o.optLong("trackTimeMillis", 0L)
                        if (item.runtime.isEmpty() && ms > 0L) {
                            val mins = ms / 60000L
                            item.runtime = "${mins / 60}h ${mins % 60}m"
                        }
                    }
                }
            }

            // Fallback synopsis via Wikipedia if iTunes/TVMaze had no description
            if (item.overview.isEmpty()) {
                val suffix = if (item.isSeries) "%20TV%20series" else "%20film"
                val wikiReq = Request.Builder()
                    .url("https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$q$suffix&gsrlimit=2&prop=extracts&exintro=1&explaintext=1&exchars=320&format=json")
                    .header("User-Agent", "AppleTVMedia/1.0 (https://github.com)")
                    .build()
                httpClient.newCall(wikiReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val pages = JSONObject(resp.body?.string().orEmpty())
                            .optJSONObject("query")
                            ?.optJSONObject("pages")
                        if (pages != null) {
                            val keys = pages.keys()
                            while (keys.hasNext()) {
                                val o = pages.getJSONObject(keys.next())
                                val title = o.optString("title").substringBefore(" (").trim()
                                val extract = o.optString("extract").trim()
                                if (extract.isNotEmpty() &&
                                    (title.contains(item.title, ignoreCase = true) || item.title.contains(title, ignoreCase = true))
                                ) {
                                    item.overview = extract
                                    break
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun saveLibraryCache(movies: List<MediaItem>, series: List<MediaItem>) {
        try {
            val root = JSONObject()
            root.put("movies", toJsonArray(movies))
            root.put("series", toJsonArray(series))
            cacheFile.writeText(root.toString())
        } catch (_: Exception) {
        }
    }

    private fun toJsonArray(list: List<MediaItem>): JSONArray {
        val arr = JSONArray()
        for (m in list) {
            val o = JSONObject()
            o.put("id", m.id); o.put("title", m.title); o.put("rawName", m.rawName); o.put("year", m.year)
            o.put("isSeries", m.isSeries); o.put("streamUrl", m.streamUrl)
            o.put("posterUrl", m.posterUrl); o.put("backdropUrl", m.backdropUrl)
            o.put("genre", m.genre); o.put("overview", m.overview); o.put("runtime", m.runtime)
            val eps = JSONArray()
            for (ep in m.episodes) {
                eps.put(JSONObject().put("t", ep.title).put("u", ep.url))
            }
            o.put("episodes", eps)
            arr.put(o)
        }
        return arr
    }

    private fun parseJsonList(arr: JSONArray?): List<MediaItem> {
        if (arr == null) return emptyList()
        val out = mutableListOf<MediaItem>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val epsArr = o.optJSONArray("episodes")
            val eps = mutableListOf<EpisodeItem>()
            if (epsArr != null) {
                for (j in 0 until epsArr.length()) {
                    val eo = epsArr.getJSONObject(j)
                    eps.add(EpisodeItem(eo.getString("t"), eo.getString("u")))
                }
            }
            out.add(
                MediaItem(
                    id = o.getString("id"),
                    title = o.getString("title"),
                    rawName = o.optString("rawName"),
                    year = o.optString("year"),
                    isSeries = o.optBoolean("isSeries"),
                    streamUrl = o.optString("streamUrl"),
                    episodes = eps,
                    posterUrl = o.optString("posterUrl"),
                    backdropUrl = o.optString("backdropUrl"),
                    genre = o.optString("genre"),
                    overview = o.optString("overview").let { if (it.startsWith("Starring ")) "" else it },
                    runtime = o.optString("runtime")
                )
            )
        }
        return out
    }
}
