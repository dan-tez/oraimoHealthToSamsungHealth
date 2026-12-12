package com.example.oraimohealthtosamsunghealth.protocol

import java.time.LocalDateTime

/**
 * Decoders for the FitCloud health-data sync stream.
 *
 * All layouts are traced to the vendor SDK; see analysis/02_ble_protocol.md §8-§9.
 * Item sizes are device-dependent, so they are configuration (see [ItemLayout]).
 */
data class ItemLayout(
    /** STEPS item size: 2, 6 or 8 bytes (C6660s.java:32). */
    val stepItemSize: Int = 6,
    /** true => 5-byte per-minute sleep items with their own datetime (C6655n.java:93); false => 1-byte stage. */
    val sleepNewFormat: Boolean = true,
    /** true => HR/SpO2 items carry a 4-byte datetime prefix (C6647f/C6650i); false => 1 byte value. */
    val measureFormats: Boolean = false,
)

/** One decoded sync block as sent by the watch (C6641b.java:70-84). */
data class SyncBlock(
    val type: Int,
    val start: LocalDateTime,
    val intervalSeconds: Int,
    val itemCount: Int,
)

sealed class Sample {
    abstract val at: LocalDateTime
}

data class StepSample(
    override val at: LocalDateTime,
    val steps: Int,
    val distanceMeters: Int,
    val caloriesKcal: Int,
    val activeSeconds: Int,
) : Sample()

data class HeartRateSample(override val at: LocalDateTime, val bpm: Int) : Sample()

data class Spo2Sample(override val at: LocalDateTime, val percent: Int) : Sample()

/** stage: 1=DEEP, 2=LIGHT, 3=AWAKE, 4=REM (FcSleepItem.STATUS_*); 0 is remapped to AWAKE. */
data class SleepSample(override val at: LocalDateTime, val stage: Int) : Sample()

object SleepStage {
    const val AWAKE = 3
    const val DEEP = 1
    const val LIGHT = 2
    const val REM = 4

    /** SDK stage -> app/Health Connect stage (C6925e.java:323-333). */
    fun toAppStage(sdkStage: Int): Int = when (sdkStage) {
        1 -> 2      // deep
        2 -> 1      // light
        4 -> 3      // rem
        else -> 0   // awake (3, 0 or unknown)
    }
}

/**
 * Parses the concatenated chunks of one `(5,48)` sync response.
 *
 * Stream format: repeated blocks of `8-byte header + count * itemSize` (C6641b.java:92-140).
 * The decoder drops items newer than [futureCutoff] exactly like the vendor
 * (AbstractC6661t.java:25 compares against now / now+15min).
 */
