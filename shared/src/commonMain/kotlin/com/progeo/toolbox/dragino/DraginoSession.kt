package com.progeo.toolbox.dragino

import com.progeo.lang.tr
import com.progeo.toolbox.core.FlasherException
import com.progeo.toolbox.core.dragino.Dragino
import com.progeo.toolbox.core.dragino.DraginoConfigurator
import com.progeo.toolbox.core.dragino.DraginoCsv
import com.progeo.toolbox.core.dragino.DraginoResult
import com.progeo.toolbox.data.StoreGuard
import com.progeo.toolbox.platform.isFile
import com.progeo.toolbox.platform.localDateTime
import com.progeo.toolbox.platform.nowMillis
import com.progeo.toolbox.platform.readText
import com.progeo.toolbox.platform.writeAtomically
import com.progeo.toolbox.usb.SerialConnection
import com.progeo.toolbox.usb.SerialDevice
import com.progeo.toolbox.usb.SerialPorts
import com.progeo.toolbox.usb.SerialUnsupportedException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path

/**
 * The protocol of configured Dragino sensors, newest last, encrypted on the phone (it holds the
 * PINs). Exported as CSV ([DraginoCsv]).
 */
class DraginoProtocol(
    private val fs: FileSystem,
    private val file: Path,
    private val encrypt: (String) -> String,
    private val decrypt: (String) -> String,
) {
    @Serializable
    private data class StoredFile(val format: Int = 1, val rows: String)

    private val mutex = Mutex()
    private val guard = StoreGuard(fs, file)
    private val _rows = MutableStateFlow<List<DraginoResult>>(emptyList())
    val rows: StateFlow<List<DraginoResult>> = _rows.asStateFlow()

    /** Why the file could not be read; while set, nothing is saved (see [StoreGuard]). */
    val loadError: StateFlow<String?> = guard.error

    suspend fun load() = withContext(Dispatchers.IO) { mutex.withLock { loadLocked() } }

    private fun loadLocked() {
        try {
            _rows.value = if (fs.isFile(file)) {
                val stored = json.decodeFromString<StoredFile>(fs.readText(file))
                json.decodeFromString<List<DraginoResult>>(decrypt(stored.rows))
            } else {
                emptyList()
            }
            guard.loadedOk()
        } catch (e: Exception) {
            guard.loadFailed(e)
        }
    }

    suspend fun add(row: DraginoResult) = write { it + row }

    suspend fun clear() = write { emptyList() }

    fun csv(): ByteArray = DraginoCsv.render(_rows.value)

    private suspend fun write(change: (List<DraginoResult>) -> List<DraginoResult>) = withContext(Dispatchers.IO) {
        mutex.withLock {
            guard.checkWritable(::loadLocked)
            val updated = change(_rows.value)
            fs.writeAtomically(file, json.encodeToString(StoredFile(rows = encrypt(json.encodeToString(updated)))).encodeToByteArray())
            _rows.value = updated
        }
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
    }
}

data class DraginoSessionState(
    /** The cable the port is open on; null: not connected. */
    val cable: String? = null,
    val running: Boolean = false,
    val status: String? = null,
    /** `[Tx][HH:MM:SS] text` / `[Rx][HH:MM:SS] text`. */
    val log: List<String> = emptyList(),
    /** The sensor just done; the screen asks for the next one or the end. */
    val result: DraginoResult? = null,
    val error: String? = null,
)

/**
 * Configures Dragino PS-NB sensors one after another over the CP210x cable, in the app scope so it
 * survives leaving the screen. The port stays open between sensors (the cable is re-plugged at the
 * sensor, not at the phone) until [disconnect]; meanwhile no other job may use USB ([portBusy]).
 */
