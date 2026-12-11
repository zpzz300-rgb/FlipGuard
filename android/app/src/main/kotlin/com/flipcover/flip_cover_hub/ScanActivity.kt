package com.flipcover.flip_cover_hub

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.Lifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors

/**
 * Scans the camera phone's QR code with this phone's back camera. Offline: CameraX for the
 * picture, ZXing for the code. Returns the text as the "text" extra.
 */
class ScanActivity : Activity(), LifecycleOwner {
    companion object {
        const val REQ = 7311
        private const val REQ_CAM = 7312
    }

    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    private val exec = Executors.newSingleThreadExecutor()
    private lateinit var preview: PreviewView
    private lateinit var hint: TextView

    @Volatile
    private var done = false

    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registry.currentState = Lifecycle.State.CREATED
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // A pink frame in the middle shows where to put the code.
        val frame = android.view.View(this).apply {
            background = GradientDrawable().apply {
                setStroke(dp(4), Color.parseColor("#FF80AB"))
                cornerRadius = dp(24).toFloat()
            }
        }
        root.addView(frame, FrameLayout.LayoutParams(dp(250), dp(250), Gravity.CENTER))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(28))
            setBackgroundColor(Color.parseColor("#CC000000"))
        }
        hint = TextView(this).apply {
            text = "وجّه الكاميرا على الكود اللي ظاهر على موبايل الكاميرا"
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        }
        bottom.addView(hint)
        val cancel = Button(this).apply {
            text = "رجوع"
            textSize = 16f
            setOnClickListener {
                setResult(RESULT_CANCELED)
                finish()
            }
        }
        bottom.addView(cancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        root.addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAM)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAM) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
        else hint.text = "لازم تسمح للتطبيق يستخدم الكاميرا عشان يقرا الكود. أو ارجع واكتب الرقم."
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(exec) { img ->
                    try {
                        if (!done) {
                            val plane = img.planes[0]
                            val buf = plane.buffer
                            val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                            val src = PlanarYUVLuminanceSource(
                                bytes, plane.rowStride, img.height, 0, 0, img.width, img.height, false
                            )
                            val text = try {
                                reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
                            } catch (_: Exception) {
                                null
                            } finally {
                                reader.reset()
                            }
                            if (text != null) onFound(text)
                        }
                    } finally {
                        img.close()
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, pv, analysis)
            } catch (_: Exception) {
                hint.text = "الكاميرا مش متاحة دلوقتي. ارجع واكتب الرقم بدل الكود."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onFound(text: String) {
        if (done) return
        if (PairingManager.parseLink(text) == null && PairingManager.parsePairCode(text) == null &&
            CloudLink.parseQr(text) == null) {
            runOnUiThread { hint.text = "ده مش كود FlipGuard. افتح \"اربط موبايل تاني\" على موبايل الكاميرا." }
            return
        }
        done = true
        runOnUiThread {
            setResult(RESULT_OK, intent.putExtra("text", text))
            finish()
        }
    }

    override fun onStart() {
        super.onStart()
        registry.currentState = Lifecycle.State.STARTED
    }

    override fun onResume() {
        super.onResume()
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onPause() {
        registry.currentState = Lifecycle.State.STARTED
        super.onPause()
    }

    override fun onStop() {
        registry.currentState = Lifecycle.State.CREATED
        super.onStop()
    }

    override fun onDestroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        exec.shutdown()
        super.onDestroy()
    }
}
