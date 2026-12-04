package com.flipcover.flip_cover_hub

import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Seals the live-view signalling messages that travel through the public ntfy.sh relay.
 *
 * Wire format (identical in docs/live/index.html): base64url( iv[12] || AES-256-GCM( deflate-raw( JSON ) ) ).
 * The 32-byte key is only ever in the viewer link's #hash, which browsers never send to a server,
 * so the relay sees opaque bytes and nobody without the link can forge or read an offer.
 */
object LiveCrypto {
    private val rng = SecureRandom()
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
    private const val ALNUM = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun newKey(): String = Base64.encodeToString(ByteArray(32).also { rng.nextBytes(it) }, FLAGS)

    /** ntfy topics are public names: 24 random characters make them unguessable. */
    fun newTopic(): String = "fg" + (1..24).map { ALNUM[rng.nextInt(ALNUM.length)] }.joinToString("")

    fun seal(keyB64: String, obj: JSONObject): String {
        val key = Base64.decode(keyB64, FLAGS)
        val packed = deflate(obj.toString().toByteArray(Charsets.UTF_8))
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + c.doFinal(packed), FLAGS)
    }

    /** Returns null for anything not sealed with [keyB64] (noise, tampering, other links). */
    fun open(keyB64: String, text: String): JSONObject? = try {
        val key = Base64.decode(keyB64, FLAGS)
        val all = Base64.decode(text.trim(), FLAGS)
        if (all.size < 12 + 16) null
        else {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, all, 0, 12))
            val packed = c.doFinal(all, 12, all.size - 12)
            JSONObject(String(inflate(packed), Charsets.UTF_8))
        }
    } catch (_: Exception) {
        null
    }

    private fun deflate(data: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION, true)
        d.setInput(data)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun inflate(data: ByteArray): ByteArray {
        val inf = Inflater(true)
        // "nowrap" inflation needs one extra dummy byte after the raw stream.
        inf.setInput(data + 0.toByte())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
            out.write(buf, 0, n)
            if (out.size() > 256 * 1024) break // a signalling message is never this big
        }
        inf.end()
        return out.toByteArray()
    }
}
