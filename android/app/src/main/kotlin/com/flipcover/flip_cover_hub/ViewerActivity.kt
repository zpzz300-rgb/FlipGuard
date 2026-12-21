package com.flipcover.flip_cover_hub

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast

/**
 * Watches a linked camera inside the app: the same viewer page as the browser link
 * (docs/live), in a full-screen WebView with the microphone allowed for talking, photos
 * saved to the gallery, and a floating picture-in-picture window when the owner leaves.
 */
class ViewerActivity : Activity() {
    companion object {
        private const val REQ_MIC = 7401

        fun open(ctx: Context, id: String): Boolean {
            val cam = PairingManager.get(ctx, id) ?: return false
            PairingManager.markOpened(ctx, id)
            val i = Intent(ctx, ViewerActivity::class.java)
                .putExtra("url", cam.optString("url"))
                .putExtra("name", cam.optString("name"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            return true
        }

        /** All saved cameras side by side (docs/live/multi.html, one small player each). */
        fun openAll(ctx: Context, ids: List<String>?): Boolean {
            val all = PairingManager.list(ctx)
            val pick = all.filter { ids.isNullOrEmpty() || ids.contains(it["id"]) }.take(6)
            if (pick.isEmpty()) return false
            val arr = org.json.JSONArray()
            for (c in pick) {
                val url = c["url"] as? String ?: continue
                val hash = url.substringAfter('#', "")
                if (hash.isEmpty()) continue
                arr.put(org.json.JSONObject().put("h", hash).put("n", c["name"] as? String ?: ""))
                PairingManager.markOpened(ctx, c["id"] as? String ?: "")
            }
            if (arr.length() == 0) return false
            val b64 = Base64.encodeToString(arr.toString().toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val i = Intent(ctx, ViewerActivity::class.java)
                .putExtra("url", CctvPrefs.LIVE_VIEWER_URL + "multi.html#c=" + b64)
                .putExtra("name", "كل الكاميرات")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            return true
        }
    }

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var pendingMic: PermissionRequest? = null
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null

    @Volatile
    private var live = false

    @Volatile
    private var aspect = Rational(16, 9)

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: run {
            finish()
            return
        }
        title = intent.getStringExtra("name") ?: "FlipGuard"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#0B0F14")
        window.navigationBarColor = Color.parseColor("#0B0F14")

        root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#0B0F14")) }
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
        }
        web.setBackgroundColor(Color.parseColor("#0B0F14"))
        web.addJavascriptInterface(Bridge(), "FlipGuardApp")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.toString().startsWith(CctvPrefs.LIVE_VIEWER_URL)) return false
                // Anything else (help links etc.) opens in the browser, never inside the viewer.
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, u))
                } catch (_: Exception) {
                }
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val wantsMic = request.resources.contains(PermissionRequest.RESOURCE_AUDIO_CAPTURE)
                    val fromViewer = request.origin.toString().startsWith("https://zpzz300-rgb.github.io")
                    if (!wantsMic || !fromViewer) {
                        request.deny()
                        return@runOnUiThread
                    }
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                    } else {
                        pendingMic?.deny()
                        pendingMic = request
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
                    }
                }
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullView?.let { root.removeView(it) }
                fullView = view
                fullCallback = callback
                root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                setFullscreenUi(true)
            }

            override fun onHideCustomView() {
                fullView?.let { root.removeView(it) }
                fullView = null
                fullCallback = null
                setFullscreenUi(false)
            }
        }
        web.loadUrl(withAppFlag(url))
    }

    // Another camera opened from the list while this one is still showing.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = intent.getStringExtra("url") ?: return
        setIntent(intent)
        live = false
        leaving = false
        web.evaluateJavascript("try{cleanup()}catch(e){}", null)
        // Only the #hash differs between cameras: go through a blank page so it really reloads.
        web.postDelayed({ web.loadUrl("about:blank") }, 200)
        web.postDelayed({ web.loadUrl(withAppFlag(url)) }, 400)
    }

    /** "?app=1" tells the page it runs inside FlipGuard (save photos through the app, PiP). */
    private fun withAppFlag(url: String): String {
        val hash = url.indexOf('#')
        return if (hash < 0) "$url?app=1" else url.substring(0, hash) + "?app=1" + url.substring(hash)
    }

    @Suppress("DEPRECATION")
    private fun setFullscreenUi(on: Boolean) {
        window.decorView.systemUiVisibility = if (on) {
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } else 0
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_MIC) return
        val req = pendingMic ?: return
        pendingMic = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            req.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
        } else {
            req.deny()
        }
    }

    // Leaving the app while the video plays: keep watching in a small floating window.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        enterPip()
    }

    private fun enterPip() {
        if (!live || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        try {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(aspect).build())
        } catch (_: Exception) {
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        web.evaluateJavascript("document.body.classList.toggle('pip', $isInPictureInPictureMode)", null)
    }

    override fun onBackPressed() {
        if (fullView != null) {
            fullCallback?.onCustomViewHidden()
            return
        }
        // The page may handle back itself (one camera made big in the grid goes back to the grid).
        web.evaluateJavascript("(function(){try{return !!(window.fgBack&&fgBack())}catch(e){return false}})()") { r ->
            if (r != "true") leave()
        }
    }

    private var leaving = false

    private fun leave() {
        if (leaving) return
        leaving = true
        // Tell the camera we left (frees it right away instead of after a timeout).
        try {
            web.evaluateJavascript("try{cleanup()}catch(e){}", null)
        } catch (_: Exception) {
        }
        web.postDelayed({
            // The viewer lives in its own task: bring the app itself back, not the home screen.
            try {
                packageManager.getLaunchIntentForPackage(packageName)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                    startActivity(it)
                }
            } catch (_: Exception) {
            }
            finish()
        }, 250)
    }

    override fun onDestroy() {
        try {
            web.evaluateJavascript("try{cleanup()}catch(e){}", null)
            web.stopLoading()
            web.destroy()
        } catch (_: Exception) {
        }
        pendingMic?.deny()
        super.onDestroy()
    }

    /** Called from the viewer page (only when it runs in this activity). */
    inner class Bridge {
        @JavascriptInterface
        fun setLive(on: Boolean, w: Int, h: Int) {
            live = on
            if (w > 0 && h > 0) {
                // PiP accepts aspect ratios between 1:2.39 and 2.39:1.
                val r = (w.toFloat() / h).coerceIn(0.42f, 2.39f)
                aspect = Rational((r * 1000).toInt(), 1000)
            }
        }

        @JavascriptInterface
        fun saveJpeg(b64: String, name: String): Boolean {
            return try {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                if (bytes.size > 15_000_000) return false
                val safe = name.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }.ifBlank { "FlipGuard.jpg" }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, safe)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/FlipGuard")
                    }
                }
                val uri: Uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
                contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return false
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun pip() {
            runOnUiThread { enterPip() }
        }

        @JavascriptInterface
        fun close() {
            runOnUiThread { leave() }
        }

        @JavascriptInterface
        fun ntfyPost(topic: String, body: String): Int {
            // Browser/WebView POST sends Origin: github.io which ntfy.sh now rejects (40399).
            // Native HttpURLConnection omits Origin and succeeds (200) against existing shop cameras.
            if (!topic.matches(Regex("^[a-zA-Z0-9_-]{8,80}$")) || body.length > 65_536) return -1
            return try {
                val conn = (java.net.URL("https://ntfy.sh/$topic").openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 8000
                    readTimeout = 8000
                    setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                }
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                conn.disconnect()
                code
            } catch (_: Exception) {
                0
            }
        }

        @JavascriptInterface
        fun toast(msg: String) {
            runOnUiThread { Toast.makeText(this@ViewerActivity, msg.take(120), Toast.LENGTH_SHORT).show() }
        }
    }
}
