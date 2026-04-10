package com.irontab.browser.renderer

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class SecureWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : WebView(context, attrs, defStyleAttr) {

    companion object {
        private const val TAG = "IronTab-SecureWebView"
    }

    private var isSecureMode = true

    init {
        setupSecureSettings()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupSecureSettings() {
        val settings = this.settings

        settings.javaScriptEnabled = false

        settings.domStorageEnabled = false
        settings.databaseEnabled = false

        settings.allowFileAccess = false
        settings.allowContentAccess = false

        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

        settings.setGeolocationEnabled(false)

        settings.allowFileAccessFromFileURLs = false
        settings.allowUniversalAccessFromFileURLs = false

        settings.savePassword = false

        settings.saveFormData = false

        settings.cacheMode = WebSettings.LOAD_NO_CACHE

        settings.builtInZoomControls = false
        settings.displayZoomControls = false

        settings.loadWithOverviewMode = false
        settings.useWideViewPort = false

        settings.setSupportZoom(false)

        settings.mediaPlaybackRequiresUserGesture = true

        Log.i(TAG, "Secure WebView settings applied")
    }

    fun enableJavaScript(enabled: Boolean) {
        settings.javaScriptEnabled = enabled
    }

    fun loadUrlSecure(url: String) {
        Log.i(TAG, "Loading URL: $url")
        
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: android.webkit.WebResourceRequest?
            ): android.webkit.WebResourceResponse? {
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                Log.i(TAG, "Page started: $url")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                Log.i(TAG, "Page finished: $url")
            }

            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                super.onReceivedError(view, errorCode, description, failingUrl)
                Log.e(TAG, "Page error: $description ($errorCode) for $failingUrl")
            }
        }

        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if (newProgress == 100) {
                    Log.i(TAG, "Page loaded: 100%")
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                Log.i(TAG, "Page title: $title")
            }
        }

        loadUrl(url)
    }

    fun setSecureSurface(secure: Boolean) {
        isSecureMode = secure
        Log.i(TAG, "Secure surface flag set: $secure")
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        clearCache(true)
        clearHistory()
        clearFormData()
        Log.i(TAG, "Cleared all data on detach")
    }
}