class DraginoSession(
    private val scope: CoroutineScope,
    private val usb: SerialPorts,
    val protocol: DraginoProtocol,
) {
    private val _state = MutableStateFlow(DraginoSessionState())
    val state: StateFlow<DraginoSessionState> = _state.asStateFlow()
    private var port: SerialConnection? = null
    private var job: Job? = null

    @kotlin.concurrent.Volatile
    private var stop = false

    /** Another job holds the USB port. */
    var portBusy: () -> Boolean = { false }

    /** Holds the port: connected or running. */
    val isActive: Boolean get() = port != null || _state.value.running

    fun connect() {
        if (isActive) return
        _state.update { it.copy(running = true, error = null, status = tr("Connecting…", "Verbinde…")) }
        job = scope.launch {
            try {
                if (portBusy()) {
                    throw FlasherException(
                        tr(
                            "Another job holds the USB port. Finish or cancel it first.",
                            "Ein anderer Auftrag belegt den USB-Port. Schließ ihn erst ab oder brich ihn ab.",
                        ),
                    )
                }
                val device = cable()
                usb.requestPermission(device)
                val opened = try {
                    usb.open(device, Dragino.BAUD)
                } catch (e: FlasherException) {
                    throw FlasherException(tr("Port busy – close the other program", "Port belegt – anderes Programm schließen"), e.message)
                }
                port = opened
                _state.update { it.copy(cable = device.label, status = null) }
                log(null, tr("Connected", "Verbunden") + ": ${device.label}, ${Dragino.BAUD} 8N1")
            } catch (e: CancellationException) {
                throw e
            } catch (e: FlasherException) {
                _state.update { it.copy(error = e.userMessage, status = null) }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e::class.simpleName, status = null) }
            } finally {
                _state.update { it.copy(running = false) }
            }
        }
    }

    /** The CP210x cable; Bluetooth and other adapters are ignored. */
    private fun cable(): SerialDevice {
        if (!usb.supported) throw SerialUnsupportedException()
        usb.refresh()
        val vendor = Dragino.CABLE_VENDOR_ID.toString(16).uppercase().padStart(4, '0') + ":"
        return usb.devices.value.firstOrNull { vendor in it.label }
            ?: throw FlasherException(
                tr(
                    "No CP210x cable (Silicon Labs) found. Plug the flasher cable into the phone with an OTG adapter.",
                    "Kein CP210x-Kabel (Silicon Labs) gefunden. Steck das Flasher-Kabel mit OTG-Adapter ans Handy.",
                ),
            )
    }

    /** Runs one sensor; the result goes into the protocol and stays in [state] until [next]. */
    fun configure(pin: String, iccid: String) {
        val open = port
        if (_state.value.running || open == null) return
        val p = pin.trim()
        if (p.isEmpty()) {
            _state.update { it.copy(error = tr("Enter the PIN from the label in the box.", "PIN vom Etikett in der Box eingeben.")) }
            return
        }
        stop = false
        _state.update { it.copy(running = true, error = null, result = null, log = emptyList()) }
        job = scope.launch {
            var result: DraginoResult? = null
            try {
                open.purge()
                result = DraginoConfigurator(
                    open,
                    onLine = { sent, text -> log(sent, text) },
                    onStatus = { s -> _state.update { it.copy(status = s) } },
                    stopRequested = { stop },
                ).configure(p, iccid.trim(), now())
            } catch (e: CancellationException) {
                result = DraginoResult(date = now(), iccid = iccid.trim(), pin = p, aborted = "vom Benutzer abgebrochen", notes = listOf("vom Benutzer abgebrochen"))
                throw e
            } catch (e: Exception) {
                val why = "Verbindung verloren: ${e.message}"
                result = DraginoResult(date = now(), iccid = iccid.trim(), pin = p, aborted = why, notes = listOf(why))
            } finally {
                val r = result
                withContext(NonCancellable) {
                    if (r != null) {
                        try {
                            protocol.add(r)
                        } catch (e: Exception) {
                            _state.update { it.copy(error = tr("Protocol not saved", "Protokoll nicht gespeichert") + ": ${e.message}") }
                        }
                    }
                }
                if (!open.isOpen) dropPort()
                _state.update { it.copy(running = false, status = null, result = r) }
            }
        }
    }

    /** Cancels the running sensor; it still gets a protocol line. */
    fun cancel() {
        stop = true
    }

    /** Ready for the next sensor; the port stays open. */
    fun next() {
        if (!_state.value.running) _state.update { it.copy(result = null, log = emptyList(), error = null) }
    }

    /** Ends the series and releases the cable. */
    fun disconnect() {
        if (_state.value.running) {
            stop = true
            job?.cancel()
        }
        dropPort()
        _state.value = DraginoSessionState()
    }

    private fun dropPort() {
        try {
            port?.close()
        } catch (_: Exception) {
        }
        port = null
        _state.update { it.copy(cable = null) }
    }

    /** [sent] null: a note of the app itself. */
    private fun log(sent: Boolean?, text: String) {
        val tag = when (sent) {
            true -> "[Tx]"
            false -> "[Rx]"
            null -> "[--]"
        }
        val t = localDateTime(nowMillis())
        val line = "$tag[${t.hour.pad()}:${t.minute.pad()}:${t.second.pad()}] $text"
        _state.update { it.copy(log = (it.log + line).takeLast(MAX_LOG)) }
    }

    companion object {
        private const val MAX_LOG = 600

        private fun Int.pad() = toString().padStart(2, '0')

        /** JJJJ-MM-TT HH:MM, local time. */
        fun now(): String {
            val t = localDateTime(nowMillis())
            return "${t.year}-${(t.month.ordinal + 1).pad()}-${t.day.pad()} ${t.hour.pad()}:${t.minute.pad()}"
        }

        /** The protocol file's name for the export. */
        fun exportName(): String = "dragino-protokoll-" + now().substring(0, 10) + ".csv"
    }
}
