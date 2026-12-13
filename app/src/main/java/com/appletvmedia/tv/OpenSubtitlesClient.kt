package com.appletvmedia.tv

import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

object OpenSubtitlesClient {

    data class SubtitleOption(
        val id: String,
        val lang: String,
        val label: String,
        val url: String
    )

    private val priorityLangs = mapOf(
        "eng" to 0, "en" to 0,
        "zht" to 1, "chi" to 2, "zho" to 2, "zh" to 2,
        "jpn" to 3, "ja" to 3,
        "kor" to 4, "ko" to 4
    )

    fun parseSeasonEpisode(title: String): Pair<Int, Int> {
        val m = Regex("[Ss](\\d{1,2})(?:\\s*[·\\-]\\s*)?[Ee](\\d{1,3})").find(title)
            ?: Regex("第\\s*(\\d{1,2})\\s*季\\s*[·\\-]?\\s*第\\s*(\\d{1,3})\\s*集").find(title)
        if (m != null) {
            return Pair(
                m.groupValues[1].toIntOrNull() ?: 1,
                m.groupValues[2].toIntOrNull() ?: 1
            )
        }
        val epOnly = Regex("[Ee][Pp]?\\.?(\\d{1,3})").find(title)
        return Pair(1, epOnly?.groupValues?.get(1)?.toIntOrNull() ?: 1)
    }

    fun resolveImdbId(rawTitle: String, isSeries: Boolean): String? {
        val clean = rawTitle.substringBefore(" · ").trim()
        val q = URLEncoder.encode(clean, "UTF-8").replace("+", "%20")
        if (q.isEmpty()) return null
        val req = Request.Builder().url("https://v3.sg.media-imdb.com/suggestion/x/$q.json").build()
        return try {
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("d") ?: return null
                var fallbackId: String? = null
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id")
                    if (!id.startsWith("tt")) continue
                    if (fallbackId == null) fallbackId = id
                    val qType = o.optString("q").lowercase()
                    val looksSeries = qType.contains("tv") || qType.contains("series")
                    if (isSeries == looksSeries) return id
                }
                fallbackId
            }
        } catch (_: Exception) {
            null
        }
    }

    fun fetchSubtitles(title: String, isSeries: Boolean): List<SubtitleOption> {
        val imdbId = resolveImdbId(title, isSeries) ?: return emptyList()
        val endpoint = if (isSeries) {
            val (s, e) = parseSeasonEpisode(title)
            "https://opensubtitles-v3.strem.io/subtitles/series/$imdbId:$s:$e.json"
        } else {
            "https://opensubtitles-v3.strem.io/subtitles/movie/$imdbId.json"
        }
        val req = Request.Builder().url(endpoint).build()
        return try {
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("subtitles") ?: return emptyList()
                val list = mutableListOf<SubtitleOption>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id")
                    val url = o.optString("url")
                    val lang = o.optString("lang").ifEmpty { "und" }
                    if (url.isEmpty()) continue
                    val name = o.optString("subtitleFileName")
                        .ifEmpty { o.optString("movieReleaseName") }
                        .ifEmpty { "Subtitle #$id" }
                    list.add(
                        SubtitleOption(
                            id = id,
                            lang = lang,
                            label = "[${lang.uppercase()}] $name",
                            url = url
                        )
                    )
                }
                list.sortedBy { priorityLangs[it.lang.lowercase()] ?: 99 }.take(30)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun downloadSubtitle(url: String, id: String, cacheDir: File): File? {
        val dir = File(cacheDir, "subs").apply { mkdirs() }
        val out = File(dir, "sub_${id.hashCode()}.srt")
        val req = Request.Builder().url(url).build()
        return try {
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string() ?: return null
                val cleaned = raw
                    .replace("\\h", "\u00A0")
                    .replace(Regex("(?:/h){2,}"), "\u00A0\u00A0")
                    .replace(Regex("(?<=\\s|^)/h(?=\\s|$)"), "\u00A0")
                out.writeText(cleaned, Charsets.UTF_8)
                out
            }
        } catch (_: Exception) {
            null
        }
    }

    fun shiftSubtitleFile(src: File, cacheDir: File, offsetMs: Long): File {
        if (offsetMs == 0L) return src
        val dir = File(cacheDir, "subs").apply { mkdirs() }
        val dst = File(dir, "shifted_${src.name}")
        val tsRegex = Regex("(\\d{2}):(\\d{2}):(\\d{2})([,.])(\\d{3})")
        val text = try { src.readText(Charsets.UTF_8) } catch (_: Exception) { return src }
        val shifted = tsRegex.replace(text) { m ->
            val h = m.groupValues[1].toLong()
            val min = m.groupValues[2].toLong()
            val s = m.groupValues[3].toLong()
            val sep = m.groupValues[4]
            val ms = m.groupValues[5].toLong()
            val total = (h * 3600_000L + min * 60_000L + s * 1000L + ms + offsetMs).coerceAtLeast(0L)
            val nh = total / 3600_000L
            val nmin = (total % 3600_000L) / 60_000L
            val ns = (total % 60_000L) / 1000L
            val nms = total % 1000L
            "%02d:%02d:%02d%s%03d".format(nh, nmin, ns, sep, nms)
        }
        dst.writeText(shifted, Charsets.UTF_8)
        return dst
    }
}
