package com.appletvmedia.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URLDecoder

class TraktClient(private val context: Context) {

    private val prefs = context.getSharedPreferences("appletvmedia_prefs", Context.MODE_PRIVATE)
    private val http = SharedHttp.client
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    var clientId: String
        get() = (prefs.getString("trakt_client_id", "") ?: "").ifEmpty { "YZa1RUl6Pf0pdhNcOfj-ddZU0NI7fZVatg9UoO5yKtM" }
        set(v) = prefs.edit().putString("trakt_client_id", v.trim()).apply()

    var clientSecret: String
        get() = prefs.getString("trakt_client_secret", "") ?: ""
        set(v) = prefs.edit().putString("trakt_client_secret", v.trim()).apply()

    var accessToken: String
        get() = prefs.getString("trakt_access_token", "") ?: ""
        set(v) = prefs.edit().putString("trakt_access_token", v.trim()).apply()

    val isConfigured: Boolean get() = clientId.isNotEmpty()
    val isSignedIn: Boolean get() = isConfigured && accessToken.isNotEmpty()

    fun signOut() {
        prefs.edit().remove("trakt_access_token").remove("trakt_refresh_token").apply()
    }

    data class DeviceCodeInfo(
        val deviceCode: String,
        val userCode: String,
        val verificationUrl: String,
        val expiresIn: Int,
        val interval: Int
    )

    fun requestDeviceCode(): DeviceCodeInfo? {
        if (!isConfigured) return null
        val body = JSONObject().put("client_id", clientId).toString().toRequestBody(jsonType)
        val req = Request.Builder()
            .url("https://api.trakt.tv/oauth/device/code")
            .post(body)
            .header("Content-Type", "application/json")
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val o = JSONObject(resp.body?.string().orEmpty())
                DeviceCodeInfo(
                    deviceCode = o.getString("device_code"),
                    userCode = o.getString("user_code"),
                    verificationUrl = o.getString("verification_url"),
                    expiresIn = o.optInt("expires_in", 600),
                    interval = o.optInt("interval", 5)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    fun pollDeviceToken(deviceCode: String): Boolean {
        val json = JSONObject()
            .put("code", deviceCode)
            .put("client_id", clientId)
        if (clientSecret.isNotEmpty()) json.put("client_secret", clientSecret)
        val body = json.toString().toRequestBody(jsonType)
        val req = Request.Builder()
            .url("https://api.trakt.tv/oauth/device/token")
            .post(body)
            .header("Content-Type", "application/json")
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return false
                val o = JSONObject(resp.body?.string().orEmpty())
                val tok = o.optString("access_token")
                if (tok.isEmpty()) return false
                prefs.edit()
                    .putString("trakt_access_token", tok)
                    .putString("trakt_refresh_token", o.optString("refresh_token"))
                    .apply()
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    data class SyncSummary(val watchedMatched: Int, val continueMatched: Int)

    fun syncWithLibrary(repo: WebDavRepository, movies: List<MediaItem>, series: List<MediaItem>): SyncSummary {
        if (!isSignedIn) return SyncSummary(0, 0)
        var watchedCount = 0
        var continueCount = 0

        val movieByKey = movies.associateBy { "${norm(it.title)}|${it.year}" }
        val movieByTitle = movies.associateBy { norm(it.title) }
        val seriesByKey = series.associateBy { "${norm(it.title)}|${it.year}" }
        val seriesByTitle = buildMap {
            for (s in series) {
                putIfAbsent(norm(s.title), s)
                if (s.rawName.isNotEmpty()) putIfAbsent(norm(s.rawName), s)
                val epPrefix = s.episodes.firstOrNull()?.title?.substringBefore(".")?.trim().orEmpty()
                if (epPrefix.isNotEmpty()) putIfAbsent(norm(epPrefix), s)
            }
        }

        // 1. Watched Movies
        getJsonArray("https://api.trakt.tv/sync/watched/movies")?.let { arr ->
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i).optJSONObject("movie") ?: continue
                val t = norm(m.optString("title"))
                val y = m.optInt("year", 0).takeIf { it > 0 }?.toString() ?: ""
                val item = movieByKey["$t|$y"] ?: movieByTitle[t] ?: continue
                repo.setWatched(item.id, true)
                watchedCount++
            }
        }

        // 2. Watched Shows
        getJsonArray("https://api.trakt.tv/sync/watched/shows")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val s = obj.optJSONObject("show") ?: continue
                val t = norm(s.optString("title"))
                val y = s.optInt("year", 0).takeIf { it > 0 }?.toString() ?: ""
                val item = seriesByKey["$t|$y"] ?: seriesByTitle[t] ?: continue
                val traktId = s.optJSONObject("ids")?.optInt("trakt", 0) ?: 0
                val epBySe = if (item.episodes.isNotEmpty()) {
                    item.episodes.associateBy { OpenSubtitlesClient.parseSeasonEpisode(it.title) }
                } else emptyMap()
                val seasons = obj.optJSONArray("seasons")
                var watchedEps = 0
                if (seasons != null && seasons.length() > 0) {
                    for (si in 0 until seasons.length()) {
                        val seasonObj = seasons.getJSONObject(si)
                        val sNum = seasonObj.optInt("number", 0)
                        val eps = seasonObj.optJSONArray("episodes") ?: continue
                        watchedEps += eps.length()
                        for (ei in 0 until eps.length()) {
                            val eNum = eps.getJSONObject(ei).optInt("number", 0)
                            epBySe[Pair(sNum, eNum)]?.let { repo.setEpisodeWatched(it.url, true) }
                        }
                    }
                } else if (traktId > 0 && epBySe.isNotEmpty()) {
                    val seen = HashSet<Pair<Int, Int>>()
                    getJsonArray("https://api.trakt.tv/sync/history/shows/$traktId?limit=200")?.let { hist ->
                        for (hi in 0 until hist.length()) {
                            val epObj = hist.getJSONObject(hi).optJSONObject("episode") ?: continue
                            val se = Pair(epObj.optInt("season", 0), epObj.optInt("number", 0))
                            if (seen.add(se)) {
                                epBySe[se]?.let { repo.setEpisodeWatched(it.url, true) }
                            }
                        }
                    }
                    watchedEps = seen.size
                }
                if (item.episodes.isEmpty() || watchedEps >= item.episodes.size) {
                    repo.setWatched(item.id, true)
                    watchedCount++
                }
            }
        }

