package com.irontab.browser.tor

import android.util.Log

/**
 * JNI bridge to configure WebKit's network proxy at the native C level.
 * Uses dlsym() to call webkit_network_session_set_proxy_settings() directly.
 */
object ProxyHelper {

    private const val TAG = "IronTab-ProxyHelper"

    init {
        System.loadLibrary("irontab-native")
    }

    /**
     * Set the proxy for WebKit's default network session.
     * Must be called AFTER WPEView is created (so the session exists).
     *
     * @param proxyUri e.g. "socks5://127.0.0.1:9050" for Tor
     * @return true if proxy was set successfully
     */
    fun setWebKitProxy(proxyUri: String): Boolean {
        Log.i(TAG, "Setting WebKit proxy via JNI: $proxyUri")
        return try {
            val result = nativeSetProxy(proxyUri)
            if (result) {
                Log.i(TAG, "🧅 WebKit proxy configured successfully: $proxyUri")
            } else {
                Log.e(TAG, "Failed to configure WebKit proxy")
            }
            result
        } catch (e: Exception) {
            Log.e(TAG, "JNI proxy error: ${e.message}", e)
            false
        }
    }

    @JvmStatic
    private external fun nativeSetProxy(proxyUri: String): Boolean
}
