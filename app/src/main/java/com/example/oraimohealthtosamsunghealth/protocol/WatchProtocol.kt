package com.example.oraimohealthtosamsunghealth.protocol

import java.time.LocalDateTime
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/**
 * Wire format of the TopStep / FitCloud "v2" stack used by the oraimo Watch 6R (OSW-823).
 *
 * Every constant and algorithm here is traced to the decompiled Oraimo Health 2.1.0 sources;
 * the file:line references are in analysis/02_ble_protocol.md. Nothing here was guessed.
 */
object WatchProtocol {

    /** Primary service, C6474d.java:702. Note the non-SIG base UUID. */
    val SERVICE_UUID: UUID = UUID.fromString("000001ff-3c17-d293-8e48-14fe2e4da212")

    /** Phone -> watch, C6474d.java:704. */
    val WRITE_UUID: UUID = UUID.fromString("0000ff02-0000-1000-8000-00805f9b34fb")

    /** Watch -> phone, C6474d.java:704. */
    val NOTIFY_UUID: UUID = UUID.fromString("0000ff03-0000-1000-8000-00805f9b34fb")

    /** CCCD descriptor (enabled through setupNotification in the vendor app). */
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    /** C6489d.java:23 — frame magic. */
    const val MAGIC: Int = 0xAB

    /** MTU the vendor requests (host side, RxAndroidBle default 517 capped to 515). */
    const val REQUEST_MTU = 515

    /** Frame header length, C6489d.java. */
    const val HEADER_LEN = 8

    // ---- command ids (cmdId) and keys (keyId) ----------------------------------------------
    // See analysis/02_ble_protocol.md §6 for the full table with evidence.
    const val CMD_TIME = 2
    const val KEY_TIME_SET = 1          // phone -> watch, C6639a.java:1470
    const val KEY_TIME_REQUEST = 38     // watch -> phone, C6597j.java:437

    const val CMD_DATA = 5
    const val KEY_DATA_REQUEST = 1      // phone -> watch, C6626q.java:186
    const val KEY_DATA_START = 7        // watch -> phone, C6626q.java:73
    const val KEY_DATA_CHUNK = 48       // watch -> phone, C6626q.java:82
    const val KEY_DATA_END = 8          // watch -> phone, C6626q.java:95
    const val KEY_DATA_VERIFY = 32      // phone -> watch, C6626q.java:108

    const val CMD_DEVICE_INFO = 2
    const val KEY_DEVICE_INFO_REQUEST = 55
    const val KEY_DEVICE_INFO_RESPONSE = 56

    // ---- sync data types, FcSyncDataType.java:21-44 ----------------------------------------
    const val TYPE_STEP = 1
    const val TYPE_SLEEP = 2
    const val TYPE_HEART_RATE = 3
    const val TYPE_OXYGEN = 4
    const val TYPE_SPORT = 16
    const val TYPE_TODAY_TOTAL = 255

    /** Order the vendor app syncs in (FcSyncDataType.java:75), minus the types we do not use. */
    val HEALTH_SYNC_TYPES = intArrayOf(TYPE_STEP, TYPE_SLEEP, TYPE_HEART_RATE, TYPE_OXYGEN)

    // ---- frame flags, C6489d.java:100-172 --------------------------------------------------
    const val FLAG_ACK = 0x10
    const val FLAG_ACK_ERROR = 0x20
    const val FLAG_ENCRYPTED = 0x40
    const val FLAG_TRANSPORT_MASK = 0x0F
}

/** A single transport frame. [sequence] is both the ACK id and the AES-CTR counter. */
data class FitCloudFrame(
    val flags: Int,
    val sequence: Int,
    val payload: ByteArray,
) {
    val isAck: Boolean get() = flags and WatchProtocol.FLAG_ACK != 0
    val isAckError: Boolean get() = flags and WatchProtocol.FLAG_ACK_ERROR != 0
    val isEncrypted: Boolean get() = flags and WatchProtocol.FLAG_ENCRYPTED != 0

    override fun equals(other: Any?): Boolean =
        other is FitCloudFrame && other.flags == flags && other.sequence == sequence &&
            other.payload.contentEquals(payload)

    override fun hashCode(): Int = (flags * 31 + sequence) * 31 + payload.contentHashCode()
}