        // 3. Playback Progress -> Continue Watching
        getJsonArray("https://api.trakt.tv/sync/playback")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pct = o.optDouble("progress", 0.0)
                if (pct < 1.0 || pct >= 90.0) continue
                val type = o.optString("type")
                if (type == "movie") {
                    val m = o.optJSONObject("movie") ?: continue
                    val t = norm(m.optString("title"))
                    val y = m.optInt("year", 0).takeIf { it > 0 }?.toString() ?: ""
                    val item = movieByKey["$t|$y"] ?: movieByTitle[t] ?: continue
                    val durMs = 7200_000L
                    repo.saveProgress(item.id, ((pct / 100.0) * durMs).toLong(), durMs)
                    continueCount++
                } else if (type == "episode") {
                    val s = o.optJSONObject("show") ?: continue
                    val ep = o.optJSONObject("episode")
                    val t = norm(s.optString("title"))
                    val y = s.optInt("year", 0).takeIf { it > 0 }?.toString() ?: ""
                    val item = seriesByKey["$t|$y"] ?: seriesByTitle[t] ?: continue
                    val durMs = 2700_000L
                    val epNum = ep?.let { "S%02dE%02d".format(it.optInt("season"), it.optInt("number")) } ?: ""
                    val matchedEp = if (epNum.isNotEmpty()) {
                        item.episodes.firstOrNull { it.title.contains(epNum, ignoreCase = true) }
                    } else null
                    repo.saveProgress(
                        item.id,
                        ((pct / 100.0) * durMs).toLong(),
                        durMs,
                        matchedEp?.url ?: "",
                        matchedEp?.let { "${item.title} · ${it.title}" } ?: item.title
                    )
                    continueCount++
                }
            }
        }

        repo.applyProgress(movies)
        repo.applyProgress(series)
        return SyncSummary(watchedCount, continueCount)
    }

    fun scrobble(action: String, title: String, isSeries: Boolean, progressPct: Double) {
        if (!isSignedIn || title.isBlank()) return
        val cleanTitle = title.substringBefore(" · ").trim()
        val payload = JSONObject().put("progress", progressPct.coerceIn(0.0, 100.0))
        if (isSeries) {
            val (s, e) = OpenSubtitlesClient.parseSeasonEpisode(title)
            payload.put("show", JSONObject().put("title", cleanTitle))
            payload.put("episode", JSONObject().put("season", s).put("number", e))
        } else {
            payload.put("movie", JSONObject().put("title", cleanTitle))
        }
        val req = Request.Builder()
            .url("https://api.trakt.tv/scrobble/$action")
            .post(payload.toString().toRequestBody(jsonType))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $accessToken")
            .header("trakt-api-version", "2")
            .header("trakt-api-key", clientId)
            .build()
        try {
            http.newCall(req).execute().close()
        } catch (_: Exception) {}
    }

    private fun getJsonArray(url: String): JSONArray? {
        val req = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $accessToken")
            .header("trakt-api-version", "2")
            .header("trakt-api-key", clientId)
            .build()
        return try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                JSONArray(resp.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun norm(s: String): String =
        s.lowercase().replace(Regex("[^a-z0-9\\u4e00-\\u9fff]"), "")

    companion object {
        fun makeQrBitmap(text: String, size: Int = 360): Bitmap {
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            return bmp
        }

        fun getLocalIpAddress(): String {
            return try {
                NetworkInterface.getNetworkInterfaces().toList()
                    .flatMap { it.inetAddresses.toList() }
                    .firstOrNull { !it.isLoopbackAddress && it is Inet4Address }
                    ?.hostAddress ?: "127.0.0.1"
            } catch (_: Exception) {
                "127.0.0.1"
            }
        }
    }

    fun startSetupServer(onSaved: () -> Unit): ServerSocket? {
        return try {
            val server = ServerSocket(8765)
            Thread {
                while (!server.isClosed) {
                    try {
                        val sock = server.accept()
                        Thread {
                            try {
                                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                                val requestLine = reader.readLine() ?: ""
                                var contentLen = 0
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                        contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                                    }
                                }
                                var saved = false
                                if (requestLine.startsWith("POST ") && contentLen > 0) {
                                    val buf = CharArray(contentLen)
                                    var read = 0
                                    while (read < contentLen) {
                                        val r = reader.read(buf, read, contentLen - read)
                                        if (r <= 0) break
                                        read += r
                                    }
                                    val form = String(buf, 0, read)
                                    val params = form.split("&").associate { kv ->
                                        val p = kv.split("=", limit = 2)
                                        URLDecoder.decode(p[0], "UTF-8") to URLDecoder.decode(p.getOrElse(1) { "" }, "UTF-8")
                                    }
                                    val cid = params["client_id"].orEmpty().trim()
                                    val csec = params["client_secret"].orEmpty().trim()
                                    if (cid.isNotEmpty() && csec.isNotEmpty()) {
                                        clientId = cid
                                        clientSecret = csec
                                        saved = true
                                    }
                                }
                                val html = if (saved) {
                                    "<!doctype html><html><body style='font-family:-apple-system,sans-serif;background:#111;color:#fff;padding:32px;text-align:center'><h2>Saved!</h2><p>Look at your TV to scan the Trakt sign-in QR code.</p></body></html>"
                                } else {
                                    "<!doctype html><html><meta name='viewport' content='width=device-width,initial-scale=1'><body style='font-family:-apple-system,sans-serif;background:#111;color:#fff;padding:24px;max-width:440px;margin:auto'><h2>Connect Trakt to Media</h2><p>1. Open <a style='color:#4da3ff' href='https://trakt.tv/oauth/applications/new' target='_blank'>trakt.tv/oauth/applications/new</a><br>2. Set Redirect URI to <code>urn:ietf:wg:oauth:2.0:oob</code><br>3. Paste your keys below:</p><form method='POST'><input name='client_id' placeholder='Client ID' style='width:100%;padding:12px;margin:8px 0;border-radius:8px;border:0'><input name='client_secret' placeholder='Client Secret' style='width:100%;padding:12px;margin:8px 0;border-radius:8px;border:0'><button type='submit' style='width:100%;padding:12px;margin-top:8px;border-radius:8px;border:0;background:#fff;color:#000;font-weight:600'>Save & Continue</button></form></body></html>"
                                }
                                val out = sock.getOutputStream()
                                val bytes = html.toByteArray(Charsets.UTF_8)
                                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                                out.write(bytes)
                                out.flush()
                                sock.close()
                                if (saved) onSaved()
                            } catch (_: Exception) {
                                try { sock.close() } catch (_: Exception) {}
                            }
                        }.start()
                    } catch (_: Exception) {
                        break
                    }
                }
            }.start()
            server
        } catch (_: Exception) {
            null
        }
    }
}
