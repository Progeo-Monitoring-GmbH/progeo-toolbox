package com.progeo.toolbox.flash

import com.progeo.lang.tr
import com.progeo.toolbox.core.FlasherException
import com.progeo.toolbox.core.bundle.DEVICE_CONFIG_PATH
import com.progeo.toolbox.core.config.LuaJson
import com.progeo.toolbox.core.config.LuaParseException
import com.progeo.toolbox.core.nodemcu.LuaConsole
import com.progeo.toolbox.core.nodemcu.NodeMcuFiles
import com.progeo.toolbox.usb.SerialPorts
import kotlinx.serialization.json.JsonObject

class NoDeviceConfigException : FlasherException(
    tr(
        "The board has no config/device_config.lua yet. Create a profile instead, or fetch it via the server.",
        "Das Board hat noch keine config/device_config.lua. Leg stattdessen ein Profil an oder hol sie über den " +
            "Server.",
    ),
)

class BadDeviceConfigException(detail: String) : FlasherException(
    tr(
        "The board's config/device_config.lua could not be read: $detail",
        "Die config/device_config.lua des Boards konnte nicht gelesen werden: $detail",
    ),
)

/**
 * Reads `config/device_config.lua` from the board on the USB adapter, over the NodeMCU Lua
 * console (the board runs normally: jumper removed, own power supply). No login needed.
 */
class BoardConfigReader(private val usb: SerialPorts, private val session: FlashSession) {

    suspend fun read(onStatus: (String) -> Unit = {}): JsonObject {
        if (session.isActive) {
            throw FlasherException(
                tr(
                    "A flash job holds the USB port. Finish or cancel it first.",
                    "Ein Flash-Auftrag belegt den USB-Port. Schließ ihn erst ab oder brich ihn ab.",
                ),
            )
        }
        if (session.portBusy()) {
            throw FlasherException(
                tr(
                    "Another job (M5, tester or Dragino) holds the USB port. Wait until it has finished or end it.",
                    "Ein anderer Auftrag (M5, Prüfgerät oder Dragino) belegt den USB-Port. Warte, bis er fertig ist, oder beende ihn.",
                ),
            )
        }
        onStatus(tr("Connecting to the USB adapter…", "Verbinde mit dem USB-Adapter…"))
        val device = usb.firstDevice()
        usb.requestPermission(device)
        val port = usb.open(device)
        try {
            port.purge()
            val console = LuaConsole(port)
            onStatus(
                tr(
                    "Waiting for NodeMCU… (press RST on the board if this takes long)",
                    "Warte auf NodeMCU… (drück RST am Board, falls das lange dauert)",
                ),
            )
            console.waitForPrompt(PROMPT_TIMEOUT_MS)
            val files = NodeMcuFiles(console)
            val size = files.list()[DEVICE_CONFIG_PATH] ?: throw NoDeviceConfigException()
            onStatus(tr("Reading $DEVICE_CONFIG_PATH ($size bytes)…", "Lese $DEVICE_CONFIG_PATH ($size Bytes)…"))
            val bytes = files.read(DEVICE_CONFIG_PATH, size) ?: throw NoDeviceConfigException()
            return try {
                LuaJson.parse(bytes.decodeToString())
            } catch (e: LuaParseException) {
                throw BadDeviceConfigException(e.message ?: tr("syntax error", "Syntaxfehler"))
            }
        } finally {
            port.close()
        }
    }

    companion object {
        private const val PROMPT_TIMEOUT_MS = 45_000L
    }
}
