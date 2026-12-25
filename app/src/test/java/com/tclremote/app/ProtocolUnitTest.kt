package com.tclremote.app

import com.tclremote.app.protocol.CertificateManager
import com.tclremote.app.protocol.ProtoCodec
import com.tclremote.app.protocol.ProtoReader
import com.tclremote.app.protocol.ProtoWriter
import com.tclremote.app.protocol.TvKeyCodes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey

class ProtocolUnitTest {

    @Test
    fun varintRoundTrip() {
        val values = listOf(0L, 1L, 127L, 128L, 200L, 300L, 16384L, 1000000L)
        for (v in values) {
            val out = ByteArrayOutputStream()
            ProtoCodec.encodeVarint(v, out)
            val decoded = ProtoCodec.readVarintFromStream(ByteArrayInputStream(out.toByteArray()))
            assertEquals("Mismatch for $v", v, decoded)
        }
    }

    @Test
    fun remoteKeyInjectFrameRoundTrip() {
        val payload = ProtoWriter().apply {
            writeMessageField(10) {
                writeInt32Field(1, TvKeyCodes.KEYCODE_VOLUME_UP)
                writeInt32Field(2, TvKeyCodes.DIR_SHORT)
            }
        }.toByteArray()

        val wire = ByteArrayOutputStream()
        ProtoCodec.writeDelimitedMessage(payload, wire)

        val readBack = ProtoCodec.readDelimitedMessage(ByteArrayInputStream(wire.toByteArray()))
        val root = ProtoReader(readBack)
        assertTrue(root.hasField(10))
        val inject = root.firstField(10)!!.asReader()
        assertEquals(TvKeyCodes.KEYCODE_VOLUME_UP, inject.firstField(1)!!.asInt())
        assertEquals(TvKeyCodes.DIR_SHORT, inject.firstField(2)!!.asInt())
    }

    @Test
    fun appLinkLaunchFrameRoundTrip() {
        val link = TvKeyCodes.DEFAULT_NETFLIX_LINK
        val payload = ProtoWriter().apply {
            writeMessageField(90) {
                writeStringField(1, link)
            }
        }.toByteArray()

        val reader = ProtoReader(payload)
        assertTrue(reader.hasField(90))
        assertEquals(link, reader.firstField(90)!!.asReader().firstField(1)!!.asString())
    }

    @Test
    fun pairingRequestAndSecretRoundTrip() {
        val payload = ProtoWriter().apply {
            writeInt32Field(1, 2)
            writeInt32Field(2, 200)
            writeMessageField(10) {
                writeStringField(1, "atvremote")
                writeStringField(2, "TCL Remote")
            }
        }.toByteArray()

        val reader = ProtoReader(payload)
        assertEquals(2, reader.firstField(1)!!.asInt())
        assertEquals(200, reader.firstField(2)!!.asInt())
        val req = reader.firstField(10)!!.asReader()
        assertEquals("atvremote", req.firstField(1)!!.asString())
        assertEquals("TCL Remote", req.firstField(2)!!.asString())
    }

    @Test
    fun unsignedBigEndianStripsSignByte() {
        val withSignByte = BigInteger(1, byteArrayOf(0x80.toByte(), 0x01, 0x02))
        val stripped = CertificateManager.unsignedBigEndianBytes(withSignByte)
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x01, 0x02), stripped)
    }

    @Test
    fun pairingSecretComputationMatchesProtocol() {
        val client = CertificateManager.generateIdentity("ClientTest")
        val server = CertificateManager.generateIdentity("ServerTest")
        val cKey = client.certificate.publicKey as RSAPublicKey
        val sKey = server.certificate.publicKey as RSAPublicKey

        val suffix = byteArrayOf(0xAB.toByte(), 0xCD.toByte())
        val md = MessageDigest.getInstance("SHA-256")
        md.update(CertificateManager.unsignedBigEndianBytes(cKey.modulus))
        md.update(CertificateManager.unsignedBigEndianBytes(cKey.publicExponent))
        md.update(CertificateManager.unsignedBigEndianBytes(sKey.modulus))
        md.update(CertificateManager.unsignedBigEndianBytes(sKey.publicExponent))
        md.update(suffix)
        val expectedHash = md.digest()

        val firstHex = "%02X".format(expectedHash[0])
        val code = "${firstHex}ABCD"

        val actualHash = CertificateManager.computePairingSecret(client.certificate, server.certificate, code)
        assertArrayEquals(expectedHash, actualHash)
    }

    @Test(expected = SecurityException::class)
    fun pairingSecretRejectsWrongCode() {
        val client = CertificateManager.generateIdentity("ClientBad")
        val server = CertificateManager.generateIdentity("ServerBad")
        val cKey = client.certificate.publicKey as RSAPublicKey
        val sKey = server.certificate.publicKey as RSAPublicKey
        val md = MessageDigest.getInstance("SHA-256")
        md.update(CertificateManager.unsignedBigEndianBytes(cKey.modulus))
        md.update(CertificateManager.unsignedBigEndianBytes(cKey.publicExponent))
        md.update(CertificateManager.unsignedBigEndianBytes(sKey.modulus))
        md.update(CertificateManager.unsignedBigEndianBytes(sKey.publicExponent))
        md.update(byteArrayOf(0x12, 0x34))
        val digest = md.digest()
        val wrongFirstByte = (digest[0].toInt() xor 0xFF) and 0xFF
        val badCode = "%02X1234".format(wrongFirstByte)

        CertificateManager.computePairingSecret(client.certificate, server.certificate, badCode)
    }
}
