package com.flipcover.flip_cover_hub

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Coordinates direct LAN peer discovery, one-tap remote actions (silent snapshots, 20s/60s mic clips,
 * Gemini API key sync across all linked phones, and remote Surveillance wake), and the local received
 * audio/snapshot inbox.
 */
object RemoteLanHub {
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "fg-lan-hub").apply { isDaemon = true } }
    private var activePlayer: MediaPlayer? = null
    private var playingPath: String = ""

    fun receivedDir(ctx: Context): File = File(ctx.getExternalFilesDir(null), "ReceivedMedia").apply { mkdirs() }

    fun saveReceivedFile(ctx: Context, name: String, bytes: ByteArray): File {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "media_${System.currentTimeMillis()}" }
        val dst = File(receivedDir(ctx), clean)
        dst.writeBytes(bytes)
        // Best-effort public copy in Downloads/FlipGuard
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                val cv = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, clean)
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/FlipGuard")
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    cv.clear()
                    cv.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                    ctx.contentResolver.update(uri, cv, null, null)
                }
            }
        } catch (_: Exception) {
        }
        return dst
    }

    fun parseCreds(ctx: Context, id: String): Triple<String, String, String>? {
        val cam = PairingManager.get(ctx, id) ?: return null
        val frag = cam.optString("url").substringAfter('#', "")
        val params = frag.split('&').mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to Uri.decode(it.substring(i + 1))
        }.toMap()
        val topic = params["t"] ?: return null
        val key = params["k"] ?: return null
        val lanIp = cam.optString("lanIp", "")
        return Triple(topic, key, lanIp)
    }

    /** Broadcasts UDP pings to all paired devices in parallel and refreshes live battery/status metadata. */
    fun probeAllPeers(ctx: Context): List<Map<String, Any?>> {
        val cams = PairingManager.list(ctx)
        if (cams.isEmpty()) return cams
        val futures = cams.map { cam ->
            pool.submit {
                val id = cam["id"] as? String ?: return@submit
                val creds = parseCreds(ctx, id) ?: return@submit
                probeOne(ctx, id, creds.first, creds.second, creds.third)
            }
        }
        futures.forEach {
            try { it.get(1600, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
        }
        return PairingManager.list(ctx)
    }

    private fun broadcastTargets(savedIp: String?): LinkedHashSet<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        if (!savedIp.isNullOrBlank()) {
            try { targets.add(InetAddress.getByName(savedIp)) } catch (_: Exception) {}
        }
        try { targets.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        try {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    ia.broadcast?.let { targets.add(it) }
                    val b = addr.address
                    b[3] = 255.toByte()
                    try { targets.add(InetAddress.getByAddress(b)) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
        return targets
    }

    fun discoverIp(topic: String, key: String, savedIp: String?, timeoutMs: Long = 1000L): Pair<String, JSONObject>? {
        var sock: DatagramSocket? = null
        return try {
            sock = DatagramSocket().apply {
                broadcast = true
                soTimeout = timeoutMs.toInt()
            }
            val data = LiveCrypto.seal(key, JSONObject().put("t", "ping").put("topic", topic)).toByteArray(Charsets.US_ASCII)
            for (t in broadcastTargets(savedIp)) {
                try { sock.send(DatagramPacket(data, data.size, t, LanRemoteServer.UDP_PORT)) } catch (_: Exception) {}
            }
            val rx = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val p = DatagramPacket(rx, rx.size)
                sock.receive(p)
                val s = String(p.data, p.offset, p.length, Charsets.UTF_8).trim()
                val j = LiveCrypto.open(key, s) ?: continue
                if (j.optString("t") == "pong" && j.optString("topic") == topic) {
                    val ip = p.address.hostAddress ?: continue
                    return ip to j
                }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    private fun probeOne(ctx: Context, id: String, topic: String, key: String, savedIp: String): Boolean {
        val hit = discoverIp(topic, key, savedIp, 950L) ?: return false
        val (ip, j) = hit
        PairingManager.updateDeviceMeta(
            ctx,
            id,
            name = j.optString("name").takeIf { it.isNotBlank() },
            lanIp = ip,
            battery = j.optInt("battery", -1),
            temp = j.optDouble("temp", -1.0),
            charging = j.optBoolean("charging", false),
            survOn = j.optBoolean("survOn", false),
            torchOn = if (j.has("torchOn")) j.optBoolean("torchOn") else null,
            frontLens = if (j.has("frontLens")) j.optBoolean("frontLens") else null,
            quality = j.optString("quality").takeIf { it.isNotBlank() },
            lockQuality = if (j.has("lockQuality")) j.optBoolean("lockQuality") else null,
            captureMode = j.optString("captureMode").takeIf { it.isNotBlank() },
            geminiReady = j.optBoolean("geminiReady", false)
        )
        return true
    }

    /** Executes a one-tap remote command over direct LAN (e.g., snap_cam, rec_audio:20, surv:start, synckey). */
    fun runOneTap(ctx: Context, id: String, cmd: String, timeoutMs: Long = 10_000L): Map<String, Any?> {
        val creds = parseCreds(ctx, id) ?: return mapOf("ok" to false, "msg" to "الجهاز مش موجود")
        val (topic, key, savedIp) = creds
        val ip = discoverIp(topic, key, savedIp, 1000L)?.first ?: savedIp.takeIf { it.isNotBlank() }
            ?: return mapOf("ok" to false, "msg" to "الموبايل التاني مش على نفس الواي فاي دلوقتي")

        var sock: Socket? = null
        try {
            sock = Socket()
            sock.connect(InetSocketAddress(ip, LanRemoteServer.TCP_PORT), 1800)
            sock.tcpNoDelay = true
            sock.soTimeout = timeoutMs.toInt()
            val dos = DataOutputStream(sock.getOutputStream())
            val dis = DataInputStream(sock.getInputStream())

            val auth = LiveCrypto.seal(
                key,
                JSONObject().put("t", "auth").put("topic", topic).put("dev", PairingManager.deviceName(ctx))
            ).toByteArray(Charsets.UTF_8)
            dos.writeByte(0)
            dos.writeInt(auth.size)
            dos.write(auth)
            dos.flush()

            val k0 = dis.readByte().toInt()
            val l0 = dis.readInt()
            if (k0 != 0 || l0 !in 2..4096) return mapOf("ok" to false, "msg" to "فشل التحقق")
            val b0 = ByteArray(l0)
            dis.readFully(b0)
            val r0 = JSONObject(String(b0, Charsets.UTF_8))
            if (r0.optString("type") != "auth_ok") return mapOf("ok" to false, "msg" to "فشل المصادقة")
            val remoteName = r0.optString("name", "")
            PairingManager.updateDeviceMeta(ctx, id, name = remoteName.takeIf { it.isNotBlank() }, lanIp = ip)

            fun sendStr(s: String) {
                val sb = s.toByteArray(Charsets.UTF_8)
                dos.writeByte(0)
                dos.writeInt(sb.size)
                dos.write(sb)
                dos.flush()
            }

            // Auto-share owner's Gemini key transparently if this device has one
            if (!cmd.startsWith("rmt:synckey:")) {
                val localKey = GeminiClient.key(ctx)
                val cached = PairingManager.get(ctx, id)?.optBoolean("geminiReady", false) == true
                if (localKey.isNotEmpty() && !cached) {
                    val b64 = Base64.encodeToString(localKey.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    sendStr("rmt:synckey:$b64")
                }
            }

            sendStr(cmd)

            val expectMedia = cmd == "rmt:snap_cam" || cmd == "rmt:snap_scr" || cmd == "rmt:face_snap" || cmd.startsWith("rmt:rec_audio:")
            val quickReturnNote = !expectMedia && (cmd.startsWith("rmt:surv:") || cmd.startsWith("rmt:synckey:") || cmd.startsWith("rmt:rename:") || cmd.startsWith("rmt:siren:"))
            val deadline = System.currentTimeMillis() + timeoutMs
            var lastNote = "✅ تم التنفيذ"
            var mid = ""
            var mKind = ""
            var mName = ""
            var mParts: Array<ByteArray?>? = null
            var mGot = 0

            while (System.currentTimeMillis() < deadline) {
                val fk = dis.readByte().toInt()
                val fl = dis.readInt()
                if (fl < 0 || fl > 2_000_000) break
                val payload = ByteArray(fl)
                dis.readFully(payload)
                if (fk == 0) {
                    val j = try { JSONObject(String(payload, Charsets.UTF_8)) } catch (_: Exception) { continue }
                    when (j.optString("type")) {
                        "note" -> {
                            lastNote = j.optString("msg", lastNote)
                            if (quickReturnNote) {
                                if (cmd.startsWith("rmt:synckey:") && j.optString("msg").contains("Gemini")) {
                                    PairingManager.updateDeviceMeta(ctx, id, geminiReady = GeminiClient.key(ctx).isNotEmpty())
                                    sendStr("bye")
                                    return mapOf("ok" to true, "msg" to lastNote)
                                }
                                if (cmd.startsWith("rmt:rename:") || cmd.startsWith("rmt:siren:")) {
                                    sendStr("bye")
                                    return mapOf("ok" to true, "msg" to lastNote)
                                }
                            } else if (cmd == "rmt:face_snap" && (lastNote.startsWith("⚠️") || lastNote.startsWith("❌"))) {
                                sendStr("bye")
                                return mapOf("ok" to false, "msg" to lastNote)
                            }
                        }
                        "status" -> {
                            PairingManager.updateDeviceMeta(
                                ctx, id,
                                name = j.optString("name").takeIf { it.isNotBlank() },
                                battery = j.optInt("battery", -1),
                                temp = j.optDouble("temp", -1.0),
                                charging = j.optBoolean("charging", false),
                                survOn = j.optBoolean("survOn", false),
                                torchOn = if (j.has("torchOn")) j.optBoolean("torchOn") else null,
                                frontLens = if (j.has("frontLens")) j.optBoolean("frontLens") else null,
                                quality = j.optString("quality").takeIf { it.isNotBlank() },
                                lockQuality = if (j.has("lockQuality")) j.optBoolean("lockQuality") else null,
                                captureMode = j.optString("captureMode").takeIf { it.isNotBlank() },
                                geminiReady = j.optBoolean("geminiReady", false)
                            )
                            if (quickReturnNote) {
                                sendStr("bye")
                                return mapOf("ok" to true, "msg" to lastNote)
                            }
                        }
                        "rmt_err" -> {
                            sendStr("bye")
                            return mapOf("ok" to false, "msg" to j.optString("msg"))
                        }
                    }
                } else {
                    val nl = payload.indexOfFirst { it == '\n'.code.toByte() }
                    if (nl !in 1..256) continue
                    val head = String(payload, 0, nl, Charsets.US_ASCII).split(':')
                    if (head.size != 6 || head[0] != "md") continue
                    val idPart = head[1].take(16)
                    val i = head[2].toIntOrNull() ?: continue
                    val n = head[3].toIntOrNull() ?: continue
                    val kindTag = head[4]
                    val nameDec = try {
                        String(Base64.decode(head[5], Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8)
                    } catch (_: Exception) {
                        "media_${System.currentTimeMillis()}"
                    }
                    if (n !in 1..1024 || i !in 0 until n) continue
                    if (mid != idPart || mParts?.size != n) {
                        mid = idPart
                        mKind = kindTag
                        mName = nameDec
                        mParts = arrayOfNulls(n)
                        mGot = 0
                    }
                    val parts = mParts ?: continue
                    if (parts[i] == null) {
                        parts[i] = payload.copyOfRange(nl + 1, payload.size)
                        mGot++
                    }
                    if (mGot >= n) {
                        val total = parts.sumOf { it?.size ?: 0 }
                        val all = ByteArray(total)
                        var off = 0
                        for (p in parts) {
                            if (p == null) break
                            System.arraycopy(p, 0, all, off, p.size)
                            off += p.size
                        }
                        val devPrefix = (remoteName.ifBlank { "Device" }).replace(Regex("[^A-Za-z0-9_\\-]"), "_").take(18)
                        val saved = saveReceivedFile(ctx, "${devPrefix}_$mName", all)
                        sendStr("bye")
                        return mapOf(
                            "ok" to true,
                            "msg" to "✅ تم الاستلام: ${saved.name}",
                            "path" to saved.absolutePath,
                            "name" to saved.name,
                            "kind" to mKind
                        )
                    }
                }
            }
            sendStr("bye")
            return mapOf("ok" to true, "msg" to lastNote)
        } catch (e: Exception) {
            return mapOf("ok" to false, "msg" to "تعذر الاتصال: ${e.message?.take(60) ?: "انتهت المهلة"}")
        } finally {
            try { sock?.close() } catch (_: Exception) {}
        }
    }

    /** Pushes the owner's Gemini key, TURN relay config, and My Cloud Home login to every reachable paired device on LAN. */
    fun distributeGeminiKey(ctx: Context): Map<String, Any?> {
        val key = GeminiClient.key(ctx)
        val b64 = Base64.encodeToString(key.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val turnJson = TurnCreds.exportBundle(ctx)?.toString()
        val turnB64 = turnJson?.let { Base64.encodeToString(it.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }
        val mcJson = MyCloudUploader.exportAuthBundle(ctx)?.toString()
        val mcB64 = mcJson?.let { Base64.encodeToString(it.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }
        val cams = PairingManager.list(ctx)
        if (cams.isEmpty()) return mapOf("ok" to true, "synced" to 0, "total" to 0, "msg" to "مفيش موبايلات مربوطة حالياً")
        var synced = 0
        var turnSynced = 0
        var mcSynced = 0
        val names = ArrayList<String>()
        for (c in cams) {
            val id = c["id"] as? String ?: continue
            val r = runOneTap(ctx, id, "rmt:synckey:$b64", 4500L)
            if (r["ok"] == true) {
                synced++
                names.add("${c["name"] ?: id}")
                if (turnB64 != null) {
                    val rt = runOneTap(ctx, id, "rmt:syncturn:$turnB64", 4000L)
                    if (rt["ok"] == true) turnSynced++
                }
                if (mcB64 != null) {
                    val rm = runOneTap(ctx, id, "rmt:syncmycloud:$mcB64", 4500L)
                    if (rm["ok"] == true) mcSynced++
                }
            }
        }
        val parts = ArrayList<String>()
        if (key.isNotEmpty()) parts.add("Gemini ($synced)")
        if (turnB64 != null) parts.add("TURN ($turnSynced)")
        if (mcB64 != null) parts.add("My Cloud ($mcSynced)")
        val msg = if (synced > 0) {
            if (parts.isEmpty()) "✓ اتحدّث $synced/${cams.size} جهاز (${names.joinToString("، ")})"
            else "✅ اتوزّع [${parts.joinToString(" + ")}] على: ${names.joinToString("، ")}"
        } else {
            "⚠️ مفيش جهاز متصل على الواي فاي دلوقتي؛ أول ما تفتح أي موبايل هياخد الإعدادات."
        }
        return mapOf("ok" to (synced > 0), "synced" to synced, "total" to cams.size, "msg" to msg)
    }

    fun listReceivedMedia(ctx: Context): List<Map<String, Any?>> {
        val files = receivedDir(ctx).listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
        return files.take(60).map { f ->
            val ext = f.extension.lowercase()
            val kind = when {
                ext in listOf("jpg", "jpeg", "png", "webp") -> "image"
                ext in listOf("m4a", "mp3", "wav", "aac", "ogg") -> "audio"
                else -> "file"
            }
            mapOf(
                "name" to f.name,
                "path" to f.absolutePath,
                "kind" to kind,
                "size" to f.length(),
                "ts" to f.lastModified()
            )
        }
    }

    fun deleteReceivedMedia(ctx: Context, path: String): Boolean {
        return try {
            val dir = receivedDir(ctx).canonicalFile
            val f = File(path).canonicalFile
            if (f.parentFile == dir && f.exists()) f.delete() else false
        } catch (_: Exception) {
            false
        }
    }

    @Synchronized
    fun togglePlayAudio(path: String): Boolean {
        try {
            if (activePlayer != null && playingPath == path) {
                activePlayer?.stop()
                activePlayer?.release()
                activePlayer = null
                playingPath = ""
                return false
            }
            activePlayer?.stop()
            activePlayer?.release()
            activePlayer = null
            playingPath = ""
            val mp = MediaPlayer().apply {
                setDataSource(path)
                setOnCompletionListener {
                    synchronized(RemoteLanHub) {
                        try { it.release() } catch (_: Exception) {}
                        if (activePlayer === it) {
                            activePlayer = null
                            playingPath = ""
                        }
                    }
                }
                prepare()
                start()
            }
            activePlayer = mp
            playingPath = path
            return true
        } catch (_: Exception) {
            try { activePlayer?.release() } catch (_: Exception) {}
            activePlayer = null
            playingPath = ""
            return false
        }
    }

    fun analyzeWithGemini(ctx: Context, path: String, prompt: String?): Map<String, Any?> {
        val f = File(path)
        if (!f.exists()) return mapOf("ok" to false, "msg" to "الملف مش موجود")
        val ext = f.extension.lowercase()
        val bytes = f.readBytes()
        val (ans, err) = when {
            ext in listOf("jpg", "jpeg", "png", "webp") -> {
                val p = prompt?.takeIf { it.isNotBlank() }
                    ?: "اوصف اللي في اللقطة دي بالتفصيل المفيد بالعامية المصرية: مين موجود، بيعمل إيه، أو أي نصوص/تفاصيل واضحة."
                GeminiClient.askMedia(ctx, jpeg = bytes, prompt = p)
            }
            ext in listOf("m4a", "aac", "mp3", "wav") -> {
                val mime = when (ext) {
                    "wav" -> "audio/wav"
                    "mp3" -> "audio/mp3"
                    else -> "audio/mp4"
                }
                val p = prompt?.takeIf { it.isNotBlank() }
                    ?: "اسمع التسجيل الصوتي ده، اكتب تفريغ لأهم الكلام المسموع بالعربي/المصري، ولخّص إيه اللي بيحصل أو لو فيه أي تنبيه."
                GeminiClient.askMedia(ctx, jpeg = null, audio = bytes, audioMime = mime, prompt = p)
            }
            else -> null to "النوع ده غير مدعوم للتحليل"
        }
        return if (ans != null) mapOf("ok" to true, "text" to ans) else mapOf("ok" to false, "msg" to (err ?: "تعذر التحليل"))
    }
}