/** One logical command: (cmdId, keyId, data). Multiple keys may arrive in one frame. */
data class ProtocolPacket(val cmdId: Int, val keyId: Int, val data: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is ProtocolPacket && other.cmdId == cmdId && other.keyId == keyId &&
            other.data.contentEquals(data)

    override fun hashCode(): Int = (cmdId * 31 + keyId) * 31 + data.contentHashCode()
}

/**
 * CRC-16/IBM ("ARC"): poly 0x8005 reflected (0xA001), init 0, no final xor, no input reflection.
 * Table + loop from CRCUtil.java:26-45 / CRCUtilKt.java:20; verified against the decompiled table.
 */
object Crc16Ibm {
    private val TABLE = intArrayOf(
        0x0000, 0xC0C1, 0xC181, 0x0140, 0xC301, 0x03C0, 0x0280, 0xC241,
        0xC601, 0x06C0, 0x0780, 0xC741, 0x0500, 0xC5C1, 0xC481, 0x0440,
        0xCC01, 0x0CC0, 0x0D80, 0xCD41, 0x0F00, 0xCFC1, 0xCE81, 0x0E40,
        0x0A00, 0xCAC1, 0xCB81, 0x0B40, 0xC901, 0x09C0, 0x0880, 0xC841,
        0xD801, 0x18C0, 0x1980, 0xD941, 0x1B00, 0xDBC1, 0xDA81, 0x1A40,
        0x1E00, 0xDEC1, 0xDF81, 0x1F40, 0xDD01, 0x1DC0, 0x1C80, 0xDC41,
        0x1400, 0xD4C1, 0xD581, 0x1540, 0xD701, 0x17C0, 0x1680, 0xD641,
        0xD201, 0x12C0, 0x1380, 0xD341, 0x1100, 0xD1C1, 0xD081, 0x1040,
        0xF001, 0x30C0, 0x3180, 0xF141, 0x3300, 0xF3C1, 0xF281, 0x3240,
        0x3600, 0xF6C1, 0xF781, 0x3740, 0xF501, 0x35C0, 0x3480, 0xF441,
        0x3C00, 0xFCC1, 0xFD81, 0x3D40, 0xFF01, 0x3FC0, 0x3E80, 0xFE41,
        0xFA01, 0x3AC0, 0x3B80, 0xFB41, 0x3900, 0xF9C1, 0xF881, 0x3840,
        0x2800, 0xE8C1, 0xE981, 0x2940, 0xEB01, 0x2BC0, 0x2A80, 0xEA41,
        0xEE01, 0x2EC0, 0x2F80, 0xEF41, 0x2D00, 0xEDC1, 0xEC81, 0x2C40,
        0xE401, 0x24C0, 0x2580, 0xE541, 0x2700, 0xE7C1, 0xE681, 0x2640,
        0x2200, 0xE2C1, 0xE381, 0x2340, 0xE101, 0x21C0, 0x2080, 0xE041,
        0xA001, 0x60C0, 0x6180, 0xA141, 0x6300, 0xA3C1, 0xA281, 0x6240,
        0x6600, 0xA6C1, 0xA781, 0x6740, 0xA501, 0x65C0, 0x6480, 0xA441,
        0x6C00, 0xACC1, 0xAD81, 0x6D40, 0xAF01, 0x6FC0, 0x6E80, 0xAE41,
        0xAA01, 0x6AC0, 0x6B80, 0xAB41, 0x6900, 0xA9C1, 0xA881, 0x6840,
        0x7800, 0xB8C1, 0xB981, 0x7940, 0xBB01, 0x7BC0, 0x7A80, 0xBA41,
        0xBE01, 0x7EC0, 0x7F80, 0xBF41, 0x7D00, 0xBDC1, 0xBC81, 0x7C40,
        0xB401, 0x74C0, 0x7580, 0xB541, 0x7700, 0xB7C1, 0xB681, 0x7640,
        0x7200, 0xB2C1, 0xB381, 0x7340, 0xB101, 0x71C0, 0x7080, 0xB041,
        0x5000, 0x90C1, 0x9181, 0x5140, 0x9301, 0x53C0, 0x5280, 0x9241,
        0x9601, 0x56C0, 0x5780, 0x9741, 0x5500, 0x95C1, 0x9481, 0x5440,
        0x9C01, 0x5CC0, 0x5D80, 0x9D41, 0x5F00, 0x9FC1, 0x9E81, 0x5E40,
        0x5A00, 0x9AC1, 0x9B81, 0x5B40, 0x9901, 0x59C0, 0x5880, 0x9841,
        0x8801, 0x48C0, 0x4980, 0x8941, 0x4B00, 0x8BC1, 0x8A81, 0x4A40,
        0x4E00, 0x8EC1, 0x8F81, 0x4F40, 0x8D01, 0x4DC0, 0x4C80, 0x8C41,
        0x4400, 0x84C1, 0x8581, 0x4540, 0x8701, 0x47C0, 0x4680, 0x8641,
        0x8201, 0x42C0, 0x4380, 0x8341, 0x4100, 0x81C1, 0x8081, 0x4040,
    )

