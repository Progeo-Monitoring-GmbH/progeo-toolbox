package com.progeo.toolbox.core.fakes

import com.progeo.toolbox.core.io.SerialPort
import com.progeo.toolbox.core.io.SerialPortClosedException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream

/** Simulates a Dragino PS-NB at its AT console (9600 8N1, CR+LF), as far as the configurator uses it. */
class FakeDragino(
    var pin: String = "123456",
    /** Silent: RX/TX swapped, no jumper. */
    var dead: Boolean = false,
    var firmware: String = "v1.2.5",
    var imei: String = "866207059876543",
    /** These commands answer ERROR. */
    var rejects: Set<String> = emptySet(),
    /** These commands get no answer. */
    var silentOn: Set<String> = emptySet(),
    /** After ATZ: true → "Upload data successfully", false → "Failed to send", null → nothing. */
    var upload: Boolean? = true,
    /** Echoes every line it gets, as some firmwares do. */
    var echo: Boolean = false,
    /** The cable is pulled when this command arrives. */
    var unplugOn: String? = null,
) : SerialPort {
    val received = ArrayList<String>()
    val settings = LinkedHashMap<String, String>()
    private var unlocked = false
    private var unplugged = false

    private val output = Channel<ByteArray>(Channel.UNLIMITED)
    private val line = ByteArrayOutputStream()

    private fun print(text: String) {
        output.trySend((text + "\r\n").toByteArray(Charsets.UTF_8))
    }

    override suspend fun write(data: ByteArray) {
        if (unplugged) throw SerialPortClosedException("gone")
        if (dead) return
        for (b in data) {
            val c = b.toInt() and 0xFF
            if (c == '\r'.code) continue
            if (c != '\n'.code) {
                line.write(c)
                continue
            }
            val text = line.toByteArray().toString(Charsets.UTF_8)
            line.reset()
            received += text
            handle(text)
        }
    }

    private fun handle(text: String) {
        if (text == unplugOn) {
            unplugged = true
            return
        }
        if (echo) print(text)
        if (!unlocked) {
            if (text == pin) {
                unlocked = true
                print("Password Correct")
            } else {
                print("Incorrect Password")
            }
            return
        }
        if (text in silentOn) return
        when {
            text == "AT+CFG" -> {
                print("")
                print("Stop Tx events,Please wait for all configurations to print")
                print("")
                print("AT+DEUI=$imei")
                print("AT+MODEL=PS-NB,$firmware")
                print("AT+APN=${settings["AT+APN"] ?: ""}")
                print("AT+SERVADDR=${settings["AT+SERVADDR"] ?: "0.0.0.0,0"}")
                print("")
                print("Start Tx events")
                print("")
                print("OK")
            }
            text == "ATZ" -> {
                unlocked = false
                print("")
                print("DRAGINO PS-NB-NB Device")
                print("Image Version: $firmware")
                print("NB-IoT Stack : D-BC660K-002")
                print("*****Update Time*****")
                when (upload) {
                    true -> print("Upload data successfully")
                    false -> print("Failed to send data,NB")
                    null -> Unit
                }
            }
            text in rejects -> print("ERROR")
            text.startsWith("AT+") && '=' in text -> {
                settings[text.substringBefore('=')] = text.substringAfter('=')
                print("")
                print("OK")
            }
            else -> print("AT+ERROR")
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray {
        if (unplugged) throw SerialPortClosedException("gone")
        return withTimeoutOrNull(timeoutMs) { output.receive() } ?: ByteArray(0)
    }

    override suspend fun setBaudRate(baud: Int) = Unit
    override suspend fun setDtr(value: Boolean) = Unit
    override suspend fun setRts(value: Boolean) = Unit
    override suspend fun purge() {
        while (output.tryReceive().isSuccess) Unit
    }
}
