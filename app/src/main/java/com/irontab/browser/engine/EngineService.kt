package com.irontab.browser.engine

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log

class EngineService : Service() {

    companion object {
        private const val TAG = "IronTab-Engine"
        init {
            try {
                System.loadLibrary("irontab-native")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "Native library not found: ${e.message}")
            }
        }
    }

    private var nativeEngine: Long = 0

    private val binder = object : IEngineInterface.Stub() {
        override fun startEngine(url: String, pixelFdParam: ParcelFileDescriptor?, netFdParam: ParcelFileDescriptor?) {
            Log.i(TAG, "AIDL startEngine called for: $url")
            
            val pixelFd = pixelFdParam?.detachFd() ?: -1
            val netFd = netFdParam?.detachFd() ?: -1

            Log.i(TAG, "Initializing native engine... PixelFD: $pixelFd, NetFD: $netFd")
            
            // Start the native execution block. This will trap the thread.
            try {
                nativeEngine = nativeInitEngine(url, pixelFd, netFd, -1)
            } catch (e: Exception) {
                Log.e(TAG, "Fatal engine exception: ${e.message}")
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "EngineService created (Isolated Process)")
    }

    override fun onBind(intent: Intent?): IBinder? {
        Log.i(TAG, "EngineService Bound")
        return binder
    }

    private external fun nativeInitEngine(url: String, pixelFd: Int, socketFd: Int, eventFd: Int): Long

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "EngineService destroyed")
    }
}