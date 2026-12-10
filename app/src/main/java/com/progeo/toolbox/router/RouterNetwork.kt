package com.progeo.toolbox.router

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.progeo.lang.tr
import com.progeo.teltonika.tls.CertificatePin
import com.progeo.teltonika.tls.PinningTrustManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The network to the router, and the router's address on it. */
data class AndroidRouterLink(val network: Network, override val gateway: String?, override val viaCable: Boolean) : RouterLink

/**
 * The path from the phone to the router. The router's Wi-Fi usually has no internet (no SIM yet),
 * so it is requested as a local-only network with [WifiNetworkSpecifier]: Android shows a
 * confirmation once, keeps the phone's internet on mobile data, and only sockets created through
 * the [Network] use the router. The router's HTTP client is bound to it ([httpClient]); the
 * backend keeps using the default network.
 */
class AndroidRouterNetwork(private val context: Context, private val base: OkHttpClient) : RouterNetwork {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    override var lost: Boolean = false
        private set

    override val cableSupported = true

    /**
     * Asks Android for a fresh scan and waits for it (at most 12 s); when Android throttles scans
     * (4 in 2 minutes), the last results are used.
     */
    override suspend fun scanWifi(): List<ScannedWifi> {
        val wifi = context.getSystemService(WifiManager::class.java)
        if (!wifi.isWifiEnabled) {
            throw WifiScanUnavailableException(tr("Wi-Fi is switched off.", "Das WLAN ist ausgeschaltet."))
        }
        // Without location services Android returns an empty list, without saying why.
        val location = context.getSystemService(LocationManager::class.java)
        if (location != null && !LocationManagerCompat.isLocationEnabled(location)) {
            throw WifiScanUnavailableException(
                tr("Switch on location: Android searches for Wi-Fi networks only with it.",
                    "Schalte den Standort ein: Nur dann sucht Android nach WLANs."),
            )
        }
        withTimeoutOrNull(12_000) {
            suspendCancellableCoroutine { cont ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context, intent: Intent) {
                        runCatching { context.unregisterReceiver(this) }
                        if (cont.isActive) cont.resume(Unit)
                    }
                }
                ContextCompat.registerReceiver(
                    context, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
                @Suppress("DEPRECATION")
                if (!wifi.startScan()) {
                    runCatching { context.unregisterReceiver(receiver) }
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }
        val results = try {
            wifi.scanResults
        } catch (e: SecurityException) {
            throw WifiScanUnavailableException(
                tr("The app may not search for Wi-Fi networks (permission \"precise location\").",
                    "Die App darf nicht nach WLANs suchen (Berechtigung „genauer Standort“)."),
            )
        }
        return results.mapNotNull { r ->
            val ssid = if (Build.VERSION.SDK_INT >= 33) r.wifiSsid?.toString()?.removeSurrounding("\"") else @Suppress("DEPRECATION") r.SSID
            if (ssid.isNullOrEmpty()) return@mapNotNull null
            val caps = r.capabilities.orEmpty()
            ScannedWifi(ssid, r.BSSID, r.level, open = listOf("WPA", "WEP", "SAE", "PSK", "EAP", "OWE").none { caps.contains(it) })
        }
    }

    /** Joins [ssid]; suspends until Android connected or gave up (after [timeoutMs]). */
    override suspend fun joinWifi(ssid: String, passphrase: String?, timeoutMs: Int): RouterLink {
        release()
        val spec = WifiNetworkSpecifier.Builder().setSsid(ssid).apply { if (passphrase != null) setWpa2Passphrase(passphrase) }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        val network = suspendCancellableCoroutine { cont ->
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    lost = false
                    if (cont.isActive) cont.resume(network)
                }

                override fun onUnavailable() {
                    if (cont.isActive) cont.resumeWithException(RouterWifiException(ssid))
                }

                override fun onLost(network: Network) {
                    lost = true
                }
            }
            callback = cb
            lost = false
            cm.requestNetwork(request, cb, timeoutMs)
            cont.invokeOnCancellation { release() }
        }
        return AndroidRouterLink(network, gateway(network), viaCable = false)
    }

    /** A USB Ethernet adapter connected to the router (workbench mode). */
    override suspend fun cable(): RouterLink {
        release()
        @Suppress("DEPRECATION")
        val network = cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true }
            ?: throw NoCableException()
        return AndroidRouterLink(network, gateway(network), viaCable = true)
    }

    override fun bindApp(link: RouterLink?) {
        cm.bindProcessToNetwork((link as? AndroidRouterLink)?.network)
    }

    /** Leaves the router's Wi-Fi (Android drops a network nobody requests any more). */
    override fun release() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
    }

    /** The router's address: the DHCP server or the gateway of the network (waits for DHCP). */
    private suspend fun gateway(network: Network): String? {
        repeat(20) {
            cm.getLinkProperties(network)?.let(::gatewayOf)?.let { return it }
            delay(250)
        }
        return null
    }

    private fun gatewayOf(lp: LinkProperties): String? {
        // The DHCP server is only reported from Android 11 on; the gateway is the same router.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            (lp.dhcpServerAddress as? Inet4Address)?.hostAddress?.let { return it }
        }
        return lp.routes.firstOrNull { it.gateway is Inet4Address && !it.gateway!!.isAnyLocalAddress }?.gateway?.hostAddress
    }

    /** An HTTP client that reaches the router only through [link] and trusts only [pin]. */
    override fun httpClient(link: RouterLink, pin: CertificatePin): HttpClient {
        val network = (link as AndroidRouterLink).network
        val okHttp = PinningTrustManager(pin).applyTo(base.newBuilder())
            .socketFactory(network.socketFactory)
            .dns(object : Dns {
                override fun lookup(hostname: String) = network.getAllByName(hostname).toList()
            })
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return HttpClient(OkHttp) { engine { preconfigured = okHttp } }
    }
}
