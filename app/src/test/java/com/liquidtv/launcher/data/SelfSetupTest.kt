package com.liquidtv.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfSetupTest {

    @Test
    fun readsPairingCodeAndAddressFromTheDialog() {
        val texts = listOf("Pair with device", "Wi‑Fi pairing code", "482913", "IP address & Port", "192.168.1.23:37451", "Cancel")
        val info = PairingScreen.parse(texts)!!
        assertEquals("482913", info.code)
        assertEquals("192.168.1.23", info.host)
        assertEquals(37451, info.port)
    }

    @Test
    fun readsCodeAndAddressWhenTheyShareOneLine() {
        val info = PairingScreen.parse(listOf("Wi-Fi pairing code 007361 IP address & Port 10.0.2.16:40123"))!!
        assertEquals("007361", info.code)
        assertEquals(40123, info.port)
    }

    @Test
    fun noCodeOnTheMainWirelessDebuggingScreen() {
        val texts = listOf("Wireless debugging", "Device name", "Google TV", "IP address & Port", "192.168.1.23:41999")
        assertNull(PairingScreen.parse(texts))
        val addr = PairingScreen.connectAddress(texts)!!
        assertEquals("192.168.1.23", addr.first)
        assertEquals(41999, addr.second)
    }

    @Test
    fun ignoresLongNumbersAndPortlessAddresses() {
        assertNull(PairingScreen.parse(listOf("Build 1234567", "192.168.1.23")))
        assertNull(PairingScreen.connectAddress(listOf("192.168.1.23", "port 5555")))
    }

    @Test
    fun grantCommandsCoverEverythingTheDevicesTvHas() {
        val cmds = SelfSetupCommands.grants("com.liquidtv.launcher")
        assertTrue(cmds.contains("pm grant com.liquidtv.launcher android.permission.WRITE_SECURE_SETTINGS"))
        assertTrue(cmds.contains("appops set com.liquidtv.launcher SYSTEM_ALERT_WINDOW allow"))
        assertTrue(cmds.contains("appops set com.liquidtv.launcher WRITE_SETTINGS allow"))
        assertTrue(cmds.contains("cmd notification allow_listener com.liquidtv.launcher/com.liquidtv.launcher.MediaWatchService"))
        assertEquals("pm grant com.liquidtv.launcher android.permission.WRITE_SECURE_SETTINGS", cmds.first())
    }

    @Test fun theSetupKeyGetsAValidCertificate() {
        val kp = java.security.KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val cert = setupCertificate(kp)
        cert.checkValidity()
        cert.verify(kp.public) // throws when the signature is not its own key's
        assertEquals(kp.public, cert.publicKey)
    }
}
