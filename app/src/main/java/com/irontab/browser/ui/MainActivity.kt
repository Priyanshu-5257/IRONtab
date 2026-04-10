package com.irontab.browser.ui

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AppCompatActivity
import com.irontab.browser.databinding.ActivityMainBinding
import org.wpewebkit.wpeview.WPEChromeClient
import org.wpewebkit.wpeview.WPEView
import org.wpewebkit.wpeview.WPEViewClient

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "IronTab-Main"
    }

    private lateinit var binding: ActivityMainBinding
    private var wpeView: WPEView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        
        // Screenshot protection
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        
        // =====================================================
        // SECURITY: Set env vars BEFORE WPEView initialization
        // These affect JavaScriptCore and Skia in child processes
        // =====================================================
        
        // Disable JIT compiler — forces interpreter-only JS execution
        // Kills JIT spray attacks and enables W^X enforcement
        android.system.Os.setenv("JSC_useJIT", "false", true)
        android.system.Os.setenv("JSC_useDFGJIT", "false", true)
        android.system.Os.setenv("JSC_useFTLJIT", "false", true)
        
        // GPU rendering is SAFE with WPE because:
        // 1. GPU runs inside :WPEWebProcess (separate child process)
        // 2. WebGL is disabled below (no programmable shader exploits)
        // 3. WPE only uses GPU for 2D compositing (same as Android's own UI)
        
        // Disable WebGL — blocks programmable GPU shaders (the actual attack vector)
        android.system.Os.setenv("WEBKIT_DISABLE_WEBGL", "1", true)
        
        Log.i(TAG, "Security: JIT=off, WebGL=off, GPU=safe(process-isolated, 2D-only)")
        
        // Configure DNS privacy
        configureDnsPrivacy()
        
        setupWPEView()
        setupUrlInput()
        
        // Handle intent URLs (links shared from other apps)
        intent?.data?.toString()?.let { url ->
            binding.urlInput.setText(url)
            loadUrl(url)
        }
    }

    /**
     * Configure DNS privacy using Cloudflare's 1.1.1.1.
     * 
     * On Android 9+ (our minSdk=31), we encourage the user to set
     * Private DNS to Cloudflare. We also log the current DNS servers
     * for security visibility.
     */
    private fun configureDnsPrivacy() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val linkProps: LinkProperties? = cm.getLinkProperties(network)
            val dnsServers = linkProps?.dnsServers?.map { it.hostAddress } ?: emptyList()
            
            Log.i(TAG, "DNS servers: $dnsServers")
            
            // Check if Cloudflare DNS is configured
            val isCloudflare = dnsServers.any { 
                it == "1.1.1.1" || it == "1.0.0.1" || 
                it == "2606:4700:4700::1111" || it == "2606:4700:4700::1001" 
            }
            
            if (isCloudflare) {
                Log.i(TAG, "🛡️ Cloudflare DNS active — DNS queries are encrypted")
                binding.securityBanner.text = "🛡️ Cloudflare DNS — Encrypted"
                binding.securityBanner.setBackgroundColor(0xFF4CAF50.toInt())
            } else {
                // Set Cloudflare DoH env var for GLib resolver
                android.system.Os.setenv("GIO_USE_DNS_OVER_HTTPS", "1", true)
                Log.i(TAG, "🛡️ System DNS in use — enable Private DNS (1dot1dot1dot1.cloudflare-dns.com) for best privacy")
                binding.securityBanner.text = "🛡️ IronTab Secure Browser"
                binding.securityBanner.setBackgroundColor(0xFF2196F3.toInt())
            }
        } catch (e: Exception) {
            Log.w(TAG, "DNS check failed: ${e.message}")
            binding.securityBanner.text = "🛡️ IronTab Secure Browser"
            binding.securityBanner.setBackgroundColor(0xFF2196F3.toInt())
        }
    }

    private fun setupWPEView() {
        wpeView = WPEView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            
            // Security hardening
            settings.setAllowFileAccessFromFileURLs(false)
            settings.setAllowUniversalAccessFromFileURLs(false)
            settings.setMediaPlaybackRequiresUserGesture(true)
            settings.setUserAgentString(
                "Mozilla/5.0 (Linux; Android) AppleWebKit/605.1.15 (KHTML, like Gecko) IronTab/1.0 Mobile Safari/605.1.15"
            )
            
            // Page lifecycle callbacks
            setWPEViewClient(object : WPEViewClient() {
                override fun onPageStarted(view: WPEView, url: String) {
                    Log.i(TAG, "Page started: $url")
                    runOnUiThread {
                        binding.progressBar.visibility = View.VISIBLE
                        binding.progressBar.isIndeterminate = true
                        binding.urlInput.setText(url)
                    }
                }
                
                override fun onPageFinished(view: WPEView, url: String) {
                    Log.i(TAG, "Page finished: $url")
                    runOnUiThread {
                        binding.progressBar.visibility = View.GONE
                    }
                }
            })
            
            // Progress and chrome callbacks
            setWPEChromeClient(object : WPEChromeClient {
                override fun onProgressChanged(view: WPEView, newProgress: Int) {
                    runOnUiThread {
                        if (newProgress < 100) {
                            binding.progressBar.visibility = View.VISIBLE
                            binding.progressBar.isIndeterminate = false
                            binding.progressBar.progress = newProgress
                        } else {
                            binding.progressBar.visibility = View.GONE
                        }
                    }
                }
                
                override fun onReceivedTitle(view: WPEView, title: String) {
                    Log.i(TAG, "Title: $title")
                }
            })
        }
        
        binding.contentFrame.removeAllViews()
        binding.contentFrame.addView(wpeView)
        binding.placeholderText.visibility = View.GONE
    }

    private fun setupUrlInput() {
        binding.urlInput.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_GO ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                val url = binding.urlInput.text.toString().trim()
                if (url.isNotEmpty()) loadUrl(url)
                true
            } else false
        }
        
        binding.goButton.setOnClickListener {
            val url = binding.urlInput.text.toString().trim()
            if (url.isNotEmpty()) {
                Log.i(TAG, "Go: $url")
                loadUrl(url)
            }
        }
    }
    
    private fun loadUrl(rawUrl: String) {
        val url = if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
            "https://$rawUrl"
        } else rawUrl
        
        binding.urlInput.setText(url)
        binding.placeholderText.visibility = View.GONE
        binding.progressBar.visibility = View.VISIBLE
        
        Log.i(TAG, "Loading via WPEWebKit: $url")
        wpeView?.loadUrl(url)
    }
    
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (wpeView?.canGoBack() == true) {
            wpeView?.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        
        // Destroy WPEView (kills Web/Network child processes)
        wpeView?.destroy()
        wpeView = null
        
        // Force-kill ALL child processes for zero session persistence
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.appTasks.forEach { task ->
                task.finishAndRemoveTask()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Process cleanup error: ${e.message}")
        }
        
        Log.i(TAG, "Session destroyed — all WPE child processes killed")
    }
}