class SyncStreamParser(
    private val layout: ItemLayout = ItemLayout(),
    private val futureCutoff: LocalDateTime? = null,
) {
    private val buffer = ArrayList<Byte>()
    var lastBlock: SyncBlock? = null
        private set

    fun append(chunk: ByteArray) {
        chunk.forEach { buffer.add(it) }
    }

    fun byteCount(): Int = buffer.size

    private fun itemSize(type: Int): Int? = when (type) {
        WatchProtocol.TYPE_STEP -> layout.stepItemSize
        WatchProtocol.TYPE_SLEEP -> if (layout.sleepNewFormat) 5 else 1
        WatchProtocol.TYPE_HEART_RATE -> if (layout.measureFormats) 5 else 1
        WatchProtocol.TYPE_OXYGEN -> if (layout.measureFormats) 5 else 1
        else -> null
    }

    /** Consumes whatever complete blocks are buffered. Unknown types are skipped as a whole. */
    fun drain(): List<Pair<SyncBlock, List<Sample>>> {
        val out = ArrayList<Pair<SyncBlock, List<Sample>>>()
        var offset = 0
        while (true) {
            if (buffer.size - offset < 8) break
            val count = ((buffer[offset].toInt() and 0xFF) shl 8) or (buffer[offset + 1].toInt() and 0xFF)
            val start = OraimoTime.decodeMinutePrecision(buffer.toByteArray(), offset + 2)
            val rawInterval = ((buffer[offset + 6].toInt() and 0xFF) shl 8) or (buffer[offset + 7].toInt() and 0xFF)
            // Interval is in minutes, except ECG(7) and SPORT(16) where it is seconds (C6641b.java:78-82).
            val type = lastBlock?.type ?: currentTypeHint
            val intervalSeconds = if (type == 7 || type == WatchProtocol.TYPE_SPORT) rawInterval else rawInterval * 60
            if (count <= 0 || intervalSeconds <= 0) break
            val size = itemSize(type) ?: break
            val blockBytes = 8 + count * size
            if (buffer.size - offset < blockBytes) break

            val block = SyncBlock(type, start, intervalSeconds, count)
            val samples = ArrayList<Sample>(count)
            for (i in 0 until count) {
                val itemOffset = offset + 8 + i * size
                val at = start.plusSeconds(intervalSeconds.toLong() * i)
                val item = decodeItem(type, buffer.toByteArray(), itemOffset, at)
                if (item != null && (futureCutoff == null || !item.at.isAfter(futureCutoff))) samples.add(item)
            }
            out.add(block to samples)
            lastBlock = block
            offset += blockBytes
        }
        if (offset > 0) buffer.subList(0, offset).clear()
        return out
    }

    /** Set before [drain] when the response type is known from the request (it is: we asked for it). */
    var currentTypeHint: Int = WatchProtocol.TYPE_STEP

    private fun decodeItem(type: Int, data: ByteArray, o: Int, at: LocalDateTime): Sample? = when (type) {
        WatchProtocol.TYPE_STEP -> {
            val steps = u16(data, o)
            // Distance raw unit is 1 cm (decoder divides by 100000 to get km), calories raw is 1/1000 kcal.
            val distanceCm = if (layout.stepItemSize >= 6) u16(data, o + 2) else 0
            val kcalMilli = if (layout.stepItemSize >= 6) u16(data, o + 4) else 0
            val activeMinutes = if (layout.stepItemSize >= 8) u16(data, o + 6) else 0
            StepSample(at, steps, distanceCm / 100, kcalMilli / 1000, activeMinutes * 60)
        }

        WatchProtocol.TYPE_HEART_RATE -> {
            if (layout.measureFormats) {
                val t = OraimoTime.decodeSecondPrecision(data, o)
                HeartRateSample(t, data[o + 4].toInt() and 0xFF)
            } else {
                HeartRateSample(at, data[o].toInt() and 0xFF)
            }
        }

        WatchProtocol.TYPE_OXYGEN -> {
            if (layout.measureFormats) {
                val t = OraimoTime.decodeSecondPrecision(data, o)
                Spo2Sample(t, data[o + 4].toInt() and 0xFF)
            } else {
                Spo2Sample(at, data[o].toInt() and 0xFF)
            }
        }

        WatchProtocol.TYPE_SLEEP -> {
            if (layout.sleepNewFormat) {
                val t = OraimoTime.decodeMinutePrecision(data, o)
                SleepSample(t, data[o + 4].toInt() and 0xFF)
            } else {
                SleepSample(at, data[o].toInt() and 0xFF)
            }
        }

        else -> null
    }

    private fun u16(d: ByteArray, o: Int): Int =
        ((d[o].toInt() and 0xFF) shl 8) or (d[o + 1].toInt() and 0xFF)
}

/**
 * State machine for one history-sync session (C6626q.java):
 *   send (5,1)[type] -> (5,7) start -> (5,48)* chunks -> (5,8)[int32 LE total] -> send (5,32)[0|1]
 */
class SyncSession(
    val type: Int,
    private val layout: ItemLayout = ItemLayout(),
    private val clock: () -> LocalDateTime = { LocalDateTime.now() },
) {
    var started = false
        private set
    var finished = false
        private set
    var declaredTotalBytes = -1
        private set

    private val parser = SyncStreamParser(layout).apply { currentTypeHint = type }

    fun onPacket(packet: ProtocolPacket): SyncAction = when {
        packet.cmdId != WatchProtocol.CMD_DATA -> SyncAction.Ignore

        packet.keyId == WatchProtocol.KEY_DATA_START -> {
            started = true
            SyncAction.Ignore
        }

        packet.keyId == WatchProtocol.KEY_DATA_CHUNK -> {
            parser.append(packet.data)
            SyncAction.Ignore
        }

        packet.keyId == WatchProtocol.KEY_DATA_END -> {
            declaredTotalBytes = if (packet.data.size == 4) {
                (packet.data[0].toInt() and 0xFF) or
                    ((packet.data[1].toInt() and 0xFF) shl 8) or
                    ((packet.data[2].toInt() and 0xFF) shl 16) or
                    ((packet.data[3].toInt() and 0xFF) shl 24)
            } else {
                -1
            }
            finished = true
            val ok = declaredTotalBytes == parser.byteCount()
            SyncAction.Verify(ok)
        }

        else -> SyncAction.Ignore
    }

    /** Blocks + samples decoded from everything received so far. */
    fun drain(): List<Pair<SyncBlock, List<Sample>>> =
        parser.drain().map { (block, samples) ->
            // The type of the block comes from the request, not from the wire.
            SyncBlock(type, block.start, block.intervalSeconds, block.itemCount) to samples
        }

    fun receivedBytes(): Int = parser.byteCount()
}

sealed class SyncAction {
    data object Ignore : SyncAction()
    data class Verify(val ok: Boolean) : SyncAction()
}
