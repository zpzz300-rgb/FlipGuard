package com.flipcover.flip_cover_hub

import android.content.ContentUris
import android.content.Context
import android.net.wifi.WifiManager
import android.provider.MediaStore
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

class LocalFileServer(private val context: Context, private val port: Int = 8080) {
    private var serverSocket: ServerSocket? = null
    private var running = false
    private val pool = Executors.newCachedThreadPool()

    fun isRunning(): Boolean = running

    fun getUrl(): String? {
        if (!running) return null
        val ip = getLocalIpAddress() ?: return null
        return "http://$ip:$port"
    }

    fun start(): String? {
        if (running) return getUrl()
        return try {
            val ss = ServerSocket(port)
            serverSocket = ss
            running = true
            pool.execute {
                while (running) {
                    try {
                        val client = ss.accept()
                        pool.execute { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            }
            getUrl() ?: "http://127.0.0.1:$port"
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
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(" ")
            val path = if (parts.size >= 2) parts[1] else "/"
            val out = s.getOutputStream()

            if (path.startsWith("/download/")) {
                val idStr = path.removePrefix("/download/").substringBefore("?")
                val isVideo = path.contains("type=video")
                val id = idStr.toLongOrNull()
                if (id != null) {
                    serveMediaFile(out, id, isVideo)
                    return
                }
            }
            serveIndex(out)
        }
    }

    private fun serveIndex(out: OutputStream) {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html dir='rtl'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'>")
        sb.append("<title>Flip Cover Hub - CCTV & Media</title>")
        sb.append("<style>body{font-family:sans-serif;background:#111;color:#eee;padding:16px}a{color:#4fd1c5;text-decoration:none}.card{background:#1d2227;padding:10px;margin:8px 0;border-radius:10px;display:flex;justify-content:space-between;align-items:center}</style></head><body>")
        sb.append("<h2>ملفات المراقبة والكاميرا - Flip Cover Hub</h2>")

        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.SIZE
        )
        val selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ? OR ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?"
        val args = arrayOf("FLIP_SURV_%", "FLIP_%")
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
                while (c.moveToNext() && count < 80) {
                    val id = c.getLong(idCol)
                    val name = c.getString(nameCol) ?: "file"
                    val isVid = c.getInt(typeCol) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val mb = (c.getLong(sizeCol) / (1024.0 * 1024.0))
                    val typeTag = if (isVid) "video" else "image"
                    sb.append("<div class='card'><div><b>$name</b><br><small>${"%.1f".format(mb)} MB</small></div>")
                    sb.append("<a href='/download/$id?type=$typeTag'>تحميل</a></div>")
                    count++
                }
            }
        } catch (_: Exception) {
        }

        sb.append("</body></html>")
        val body = sb.toString().toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun serveMediaFile(out: OutputStream, id: Long, isVideo: Boolean) {
        val baseUri = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = ContentUris.withAppendedId(baseUri, id)
        val mime = if (isVideo) "video/mp4" else "image/jpeg"
        val ext = if (isVideo) "mp4" else "jpg"
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val headers = "HTTP/1.1 200 OK\r\nContent-Type: $mime\r\nContent-Disposition: attachment; filename=\"flip_$id.$ext\"\r\nConnection: close\r\n\r\n"
                out.write(headers.toByteArray(Charsets.US_ASCII))
                val buf = ByteArray(16384)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                }
                out.flush()
                return
            }
        } catch (_: Exception) {
        }
        val err = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(err.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun getLocalIpAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }
}
