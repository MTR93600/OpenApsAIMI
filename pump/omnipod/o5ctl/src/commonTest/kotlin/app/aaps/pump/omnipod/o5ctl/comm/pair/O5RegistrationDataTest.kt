package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.pump.omnipod.o5ctl.comm.pair.O5RegistrationData.O5RegistrationSource
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [O5RegistrationData]: the model, the packed and JSON forms, the registry, and which base64 input
 * is taken or refused (the same as `java.util.Base64.getDecoder()` upstream).
 *
 * No real credential is used: keys and certificates here are synthetic bytes. The registry is
 * process wide, so each test uses its own controller ids and removes them afterwards.
 */
class O5RegistrationDataTest {

    private val usedControllerIds = mutableListOf<Long>()

    @AfterTest
    fun tearDown() {
        usedControllerIds.forEach { O5RegistrationData.remove(it) }
        usedControllerIds.clear()
    }

    private fun sample(controllerId: Long) = O5RegistrationData(
        controllerId = controllerId,
        privateKeyHex = "0102",
        publicKeyHex = "a0b0",
        intermediateCABase64 = "AQID",
        tlsCertificateBase64 = "BAUG"
    ).also { usedControllerIds += controllerId }

    @Test
    fun controllerIdDataIsBigEndianAndKeepsTheLow32Bits() {
        assertEquals("01020304", sample(0x01020304L).controllerIdData.toO5Hex())
        assertEquals("ffffffff", sample(0xFFFFFFFFL).controllerIdData.toO5Hex())
        assertEquals("01020304", sample(0x7701020304L).controllerIdData.toO5Hex())
    }

    @Test
    fun keysAndCertificatesAreDecoded() {
        val data = sample(0x50000001L)
        assertEquals("0102", data.privateKey.toO5Hex())
        assertEquals("a0b0", data.publicKey.toO5Hex())
        assertContentEquals(byteArrayOf(1, 2, 3), data.intermediateCA)
        assertContentEquals(byteArrayOf(4, 5, 6), data.tlsCertificate)
        assertNull(data.copy(tlsCertificateBase64 = "not base64!").tlsCertificate)
        assertFailsWith<IllegalArgumentException> { data.copy(privateKeyHex = "012").privateKey }
    }

    @Test
    fun jsonMapRoundTrip() {
        val data = sample(0x50000002L)
        val map = data.toJsonMap()
        assertEquals(
            mapOf(
                "controllerId" to "1342177282",
                "privateKey" to "0102",
                "publicKey" to "a0b0",
                "intermediateCA" to "AQID",
                "tlsCertificate" to "BAUG"
            ),
            map
        )
        assertEquals(data, O5RegistrationData.fromJsonMap(map))
    }

    @Test
    fun fromJsonMapIsNullForAMissingFieldOrABadId() {
        val map = sample(0x50000003L).toJsonMap()
        for (key in map.keys) assertNull(O5RegistrationData.fromJsonMap(map - key), "without $key")
        assertNull(O5RegistrationData.fromJsonMap(map + ("controllerId" to "12ab")))
        assertNull(O5RegistrationData.fromJsonMap(map + ("publicKey" to null)))
    }

    @Test
    fun installPackedInstallsAnImportedEntryWithHexKeys() {
        usedControllerIds += 1234L
        assertTrue(O5RegistrationData.installPacked("  1234|AQID|BAUGBw==|aWNh|dGxz \n"))
        val data = assertNotNull(O5RegistrationData.get(1234L))
        assertEquals("010203", data.privateKeyHex)
        assertEquals("04050607", data.publicKeyHex)
        assertEquals("aWNh", data.intermediateCABase64)
        assertEquals("dGxz", data.tlsCertificateBase64)
        assertEquals(O5RegistrationSource.IMPORTED, O5RegistrationData.source(1234L))
        assertEquals("1234|AQID|BAUGBw==|aWNh|dGxz", O5RegistrationData.toPacked(data))
    }