    fun compute(data: ByteArray, from: Int = 0, until: Int = data.size): Int {
        var crc = 0
        for (i in from until until) {
            crc = (crc shr 8) xor TABLE[(data[i].toInt() xor crc) and 0xFF]
        }
        return crc and 0xFFFF
    }
}

/**
 * Application-layer "AES-256-CTR" of Aes256CtrUtil.java.
 *
 * Quirk kept deliberately: the vendor repeats ONE keystream block for the whole payload
 * (`out[i] = in[i] xor block[i % 16]`, Aes256CtrUtil.java:100-102) instead of incrementing the
 * counter per block. The counter is the frame sequence id.
 */
object OraimoCrypto {

    /** Mask "MJBTU\xAA\xA5Z", Aes256CtrUtil.java:132. */
    private val MASK = byteArrayOf(
        0x4D, 0x4A, 0x42, 0x54, 0x55, 0xAA.toByte(), 0xA5.toByte(), 0x5A,
    )

    /** IV prefix, Aes256CtrUtil.java:51-57 (constants resolved from C6639a). */
    private val IV_PREFIX = byteArrayOf(
        0xD4.toByte(), 0xEF.toByte(), 0xF0.toByte(), 0xD3.toByte(),
        0xF4.toByte(), 0xE5.toByte(), 0xF0.toByte(),
    )

    fun parseMac(mac: String): ByteArray {
        val parts = mac.split(':', '-')
        require(parts.size >= 6) { "MAC must have 6 octets: $mac" }
        return ByteArray(6) { parts[it].toInt(16).toByte() }
    }

    /** key[i] = (i < 6 ? mac[i] : 0) ^ (userIdPadded[i] ^ mask[i % 8]), Aes256CtrUtil.java:117-145. */
    fun deriveKey(userId: String, mac: String): ByteArray {
        val macBytes = parseMac(mac)
        val user = ByteArray(32)
        val raw = userId.toByteArray(Charsets.UTF_8)
        System.arraycopy(raw, 0, user, 0, minOf(raw.size, 28))
        return ByteArray(32) { i ->
            val macPart = if (i < 6) macBytes[i] else 0
            (macPart.toInt() xor (user[i].toInt() xor MASK[i % 8].toInt())).toByte()
        }
    }

    /** iv = D4 EF F0 D3 F4 E5 F0 | mac[0..5] | A1 | counterHi | counterLo. */
    fun deriveIv(mac: String): ByteArray {
        val macBytes = parseMac(mac)
        val iv = ByteArray(16)
        System.arraycopy(IV_PREFIX, 0, iv, 0, IV_PREFIX.size)
        System.arraycopy(macBytes, 0, iv, 7, 6)
        iv[13] = 0xA1.toByte()
        return iv
    }

    fun keystreamBlock(key: ByteArray, iv: ByteArray, counter: Int): ByteArray {
        require(key.size == 32) { "key must be 32 bytes" }
        require(iv.size == 16) { "iv must be 16 bytes" }
        val block = iv.copyOf()
        block[14] = ((counter shr 8) and 0xFF).toByte()
        block[15] = (counter and 0xFF).toByte()
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        return cipher.doFinal(block)
    }

