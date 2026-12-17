package com.progeo.toolbox.core.lcd349

import com.progeo.lang.tr
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** What the tester does with NFC writes (its `mode` command, as on the XIAO module). */
@Serializable
enum class Lcd349Mode(val command: String) {
    @SerialName("werk")
    WERK("werk"),

    @SerialName("baustelle")
    BAUSTELLE("baustelle"),
}

/** One Wi-Fi network the tester uploads through (office, phone hotspot). Empty [pwd]: open network. */
@Serializable
data class Lcd349Wifi(val ssid: String, val pwd: String = "")

/**
 * The settings of an Rx tester on the Waveshare ESP32-S3-Touch-LCD-3.49 (repo ESP32S3_LCD349_Rx,
 * firmware 2.2.0 or newer) that change from one use to the next. They are what the firmware keeps
 * in its NVS and sets with its serial commands (src/uplink.cpp, src/main.cpp):
 *
 * | Field          | Firmware                          | NVS                 |
 * |----------------|-----------------------------------|---------------------|
 * | [serverUrl]    | `server <url>` / `server -`        | `uplink/url`        |
 * | [serverToken]  | `token <t>` / `token -`            | `uplink/tok`        |
 * | [wifi]         | `wlan clear`, `wlan add <ssid> <pw>` | `uplink/n, s0.., p0..` |
 * | [mode]         | `mode werk` / `mode baustelle`     | `meas/site`         |
 *
 * Left out on purpose: the calibration (`rxcal`, measured per device), the measurement counter
 * (`meas/rec`, the IDs the server de-duplicates by - it must never go back) and everything in
 * config.h (pins, limits, BLE name, root CA): that needs a new firmware build.
 *
 * [projectId] is not written to the tester. The backend files the profile under it and checks the
 * user's access by its location (v1/flasher/profiles/, kind `lcd349`).
 */
@Serializable
data class Lcd349Config(
    @SerialName("project_id") val projectId: String = "",
    /** Where measurements are POSTed (JSON); empty: they stay on the SD card. */
    @SerialName("server_url") val serverUrl: String = "",
    /** Sent as `Authorization: Bearer <token>`; empty: no header. */
    @SerialName("server_token") val serverToken: String = "",
    val wifi: List<Lcd349Wifi> = emptyList(),
    /** Null: the tester keeps its mode. */
    val mode: Lcd349Mode? = null,
) {
    fun toJson(): JsonObject = json.encodeToJsonElement(this) as JsonObject

    /** Why the tester could not take this config; empty when it can. */
    fun problems(): List<String> = buildList {
        if (!PROJECT.matches(projectId)) add(tr("Project number: digits only", "Projektnummer: nur Ziffern"))
        if (serverUrl.isNotEmpty()) {
            val scheme = serverUrl.startsWith("http://") || serverUrl.startsWith("https://")
            if (!scheme || serverUrl.any { it.isWhitespace() || it.isISOControl() }) {
                add(tr("Server URL: http:// or https://, without spaces", "Server-URL: http:// oder https://, ohne Leerzeichen"))
            }
        }
        if (serverToken.any { it.isWhitespace() || it.isISOControl() } || serverToken == CLEAR) {
            add(tr("Token: without spaces", "Token: ohne Leerzeichen"))
        }
        if (wifi.size > MAX_WIFI) add(tr("At most $MAX_WIFI Wi-Fi networks", "Höchstens $MAX_WIFI WLANs"))
        val seen = HashSet<String>()
        for (w in wifi) {
            val label = w.ssid.ifBlank { "?" }
            when {
                w.ssid.isBlank() -> add(tr("Wi-Fi: the name is missing", "WLAN: der Name fehlt"))
                w.ssid.encodeToByteArray().size > 32 -> add(tr("Wi-Fi $label: name longer than 32 bytes", "WLAN $label: Name länger als 32 Byte"))
                w.ssid.trim() != w.ssid || '"' in w.ssid || w.ssid.any { it.isISOControl() } ->
                    add(tr("Wi-Fi $label: name without quotes and without spaces at the ends", "WLAN $label: Name ohne Anführungszeichen und ohne Leerzeichen am Rand"))
                !seen.add(w.ssid) -> add(tr("Wi-Fi $label is listed twice", "WLAN $label steht doppelt in der Liste"))
            }
            when {
                w.pwd.isEmpty() -> Unit
                w.pwd.trim() != w.pwd || w.pwd.any { it.isISOControl() } ->
                    add(tr("Wi-Fi $label: password without spaces at the ends", "WLAN $label: Passwort ohne Leerzeichen am Rand"))
                w.pwd.length < 8 || w.pwd.length > 64 || (w.pwd.length == 64 && !w.pwd.all { it in HEX }) ->
                    add(tr("Wi-Fi $label: password 8 to 63 characters", "WLAN $label: Passwort 8 bis 63 Zeichen"))
            }
        }
        // The firmware keeps the first 128 bytes of a line and drops the rest without a word.
        for (line in commands()) {
            if (line.encodeToByteArray().size > MAX_LINE_BYTES) {
                val what = line.substringBefore(' ')
                add(tr("Too long for the tester ($what): at most $MAX_LINE_BYTES bytes per command", "Zu lang für das Prüfgerät ($what): höchstens $MAX_LINE_BYTES Byte je Befehl"))
            }
        }
    }

    /** The serial commands that put this config on the tester, in order. */
    fun commands(): List<String> = buildList {
        add("server " + serverUrl.ifEmpty { CLEAR })
        add("token " + serverToken.ifEmpty { CLEAR })
        add("wlan clear")
        for (w in wifi) add(wlanAdd(w))
        mode?.let { add("mode ${it.command}") }
    }

    companion object {
        /** uplink.cpp MAX_NETS. */
        const val MAX_WIFI = 5

        /** main.cpp poll_serial: `if (line.length() < 128) line += c`. */
        const val MAX_LINE_BYTES = 128

        /** `server -` / `token -` clear the value. */
        private const val CLEAR = "-"

        private val PROJECT = Regex("[0-9]{1,10}")
        private const val HEX = "0123456789abcdefABCDEF"

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        fun fromJson(obj: JsonObject): Lcd349Config = json.decodeFromJsonElement(obj)

        /** A name with a space goes in quotes (uplink.cpp split_first); the password is the rest of the line. */
        fun wlanAdd(w: Lcd349Wifi): String {
            val ssid = if (' ' in w.ssid) "\"${w.ssid}\"" else w.ssid
            return if (w.pwd.isEmpty()) "wlan add $ssid" else "wlan add $ssid ${w.pwd}"
        }
    }
}
