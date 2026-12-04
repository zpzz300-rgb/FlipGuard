package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Small Wi-Fi file server (http://<ip>:8080/?k=<key>) to download recordings from a laptop.
 *
 * Every request must carry the random access key that is part of the URL shown in the app,
 * so other people on the same Wi-Fi (shop, café) cannot browse the camera recordings.
 * Supports HTTP Range so videos can be streamed and seeked in the browser.
 */
class LocalFileServer(private val context: Context, private val port: Int = 8080) {
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false
    private val pool = Executors.newCachedThreadPool()
    private val accessKey: String = run {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val rnd = SecureRandom()
        (1..8).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
    }

    fun isRunning(): Boolean = running

    fun getUrl(): String? {
        if (!running) return null
        val ip = getLocalIpAddress() ?: return null
        return "http://$ip:$port/?k=$accessKey"
    }

    fun start(): String? {
        if (running) return getUrl()
        return try {
            val ss = ServerSocket(port)
            serverSocket = ss
            running = true
            Thread {
                while (running) {
                    try {
                        val client = ss.accept()
                        client.soTimeout = 15_000
                        pool.execute { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }.apply { isDaemon = true }.start()
            getUrl() ?: "http://127.0.0.1:$port/?k=$accessKey"
        } catch (_: Exception) {
            running = false
            null
        }
    }

    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.use { s ->
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val reqLine = reader.readLine() ?: return
                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }
                val parts = reqLine.split(" ")
                val target = if (parts.size >= 2) parts[1] else "/"
                val path = target.substringBefore("?")
                val query = target.substringAfter("?", "")
                val params = query.split("&").mapNotNull {
                    val kv = it.split("=", limit = 2)
                    if (kv.size == 2) kv[0] to kv[1] else null
                }.toMap()
                val out = s.getOutputStream()

                if (params["k"] != accessKey) {
                    writeSimple(out, "403 Forbidden", "مفتاح الدخول غير صحيح — افتح الرابط الكامل الظاهر في التطبيق")
                    return
                }

                if (path.startsWith("/download/")) {
                    val id = path.removePrefix("/download/").toLongOrNull()
                    if (id != null) {
                        serveMediaFile(out, id, params["type"] == "video", rangeHeader)
                        return
                    }
                }
                serveIndex(out)
            }
        } catch (_: Exception) {
        }
    }

    private fun writeSimple(out: OutputStream, status: String, msg: String) {
        val body = "<html dir='rtl'><meta charset='utf-8'><body style='font-family:sans-serif'>$msg</body></html>"
            .toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;")

    private fun serveIndex(out: OutputStream) {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html dir='rtl'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>")
        sb.append("<title>FlipGuard - التسجيلات</title>")
        sb.append("<style>body{font-family:sans-serif;background:#111;color:#eee;padding:16px}a{color:#4fd1c5;text-decoration:none;margin-inline-start:10px}.card{background:#1d2227;padding:10px;margin:8px 0;border-radius:10px;display:flex;justify-content:space-between;align-items:center}</style></head><body>")
        sb.append("<h2>تسجيلات FlipGuard</h2>")

        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.SIZE
        )
        val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("FLIP%")
        val sort = "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"

        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                sort
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val typeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                var count = 0
                while (c.moveToNext() && count < 150) {
                    val type = c.getInt(typeCol)
                    if (type != MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO &&
                        type != MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE
                    ) continue
                    val id = c.getLong(idCol)
                    val name = esc(c.getString(nameCol) ?: "file")
                    val isVid = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val mb = (c.getLong(sizeCol) / (1024.0 * 1024.0))
                    val typeTag = if (isVid) "video" else "image"
                    val link = "/download/$id?type=$typeTag&k=$accessKey"
                    sb.append("<div class='card'><div><b>$name</b><br><small>${"%.1f".format(mb)} MB</small></div><div>")
                    sb.append("<a href='$link' target='_blank'>عرض</a>")
                    sb.append("<a href='$link&dl=1' download>تحميل</a></div></div>")
                    count++
                }
            }
        } catch (_: Exception) {
        }

        sb.append("</body></html>")
        val body = sb.toString().toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun serveMediaFile(out: OutputStream, id: Long, isVideo: Boolean, range: String?) {
        val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(baseUri, id)
        val mime = if (isVideo) "video/mp4" else "image/jpeg"
        val ext = if (isVideo) "mp4" else "jpg"
        try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val total = pfd.statSize
                var start = 0L
                var end = total - 1
                var partial = false
                if (range != null && range.startsWith("bytes=") && total > 0) {
                    val spec = range.removePrefix("bytes=").substringBefore(",")
                    val s = spec.substringBefore("-").toLongOrNull()
                    val e = spec.substringAfter("-").toLongOrNull()
                    if (s != null) {
                        start = s
                        if (e != null) end = minOf(e, total - 1)
                    } else if (e != null) {
                        start = (total - e).coerceAtLeast(0L)
                    }
                    if (start > end || start >= total) {
                        out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        out.flush()
                        return
                    }
                    partial = true
                }
                val len = end - start + 1
                val sb = StringBuilder()
                sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                sb.append("Content-Type: $mime\r\n")
                sb.append("Accept-Ranges: bytes\r\n")
                sb.append("Content-Length: $len\r\n")
                if (partial) sb.append("Content-Range: bytes $start-$end/$total\r\n")
                sb.append("Content-Disposition: inline; filename=\"flip_$id.$ext\"\r\n")
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray(Charsets.US_ASCII))

                java.io.FileInputStream(pfd.fileDescriptor).use { input ->
                    input.channel.position(start)
                    val buf = ByteArray(64 * 1024)
                    var remaining = len
                    while (remaining > 0) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        remaining -= n
                    }
                }
                out.flush()
                return
            }
        } catch (_: Exception) {
        }
        writeSimple(out, "404 Not Found", "الملف غير موجود")
    }

    /** Prefer the Wi-Fi / hotspot interface; the first IPv4 found used to be the mobile-data one. */
    private fun getLocalIpAddress(): String? {
        var fallback: String? = null
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val name = ni.name.lowercase()
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("swlan")) {
                            return addr.hostAddress
                        }
                        if (fallback == null && addr.isSiteLocalAddress) fallback = addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return fallback
    }
}