    /** Encrypt == decrypt (XOR keystream). */
    fun apply(key: ByteArray, iv: ByteArray, counter: Int, data: ByteArray): ByteArray {
        if (data.isEmpty()) return ByteArray(0)
        val ks = keystreamBlock(key, iv, counter)
        return ByteArray(data.size) { i -> (data[i].toInt() xor ks[i % 16].toInt()).toByte() }
    }
}

/** Frame encode/decode, C6489d.java. */
object FrameCodec {

    fun encode(payload: ByteArray, sequence: Int, encrypted: Boolean, key: ByteArray?, iv: ByteArray?): ByteArray {
        val crc = Crc16Ibm.compute(payload)
        val body = if (encrypted) {
            requireNotNull(key) { "key required for encrypted frames" }
            requireNotNull(iv) { "iv required for encrypted frames" }
            OraimoCrypto.apply(key, iv, sequence, payload)
        } else {
            payload
        }
        val out = ByteArray(WatchProtocol.HEADER_LEN + body.size)
        out[0] = WatchProtocol.MAGIC.toByte()
        out[1] = ((if (encrypted) WatchProtocol.FLAG_ENCRYPTED else 0) and 0xFF).toByte()
        out[2] = ((body.size shr 8) and 0xFF).toByte()
        out[3] = (body.size and 0xFF).toByte()
        out[4] = ((crc shr 8) and 0xFF).toByte()
        out[5] = (crc and 0xFF).toByte()
        out[6] = ((sequence shr 8) and 0xFF).toByte()
        out[7] = (sequence and 0xFF).toByte()
        System.arraycopy(body, 0, out, WatchProtocol.HEADER_LEN, body.size)
        return out
    }

    /** 8-byte header-only ACK, C6489d.java:100-110 / m12334a. */
    fun encodeAck(sequence: Int, error: Boolean): ByteArray =
        encode(ByteArray(0), sequence, encrypted = false, key = null, iv = null).also {
            it[1] = ((WatchProtocol.FLAG_ACK or (if (error) WatchProtocol.FLAG_ACK_ERROR else 0)) and 0xFF).toByte()
        }

    /**
     * Incremental reassembler: BLE notifications may split a frame arbitrarily
     * (C6489d.java:57-84 buffers until headerLen bytes arrived).
     */
    class Reassembler(private val key: ByteArray?, private val iv: ByteArray?) {
        private val buffer = ByteArray(1024)
        private var filled = 0
        private var expected = -1
        private var crcExpected = 0
        private var flags = 0
        private var sequence = 0

        /** Returns the frames completed by this chunk. Throws on CRC mismatch / bad magic. */
        fun feed(chunk: ByteArray): List<FitCloudFrame> {
            val frames = ArrayList<FitCloudFrame>(1)
            for (b in chunk) {
                if (filled == buffer.size) throw IllegalArgumentException("frame overflow")
                buffer[filled++] = b
                if (filled == WatchProtocol.HEADER_LEN) {
                    if ((buffer[0].toInt() and 0xFF) != WatchProtocol.MAGIC) {
                        filled = 0
                        expected = -1
                        throw IllegalArgumentException("bad magic ${buffer[0]}")
                    }
                    flags = buffer[1].toInt() and 0xFF
                    expected = ((buffer[2].toInt() and 0xFF) shl 8) or (buffer[3].toInt() and 0xFF)
                    crcExpected = ((buffer[4].toInt() and 0xFF) shl 8) or (buffer[5].toInt() and 0xFF)
                    sequence = ((buffer[6].toInt() and 0xFF) shl 8) or (buffer[7].toInt() and 0xFF)
                }
                if (expected >= 0 && filled == WatchProtocol.HEADER_LEN + expected) {
                    val encrypted = flags and WatchProtocol.FLAG_ENCRYPTED != 0
                    var payload = buffer.copyOfRange(WatchProtocol.HEADER_LEN, filled)
                    if (encrypted) {
                        requireNotNull(key) { "encrypted frame but no key configured" }
                        requireNotNull(iv) { "encrypted frame but no iv configured" }
                        payload = OraimoCrypto.apply(key, iv, sequence, payload)
                    }
                    if (Crc16Ibm.compute(payload) != crcExpected) {
                        filled = 0
                        expected = -1
                        throw IllegalArgumentException("CRC mismatch seq=$sequence")
                    }
                    frames.add(FitCloudFrame(flags, sequence, payload))
                    filled = 0
                    expected = -1
                }
            }
            return frames
        }
    }
}

