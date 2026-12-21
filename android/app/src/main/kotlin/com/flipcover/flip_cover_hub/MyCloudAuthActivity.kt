package com.flipcover.flip_cover_hub

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Interactive login page for WD My Cloud Home using Auth0 Web OAuth so the user signs in safely
 * (completing any CAPTCHA themselves) and passes the session tokens back to MyCloudUploader.
 */
class MyCloudAuthActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private var handledCode = false
    private lateinit var infoTv: TextView
    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val localIp = (intent.getStringExtra("localIp") ?: "192.168.1.107").trim()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111724"))
            fitsSystemWindows = true
        }
        infoTv = TextView(this).apply {
            text = "سجّل دخول حساب My Cloud Home — أول ما يخلص هيرجع للتطبيق لوحده"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(24, 18, 24, 18)
            setBackgroundColor(Color.parseColor("#D81B60"))
        }
        root.addView(infoTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val u = request?.url ?: return false
                    return maybeCaptureCode(u, localIp)
                }

                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    val u = url?.let { Uri.parse(it) } ?: return false
                    return maybeCaptureCode(u, localIp)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val u = url?.let { Uri.parse(it) } ?: return
                    maybeCaptureCode(u, localIp)
                }
            }
        }
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        val stateJson = JSONObject()
            .put("app", "My Cloud Home")
            .put("clientId", MyCloudUploader.CLIENT_ID)
            .put("url", "http://$localIp/static/")
            .put("locale", "ar")
            .put("ui_locales", "ar")
            .toString()
        val stateB64 = Base64.encodeToString(stateJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val authUrl = "${MyCloudUploader.AUTH_BASE}/authorize?" +
            "response_type=code" +
            "&client_id=${MyCloudUploader.CLIENT_ID}" +
            "&redirect_uri=${URLEncoder.encode(MyCloudUploader.REDIRECT_URI, "UTF-8")}" +
            "&scope=${URLEncoder.encode("openid offline_access", "UTF-8")}" +
            "&audience=mycloud.com" +
            "&state=${URLEncoder.encode(stateB64, "UTF-8")}"
        web.loadUrl(authUrl)
    }

    private fun maybeCaptureCode(uri: Uri, localIp: String): Boolean {
        val code = uri.getQueryParameter("code") ?: return false
        if (handledCode) return true
        handledCode = true
        runOnUiThread { infoTv.text = "⏳ جاري تفعيل الربط مع My Cloud Home ($localIp)..." }
        io.execute {
            try {
                val payload = JSONObject()
                    .put("grant_type", "authorization_code")
                    .put("client_id", MyCloudUploader.CLIENT_ID)
                    .put("code", code)
                    .put("redirect_uri", MyCloudUploader.REDIRECT_URI)
                    .put("audience", "mycloud.com")
                    .put("scope", "openid offline_access")
                    .toString()
                val c = URL("http://$localIp/proxy/account/oauth/token").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.connectTimeout = 12_000
                c.readTimeout = 15_000
                c.setRequestProperty("Content-Type", "application/json")
                c.doOutput = true
                c.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val rc = c.responseCode
                val body = (if (rc >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() } ?: ""
                c.disconnect()
                if (rc in 200..299) {
                    val j = JSONObject(body)
                    val out = Intent()
                        .putExtra("access_token", j.optString("access_token"))
                        .putExtra("refresh_token", j.optString("refresh_token"))
                        .putExtra("expires_in", j.optLong("expires_in", 3600L))
                    setResult(RESULT_OK, out)
                } else {
                    setResult(RESULT_CANCELED, Intent().putExtra("error", "HTTP $rc"))
                }
            } catch (e: Throwable) {
                setResult(RESULT_CANCELED, Intent().putExtra("error", e.message ?: "تعذر الاتصال بالجهاز $localIp"))
            }
            runOnUiThread { finish() }
        }
        return true
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }
}
