package com.progeo.toolbox.core.dragino

import com.progeo.lang.tr
import com.progeo.toolbox.core.io.ByteArrayBuilder
import com.progeo.toolbox.core.io.SerialPort
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * Dragino PS-NB pressure sensors (NB-IoT, sold as "smartex io Punktsensor"): settings by AT command
 * over a USB-TTL cable (Silicon Labs CP210x). The firmware is not flashed.
 *
 * Wiring: jumper on the Dragino; Dragino plug from the left GND – RX – TX, cable GND – TX – RX
 * (crossed). No answer at all usually means RX and TX are swapped.
 *
 * Same flow as tools/dragino-ps-nb.html; keep both in step.
 */
object Dragino {
    /** The firmware the sensors should have; another one is noted, the run goes on. */
    const val TARGET_FIRMWARE = "v1.2.5"

    /** Sent in order; each must answer OK. ROC always 0: ROC=1 causes trouble. */
    val COMMANDS = listOf(
        "AT+SERVADDR=udp.os.1nce.com,4445",
        "AT+APN=iot.1nce.net",
        "AT+5VT=500",
        "AT+12VT=500",
        "AT+PRO=2,5",
        "AT+QBAND=2,8,20",
        "AT+TDC=43200",
        "AT+CLOCKLOG=1,65535,120,1",
        "AT+ROC=0,21600,1,0",
    )

    /** 9600 baud, 8N1. */
    const val BAUD = 9600

    /** USB vendor of the cable (Silicon Labs CP210x): only this adapter is used. */
    const val CABLE_VENDOR_ID = 0x10C4

    const val PIN_TIMEOUT_MS = 4_000L
    const val CFG_TIMEOUT_MS = 8_000L
    const val COMMAND_TIMEOUT_MS = 4_000L
    const val COMMAND_PAUSE_MS = 200L
    const val UPLOAD_TIMEOUT_MS = 300_000L

    const val WIRING = "Dragino (von links): GND – RX – TX  ↔  Flasher: GND – TX – RX, Jumper stecken"

    private val MODEL = Regex("""AT\+MODEL=([^,]+),(v[\d.]+)""")
    private val DEUI = Regex("""AT\+DEUI=(\d+)""")

    /** (model, version) from the AT+CFG output. */
    fun model(text: String): Pair<String, String>? = MODEL.find(text)?.let { it.groupValues[1].trim() to it.groupValues[2] }

    /** The IMEI (AT+DEUI) from the AT+CFG output. */
    fun imei(text: String): String? = DEUI.find(text)?.groupValues?.get(1)
}

/** One sensor of the protocol. */
@Serializable
data class DraginoResult(
    /** JJJJ-MM-TT HH:MM, local time. */
    val date: String,
    val imei: String = "",
    val iccid: String = "",
    val pin: String = "",
    val model: String = "",
    val version: String = "",
    val configOk: Boolean = false,
    val uploadOk: Boolean = false,
    val notes: List<String> = emptyList(),
    /** Settings commands without OK, with the reason. */
    val failedCommands: List<String> = emptyList(),
    /** Why the run stopped early (wrong PIN, no answer, cancelled, cable gone); null if it ran through. */
    val aborted: String? = null,
)

/**
 * Runs the steps for one sensor on an open port (9600 8N1): PIN, AT+CFG, the [Dragino.COMMANDS],
 * ATZ and the wait for the first upload. Every line sent and received goes to [onLine]; empty lines
 * are ignored. [stopRequested] cancels between and during the waits; the result says so.
 */
