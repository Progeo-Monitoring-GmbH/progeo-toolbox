package com.progeo.toolbox.core.fakes

import com.progeo.toolbox.core.io.SerialPort
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/**
 * Simulates the Rx tester (ESP32S3_LCD349_Rx 2.2.0) at its USB serial console: exactly the
 * command handling of src/main.cpp (poll_serial, handle_command) and src/uplink.cpp
 * (uplink_command, split_first), with the texts the firmware prints.
 */
class FakeLcd349(
    /** Silent: wrong cable, switched off. */
    var dead: Boolean = false,
    /** Firmware before 2.2.0: no server/token/wlan commands. */
    var old: Boolean = false,
    /** Answers the first commands only after this many lines (still booting). */
    var ignoreLines: Int = 0,
    /** Prints a line of another task before every answer. */
    var chatty: Boolean = false,
    banner: Boolean = false,
) : SerialPort {
    var url = ""
    var token = ""
    val nets = ArrayList<Pair<String, String>>()
    var site = false
    val received = ArrayList<String>()

    private val output = Channel<ByteArray>(Channel.UNLIMITED)
    private val line = ByteArrayOutputStream()

    init {
        if (banner) print("\nRx-Messung ESP32-S3-Touch-LCD-3.49 V2, Firmware 2.2.0 (BLE-Emulation XIAO-Messmodul)")
    }

    private fun print(text: String) {
        output.trySend((text + "\n").toByteArray(Charsets.UTF_8))
    }

    override suspend fun write(data: ByteArray) {
        if (dead) return
        for (b in data) {
            val c = b.toInt() and 0xFF
            if (c == '\r'.code) continue
            if (c != '\n'.code) {
                if (line.size() < 128) line.write(c)
                continue
            }
            val text = line.toByteArray().toString(Charsets.UTF_8)
            line.reset()
            received += text
            if (ignoreLines > 0) {
                ignoreLines--
                continue
            }
            if (chatty) print("[UPLOAD] Fehler -1 (connection refused) - neuer Versuch in 30 s")
            handle(text)
        }
    }

    private fun handle(lineIn: String) {
        val l = lineIn.trim()
        if (l.isEmpty()) return
        val sp = l.indexOf(' ')
        val cmd = (if (sp > 0) l.substring(0, sp) else l).lowercase()
        val arg = if (sp > 0) l.substring(sp + 1).trim() else ""
        when {
            cmd == "mode" && arg.lowercase() in setOf("werk", "baustelle") -> {
                site = arg.lowercase() == "baustelle"
                print("[CMD] mode: ok ${arg.lowercase()}")
            }
            !old && (cmd == "server" || cmd == "token") -> {
                if (arg.isNotEmpty()) {
                    val v = if (arg == "-") "" else arg
                    if (cmd == "server") url = v else token = v
                }
                print("[UPLOAD] Server ${url.ifEmpty { "(nicht gesetzt)" }}, Token ${if (token.isNotEmpty()) "gesetzt" else "-"}")
            }
            !old && cmd == "wlan" -> wlan(arg)
            else -> print("[CMD] $cmd: FEHLER Unbekannter Befehl. Gueltig: messen | read | status")
        }
    }

    private fun splitFirst(input: String): Pair<String, String> {
        val s = input.trim()
        val (first, rest) = if (s.startsWith("\"")) {
            val e = s.indexOf('"', 1)
            (if (e > 0) s.substring(1, e) else s.substring(1)) to (if (e > 0) s.substring(e + 1) else "")
        } else {
            val sp = s.indexOf(' ')
            (if (sp > 0) s.substring(0, sp) else s) to (if (sp > 0) s.substring(sp + 1) else "")
        }
        return first to rest.trim()
    }

    private fun wlan(arg: String) {
        val (subRaw, rest) = splitFirst(arg)
        when (subRaw.lowercase()) {
            "add" -> {
                val (ssid, pass) = splitFirst(rest)
                if (ssid.isEmpty()) return print("wlan add <ssid> <passwort>")
                val k = nets.indexOfFirst { it.first == ssid }
                if (k < 0) {
                    if (nets.size == 5) return print("[WLAN] max. 5 WLANs - erst eines loeschen")
                    nets += ssid to pass
                } else {
                    nets[k] = ssid to pass
                }
                print("[WLAN] $ssid gespeichert")
            }
            "clear" -> {
                nets.clear()
                print("[WLAN] alle WLANs geloescht")
            }
            else -> {
                print("[WLAN] ${nets.size} bekannte WLANs${if (nets.isNotEmpty()) ":" else " (wlan add <ssid> <passwort>)"}")
                for ((ssid, _) in nets) print("  $ssid")
            }
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray =
        withTimeoutOrNull(timeoutMs) { output.receive() } ?: ByteArray(0)

    override suspend fun setBaudRate(baud: Int) = Unit
    override suspend fun setDtr(value: Boolean) = Unit
    override suspend fun setRts(value: Boolean) = Unit
    override suspend fun purge() {
        while (output.tryReceive().isSuccess) Unit
    }
}
