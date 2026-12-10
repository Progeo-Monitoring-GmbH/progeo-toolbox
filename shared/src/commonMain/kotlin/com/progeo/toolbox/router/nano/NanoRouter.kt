package com.progeo.toolbox.router.nano

import com.progeo.core.security.SecretCipher
import com.progeo.teltonika.label.RouterLabels
import com.progeo.toolbox.data.StoreGuard
import com.progeo.toolbox.platform.isFile
import com.progeo.toolbox.platform.readText
import com.progeo.toolbox.platform.writeAtomically
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import okio.FileSystem
import okio.Path

/**
 * A TP-Link nano router (TL-WR802N V4) used as Wi-Fi access point for the microBOXes. Known by
 * its MAC (label barcode, or the BSSID of its Wi-Fi) - the label has no serial number. Factory
 * state: the Wi-Fi `TP-Link_<last 4 hex digits of the MAC>` (open, or with the 8 digits at
 * "Wireless Password/PIN" on the label) and the admin password [FACTORY_ADMIN_PASSWORD].
 */
@Serializable
data class NanoRouter(
    /** The label's MAC as `AA:BB:CC:DD:EE:FF`. */
    val mac: String,
    val model: String = MODEL,
    val ssid: String,
    /** The Wi-Fi password; null: open. */
    val wifiKey: String?,
    /** The web interface's admin password; null: still the factory one. */
    val adminPassword: String? = null,
    /** When the label was scanned (ISO). */
    val scannedAt: String,
    /** The last check: when, and where the web interface answered. */
    val checkedAt: String? = null,
    val webUrl: String? = null,
    val note: String? = null,
) {
    override fun toString() = "NanoRouter($mac, $ssid, ${if (wifiKey == null) "open" else "***"}, admin ${if (adminPassword == null) "factory" else "***"})"

    /** The password to log in to the web interface with. */
    val loginPassword: String get() = adminPassword ?: FACTORY_ADMIN_PASSWORD

    companion object {
        const val MODEL = "TL-WR802N"
        const val FACTORY_ADMIN_PASSWORD = "TL-WR802N"
    }
}

/**
 * The two barcodes (Code 128) on the TL-WR802N label: "MAC Address" (`E0D3625B7F06`, maybe with
 * dashes) and "Wireless Password/PIN" (8 digits): the Wi-Fi password, if the Wi-Fi has one. Neither
 * looks like a Teltonika code (10-digit serial or `WIFI:`/`SN:` fields), so both scanners share
 * one button.
 */
object NanoLabels {
    sealed interface Part {
        data class Mac(val mac: String) : Part
        /** "Wireless Password/PIN": the Wi-Fi password, if the Wi-Fi has one. */
        data class Pin(val pin: String) : Part {
            override fun toString() = "Pin(***)"
        }
    }

    private val PIN = Regex("\\d{8}")
    private val FACTORY_SSID = Regex("TP-Link_[0-9A-Fa-f]{4}")

    /** What a scanned or typed code is on a nano router label; null if neither part. */
    fun part(code: String): Part? {
        val text = code.trim()
        if (PIN.matches(text)) return Part.Pin(text)
        return RouterLabels.normalizeMac(text)?.let { Part.Mac(it) }
    }

    /** The factory SSID: `TP-Link_` and the last two bytes of the MAC (`…:7F:06` → `TP-Link_7F06`). */
    fun factorySsid(mac: String): String = "TP-Link_" + mac.replace(":", "").takeLast(4).uppercase()

    /**
     * The id of a router found by its Wi-Fi: the BSSID if Android gave a real one (it is the
     * label's MAC on the TL-WR802N), else the SSID - a later label scan of the same router then
     * finds it by its factory SSID.
     */
    fun macFromWifi(bssid: String?, ssid: String): String {
        val mac = bssid?.let { RouterLabels.normalizeMac(it) }
        return if (mac == null || mac == "02:00:00:00:00:00") ssid else mac
    }

    /** A Wi-Fi name as the nano router has it from the factory. */
    fun isFactorySsid(ssid: String): Boolean = FACTORY_SSID.matches(ssid)

    /** A Wi-Fi name the router takes: 1 to 32 printable ASCII characters. */
    fun validSsid(ssid: String): Boolean = ssid.length in 1..32 && ssid.all { it.code in 0x20..0x7e }

    /** A WPA2 key has 8 to 63 characters. */
    fun validKey(key: String): Boolean = key.length in 8..63 && key.all { it.code in 0x20..0x7e }
}

/**
 * The nano routers on the phone, encrypted as a whole (the Wi-Fi keys), like the Teltonika routers
 * in RouterStore. Phone only for now: the backend knows routers by serial number.
 */
class NanoRouterStore(private val fs: FileSystem, private val file: Path, private val cipher: SecretCipher) {

    @Serializable
    private data class Stored(val format: Int = 1, val routers: List<NanoRouter> = emptyList())

    private val mutex = Mutex()
    private val guard = StoreGuard(fs, file)
    val loadError: StateFlow<String?> = guard.error
    private val _routers = MutableStateFlow<List<NanoRouter>>(emptyList())
    val routers: StateFlow<List<NanoRouter>> = _routers.asStateFlow()

    fun get(mac: String): NanoRouter? = _routers.value.firstOrNull { it.mac == mac }

    /** By MAC, or by the factory SSID the MAC gives (the Wi-Fi's BSSID may differ from the label's MAC). */
    fun find(mac: String?, ssid: String?): NanoRouter? =
        _routers.value.firstOrNull { (mac != null && it.mac == mac) || (ssid != null && it.ssid == ssid) }

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    private fun loadLocked() {
        try {
            if (fs.isFile(file)) _routers.value = json.decodeFromString<Stored>(cipher.decrypt(fs.readText(file))).routers
            guard.loadedOk()
        } catch (e: Exception) {
            guard.loadFailed(e)
        }
    }

    /** Adds the router or replaces the one with its MAC. */
    suspend fun put(router: NanoRouter) = write { list -> list.filter { it.mac != router.mac } + router }

    suspend fun update(mac: String, change: (NanoRouter) -> NanoRouter) = write { list -> list.map { if (it.mac == mac) change(it) else it } }

    suspend fun delete(mac: String) = write { list -> list.filter { it.mac != mac } }

    private suspend fun write(change: (List<NanoRouter>) -> List<NanoRouter>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            guard.checkWritable(::loadLocked)
            val list = change(_routers.value).sortedBy { it.mac }
            fs.writeAtomically(file, cipher.encrypt(json.encodeToString(Stored.serializer(), Stored(routers = list))).encodeToByteArray(), sync = true)
            _routers.value = list
        }
    }

    companion object {
        @OptIn(ExperimentalSerializationApi::class)
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
            namingStrategy = JsonNamingStrategy.SnakeCase
        }
    }
}