class DraginoConfigurator(
    private val port: SerialPort,
    private val onLine: (sent: Boolean, text: String) -> Unit = { _, _ -> },
    private val onStatus: (String) -> Unit = {},
    private val stopRequested: () -> Boolean = { false },
) {
    private class Stop(message: String) : Exception(message)

    private val pending = ByteArrayBuilder()
    private val lines = ArrayDeque<String>()

    /**
     * Never throws for the sensor's sake: a failed run is a result too, so it lands in the protocol.
     * Notes and abort reasons are German whatever the app language: they go into the German protocol.
     */
    suspend fun configure(pin: String, iccid: String, date: String): DraginoResult {
        var r = DraginoResult(date = date, iccid = iccid, pin = pin)
        val notes = ArrayList<String>()
        val failed = ArrayList<String>()
        fun checkStop() {
            if (stopRequested()) throw Stop("vom Benutzer abgebrochen")
        }
        try {
            // 2. PIN on a line of its own.
            onStatus(tr("Sending the PIN…", "PIN senden…"))
            send(pin)
            val answer = await(Dragino.PIN_TIMEOUT_MS) { INCORRECT.containsMatchIn(it) || CORRECT.containsMatchIn(it) }
            checkStop()
            if (answer == null) throw Stop("Keine Antwort – Verkabelung (GND/RX/TX) und Jumper prüfen")
            if (INCORRECT.containsMatchIn(answer)) throw Stop("PIN nicht akzeptiert")

            // 3. AT+CFG: model, firmware, IMEI.
            onStatus(tr("Reading the configuration (AT+CFG)…", "Konfiguration lesen (AT+CFG)…"))
            val cfg = ArrayList<String>()
            send("AT+CFG")
            val cfgOk = await(Dragino.CFG_TIMEOUT_MS) { cfg += it; isOk(it) }
            checkStop()
            val text = cfg.joinToString("\n")
            val model = Dragino.model(text)
            val imei = Dragino.imei(text)
            r = r.copy(model = model?.first.orEmpty(), version = model?.second.orEmpty(), imei = imei.orEmpty())
            if (cfgOk == null) notes += "AT+CFG ohne OK"
            when {
                model == null -> notes += "Modell/Firmware nicht gelesen"
                model.second != Dragino.TARGET_FIRMWARE ->
                    notes += "Firmware ${model.second} statt ${Dragino.TARGET_FIRMWARE}"
            }
            if (imei == null) notes += "IMEI nicht gelesen"

            // 4. The settings.
            Dragino.COMMANDS.forEachIndexed { i, command ->
                checkStop()
                onStatus(tr("Command", "Befehl") + " ${i + 1}/${Dragino.COMMANDS.size}: $command")
                send(command)
                val reply = await(Dragino.COMMAND_TIMEOUT_MS) { isOk(it) || isError(it) }
                when {
                    reply == null -> failed += "$command (keine Antwort)"
                    !isOk(reply) -> failed += "$command (ERROR)"
                }
                delay(Dragino.COMMAND_PAUSE_MS)
            }
            checkStop()
            r = r.copy(configOk = failed.isEmpty())
            if (failed.isNotEmpty()) notes += "ohne OK: " + failed.joinToString(", ")

            // 5. Restart and wait for the first upload.
            onStatus(tr("Restart (ATZ), waiting for the upload…", "Neustart (ATZ), warte auf den Upload…"))
            send("ATZ")
            val upload = await(Dragino.UPLOAD_TIMEOUT_MS) { UPLOADED.containsMatchIn(it) || NOT_SENT.containsMatchIn(it) }
            checkStop()
            when {
                upload == null -> notes += "kein Upload-Ergebnis nach ${Dragino.UPLOAD_TIMEOUT_MS / 1000} s"
                NOT_SENT.containsMatchIn(upload) -> notes += "Upload fehlgeschlagen (Failed to send)"
                else -> r = r.copy(uploadOk = true)
            }
        } catch (e: Stop) {
            r = r.copy(aborted = e.message)
            notes.add(0, e.message.orEmpty())
        } catch (e: okio.IOException) {
            // The cable went away (SerialPortClosedException).
            val why = "Verbindung verloren: " + e.message
            r = r.copy(aborted = why)
            notes.add(0, why)
        }
        return r.copy(notes = notes, failedCommands = failed)
    }

    private suspend fun send(text: String) {
        lines.clear()
        port.write((text + "\r\n").encodeToByteArray())
        onLine(true, text)
    }

    /** The first line after the last [send] that [match] accepts, or null after [timeoutMs] or on stop. */
    private suspend fun await(timeoutMs: Long, match: (String) -> Boolean): String? = withTimeoutOrNull(timeoutMs) {
        var found: String? = null
        while (found == null && !stopRequested()) {
            val line = lines.removeFirstOrNull()
            if (line == null) pump(POLL_MS) else if (match(line)) found = line
        }
        found
    }

    private suspend fun pump(timeoutMs: Long) {
        for (b in port.read(timeoutMs)) {
            val c = b.toInt() and 0xFF
            if (c == '\r'.code || c == '\n'.code) {
                val line = pending.toByteArray().decodeToString()
                pending.reset()
                if (line.isNotBlank()) {
                    onLine(false, line)
                    lines.addLast(line)
                }
            } else {
                pending.write(c)
            }
        }
    }

    companion object {
        private const val POLL_MS = 200L
        private val CORRECT = Regex("Password Correct", RegexOption.IGNORE_CASE)
        private val INCORRECT = Regex("Incorrect", RegexOption.IGNORE_CASE)
        private val UPLOADED = Regex("Upload data successfully", RegexOption.IGNORE_CASE)
        private val NOT_SENT = Regex("Failed to send", RegexOption.IGNORE_CASE)
        private val ERROR = Regex("""\bERROR\b""", RegexOption.IGNORE_CASE)

        fun isOk(line: String) = line.trim().equals("OK", ignoreCase = true)
        fun isError(line: String) = ERROR.containsMatchIn(line)
    }
}

/** The protocol as CSV for Excel: `;`, UTF-8 with BOM, CRLF, one header line. */
object DraginoCsv {
    val COLUMNS = listOf("datum", "imei", "iccid", "pin", "modell", "version", "konfig_ok", "upload_ok", "bemerkung")

    fun render(rows: List<DraginoResult>): ByteArray {
        val text = buildString {
            append(COLUMNS.joinToString(";")).append("\r\n")
            for (r in rows) {
                val fields = listOf(
                    r.date, r.imei, r.iccid, r.pin, r.model, r.version,
                    if (r.configOk) "ja" else "nein", if (r.uploadOk) "ja" else "nein",
                    r.notes.joinToString(", "),
                )
                append(fields.joinToString(";", transform = ::field)).append("\r\n")
            }
        }
        return byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.encodeToByteArray()
    }

    private fun field(s: String): String =
        if (s.any { it == ';' || it == '"' || it == '\r' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
}
