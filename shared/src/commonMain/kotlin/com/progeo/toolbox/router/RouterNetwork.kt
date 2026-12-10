package com.progeo.toolbox.router

import com.progeo.lang.tr
import com.progeo.teltonika.api.RouterException
import com.progeo.teltonika.tls.CertificatePin
import io.ktor.client.HttpClient

class RouterWifiException(ssid: String) : RouterException(
    tr(
        "The phone could not join the Wi-Fi \"$ssid\". Is the router on and close by? Allow the connection when the phone asks.",
        "Das Handy konnte sich nicht mit dem WLAN \"$ssid\" verbinden. Ist der Router an und in der Nähe? Erlaube die " +
            "Verbindung, wenn das Handy fragt.",
    ),
    "joining $ssid failed",
)

class NoCableException : RouterException(
    tr(
        "No network cable found. Connect the router with a USB Ethernet adapter.",
        "Kein Netzwerkkabel gefunden. Schließ den Router mit einem USB-Ethernet-Adapter an.",
    ),
)

/** A Wi-Fi network the phone sees nearby. [level] in dBm; [open]: no password. */
data class ScannedWifi(val ssid: String, val bssid: String?, val level: Int, val open: Boolean)

class WifiScanUnavailableException(reason: String) : RouterException(reason)

/** The network to the router, and the router's address on it. */
interface RouterLink {
    /** The router's address (DHCP server or gateway), if the platform could tell. */
    val gateway: String?
    val viaCable: Boolean
}

/**
 * The path from the phone to the router. The router's Wi-Fi usually has no internet (no SIM
 * yet): Android requests it as a local-only network and binds only the router's client to it;
 * iOS joins it with NEHotspotConfiguration. The backend keeps using the phone's internet.
 */
interface RouterNetwork {
    /** The link went away (Wi-Fi lost, cable pulled). */
    val lost: Boolean

    /** Whether the platform can reach a router by cable. */
    val cableSupported: Boolean

    /** Joins [ssid]; suspends until the phone connected or gave up (after [timeoutMs]). */
    suspend fun joinWifi(ssid: String, passphrase: String?, timeoutMs: Int = 60_000): RouterLink

    /** The router on a USB Ethernet adapter; [NoCableException] without one. */
    suspend fun cable(): RouterLink

    /**
     * The Wi-Fi networks nearby (Android: needs precise location).
     * iOS lets no app scan: [WifiScanUnavailableException].
     */
    suspend fun scanWifi(): List<ScannedWifi> = throw WifiScanUnavailableException(
        tr("This phone cannot search for Wi-Fi networks. Scan the router's label instead.",
            "Dieses Handy kann nicht nach WLANs suchen. Scanne stattdessen das Etikett des Routers."),
    )

    /** Leaves the router's Wi-Fi. */
    fun release()

    /**
     * Routes all of the app's traffic, a web view included, through [link] (null: back to the
     * default network). Android only; iOS joins the router Wi-Fi for the whole phone anyway.
     */
    fun bindApp(link: RouterLink?) {}

    /** An HTTP client that reaches the router only through [link] and trusts only [pin]. */
    fun httpClient(link: RouterLink, pin: CertificatePin): HttpClient
}
