package com.progeo.toolbox.core.lcd349

import com.progeo.lang.tr
import com.progeo.toolbox.core.FlasherException
import com.progeo.toolbox.core.io.ByteArrayBuilder
import com.progeo.toolbox.core.io.SerialPort
import kotlinx.coroutines.withTimeoutOrNull

/** What the tester reported over USB. */
data class Lcd349DeviceInfo(
    /** Empty: not set. */
    val serverUrl: String,
    val tokenSet: Boolean,
    val wifi: List<String>,
    /** From the boot banner, if the tester started while the app listened. */
    val firmware: String? = null,
)

enum class Lcd349Step(private val en: String, private val de: String) {
    CONNECT("Connecting to the tester", "Verbindung zum Prüfgerät"),
    WRITE("Writing the settings", "Einstellungen schreiben"),
    VERIFY("Checking the settings", "Einstellungen prüfen"),
    ;

    val label: String get() = tr(en, de)
}

class Lcd349NoAnswerException : FlasherException(
    tr(
        "The tester does not answer. Is it switched on, connected with a USB-C data cable and running firmware 2.2.0 or newer?",
        "Das Prüfgerät antwortet nicht. Ist es eingeschaltet, mit einem USB-C-Datenkabel angeschlossen und läuft Firmware 2.2.0 oder neuer?",
    ),
)

class Lcd349FirmwareTooOldException : FlasherException(
    tr(
        "The tester's firmware is too old: it has no server settings yet. Update it to 2.2.0 or newer.",
        "Die Firmware des Prüfgeräts ist zu alt: Sie kennt noch keine Server-Einstellungen. Aktualisiere sie auf 2.2.0 oder neuer.",
    ),
)

class Lcd349CommandException(command: String, detail: String) : FlasherException(
    tr(
        "The tester did not take the setting ($command). Nothing else was changed after it; start again.",
        "Das Prüfgerät hat die Einstellung nicht übernommen ($command). Danach wurde nichts mehr geändert; starte erneut.",
    ),
    "$command: $detail",
)

/**
 * Writes an [Lcd349Config] with the tester's own serial commands (115200 baud over its native USB)
 * and reads it back. The firmware keeps running: no reset, no flash write besides its NVS, so the
 * calibration, the measurement counter and the BLE pairings stay as they are.
 *
 * The firmware answers every command with one log line (it does not echo). Lines of its other
 * tasks may come in between; they are passed to [onLog] and otherwise ignored.
 */
