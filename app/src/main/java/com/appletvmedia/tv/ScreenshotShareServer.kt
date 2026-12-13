package com.appletvmedia.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Serves temporary video screenshots over local HTTP for 10 minutes
 * and generates QR codes so mobile devices on the LAN can download them.
 */
class ScreenshotShareServer(context: Context) {

    data class SharedScreenshot(
        val token: String,
        val shareUrl: String,
        val expiresAtMs: Long
    )

    private data class Entry(
        val file: File,
        val expiresAtMs: Long,
        val downloadName: String
    )

    private val dir = File(context.cacheDir, "screenshots").apply { mkdirs() }
    private val entries = ConcurrentHashMap<String, Entry>()
    private val workerPool = Executors.newCachedThreadPool { r ->
        Thread(r, "ScreenshotHttpWorker").apply { isDaemon = true }
    }

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var port: Int = -1

    @Volatile
    private var running = false

    init {
        purgeStaleDiskFiles()
    }

    fun saveAndShare(bitmap: Bitmap, mediaTitle: String): SharedScreenshot? {
        purgeExpired()
        ensureServerStarted()
        val activePort = port
        if (activePort <= 0) return null

        val ip = getLanIpAddress() ?: return null
        val token = UUID.randomUUID().toString().replace("-", "").take(12)
        val file = File(dir, "$token.png")

        try {
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } catch (_: Exception) {
            return null
        }

        val safeTitle = mediaTitle
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .take(40)
            .ifEmpty { "screenshot" }

        val expiresAt = System.currentTimeMillis() + TTL_MS
        entries[token] = Entry(file = file, expiresAtMs = expiresAt, downloadName = "${safeTitle}_$token.png")

        val shareUrl = "http://$ip:$activePort/s/$token"
        return SharedScreenshot(token = token, shareUrl = shareUrl, expiresAtMs = expiresAt)
    }

    fun generateQrBitmap(content: String, sizePx: Int = 420): Bitmap {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }

    fun purgeExpired() {
        val now = System.currentTimeMillis()
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val (_, entry) = it.next()
            if (entry.expiresAtMs <= now || !entry.file.exists()) {
                entry.file.delete()
                it.remove()
            }
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        port = -1
        for (entry in entries.values) {
            entry.file.delete()
        }
        entries.clear()
        purgeStaleDiskFiles()
    }

    private fun purgeStaleDiskFiles() {
        val cutoff = System.currentTimeMillis() - TTL_MS
        dir.listFiles()?.forEach { f ->
            if (f.lastModified() < cutoff) {
                f.delete()
            }
        }
    }

    @Synchronized
    private fun ensureServerStarted() {
        if (running && serverSocket != null && port > 0) return
        try {
            val ss = ServerSocket(0)
            serverSocket = ss
            port = ss.localPort
            running = true
            val acceptThread = Thread({
                while (running && !ss.isClosed) {
                    try {
                        val client = ss.accept()
                        workerPool.execute { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }, "ScreenshotHttpAccept").apply { isDaemon = true }
            acceptThread.start()
        } catch (_: Exception) {
            running = false
            port = -1
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5000
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val path = parts[1].substringBefore("?")

            purgeExpired()

            when {
                path.startsWith("/s/") -> {
                    val token = path.removePrefix("/s/").trim('/')
                    val entry = entries[token]
                    if (entry == null || !entry.file.exists() || entry.expiresAtMs <= System.currentTimeMillis()) {
                        writeResponse(s, 410, "Gone", "text/html; charset=utf-8", EXPIRED_HTML.toByteArray())
                        return
                    }
                    val minsLeft = ((entry.expiresAtMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1L)
                    val html = """
                        <!doctype html>
                        <html>
                        <head>
                          <meta name="viewport" content="width=device-width,initial-scale=1">
                          <title>TV Screenshot</title>
                          <style>
                            body{margin:0;background:#0b0b0f;color:#fff;font-family:-apple-system,BlinkMacSystemFont,sans-serif;display:flex;flex-direction:column;align-items:center;justify-content:center;min-height:100vh;padding:20px;box-sizing:border-box;text-align:center}
                            img{max-width:100%;max-height:65vh;border-radius:14px;box-shadow:0 12px 36px rgba(0,0,0,.6);margin-bottom:20px}
                            a.btn{display:inline-block;background:#fff;color:#000;text-decoration:none;font-weight:600;padding:14px 28px;border-radius:999px;font-size:16px}
                            p{color:rgba(255,255,255,.6);font-size:13px;margin-top:14px}
                          </style>
                        </head>
                        <body>
                          <img src="/img/$token.png" alt="Screenshot">
                          <a class="btn" href="/img/$token.png" download="${entry.downloadName}">Download PNG</a>
                          <p>Available for ~$minsLeft min</p>
                        </body>
                        </html>
                    """.trimIndent()
                    writeResponse(s, 200, "OK", "text/html; charset=utf-8", html.toByteArray())
                }

                path.startsWith("/img/") && path.endsWith(".png") -> {
                    val token = path.removePrefix("/img/").removeSuffix(".png").trim('/')
                    val entry = entries[token]
                    if (entry == null || !entry.file.exists() || entry.expiresAtMs <= System.currentTimeMillis()) {
                        writeResponse(s, 410, "Gone", "text/plain; charset=utf-8", "Screenshot expired".toByteArray())
                        return
                    }
                    val bytes = entry.file.readBytes()
                    writeResponse(
                        s,
                        200,
                        "OK",
                        "image/png",
                        bytes,
                        extraHeaders = listOf("Content-Disposition: attachment; filename=\"${entry.downloadName}\"")
                    )
                }

                else -> {
                    writeResponse(s, 404, "Not Found", "text/plain; charset=utf-8", "Not found".toByteArray())
                }
            }
        }
    }

    private fun writeResponse(
        socket: Socket,
        code: Int,
        status: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: List<String> = emptyList()
    ) {
        val header = ByteArrayOutputStream().apply {
            val lines = buildList {
                add("HTTP/1.1 $code $status")
                add("Content-Type: $contentType")
                add("Content-Length: ${body.size}")
                add("Cache-Control: no-store")
                add("Connection: close")
                addAll(extraHeaders)
            }
            write((lines.joinToString("\r\n") + "\r\n\r\n").toByteArray())
        }.toByteArray()

        val out = socket.getOutputStream()
        out.write(header)
        out.write(body)
        out.flush()
    }

    private fun getLanIpAddress(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces().toList()
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback) continue
                for (addr in ni.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val TTL_MS = 10L * 60L * 1000L
        private const val EXPIRED_HTML =
            "<!doctype html><html><body style='background:#0b0b0f;color:#fff;font-family:sans-serif;text-align:center;padding:48px'><h2>Screenshot Expired</h2><p>Temporary screenshots are kept for 10 minutes.</p></body></html>"
    }
}
