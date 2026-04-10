package com.irontab.browser.dns

import android.util.Log
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cloudflare DNS-over-HTTPS resolver.
 * 
 * Resolves domain names via Cloudflare's 1.1.1.1 DoH endpoint,
 * preventing DNS snooping by ISPs and network operators.
 * 
 * This is used to verify DNS privacy and can resolve domains
 * when the system DNS is unreliable or compromised.
 */
object CloudflareDns {

    private const val TAG = "IronTab-DNS"
    private const val DOH_URL = "https://cloudflare-dns.com/dns-query"

    /**
     * Resolve a domain name via Cloudflare DoH (JSON API).
     * Returns the first A record IP, or null on failure.
     */
    fun resolve(domain: String): String? {
        return try {
            val url = URL("$DOH_URL?name=$domain&type=A")
            val conn = url.openConnection() as HttpURLConnection
            conn.setRequestProperty("Accept", "application/dns-json")
            conn.connectTimeout = 5000
            conn.readTimeout = 5000

            if (conn.responseCode == 200) {
                val reader = BufferedReader(InputStreamReader(conn.inputStream))
                val response = reader.readText()
                reader.close()

                val json = JSONObject(response)
                val answers = json.optJSONArray("Answer")
                if (answers != null && answers.length() > 0) {
                    val ip = answers.getJSONObject(0).getString("data")
                    Log.i(TAG, "DoH resolved $domain → $ip")
                    ip
                } else {
                    Log.w(TAG, "DoH: no answers for $domain")
                    null
                }
            } else {
                Log.e(TAG, "DoH error: ${conn.responseCode}")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "DoH resolve failed: ${e.message}")
            null
        }
    }
}