class Lcd349Installer(
    private val port: SerialPort,
    private val onStep: (Lcd349Step) -> Unit = {},
    private val onLog: (String) -> Unit = {},
) {
    private val pending = ByteArrayBuilder()
    private val lines = ArrayDeque<String>()
    private var firmware: String? = null

    /** Finds the tester and reads its current settings. */
    suspend fun connect(): Lcd349DeviceInfo {
        onStep(Lcd349Step.CONNECT)
        // A tester that just got power prints its banner first (it names the firmware).
        drain(BOOT_SETTLE_MS)
        repeat(CONNECT_ATTEMPTS) {
            send("server")
            val line = await(CONNECT_POKE_MS) { SERVER.containsMatchIn(it) || UNKNOWN_SERVER.containsMatchIn(it) }
            if (line != null) {
                if (UNKNOWN_SERVER.containsMatchIn(line)) throw Lcd349FirmwareTooOldException()
                return read(line)
            }
        }
        throw Lcd349NoAnswerException()
    }

    /** Writes [config] and returns what the tester reports afterwards; throws if it differs. */
    suspend fun apply(config: Lcd349Config): Lcd349DeviceInfo {
        val problems = config.problems()
        require(problems.isEmpty()) { problems.joinToString("; ") }
        onStep(Lcd349Step.WRITE)
        val url = config.serverUrl.ifEmpty { NOT_SET }
        val token = if (config.serverToken.isEmpty()) "-" else "gesetzt"
        val wifi = config.wifi.iterator()
        // Each command with the answer that confirms it - by content, so a late line of an
        // earlier command never counts as the confirmation of this one.
        for (command in config.commands()) {
            val shown = command.redacted()
            send(command)
            val (confirms, fails) = when {
                command.startsWith("server ") -> SERVER.confirms { it[1] == url } to null
                command.startsWith("token ") -> SERVER.confirms { it[1] == url && it[2] == token } to null
                command == "wlan clear" -> WLAN_CLEARED.confirms { true } to null
                command.startsWith("wlan add ") -> {
                    val ssid = wifi.next().ssid
                    WLAN_SAVED.confirms { it[1] == ssid } to WLAN_FULL
                }
                command.startsWith("mode ") -> MODE.confirms { it[1] == "ok" && it[2] == command.removePrefix("mode ") } to MODE
                else -> error("unexpected command $command")
            }
            val line = await(COMMAND_TIMEOUT_MS) { confirms(it) || fails?.containsMatchIn(it) == true }
                ?: throw Lcd349CommandException(shown, "no answer")
            if (!confirms(line)) throw Lcd349CommandException(shown, line)
        }
        onStep(Lcd349Step.VERIFY)
        val after = readBack()
        val wanted = config.wifi.map { it.ssid }
        val differences = listOfNotNull(
            "server".takeIf { after.serverUrl != config.serverUrl },
            "token".takeIf { after.tokenSet != config.serverToken.isNotEmpty() },
            "wlan".takeIf { after.wifi != wanted },
        )
        if (differences.isNotEmpty()) {
            throw Lcd349CommandException(differences.joinToString(), "read back: server=${after.serverUrl} token=${after.tokenSet} wlan=${after.wifi}")
        }
        return after
    }

    /** The settings as the tester reports them now. */
    suspend fun readBack(): Lcd349DeviceInfo {
        send("server")
        val line = await(COMMAND_TIMEOUT_MS) { SERVER.containsMatchIn(it) } ?: throw Lcd349CommandException("server", "no answer")
        return read(line)
    }

    private suspend fun read(serverLine: String): Lcd349DeviceInfo {
        val m = SERVER.find(serverLine)!!
        val url = m.groupValues[1].takeIf { it != NOT_SET }.orEmpty()
        val tokenSet = m.groupValues[2] == "gesetzt"
        send("wlan list")
        val header = await(COMMAND_TIMEOUT_MS) { WLAN_LIST.containsMatchIn(it) } ?: throw Lcd349CommandException("wlan list", "no answer")
        val count = WLAN_LIST.find(header)!!.groupValues[1].toInt()
        val ssids = ArrayList<String>()
        while (ssids.size < count) {
            val entry = await(COMMAND_TIMEOUT_MS) { it.startsWith("  ") } ?: throw Lcd349CommandException("wlan list", "${ssids.size} of $count networks")
            ssids += entry.removePrefix("  ").removeSuffix(CONNECTED)
        }
        return Lcd349DeviceInfo(url, tokenSet, ssids, firmware)
    }

    /** Sends one command; what came before it is dropped (it can't be the answer). */
    private suspend fun send(command: String) {
        lines.clear()
        onLog("> " + command.redacted())
        port.write((command + "\n").encodeToByteArray())
    }

    /** The first new line [match] accepts, or null after [timeoutMs]. */
    private suspend fun await(timeoutMs: Long, match: (String) -> Boolean): String? = withTimeoutOrNull(timeoutMs) {
        var found: String? = null
        while (found == null) {
            val line = lines.removeFirstOrNull()
            if (line == null) pump(timeoutMs) else if (match(line)) found = line
        }
        found
    }

    private suspend fun drain(durationMs: Long) {
        withTimeoutOrNull(durationMs) { while (true) pump(durationMs) }
    }

    private suspend fun pump(timeoutMs: Long) {
        val data = port.read(timeoutMs)
        for (b in data) {
            if (b == '\n'.code.toByte()) {
                val line = pending.toByteArray().decodeToString().trimEnd('\r')
                pending.reset()
                onLog(line)
                BANNER.find(line)?.let { firmware = it.groupValues[1] }
                lines.addLast(line)
            } else {
                pending.write(b.toInt() and 0xFF)
            }
        }
    }

    companion object {
        private const val BOOT_SETTLE_MS = 500L
        private const val CONNECT_ATTEMPTS = 6
        private const val CONNECT_POKE_MS = 2_000L
        private const val COMMAND_TIMEOUT_MS = 5_000L
        private const val NOT_SET = "(nicht gesetzt)"
        private const val CONNECTED = "  (verbunden)"

        // The firmware's own texts (src/uplink.cpp, src/main.cpp), German as it prints them.
        private val SERVER = Regex("""\[UPLOAD] Server (.*), Token (gesetzt|-)$""")
        private val UNKNOWN_SERVER = Regex("""\[CMD] server: FEHLER""")
        private val WLAN_CLEARED = Regex("""\[WLAN] alle WLANs geloescht""")
        private val WLAN_SAVED = Regex("""\[WLAN] (.*) gespeichert$""")
        private val WLAN_FULL = Regex("""\[WLAN] max\. \d+ WLANs""")
        private val WLAN_LIST = Regex("""\[WLAN] (\d+) bekannte WLANs""")
        private val MODE = Regex("""\[CMD] mode: (ok|FEHLER) ?(\S*)""")
        private val BANNER = Regex("""Rx-Messung ESP32-S3-Touch-LCD-3\.49 V2, Firmware (\S+)""")

        /** A line this regex finds and whose groups pass [check]. */
        private fun Regex.confirms(check: (List<String>) -> Boolean): (String) -> Boolean =
            { line -> find(line)?.let { check(it.groupValues) } == true }

        /** A command as it may appear in the log: no token, no Wi-Fi password. */
        fun String.redacted(): String = when {
            startsWith("token ") -> if (this == "token -") this else "token ••••"
            startsWith("wlan add ") -> {
                val rest = removePrefix("wlan add ")
                val ssidEnd = if (rest.startsWith("\"")) rest.indexOf('"', 1) + 1 else rest.indexOf(' ').let { if (it < 0) rest.length else it }
                val ssid = rest.substring(0, ssidEnd)
                if (ssidEnd < rest.length) "wlan add $ssid ••••" else "wlan add $ssid"
            }
            else -> this
        }
    }
}
