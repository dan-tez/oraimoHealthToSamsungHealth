package com.example.oraimohealthtosamsunghealth.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Wire-format tests.
 *
 * The expected values were NOT taken from a capture (we do not have one yet); they were computed
 * independently from the documented algorithm (CRC-16/IBM table + the AES-CBC/ECB keystream
 * construction) with a reference implementation, so they prove this Kotlin code matches the
 * algorithm as documented in analysis/02_ble_protocol.md — not that the watch sends it.
 */
class WatchProtocolTest {

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    private fun bytes(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `crc16 ibm matches reference vectors`() {
        assertEquals(0x0000, Crc16Ibm.compute(ByteArray(0)))
        assertEquals(0x005C, Crc16Ibm.compute(bytes("0500010001")))
        assertEquals(0x9097, Crc16Ibm.compute(bytes("0200010004340e01c4")))
    }

    @Test
    fun `time payload for 2026-01-14 07=32 encodes as documented`() {
        val payload = OraimoTime.encodeMinutePrecision(LocalDateTime.of(2026, 1, 14, 7, 32))
        assertEquals("340e01c4", hex(payload))
    }

    @Test
    fun `minute precision timestamp round trips`() {
        val t = LocalDateTime.of(2026, 1, 14, 7, 32)
        assertEquals(t, OraimoTime.decodeMinutePrecision(OraimoTime.encodeMinutePrecision(t)))
        val edge = LocalDateTime.of(2000, 12, 31, 23, 59)
        assertEquals(edge, OraimoTime.decodeMinutePrecision(OraimoTime.encodeMinutePrecision(edge)))
    }

    @Test
    fun `second precision timestamp round trips`() {
        val t = LocalDateTime.of(2026, 11, 3, 18, 47, 51)
        assertEquals(t, OraimoTime.decodeSecondPrecision(OraimoTime.encodeSecondPrecision(t)))
    }

    @Test
    fun `frame header is magic flags len crc seq`() {
        val payload = bytes("0200010004340e01c4")
        val frame = FrameCodec.encode(payload, sequence = 1, encrypted = false, key = null, iv = null)
        assertEquals("ab00000990970001", hex(frame.copyOfRange(0, 8)))
        assertEquals(payload.size, frame.size - 8)
        assertArrayEquals(payload, frame.copyOfRange(8, frame.size))
    }

    @Test
    fun `ack frame has no payload and the ack flags`() {
        assertEquals("ab10000000000017", hex(FrameCodec.encodeAck(0x0017, error = false)))
        assertEquals("ab30000000000017", hex(FrameCodec.encodeAck(0x0017, error = true)))
    }

    @Test
    fun `reassembler accepts frames split across notifications`() {
        val payload = bytes("0200010004340e01c4")
        val frame = FrameCodec.encode(payload, sequence = 1, encrypted = false, key = null, iv = null)
        val r = FrameCodec.Reassembler(null, null)
        assertTrue(r.feed(frame.copyOfRange(0, 3)).isEmpty())
        assertTrue(r.feed(frame.copyOfRange(3, 11)).isEmpty())
        val frames = r.feed(frame.copyOfRange(11, frame.size))
        assertEquals(1, frames.size)
        assertEquals(1, frames[0].sequence)
        assertArrayEquals(payload, frames[0].payload)
        assertFalse(frames[0].isAck)
    }

    @Test
    fun `reassembler rejects a corrupted crc`() {
        val payload = bytes("0200010004340e01c4")
        val frame = FrameCodec.encode(payload, sequence = 1, encrypted = false, key = null, iv = null)
        frame[frame.size - 1] = (frame[frame.size - 1] + 1).toByte()
        val r = FrameCodec.Reassembler(null, null)
        val thrown = runCatching { r.feed(frame) }.exceptionOrNull()
        assertTrue(thrown is IllegalArgumentException)
    }

    @Test
    fun `key derivation matches the derived reference vector`() {
        val key = OraimoCrypto.deriveKey("test", "AA:BB:CC:DD:EE:FF")
        assertEquals(
            "9394fdfdbb55a55a4d4a425455aaa55a4d4a425455aaa55a4d4a425455aaa55a",
            hex(key),
        )
    }

    @Test
    fun `iv contains the mac and the counter is applied per frame`() {
        val iv = OraimoCrypto.deriveIv("AA:BB:CC:DD:EE:FF")
        assertEquals("d4eff0d3f4e5f0aabbccddeeffa10000", hex(iv))
        val key = OraimoCrypto.deriveKey("test", "AA:BB:CC:DD:EE:FF")
        assertEquals("20197894b02d3baae8260bab9d1da7f4", hex(OraimoCrypto.keystreamBlock(key, iv, 1)))
        assertEquals("9860c5147ea38545f0feebcf3f12ab8a", hex(OraimoCrypto.keystreamBlock(key, iv, 2)))
    }

    @Test
    fun `encrypted payload uses one repeated keystream block`() {
        val key = OraimoCrypto.deriveKey("test", "AA:BB:CC:DD:EE:FF")
        val iv = OraimoCrypto.deriveIv("AA:BB:CC:DD:EE:FF")
        val plain = bytes("0200010004340e01c4")
        assertEquals("22197994b41935ab2c", hex(OraimoCrypto.apply(key, iv, 1, plain)))
        // decrypt is the same operation
        assertEquals(
            hex(plain),
            hex(OraimoCrypto.apply(key, iv, 1, bytes("22197994b41935ab2c"))),
        )
    }

    @Test
    fun `packet codec round trips a command with one tlv`() {
        val data = bytes("0001")
        val encoded = PacketCodec.encode(WatchProtocol.CMD_DATA, WatchProtocol.KEY_DATA_REQUEST, data)
        assertEquals("0500010002" + "0001", hex(encoded))
        val decoded = PacketCodec.decode(encoded)
        assertEquals(1, decoded.size)
        assertEquals(WatchProtocol.CMD_DATA, decoded[0].cmdId)
        assertEquals(WatchProtocol.KEY_DATA_REQUEST, decoded[0].keyId)
        assertArrayEquals(data, decoded[0].data)
    }

    @Test
    fun `packet codec reads several tlvs`() {
        // cmd 5, count nibble 0, then key 7 (no data) and key 48 (2 bytes)
        val payload = bytes("05" + "00" + "07" + "0000" + "30" + "0002" + "beef")
        val decoded = PacketCodec.decode(payload)
        assertEquals(2, decoded.size)
        assertEquals(7, decoded[0].keyId)
        assertEquals(0, decoded[0].data.size)
        assertEquals(48, decoded[1].keyId)
        assertArrayEquals(bytes("beef"), decoded[1].data)
    }
}
