package com.progeo.toolbox.router.nano

import com.progeo.lang.tr
import com.progeo.teltonika.tls.CertificatePin
import com.progeo.toolbox.platform.nowIso
import com.progeo.toolbox.router.RouterNetwork
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** What a check found: where the web interface answered, if anywhere. */
data class NanoCheckResult(val webUrl: String?, val looksLikeTpLink: Boolean)

class NanoRouterBusyException : IllegalStateException(
    tr("Close the open router session first.", "Schließ zuerst die offene Router-Sitzung."),
)

/**
 * Checks a nano router from its label: the phone joins its Wi-Fi with the key from the label (a
 * wrong key or a router out of range fails here) and asks for its web interface on the addresses
 * TP-Link uses. Shares the router Wi-Fi with the Teltonika session, so never while one is open.
 */
class NanoRouterCheck(
    private val network: RouterNetwork,
    private val store: NanoRouterStore,
    private val routerSessionOpen: () -> Boolean,
) {
    private val mutex = Mutex()

    suspend fun check(router: NanoRouter): NanoCheckResult = mutex.withLock {
        if (routerSessionOpen()) throw NanoRouterBusyException()
        val link = network.joinWifi(router.ssid, router.wifiKey, timeoutMs = 45_000)
        try {
            val client = network.httpClient(link, CertificatePin(null))
            val result = try {
                probe(listOfNotNull(link.gateway, ROUTER_IP, ACCESS_POINT_IP).distinct()) { url ->
                    withTimeoutOrNull(PROBE_MS) { client.get(url).bodyAsText() }
                }
            } finally {
                client.close()
            }
            store.update(router.mac) { it.copy(checkedAt = nowIso(), webUrl = result.webUrl) }
            result
        } finally {
            network.release()
        }
    }

    companion object {
        /** The web interface in router mode (DHCP on, the phone gets 192.168.0.x). */
        const val ROUTER_IP = "192.168.0.1"

        /** ... and in access point mode. */
        const val ACCESS_POINT_IP = "192.168.0.254"
        private const val PROBE_MS = 8_000L

        /** The first host whose start page answers; [fetch] returns the page or null. */
        suspend fun probe(hosts: List<String>, fetch: suspend (url: String) -> String?): NanoCheckResult {
            for (host in hosts) {
                val url = "http://$host/"
                val page = runCatching { fetch(url) }.getOrNull() ?: continue
                return NanoCheckResult(url, looksLikeTpLink(page))
            }
            return NanoCheckResult(null, false)
        }

        fun looksLikeTpLink(page: String): Boolean =
            listOf("tp-link", "tplink", "TL-WR802N").any { page.contains(it, ignoreCase = true) }
    }
}
