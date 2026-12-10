package com.progeo.toolbox.router.nano

import com.progeo.teltonika.label.RouterLabels
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NanoRouterTest {
    @Test
    fun `the two barcodes of the label`() {
        assertFalse(NanoRouter(mac = "A0:B1:C2:12:3F:0A", ssid = "x", wifiKey = "12345678", scannedAt = "t").toString().contains("12345678"))
        assertEquals(NanoLabels.Part.Mac("A0:B1:C2:12:3F:0A"), NanoLabels.part("A0B1C2123F0A"))
        assertEquals(NanoLabels.Part.Mac("A0:B1:C2:12:3F:0A"), NanoLabels.part(" a0-b1-c2-12-3f-0a "))
        assertEquals(NanoLabels.Part.Pin("12345678"), NanoLabels.part("12345678"))
        assertNull(NanoLabels.part("1234567"))
        assertNull(NanoLabels.part("6009511745")) // a Teltonika serial stays Teltonika
        assertNull(NanoLabels.part("WIFI:T:WPA;S:x;P:y;SN:6009511745;"))
        assertNull(RouterLabels.parse("A0B1C2123F0A")) // and the MAC is no Teltonika label
    }

    @Test
    fun `factory ssid from the mac`() {
        assertEquals("TP-Link_3F0A", NanoLabels.factorySsid("A0:B1:C2:12:3F:0A"))
        assertEquals("TP-Link_3F0A", NanoLabels.factorySsid("a0:b1:c2:12:3f:0a"))
    }

    @Test
    fun `factory state`() {
        assertTrue(NanoLabels.isFactorySsid("TP-Link_3F0A"))
        assertFalse(NanoLabels.isFactorySsid("TP-Link_3F0A_5G"))
        assertFalse(NanoLabels.isFactorySsid("smartex7011-1"))
        val r = NanoRouter(mac = "A0:B1:C2:12:3F:0A", ssid = "TP-Link_3F0A", wifiKey = null, scannedAt = "t")
        assertEquals("TL-WR802N", r.loginPassword)
        assertEquals("own-pass", r.copy(adminPassword = "own-pass").loginPassword)
        assertFalse(r.copy(adminPassword = "own-pass").toString().contains("own-pass"))
    }

    @Test
    fun `wpa key length`() {
        assertTrue(NanoLabels.validKey("12345678"))
        assertFalse(NanoLabels.validKey("1234567"))
        assertFalse(NanoLabels.validKey("x".repeat(64)))
    }

    @Test
    fun `probe takes the first host that answers`() = runTest {
        val asked = mutableListOf<String>()
        val result = NanoRouterCheck.probe(listOf("192.168.0.1", "192.168.0.254")) { url ->
            asked += url
            if (url.contains("254")) "<html><title>TL-WR802N</title></html>" else null
        }
        assertEquals(listOf("http://192.168.0.1/", "http://192.168.0.254/"), asked)
        assertEquals("http://192.168.0.254/", result.webUrl)
        assertTrue(result.looksLikeTpLink)

        val none = NanoRouterCheck.probe(listOf("192.168.0.1")) { error("timeout") }
        assertNull(none.webUrl)
    }

}