    @Test
    fun installPackedRefusesMalformedInput() {
        usedControllerIds += 1235L
        assertFalse(O5RegistrationData.installPacked("1235|AQID|BAUG|aWNh"), "four fields")
        assertFalse(O5RegistrationData.installPacked("1235|AQID|BAUG|aWNh|dGxz|x"), "six fields")
        assertFalse(O5RegistrationData.installPacked("12x5|AQID|BAUG|aWNh|dGxz"), "id not a number")
        assertFalse(O5RegistrationData.installPacked("1235|AQ=D|BAUG|aWNh|dGxz"), "private key not base64")
        assertFalse(O5RegistrationData.installPacked("1235|AQID|BA-G|aWNh|dGxz"), "public key in the URL alphabet")
        assertNull(O5RegistrationData.get(1235L))
    }

    /** Pins java.util.Base64.getDecoder() behaviour: these are the answers of Java 17 and 21. */
    @Test
    fun base64TakesAndRefusesTheSameInputAsJava() {
        assertEquals("010203", JavaBase64.decode("AQID").toO5Hex())
        assertEquals("01", JavaBase64.decode("AQ==").toO5Hex())
        assertEquals("01", JavaBase64.decode("AQ").toO5Hex(), "padding is optional")
        assertEquals("0102", JavaBase64.decode("AQI").toO5Hex())
        assertEquals("0102", JavaBase64.decode("AQI=").toO5Hex())
        assertEquals("01", JavaBase64.decode("AR==").toO5Hex(), "bits after the last byte are ignored")
        assertEquals("", JavaBase64.decode("").toO5Hex())
        for (bad in listOf("A", "AQ=", "AQ=x", "AQ==x", "=", "====", "AQID=", "A===", " AQ", "AQ\n", "-_8", "AQ==AQ==", "éAQ")) {
            assertFailsWith<IllegalArgumentException>("\"$bad\"") { JavaBase64.decode(bad) }
        }
    }

    @Test
    fun base64EncodesLikeJava() {
        assertEquals("", JavaBase64.encode(ByteArray(0)))
        assertEquals("AQ==", JavaBase64.encode(byteArrayOf(1)))
        assertEquals("AQI=", JavaBase64.encode(byteArrayOf(1, 2)))
        assertEquals("AQID", JavaBase64.encode(byteArrayOf(1, 2, 3)))
        assertEquals("+/8=", JavaBase64.encode(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
    }

    @Test
    fun registryInstallGetSourceRemove() {
        val a = sample(0x50000010L)
        val b = sample(0x50000011L)
        O5RegistrationData.install(a, O5RegistrationSource.DOWNLOADED)
        O5RegistrationData.install(b, O5RegistrationSource.BUILT_IN)

        assertEquals(a, O5RegistrationData.get(a.controllerId))
        assertTrue(O5RegistrationData.contains(b.controllerId))
        assertEquals(O5RegistrationSource.BUILT_IN, O5RegistrationData.source(b.controllerId))
        O5RegistrationData.markSource(b.controllerId, O5RegistrationSource.IMPORTED)
        assertEquals(O5RegistrationSource.IMPORTED, O5RegistrationData.source(b.controllerId))
        assertTrue(O5RegistrationData.allValues.containsAll(listOf(a, b)))
        assertFalse(O5RegistrationData.isEmpty)

        O5RegistrationData.remove(a.controllerId)
        assertNull(O5RegistrationData.get(a.controllerId))
        assertNull(O5RegistrationData.source(a.controllerId))
        assertFalse(O5RegistrationData.contains(a.controllerId))
    }

    @Test
    fun randomPickComesFromTheRegistryAndIsZeroWhenEmpty() {
        assertTrue(O5RegistrationData.isEmpty, "other tests must remove their entries")
        assertNull(O5RegistrationData.getRandom())
        assertEquals(0L, O5RegistrationData.pickControllerId)

        val a = sample(0x50000020L)
        val b = sample(0x50000021L)
        O5RegistrationData.install(a, O5RegistrationSource.IMPORTED)
        O5RegistrationData.install(b, O5RegistrationSource.IMPORTED)
        repeat(20) { assertTrue(O5RegistrationData.pickControllerId in setOf(a.controllerId, b.controllerId)) }
    }
}
