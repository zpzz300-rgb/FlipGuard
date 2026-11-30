package com.flipcover.flip_cover_hub

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.platform.PlatformView

class CoverWebView(
    context: Context,
    messenger: BinaryMessenger,
    viewId: Int,
    args: Map<String, Any?>
) : PlatformView {

    private val channel = MethodChannel(messenger, "flip_cover_hub/webview_$viewId")

    @SuppressLint("SetJavaScriptEnabled")
    private val webView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.builtInZoomControls = true
        settings.displayZoomControls = false
        settings.useWideViewPort = true
        settings.loadWithOverviewMode = true
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                channel.invokeMethod("onUrlChanged", mapOf("url" to (url ?: ""), "title" to (view?.title ?: "")))
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                channel.invokeMethod("onProgress", mapOf("progress" to newProgress))
            }
        }
    }

    init {
        channel.setMethodCallHandler { call, result ->
            when (call.method) {
                "loadUrl" -> {
                    val u = call.argument<String>("url") ?: ""
                    if (u.isNotEmpty()) webView.loadUrl(u)
                    result.success(true)
                }
                "goBack" -> {
                    if (webView.canGoBack()) {
                        webView.goBack()
                        result.success(true)
                    } else {
                        result.success(false)
                    }
                }
                "reload" -> {
                    webView.reload()
                    result.success(true)
                }
                else -> result.notImplemented()
            }
        }
        val initialUrl = args["url"] as? String ?: "https://github.com/zpzz300-rgb/FlipGuard"
        webView.loadUrl(initialUrl)
    }

    override fun getView(): View = webView

    override fun dispose() {
        channel.setMethodCallHandler(null)
        webView.destroy()
    }
}
