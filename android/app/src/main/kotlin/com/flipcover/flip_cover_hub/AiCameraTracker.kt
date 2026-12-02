package com.flipcover.flip_cover_hub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Base64
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class AiCameraTracker(
    private val onZoomRecommended: (Double, String) -> Unit
) {
    private val options = ObjectDetectorOptions.Builder()
        .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
        .enableMultipleObjects()
        .enableClassification()
        .build()

    private val detector = ObjectDetection.getClient(options)
    private val geminiExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    var targetPrompt: String = "person, ball"

    @Volatile
    var geminiApiKey: String = ""

    private var lastMlMs: Long = 0L
    private var lastGeminiMs: Long = 0L
    private var currentSmoothZoom: Double = 1.0

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    fun processFrame(proxy: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastMlMs < 350L) {
            proxy.close()
            return
        }
        lastMlMs = now

        val mediaImage = proxy.image
        if (mediaImage == null) {
            proxy.close()
            return
        }

        val imgW = proxy.width.coerceAtLeast(1)
        val imgH = proxy.height.coerceAtLeast(1)
        val frameArea = (imgW * imgH).toDouble()

        // If Gemini API key is set, periodically query Gemini Vision every 3.5s on a compressed JPEG
        if (geminiApiKey.isNotBlank() && now - lastGeminiMs >= 3500L) {
            lastGeminiMs = now
            val jpegB64 = imageProxyToBase64Jpeg(proxy)
            if (jpegB64 != null) {
                queryGeminiForTarget(jpegB64, targetPrompt, geminiApiKey.trim())
            }
        }

        val inputImage = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
        detector.process(inputImage)
            .addOnSuccessListener { objects ->
                if (objects.isEmpty()) return@addOnSuccessListener
                // If user has Gemini key active, let Gemini steer custom target zoom;
                // otherwise use instant on-device ML Kit bounding box distance zoom!
                if (geminiApiKey.isBlank()) {
                    var bestAreaRatio = 0.0
                    var bestLabel = "هدف"
                    val wantPerson = targetPrompt.contains("شخص") || targetPrompt.contains("person", true) || targetPrompt.contains("لاعب")
                    val wantBall = targetPrompt.contains("كورة") || targetPrompt.contains("كرة") || targetPrompt.contains("ball", true)

                    for (obj in objects) {
                        val box = obj.boundingBox
                        val area = (box.width().coerceAtLeast(1) * box.height().coerceAtLeast(1)).toDouble()
                        val ratio = area / frameArea
                        val labels = obj.labels.joinToString(",") { it.text }
                        // Prefer smaller/medium objects if looking for ball, or largest person
                        if (wantBall && ratio in 0.001..0.05) {
                            bestAreaRatio = ratio
                            bestLabel = "هدف بعيد ($labels)"
                            break
                        } else if (wantPerson || ratio > bestAreaRatio) {
                            bestAreaRatio = ratio
                            bestLabel = if (labels.isNotEmpty()) labels else "هدف"
                        }
                    }

                    val desiredZoom = when {
                        bestAreaRatio <= 0.0 -> 1.0
                        bestAreaRatio < 0.03 -> 2.4
                        bestAreaRatio < 0.08 -> 1.8
                        bestAreaRatio < 0.14 -> 1.3
                        else -> 1.0
                    }
                    currentSmoothZoom = currentSmoothZoom * 0.65 + desiredZoom * 0.35
                    onZoomRecommended(currentSmoothZoom, "تتبع: $bestLabel (${"%.1f".format(currentSmoothZoom)}x)")
                }
            }
            .addOnCompleteListener {
                proxy.close()
            }
    }

    private fun queryGeminiForTarget(b64Jpeg: String, targets: String, key: String) {
        geminiExecutor.execute {
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/interactions")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 6000
                    readTimeout = 8000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("x-goog-api-key", key)
                }

                val prompt = "You are a smart camera auto-zoom assistant. Target(s) to track: '$targets'. " +
                    "Analyze the image and respond ONLY with raw JSON (no markdown): " +
                    "{\"found\":true/false,\"distance\":\"far|medium|close\",\"zoom\":1.0 to 3.5,\"note_ar\":\"short 4-word Arabic status\"}. " +
                    "If target is far recommend zoom 2.0-3.2, medium 1.4-1.9, close or not found 1.0."

                val body = JSONObject().apply {
                    put("model", "gemini-3.8-flash")
                    put(
                        "input",
                        JSONArray().apply {
                            put(JSONObject().put("type", "text").put("text", prompt))
                            put(
                                JSONObject()
                                    .put("type", "image")
                                    .put("data", b64Jpeg)
                                    .put("mime_type", "image/jpeg")
                            )
                        }
                    )
                }

                OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }
                val code = conn.responseCode
                if (code in 200..299) {
                    val respText = conn.inputStream.bufferedReader().readText()
                    val json = JSONObject(respText)
                    val outputs = json.optJSONArray("outputs")
                    var textOut = ""
                    if (outputs != null) {
                        for (i in 0 until outputs.length()) {
                            val item = outputs.getJSONObject(i)
                            if (item.optString("type") == "text") {
                                textOut = item.optString("text", "")
                            }
                        }
                    }
                    val cleaned = textOut.replace("```json", "").replace("```", "").trim()
                    if (cleaned.startsWith("{")) {
                        val parsed = JSONObject(cleaned)
                        val zoom = parsed.optDouble("zoom", 1.0).coerceIn(1.0, 4.0)
                        val note = parsed.optString("note_ar", "Gemini AI")
                        currentSmoothZoom = zoom
                        onZoomRecommended(zoom, "AI: $note (${"%.1f".format(zoom)}x)")
                    }
                }
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun imageProxyToBase64Jpeg(proxy: ImageProxy): String? {
        return try {
            val yBuffer = proxy.planes[0].buffer
            val uBuffer = proxy.planes[1].buffer
            val vBuffer = proxy.planes[2].buffer
            val ySize = yBuffer.remaining()
            val uSize = uBuffer.remaining()
            val vSize = vBuffer.remaining()
            val nv21 = ByteArray(ySize + uSize + vSize)
            yBuffer.get(nv21, 0, ySize)
            vBuffer.get(nv21, ySize, vSize)
            uBuffer.get(nv21, ySize + vSize, uSize)

            val yuv = YuvImage(nv21, ImageFormat.NV21, proxy.width, proxy.height, null)
            val rawOut = ByteArrayOutputStream()
            yuv.compressToJpeg(Rect(0, 0, proxy.width, proxy.height), 55, rawOut)
            val rawBytes = rawOut.toByteArray()
            val bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            val scaled = Bitmap.createScaledBitmap(bmp, 480, (480 * bmp.height / bmp.width.coerceAtLeast(1)).coerceAtLeast(240), true)
            bmp.recycle()
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 60, out)
            scaled.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            null
        }
    }

    fun close() {
        try {
            detector.close()
        } catch (_: Exception) {
        }
        geminiExecutor.shutdownNow()
    }
}
