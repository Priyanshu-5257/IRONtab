package com.irontab.browser.network

import android.content.Context
import android.util.Log
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.io.InputStream
import java.io.OutputStream

class Socks5Proxy(
    private val host: String,
    private val port: Int,
    private val username: String? = null,
    private val password: String? = null
) {
    companion object {
        private const val TAG = "IronTab-SOCKS5"
    }

    private var socket: Socket? = null

    fun connect(): Boolean {
        return try {
            socket = Socket()
            socket?.connect(InetSocketAddress(host, port), 10000)
            
            // SOCKS5 greeting
            val greeting = if (username != null && password != null) {
                byteArrayOf(0x05, 0x02, 0x02, 0x00)  // 2 auth methods: user/pass, no auth
            } else {
                byteArrayOf(0x05, 0x01, 0x00)  // 1 auth method: no auth
            }
            
            socket?.getOutputStream()?.write(greeting)
            
            // Read server auth selection
            val authResponse = ByteArray(2)
            socket?.getInputStream()?.read(authResponse)
            
            if (authResponse[0] != 0x05.toByte()) {
                Log.e(TAG, "Invalid SOCKS version")
                return false
            }
            
            // Handle authentication if needed
            if (authResponse[1] == 0x02.toByte() && username != null && password != null) {
                // Username/password auth
                val authPacket = buildAuthPacket(username, password)
                socket?.getOutputStream()?.write(authPacket)
                
                val authResult = ByteArray(2)
                socket?.getInputStream()?.read(authResult)
                
                if (authResult[1] != 0x00.toByte()) {
                    Log.e(TAG, "Authentication failed")
                    return false
                }
            } else if (authResponse[1] == 0xFF.toByte()) {
                Log.e(TAG, "No acceptable auth methods")
                return false
            }
            
            Log.i(TAG, "SOCKS5 connection established")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to connect to SOCKS5 proxy: ${e.message}")
            false
        }
    }

    private fun buildAuthPacket(user: String, pass: String): ByteArray {
        val userBytes = user.toByteArray(Charsets.UTF_8)
        val passBytes = pass.toByteArray(Charsets.UTF_8)
        
        return byteArrayOf(0x01) +  // auth version
               userBytes.size.toByte() + userBytes +
               passBytes.size.toByte() + passBytes
    }

    fun tunnel(targetHost: String, targetPort: Int): Socket? {
        return try {
            // SOCKS5 connect request
            val request = byteArrayOf(
                0x05,              // SOCKS version
                0x01,              // Connect command
                0x00,              // Reserved
                0x01,              // Address type: IPv4
            ) + java.net.InetAddress.getByName(targetHost).address +
               (targetPort shr 8).toByte() + (targetPort and 0xFF).toByte()

            socket?.getOutputStream()?.write(request)

            // Read server response
            val response = ByteArray(10)
            socket?.getInputStream()?.read(response)

            if (response[1] != 0x00.toByte()) {
                Log.e(TAG, "Tunnel failed with status: ${response[1]}")
                return null
            }

            Log.i(TAG, "Tunnel established to $targetHost:$targetPort")
            socket
        } catch (e: Exception) {
            Log.e(TAG, "Failed to create tunnel: ${e.message}")
            null
        }
    }

    fun disconnect() {
        try {
            socket?.close()
            socket = null
            Log.i(TAG, "SOCKS5 connection closed")
        } catch (e: Exception) {
            Log.e(TAG, "Error disconnecting: ${e.message}")
        }
    }
}

class ProxyManager(private val context: Context) {
    companion object {
        private const val TAG = "IronTab-ProxyManager"
    }

    private var socksProxy: Socks5Proxy? = null
    private var useProxy = false
    private var proxyHost: String = ""
    private var proxyPort: Int = 1080

    fun setProxy(host: String, port: Int, username: String? = null, password: String? = null) {
        proxyHost = host
        proxyPort = port
        socksProxy = Socks5Proxy(host, port, username, password)
        Log.i(TAG, "Proxy configured: $host:$port")
    }

    fun enableProxy(enabled: Boolean) {
        useProxy = enabled
        Log.i(TAG, "Proxy enabled: $enabled")
    }

    fun isProxyEnabled(): Boolean = useProxy

    fun connect(): Boolean {
        if (!useProxy || socksProxy == null) {
            return false
        }
        return socksProxy?.connect() ?: false
    }

    fun disconnect() {
        socksProxy?.disconnect()
    }

    fun getJavaProxy(): Proxy? {
        if (!useProxy || socksProxy == null) {
            return null
        }
        return Proxy(Proxy.Type.SOCKS, InetSocketAddress(proxyHost, proxyPort))
    }
}