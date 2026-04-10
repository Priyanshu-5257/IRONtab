package com.irontab.browser.renderer

import android.content.Context
import android.util.Log

class PixelBuffer(val width: Int, val height: Int) {
    private val TAG = "IronTab-PixelBuffer"
    private var readPfd: android.os.ParcelFileDescriptor? = null
    private var writePfd: android.os.ParcelFileDescriptor? = null
    
    fun init() {
        try {
            val pipes = android.os.ParcelFileDescriptor.createPipe()
            readPfd = pipes[0]
            writePfd = pipes[1]
            Log.i(TAG, "Pixel buffer created: readFd=${readPfd?.fd}, writeFd=${writePfd?.fd}")
        } catch (e: Exception) {
            Log.e(TAG, "Error creating pixel buffer: ${e.message}")
        }
    }
    
    fun getReadFd(): Int = readPfd?.fd ?: -1
    fun getWriteFd(): Int = writePfd?.fd ?: -1
    
    fun release() {
        try {
            readPfd?.close()
            writePfd?.close()
            readPfd = null
            writePfd = null
            Log.i(TAG, "Pixel buffer released")
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing buffer: ${e.message}")
        }
    }
}

class NetworkTunnel {
    private val TAG = "IronTab-NetworkTunnel"
    private var readPfd: android.os.ParcelFileDescriptor? = null
    private var writePfd: android.os.ParcelFileDescriptor? = null
    
    fun init() {
        try {
            val pipes = android.os.ParcelFileDescriptor.createPipe()
            readPfd = pipes[0]
            writePfd = pipes[1]
            Log.i(TAG, "Network tunnel initialized: readFd=${readPfd?.fd}, writeFd=${writePfd?.fd}")
        } catch (e: Exception) {
            Log.e(TAG, "Error creating tunnel: ${e.message}")
        }
    }
    
    fun getReadFd(): Int = readPfd?.fd ?: -1
    fun getWriteFd(): Int = writePfd?.fd ?: -1
    
    fun release() {
        try {
            readPfd?.close()
            writePfd?.close()
            readPfd = null
            writePfd = null
            Log.i(TAG, "Network tunnel released")
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing tunnel: ${e.message}")
        }
    }
}

class EventChannel {
    private val TAG = "IronTab-EventChannel"
    private var readPfd: android.os.ParcelFileDescriptor? = null
    private var writePfd: android.os.ParcelFileDescriptor? = null
    
    fun init() {
        try {
            val pipes = android.os.ParcelFileDescriptor.createPipe()
            readPfd = pipes[0]
            writePfd = pipes[1]
            Log.i(TAG, "Event channel initialized: readFd=${readPfd?.fd}")
        } catch (e: Exception) {
            Log.e(TAG, "Error creating event channel: ${e.message}")
        }
    }
    
    fun getReadFd(): Int = readPfd?.fd ?: -1
    fun getWriteFd(): Int = writePfd?.fd ?: -1
    
    fun release() {
        try {
            readPfd?.close()
            writePfd?.close()
            readPfd = null
            writePfd = null
            Log.i(TAG, "Event channel released")
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing event channel: ${e.message}")
        }
    }
}