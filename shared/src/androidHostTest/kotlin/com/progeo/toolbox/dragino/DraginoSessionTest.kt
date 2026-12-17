package com.progeo.toolbox.dragino

import com.progeo.lang.Lang
import com.progeo.toolbox.core.dragino.Dragino
import com.progeo.toolbox.okio
import com.progeo.toolbox.testFs
import com.progeo.toolbox.usb.SerialConnection
import com.progeo.toolbox.usb.SerialDevice
import com.progeo.toolbox.usb.SerialPorts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Dragino series against a fake cable: device choice, open port across sensors, protocol. */
class DraginoSessionTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class Device(override val label: String) : SerialDevice {
        override val id = label
    }

    /** Answers like a Dragino PS-NB with PIN 123456. */
    private class Sensor : SerialConnection {
        val received = ArrayList<String>()
        var closed = false
        private var unlocked = false
        private val out = Channel<ByteArray>(Channel.UNLIMITED)
        private val line = StringBuilder()
        override val isOpen get() = !closed

        private fun say(vararg lines: String) = lines.forEach { out.trySend("$it\r\n".encodeToByteArray()) }

        override suspend fun write(data: ByteArray) {
            for (c in data.decodeToString()) {
                if (c == '\r') continue
                if (c != '\n') {
                    line.append(c)
                    continue
                }
                val text = line.toString()
                line.clear()
                received += text
                when {
                    !unlocked -> if (text == "123456") {
                        unlocked = true
                        say("Password Correct")
                    } else {
                        say("Incorrect Password")
                    }
                    text == "AT+CFG" -> say("", "AT+DEUI=866207059876543", "AT+MODEL=PS-NB,v1.2.5", "", "OK")
                    text == "ATZ" -> {
                        unlocked = false
                        say("DRAGINO PS-NB", "Upload data successfully")
                    }
                    else -> say("", "OK")
                }
            }
        }

        override suspend fun read(timeoutMs: Long) = withTimeoutOrNull(timeoutMs) { out.receive() } ?: ByteArray(0)
        override suspend fun setBaudRate(baud: Int) = Unit
        override suspend fun setDtr(value: Boolean) = Unit
        override suspend fun setRts(value: Boolean) = Unit
        override suspend fun purge() {
            while (out.tryReceive().isSuccess) Unit
        }

        override fun close() {
            closed = true
        }
    }

    private class Usb(labels: List<String>) : SerialPorts {
        override val supported = true
        private val list = MutableStateFlow<List<SerialDevice>>(labels.map(::Device))
        override val devices: StateFlow<List<SerialDevice>> = list
        val opened = ArrayList<Pair<String, Int>>()
        val sensor = Sensor()
        override fun refresh() = Unit
        override fun firstDevice() = list.value.first()
        override fun hasPermission(device: SerialDevice) = true
        override suspend fun requestPermission(device: SerialDevice) = Unit
        override fun open(device: SerialDevice, baud: Int): SerialConnection {
            opened += device.label to baud
            return sensor
        }
    }

    private fun protocol() = DraginoProtocol(testFs, tmp.root.okio / "dragino.json", { "enc:" + it.reversed() }, { it.removePrefix("enc:").reversed() })

    @Before
    fun german() {
        Lang.override = Lang.GERMAN
    }

    @After
    fun tearDown() {
        Lang.override = null
        scope.cancel()
    }

    private fun DraginoSession.settle() = runBlocking { withTimeout(10_000) { state.first { !it.running } } }

    @Test
    fun `connects to the cp210x cable only, at 9600 baud`() {
        val usb = Usb(listOf("CH34x (1A86:7523)", "CP210x (10C4:EA60)"))
        val session = DraginoSession(scope, usb, protocol())
        session.connect()
        val s = session.settle()
        assertEquals("CP210x (10C4:EA60)", s.cable)
        assertEquals(listOf("CP210x (10C4:EA60)" to Dragino.BAUD), usb.opened)
        assertTrue(session.isActive)

        val none = DraginoSession(scope, Usb(listOf("CH34x (1A86:7523)")), protocol())
        none.connect()
        val e = none.settle()
        assertNull(e.cable)
        assertTrue(e.error!!.startsWith("Kein CP210x-Kabel"))
        assertFalse(none.isActive)
    }

    @Test
    fun `a series keeps the port open and writes the protocol`() = runBlocking {
        val usb = Usb(listOf("CP210x (10C4:EA60)"))
        val session = DraginoSession(scope, usb, protocol())
        session.connect()
        session.settle()

        session.configure("123456", "8988228066612345678")
        var s = session.settle()
        val first = assertNotNull(s.result)
        assertTrue(first.configOk && first.uploadOk)
        assertEquals("866207059876543", first.imei)
        assertTrue(s.log.first().matches(Regex("""\[Tx]\[\d\d:\d\d:\d\d] 123456""")))
        assertTrue(s.log.any { it.startsWith("[Rx]") && it.endsWith("Password Correct") })

        session.next()
        assertNull(session.state.value.result)
        assertNotNull(session.state.value.cable)
        session.configure("999999", "")
        s = session.settle()
        assertEquals("PIN nicht akzeptiert", s.result?.aborted)

        assertEquals(2, session.protocol.rows.value.size)
        assertEquals(1, usb.opened.size)
        assertFalse(usb.sensor.closed)

        // Stored encrypted, read back by a new store.
        val file = (tmp.root.okio / "dragino.json").toFile().readText()
        assertFalse("8988228066612345678" in file)
        val again = protocol().also { it.load() }
        assertEquals(session.protocol.rows.value, again.rows.value)
        val csv = again.csv().decodeToString()
        assertTrue(";8988228066612345678;123456;PS-NB;v1.2.5;ja;ja;" in csv)
        assertTrue(";;999999;;;nein;nein;PIN nicht akzeptiert" in csv)

        session.disconnect()
        assertTrue(usb.sensor.closed)
        assertFalse(session.isActive)
    }

    @Test
    fun `an empty pin is refused before anything is sent`() {
        val usb = Usb(listOf("CP210x (10C4:EA60)"))
        val session = DraginoSession(scope, usb, protocol())
        session.connect()
        session.settle()
        session.configure("  ", "")
        assertEquals("PIN vom Etikett in der Box eingeben.", session.state.value.error)
        assertTrue(usb.sensor.received.isEmpty())
    }

    @Test
    fun `nothing is opened while another job holds the port`() {
        val usb = Usb(listOf("CP210x (10C4:EA60)"))
        val session = DraginoSession(scope, usb, protocol()).apply { portBusy = { true } }
        session.connect()
        val s = session.settle()
        assertNull(s.cable)
        assertTrue(usb.opened.isEmpty())
        assertNotNull(s.error)
    }
}
