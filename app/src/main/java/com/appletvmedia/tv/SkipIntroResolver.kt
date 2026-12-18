package com.appletvmedia.tv

import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class IntroWindow(
    val startMs: Long,
    val endMs: Long,
    val source: String
)

object SkipIntroResolver {

    private val INTRO_NAME_REGEX = Regex(
        "^(intro|opening|op|op\\s*\\d+|title\\s*sequence|main\\s*title|theme)(\\s+.*)?$",
        RegexOption.IGNORE_CASE
    )

    fun resolve(
        mediaUrl: String,
        authHeader: String,
        mediaTitle: String,
        isSeries: Boolean
    ): IntroWindow? {
        if (mediaUrl.contains(".mkv", ignoreCase = true)) {
            parseMkvIntroChapter(mediaUrl, authHeader)?.let { return it }
        }
        if (isSeries) {
            fetchIntroFromDb(mediaTitle)?.let { return it }
        }
        return null
    }

    private fun fetchIntroFromDb(mediaTitle: String): IntroWindow? {
        val (season, episode) = OpenSubtitlesClient.parseSeasonEpisode(mediaTitle)
        if (season <= 0 || episode <= 0) return null
        val showName = mediaTitle.substringBefore(" · ").trim().ifEmpty { mediaTitle }
        val imdbId = lookupImdbIdTvMaze(showName) ?: return null

        val urls = listOf(
            "https://api.introdb.app/intro?imdb_id=${URLEncoder.encode(imdbId, "UTF-8")}&season=$season&episode=$episode",
            "https://api.theintrodb.org/v1/media?imdb_id=${URLEncoder.encode(imdbId, "UTF-8")}&season=$season&episode=$episode"
        )
        for (url in urls) {
            try {
                val req = Request.Builder().url(url).build()
                SharedHttp.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val body = resp.body?.string() ?: return@use
                    val json = JSONObject(body)
                    val target = json.optJSONObject("intro") ?: json
                    val startMs = parseTimestampMs(target, "start_ms", "start_sec", "start")
                    val endMs = parseTimestampMs(target, "end_ms", "end_sec", "end")
                    if (startMs >= 0L && endMs - startMs in 5_000L..240_000L) {
                        return IntroWindow(startMs, endMs, "IntroDB")
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun parseTimestampMs(obj: JSONObject, msKey: String, secKey: String, altKey: String): Long {
        if (obj.has(msKey) && !obj.isNull(msKey)) {
            return obj.optLong(msKey, -1L)
        }
        if (obj.has(secKey) && !obj.isNull(secKey)) {
            val sec = obj.optDouble(secKey, -1.0)
            if (sec >= 0.0) return (sec * 1000.0).toLong()
        }
        if (obj.has(altKey) && !obj.isNull(altKey)) {
            val v = obj.optDouble(altKey, -1.0)
            if (v >= 0.0) return if (v > 1000.0) v.toLong() else (v * 1000.0).toLong()
        }
        return -1L
    }

    private fun lookupImdbIdTvMaze(showName: String): String? {
        return try {
            val q = URLEncoder.encode(showName, "UTF-8")
            val req = Request.Builder()
                .url("https://api.tvmaze.com/singlesearch/shows?q=$q")
                .build()
            SharedHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val json = JSONObject(resp.body?.string() ?: return null)
                json.optJSONObject("externals")
                    ?.optString("imdb")
                    ?.takeIf { it.startsWith("tt") }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchRange(url: String, authHeader: String, start: Long, length: Int): ByteArray? {
        return try {
            val end = start + length - 1
            val builder = Request.Builder()
                .url(url)
                .header("Range", "bytes=$start-$end")
            if (authHeader.isNotEmpty()) {
                builder.header("Authorization", authHeader)
            }
            SharedHttp.client.newCall(builder.build()).execute().use { resp ->
                if (resp.code == 206 || resp.code == 200) resp.body?.bytes() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseMkvIntroChapter(url: String, authHeader: String): IntroWindow? {
        val head = fetchRange(url, authHeader, 0L, 65536) ?: return null
        if (head.size < 16) return null
        // Verify EBML magic (0x1A 0x45 0xDF 0xA3)
        if (head[0] != 0x1A.toByte() || head[1] != 0x45.toByte() ||
            head[2] != 0xDF.toByte() || head[3] != 0xA3.toByte()
        ) return null

        var pos = 0
        // Skip EBML header element
        val ebmlId = readVintId(head, pos) ?: return null
        pos += ebmlId.second
        val ebmlSize = readVintSize(head, pos) ?: return null
        pos += ebmlSize.second + ebmlSize.first.toInt()
        if (pos >= head.size) return null

        // Expect Segment (0x18538067)
        val segId = readVintId(head, pos) ?: return null
        if (segId.first != 0x18538067L) return null
        pos += segId.second
        val segSize = readVintSize(head, pos) ?: return null
        pos += segSize.second
        val segmentDataStart = pos.toLong()

        var chaptersOffsetInSeg: Long? = null
        var inlineChaptersData: ByteArray? = null

        val scanEnd = head.size
        while (pos < scanEnd) {
            val id = readVintId(head, pos) ?: break
            pos += id.second
            val size = readVintSize(head, pos) ?: break
            pos += size.second
            val elemSize = size.first.toInt().coerceAtLeast(0)

            when (id.first) {
                0x1043A770L -> { // Chapters directly in initial header
                    if (pos + elemSize <= head.size) {
                        inlineChaptersData = head.copyOfRange(pos, pos + elemSize)
                    } else {
                        chaptersOffsetInSeg = pos.toLong() - segmentDataStart
                    }
                    break
                }
                0x114D9B74L -> { // SeekHead
                    if (pos + elemSize <= head.size) {
                        chaptersOffsetInSeg = findChaptersOffsetInSeekHead(head, pos, pos + elemSize)
                        if (chaptersOffsetInSeg != null) break
                    }
                }
                0x1F43B675L -> break // Cluster reached; Chapters won't follow
            }
            if (elemSize == 0 || pos + elemSize > scanEnd) break
            pos += elemSize
        }

        val chaptersBytes = inlineChaptersData ?: chaptersOffsetInSeg?.let { relOffset ->
            val absOffset = segmentDataStart + relOffset
            val raw = fetchRange(url, authHeader, absOffset, 65536) ?: return null
            val cid = readVintId(raw, 0) ?: return null
            if (cid.first != 0x1043A770L) return null
            val csize = readVintSize(raw, cid.second) ?: return null
            val payloadStart = cid.second + csize.second
            val payloadEnd = (payloadStart + csize.first.toInt()).coerceAtMost(raw.size)
            if (payloadStart >= payloadEnd) return null
            raw.copyOfRange(payloadStart, payloadEnd)
        } ?: return null

        return extractIntroFromChaptersPayload(chaptersBytes)
    }

    private fun findChaptersOffsetInSeekHead(buf: ByteArray, start: Int, end: Int): Long? {
        var pos = start
        while (pos < end) {
            val id = readVintId(buf, pos) ?: break
            pos += id.second
            val size = readVintSize(buf, pos) ?: break
            pos += size.second
            val elemEnd = (pos + size.first.toInt()).coerceAtMost(end)
            if (id.first == 0x4DBBL) { // Seek
                var sPos = pos
                var seekIdBytes: ByteArray? = null
                var seekPos: Long? = null
                while (sPos < elemEnd) {
                    val sid = readVintId(buf, sPos) ?: break
                    sPos += sid.second
                    val ssize = readVintSize(buf, sPos) ?: break
                    sPos += ssize.second
                    val sLen = ssize.first.toInt().coerceAtLeast(0)
                    if (sPos + sLen > elemEnd) break
                    when (sid.first) {
                        0x53ABL -> seekIdBytes = buf.copyOfRange(sPos, sPos + sLen) // SeekID
                        0x53ACL -> seekPos = readUInt(buf, sPos, sLen) // SeekPosition
                    }
                    sPos += sLen
                }
                if (seekIdBytes != null && seekPos != null &&
                    seekIdBytes.size == 4 &&
                    seekIdBytes[0] == 0x10.toByte() &&
                    seekIdBytes[1] == 0x43.toByte() &&
                    seekIdBytes[2] == 0xA7.toByte() &&
                    seekIdBytes[3] == 0x70.toByte()
                ) {
                    return seekPos
                }
            }
            pos = elemEnd
        }
        return null
    }

    private data class MkvChapter(val startMs: Long, val endMs: Long?, val title: String)

    private fun extractIntroFromChaptersPayload(buf: ByteArray): IntroWindow? {
        val chapters = mutableListOf<MkvChapter>()
        var pos = 0
        while (pos < buf.size) {
            val id = readVintId(buf, pos) ?: break
            pos += id.second
            val size = readVintSize(buf, pos) ?: break
            pos += size.second
            val elemEnd = (pos + size.first.toInt()).coerceAtMost(buf.size)
            if (id.first == 0x45B9L) { // EditionEntry
                parseEditionEntry(buf, pos, elemEnd, chapters)
            }
            pos = elemEnd
        }
        if (chapters.isEmpty()) return null
        chapters.sortBy { it.startMs }

        for (i in chapters.indices) {
            val ch = chapters[i]
            if (ch.startMs < 600_000L && INTRO_NAME_REGEX.matches(ch.title.trim())) {
                val endMs = ch.endMs ?: chapters.getOrNull(i + 1)?.startMs ?: continue
                if (endMs - ch.startMs in 10_000L..180_000L) {
                    return IntroWindow(ch.startMs, endMs, "Chapter")
                }
            }
        }
        return null
    }

    private fun parseEditionEntry(buf: ByteArray, start: Int, end: Int, out: MutableList<MkvChapter>) {
        var pos = start
        while (pos < end) {
            val id = readVintId(buf, pos) ?: break
            pos += id.second
            val size = readVintSize(buf, pos) ?: break
            pos += size.second
            val elemEnd = (pos + size.first.toInt()).coerceAtMost(end)
            if (id.first == 0xB6L) { // ChapterAtom
                parseChapterAtom(buf, pos, elemEnd)?.let { out.add(it) }
            }
            pos = elemEnd
        }
    }

    private fun parseChapterAtom(buf: ByteArray, start: Int, end: Int): MkvChapter? {
        var pos = start
        var startMs: Long? = null
        var endMs: Long? = null
        var title = ""
        while (pos < end) {
            val id = readVintId(buf, pos) ?: break
            pos += id.second
            val size = readVintSize(buf, pos) ?: break
            pos += size.second
            val len = size.first.toInt().coerceAtLeast(0)
            val elemEnd = (pos + len).coerceAtMost(end)
            when (id.first) {
                0x91L -> startMs = readUInt(buf, pos, len) / 1_000_000L // ChapterTimeStart (ns -> ms)
                0x92L -> endMs = readUInt(buf, pos, len) / 1_000_000L   // ChapterTimeEnd (ns -> ms)
                0x80L -> { // ChapterDisplay
                    var dPos = pos
                    while (dPos < elemEnd) {
                        val did = readVintId(buf, dPos) ?: break
                        dPos += did.second
                        val dsize = readVintSize(buf, dPos) ?: break
                        dPos += dsize.second
                        val dlen = dsize.first.toInt().coerceAtLeast(0)
                        if (dPos + dlen > elemEnd) break
                        if (did.first == 0x85L && title.isEmpty()) { // ChapString
                            title = String(buf, dPos, dlen, StandardCharsets.UTF_8)
                        }
                        dPos += dlen
                    }
                }
            }
            pos = elemEnd
        }
        return startMs?.let { MkvChapter(it, endMs, title) }
    }

    private fun readVintId(buf: ByteArray, offset: Int): Pair<Long, Int>? {
        if (offset >= buf.size) return null
        val first = buf[offset].toInt() and 0xFF
        if (first == 0) return null
        var len = 1
        var mask = 0x80
        while (len <= 4 && (first and mask) == 0) {
            mask = mask shr 1
            len++
        }
        if (len > 4 || offset + len > buf.size) return null
        var value = first.toLong()
        for (i in 1 until len) {
            value = (value shl 8) or (buf[offset + i].toLong() and 0xFFL)
        }
        return value to len
    }

    private fun readVintSize(buf: ByteArray, offset: Int): Pair<Long, Int>? {
        if (offset >= buf.size) return null
        val first = buf[offset].toInt() and 0xFF
        if (first == 0) return null
        var len = 1
        var mask = 0x80
        while (len <= 8 && (first and mask) == 0) {
            mask = mask shr 1
            len++
        }
        if (len > 8 || offset + len > buf.size) return null
        var value = (first and (mask - 1)).toLong()
        for (i in 1 until len) {
            value = (value shl 8) or (buf[offset + i].toLong() and 0xFFL)
        }
        return value to len
    }

    private fun readUInt(buf: ByteArray, offset: Int, len: Int): Long {
        var v = 0L
        for (i in 0 until len.coerceAtMost(8)) {
            v = (v shl 8) or (buf[offset + i].toLong() and 0xFFL)
        }
        return v
    }
}