/**
 * Inner layer: [cmdId][countHiNibble][ (keyId, lenHi, lenLo, data) ... ], C6487b/C6488c.
 */
object PacketCodec {

    fun encode(cmdId: Int, keyId: Int, data: ByteArray): ByteArray {
        val out = ByteArray(2 + 3 + data.size)
        out[0] = cmdId.toByte()
        out[1] = 0                       // vendor always writes count=0 on send (C6487b.java:50)
        out[2] = keyId.toByte()
        out[3] = ((data.size shr 8) and 0xFF).toByte()
        out[4] = (data.size and 0xFF).toByte()
        System.arraycopy(data, 0, out, 5, data.size)
        return out
    }

    fun decode(payload: ByteArray): List<ProtocolPacket> {
        if (payload.size < 2) return emptyList()
        val cmdId = payload[0].toInt() and 0xFF
        val out = ArrayList<ProtocolPacket>()
        var offset = 2
        while (offset + 3 <= payload.size) {
            val keyId = payload[offset].toInt() and 0xFF
            val len = ((payload[offset + 1].toInt() and 0xFF) shl 8) or (payload[offset + 2].toInt() and 0xFF)
            if (offset + 3 + len > payload.size) break
            out.add(ProtocolPacket(cmdId, keyId, payload.copyOfRange(offset + 3, offset + 3 + len)))
            offset += 3 + len
        }
        return out
    }
}

/**
 * Two timestamp encodings, both LOCAL WALL CLOCK with no zone (02_ble_protocol.md §7).
 * - minute precision: block headers, time sync (C6639a.java:2169-2196)
 * - second precision: HR / SpO2 "measure" items (C6639a.java:1357-1372)
 */
object OraimoTime {

    fun encodeMinutePrecision(t: LocalDateTime): ByteArray {
        val year = t.year - 2000
        val month = t.monthValue          // 1..12
        val m0 = month - 1                // 0..11
        val minutes = t.hour * 60 + t.minute
        return byteArrayOf(
            (((year and 0x7F) shl 1) or (m0 shr 3)).toByte(),
            (((m0 and 0x07) shl 5) or (t.dayOfMonth and 0x1F)).toByte(),
            ((minutes shr 8) and 0xFF).toByte(),
            (minutes and 0xFF).toByte(),
        )
    }

    fun decodeMinutePrecision(data: ByteArray, offset: Int = 0): LocalDateTime {
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        val minutes = ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
        val year = 2000 + ((b0 shr 1) and 0x7F)
        val month = (((b0 and 0x01) shl 3) or ((b1 shr 5) and 0x07)) + 1
        val day = b1 and 0x1F
        return LocalDateTime.of(year, month, day, minutes / 60, minutes % 60, 0)
    }

    fun encodeSecondPrecision(t: LocalDateTime): ByteArray {
        val year = t.year - 2000
        val m0 = t.monthValue - 1
        return byteArrayOf(
            (((year and 0x3F) shl 2) or (m0 shr 2)).toByte(),
            (((m0 and 0x03) shl 6) or ((t.dayOfMonth and 0x1F) shl 1) or (t.hour shr 4)).toByte(),
            (((t.hour and 0x0F) shl 4) or (t.minute shr 2)).toByte(),
            (((t.minute and 0x03) shl 6) or (t.second and 0x3F)).toByte(),
        )
    }

    fun decodeSecondPrecision(data: ByteArray, offset: Int = 0): LocalDateTime {
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        val b2 = data[offset + 2].toInt() and 0xFF
        val b3 = data[offset + 3].toInt() and 0xFF
        val year = 2000 + ((b0 shr 2) and 0x3F)
        val month = (((b0 and 0x03) shl 2) or ((b1 shr 6) and 0x03)) + 1
        val day = (b1 shr 1) and 0x1F
        val hour = ((b1 and 0x01) shl 4) or ((b2 shr 4) and 0x0F)
        val minute = ((b2 and 0x0F) shl 2) or ((b3 shr 6) and 0x03)
        val second = b3 and 0x3F
        return LocalDateTime.of(year, month, day, hour, minute, second)
    }
}
