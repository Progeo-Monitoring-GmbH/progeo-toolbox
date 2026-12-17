package com.progeo.toolbox.core.dragino

import com.progeo.toolbox.core.fakes.FakeDragino
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DraginoTest {
    private val date = "2026-12-17 09:30"

    private suspend fun run(fake: FakeDragino, pin: String = "123456", stop: () -> Boolean = { false }): Pair<DraginoResult, List<Pair<Boolean, String>>> {
        val log = ArrayList<Pair<Boolean, String>>()
        val r = DraginoConfigurator(fake, onLine = { sent, text -> log += sent to text }, stopRequested = stop)
            .configure(pin, "8988228066612345678", date)
        return r to log
    }

    @Test
    fun `a good sensor is configured and uploads`() = runTest {
        val fake = FakeDragino()
        val (r, log) = run(fake)
        assertNull(r.aborted)
        assertEquals("PS-NB", r.model)
        assertEquals("v1.2.5", r.version)
        assertEquals("866207059876543", r.imei)
        assertEquals("8988228066612345678", r.iccid)
        assertEquals("123456", r.pin)
        assertTrue(r.configOk)
        assertTrue(r.uploadOk)
        assertEquals(emptyList(), r.notes)
        // PIN on a line of its own, then AT+CFG, the commands in order, ATZ.
        assertEquals(listOf("123456", "AT+CFG") + Dragino.COMMANDS + "ATZ", fake.received)
        assertEquals("udp.os.1nce.com,4445", fake.settings["AT+SERVADDR"])
        assertEquals("0,21600,1,0", fake.settings["AT+ROC"])
        // No empty lines in the log, and what was sent is marked as such.
        assertTrue(log.none { it.second.isBlank() })
        assertEquals(true to "123456", log.first())
        assertTrue(false to "Password Correct" in log)
    }

    @Test
    fun `the echo of a command is not taken for its answer`() = runTest {
        val (r, _) = run(FakeDragino(echo = true))
        assertTrue(r.configOk)
        assertTrue(r.uploadOk)
    }

    @Test
    fun `a wrong pin stops at once`() = runTest {
        val fake = FakeDragino()
        val (r, _) = run(fake, pin = "000000")
        assertEquals("PIN nicht akzeptiert", r.aborted)
        assertEquals(listOf("000000"), fake.received)
        assertFalse(r.configOk)
        assertFalse(r.uploadOk)
        assertEquals(listOf("PIN nicht akzeptiert"), r.notes)
    }

    @Test
    fun `no answer points at the wiring`() = runTest {
        val (r, _) = run(FakeDragino(dead = true))
        assertEquals("Keine Antwort – Verkabelung (GND/RX/TX) und Jumper prüfen", r.aborted)
    }

    @Test
    fun `another firmware is noted, the run goes on`() = runTest {
        val (r, _) = run(FakeDragino(firmware = "v1.2.3"))
        assertNull(r.aborted)
        assertEquals("v1.2.3", r.version)
        assertTrue(r.configOk)
        assertTrue(r.uploadOk)
        assertEquals(listOf("Firmware v1.2.3 statt v1.2.5"), r.notes)
    }

    @Test
    fun `commands without OK are collected and the run goes on`() = runTest {
        val fake = FakeDragino(rejects = setOf("AT+5VT=500"), silentOn = setOf("AT+TDC=43200"))
        val (r, _) = run(fake)
        assertFalse(r.configOk)
        assertTrue(r.uploadOk)
        assertEquals(listOf("AT+5VT=500 (ERROR)", "AT+TDC=43200 (keine Antwort)"), r.failedCommands)
        assertEquals(listOf("ohne OK: AT+5VT=500 (ERROR), AT+TDC=43200 (keine Antwort)"), r.notes)
        assertEquals("ATZ", fake.received.last())
    }

    @Test
    fun `a failed or missing upload is noted`() = runTest {
        val (failed, _) = run(FakeDragino(upload = false))
        assertTrue(failed.configOk)
        assertFalse(failed.uploadOk)
        assertEquals(listOf("Upload fehlgeschlagen (Failed to send)"), failed.notes)

        val (silent, _) = run(FakeDragino(upload = null))
        assertFalse(silent.uploadOk)
        assertEquals(listOf("kein Upload-Ergebnis nach 300 s"), silent.notes)
    }

    @Test
    fun `a pulled cable ends the run with a result`() = runTest {
        val (r, _) = run(FakeDragino(unplugOn = "AT+PRO=2,5"))
        assertNotNull(r.aborted)
        assertTrue(r.aborted!!.startsWith("Verbindung verloren"))
        assertEquals("PS-NB", r.model)
        assertFalse(r.configOk)
    }

    @Test
    fun `stop cancels and still gives a result`() = runTest {
        val fake = FakeDragino()
        var stop = false
        val log = ArrayList<String>()
        val r = DraginoConfigurator(fake, onLine = { sent, t -> if (sent) log += t; if (t == "AT+APN=iot.1nce.net") stop = true }, stopRequested = { stop })
            .configure("123456", "", date)
        assertEquals("vom Benutzer abgebrochen", r.aborted)
        assertFalse("AT+5VT=500" in log)
        assertEquals("866207059876543", r.imei)
    }

    @Test
    fun `the cfg output is parsed with the spec's patterns`() {
        val text = "AT+DEUI=866207059876543\nAT+MODEL=PS-NB-GE,v1.2.5\n"
        assertEquals("PS-NB-GE" to "v1.2.5", Dragino.model(text))
        assertEquals("866207059876543", Dragino.imei(text))
        assertNull(Dragino.model("AT+MODEL=PS-NB"))
    }

    @Test
    fun `csv is excel's format`() {
        val rows = listOf(
            DraginoResult(date, "866207059876543", "8988228066612345678", "123456", "PS-NB", "v1.2.5", configOk = true, uploadOk = true),
            DraginoResult(date, pin = "000000", notes = listOf("PIN nicht akzeptiert", "a;b \"c\"")),
        )
        val bytes = DraginoCsv.render(rows)
        assertContentEquals(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()), bytes.copyOf(3))
        assertEquals(
            "datum;imei;iccid;pin;modell;version;konfig_ok;upload_ok;bemerkung\r\n" +
                "2026-12-17 09:30;866207059876543;8988228066612345678;123456;PS-NB;v1.2.5;ja;ja;\r\n" +
                "2026-12-17 09:30;;;000000;;;nein;nein;\"PIN nicht akzeptiert, a;b \"\"c\"\"\"\r\n",
            bytes.copyOfRange(3, bytes.size).decodeToString(),
        )
    }
}
