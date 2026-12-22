package com.antigravity.remoteapp

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-touch LAN UDP auto-discovery & automatic one-time pairing for Antigravity PC Bridge.
 * Broadcasts AG_BRIDGE_DISCOVER on UDP 45876; when the PC Bridge responds with its LAN URL
 * and short-lived pair_code, exchanges it via POST /pair/exchange and stores encrypted credentials.
 */
object BridgeAutoDiscovery {
    private const val TAG = "BridgeAutoDiscovery"
    private const val DISCOVERY_PORT = 45876
    private const val PROBE_PAYLOAD = "AG_BRIDGE_DISCOVER"
    private val inFlight = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    data class DiscoveryResult(
        val connected: Boolean,
        val url: String = "",
        val host: String = ""
    )

    fun discoverAndPairIfNeeded(
        context: Context,
        force: Boolean = false,
        onDone: ((DiscoveryResult) -> Unit)? = null
    ) {
        val app = context.applicationContext
        if (!inFlight.compareAndSet(false, true)) return
        Thread {
            var result = DiscoveryResult(false)
            try {
                val existingUrl = AppPrefs.bridgeUrl(app)
                val existingToken = AppPrefs.bridgeToken(app)
                if (!force && existingUrl.isNotEmpty() && existingToken.isNotEmpty()) {
                    if (isBridgeHealthy(existingUrl, existingToken)) {
                        result = DiscoveryResult(true, existingUrl, "")
                        return@Thread
                    }
                }
                val announced = broadcastProbe()
                if (announced != null) {
                    val url = announced.optString("url", "").trim().trimEnd('/')
                    val host = announced.optString("host", "").trim()
                    val pairCode = announced.optString("pair_code", "").trim()
                    if (url.isNotEmpty() && pairCode.isNotEmpty()) {
                        val exchangedToken = exchangePairCode(app, url, pairCode)
                        if (exchangedToken.isNotEmpty()) {
                            AppPrefs.get(app).edit()
                                .putString(AppPrefs.KEY_BRIDGE_URL, url)
                                .apply()
                            AppPrefs.saveBridgeToken(app, exchangedToken)
                            Log.i(TAG, "Auto-paired PC Bridge at $url ($host)")
                            result = DiscoveryResult(true, url, host)
                        }
                    } else if (url.isNotEmpty() && existingToken.isNotEmpty() && isBridgeHealthy(url, existingToken)) {
                        AppPrefs.get(app).edit()
                            .putString(AppPrefs.KEY_BRIDGE_URL, url)
                            .apply()
                        result = DiscoveryResult(true, url, host)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "LAN discovery skipped: ${e.javaClass.simpleName}: ${e.message}")
            } finally {
                inFlight.set(false)
                onDone?.let { cb -> mainHandler.post { cb(result) } }
            }
        }.start()
    }

    private fun isBridgeHealthy(baseUrl: String, token: String): Boolean {
        return try {
            val conn = (URL("${baseUrl.trimEnd('/')}/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 1500
                readTimeout = 1500
                setRequestProperty("X-Bridge-Token", token)
            }
            try {
                conn.responseCode in 200..299
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun broadcastProbe(): JSONObject? {
        var socket: DatagramSocket? = null
        return try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 1600
            }
            val payload = PROBE_PAYLOAD.toByteArray(Charsets.UTF_8)
            val targets = LinkedHashSet<InetAddress>()
            targets.add(InetAddress.getByName("255.255.255.255"))
            try {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ia in iface.interfaceAddresses) {
                        val bcast = ia.broadcast
                        if (bcast is Inet4Address) targets.add(bcast)
                    }
                }
            } catch (_: Exception) {
            }
            for (addr in targets) {
                try {
                    socket.send(DatagramPacket(payload, payload.size, addr, DISCOVERY_PORT))
                } catch (_: Exception) {
                }
            }
            val buf = ByteArray(2048)
            val resp = DatagramPacket(buf, buf.size)
            socket.receive(resp)
            val text = String(resp.data, 0, resp.length, Charsets.UTF_8).trim()
            val obj = JSONObject(text)
            if (obj.optString("type") == "ag_bridge_announce") obj else null
        } catch (_: Exception) {
            null
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun exchangePairCode(app: Context, baseUrl: String, pairCode: String): String {
        val deviceId = try {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.ANDROID_ID).orEmpty()
        } catch (_: Exception) {
            ""
        }
        val body = JSONObject()
            .put("pair_code", pairCode)
            .put("device_id", deviceId)
            .put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .toString()
            .toByteArray(Charsets.UTF_8)

        val conn = (URL("${baseUrl.trimEnd('/')}/pair/exchange").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 3500
            readTimeout = 3500
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        return try {
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode !in 200..299) return ""
            val respText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            JSONObject(respText).optString("token", "").trim()
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
    }
}
