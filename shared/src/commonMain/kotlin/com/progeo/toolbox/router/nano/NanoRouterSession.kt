package com.progeo.toolbox.router.nano

import com.progeo.lang.tr
import com.progeo.teltonika.api.RouterException
import com.progeo.teltonika.tls.CertificatePin
import com.progeo.toolbox.platform.nowIso
import com.progeo.toolbox.router.RouterLink
import com.progeo.toolbox.router.RouterNetwork
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class NanoWebUnreachableException : RouterException(
    tr(
        "Joined the Wi-Fi, but $NANO_WEB_URL does not answer: this does not seem to be a TP-Link router.",
        "Mit dem WLAN verbunden, aber $NANO_WEB_URL antwortet nicht: Das scheint kein TP-Link-Router zu sein.",
    ),
)

/** The TP-Link web interface: the router's own DNS answers this name, so it only works on its Wi-Fi. */
const val NANO_WEB_URL = "http://tplinkwifi.net/"

/**
 * A held connection to a nano router's Wi-Fi. The phone stays on it although it has no internet
 * (Android keeps a requested local-only network as long as the request lives) until [close]. On
 * connecting, $NANO_WEB_URL is fetched first: it answers only on a TP-Link's Wi-Fi.
 *
 * Shares the router Wi-Fi with the Teltonika session and [NanoRouterCheck]: one at a time.
 */
class NanoRouterSession(
    private val network: RouterNetwork,
    private val store: NanoRouterStore,
    private val routerSessionOpen: () -> Boolean,
) {
    enum class Phase { CONNECTING, CONNECTED, FAILED }

    data class State(val router: NanoRouter, val phase: Phase, val error: String? = null)

    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state.asStateFlow()

    private val mutex = Mutex()
    private var link: RouterLink? = null
    private var client: HttpClient? = null

    /** Whether this session holds the router Wi-Fi. */
    val isOpen: Boolean get() = link != null

    /** The Wi-Fi went away under the open session (router off, out of range). */
    val lost: Boolean get() = link != null && network.lost

    /** Joins [router]'s Wi-Fi and checks the web interface; the outcome is in [state]. */
    suspend fun connect(router: NanoRouter) {
        mutex.withLock {
            val current = _state.value
            if (current?.router?.mac == router.mac && current.phase == Phase.CONNECTED && !lost) return
            if (routerSessionOpen()) {
                _state.value = State(router, Phase.FAILED, NanoRouterBusyException().message)
                return
            }
            drop()
            _state.value = State(router, Phase.CONNECTING)
            try {
                val joined = network.joinWifi(router.ssid, router.wifiKey, timeoutMs = 45_000)
                link = joined
                val http = network.httpClient(joined, CertificatePin(null))
                client = http
                val page = withTimeoutOrNull(PING_MS) { runCatching { http.get(NANO_WEB_URL).bodyAsText() }.getOrNull() }
                if (page == null || !NanoRouterCheck.looksLikeTpLink(page)) throw NanoWebUnreachableException()
                store.update(router.mac) { it.copy(checkedAt = nowIso(), webUrl = NANO_WEB_URL) }
                _state.value = State(router, Phase.CONNECTED)
            } catch (e: CancellationException) {
                drop()
                _state.value = null
                throw e
            } catch (e: Exception) {
                drop()
                _state.value = State(router, Phase.FAILED, e.message ?: e.toString())
            }
        }
    }

    /** What [configure] did. */
    data class SetupResult(val wifiChanged: Boolean, val passwordCreated: Boolean, val modeChanged: Boolean, val unconfirmed: Boolean)

    /**
     * Sets the connected router up: creates the admin password on a factory-new router (the
     * router's own, [NanoRouter.loginPassword]), logs in, sets the Wi-Fi name and WPA2 key and,
     * with [accessPoint], switches to access point mode (the router reboots). The router's Wi-Fi
     * restarts, so the session ends; the phone keeps the new name and key. [onStep] reports
     * progress.
     */
    suspend fun configure(ssid: String, key: String, accessPoint: Boolean, onStep: (String) -> Unit = {}): SetupResult = mutex.withLock {
        val current = _state.value
        val http = client()
        if (current == null || http == null) throw TpLinkException(tr("Not connected to the router.", "Nicht mit dem Router verbunden."))
        val router = current.router
        val web = TpLinkClient(http)
        onStep(tr("Reading the router…", "Lese den Router…"))
        val state = web.state()
        var created = false
        if (state.firstLogin) {
            onStep(tr("Creating the admin password…", "Lege das Admin-Passwort an…"))
            web.createPassword(router.loginPassword)
            created = true
        }
        onStep(tr("Logging in…", "Melde mich an…"))
        web.login(router.loginPassword)
        val wlan = web.wlans().let { all -> all.firstOrNull { it.band.startsWith("2.4") } ?: all.firstOrNull() }
            ?: throw TpLinkException(tr("The router reports no Wi-Fi.", "Der Router meldet kein WLAN."))
        val changeWifi = wlan.ssid != ssid || router.wifiKey != key
        val changeMode = accessPoint && state.mode != MODE_ACCESS_POINT
        var unconfirmed = false
        if (changeWifi) {
            onStep(tr("Setting Wi-Fi name and key…", "Setze WLAN-Name und Schlüssel…"))
            try {
                web.setWifi(wlan, ssid, key)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TpLinkConnectionException) {
                // The router may restart its Wi-Fi before the answer arrives: most likely applied.
                unconfirmed = true
            } catch (e: TpLinkException) {
                throw e
            } catch (e: Exception) {
                unconfirmed = true
            }
            store.update(router.mac) { it.copy(ssid = ssid, wifiKey = key, checkedAt = nowIso()) }
        }
        if (changeMode && !unconfirmed) {
            onStep(tr("Switching to access point mode, the router restarts…", "Schalte auf Access-Point-Modus, der Router startet neu…"))
            web.setMode(MODE_ACCESS_POINT)
        } else if (!unconfirmed) {
            web.logout()
        }
        // The Wi-Fi this session joined is gone (new name or key, or a reboot).
        if (changeWifi || changeMode) {
            drop()
            _state.value = null
        }
        SetupResult(changeWifi, created, changeMode && !unconfirmed, unconfirmed)
    }

    /** The HTTP client bound to the router's Wi-Fi, while connected. */
    fun client(): HttpClient? = client.takeIf { _state.value?.phase == Phase.CONNECTED }

    /** Routes the whole app (the web view) through the router's Wi-Fi, or back ([on] false). */
    fun bindApp(on: Boolean) {
        network.bindApp(if (on) link else null)
    }

    /** Leaves the router's Wi-Fi. */
    fun close() {
        drop()
        _state.value = null
    }

    /** Forgets a failed attempt. */
    fun dismissError() {
        if (_state.value?.phase == Phase.FAILED) _state.value = null
    }

    private fun drop() {
        client?.close()
        client = null
        if (link != null) {
            network.bindApp(null)
            network.release()
            link = null
        }
    }

    companion object {
        private const val PING_MS = 10_000L
        const val MODE_ACCESS_POINT = "AP"
    }
}
