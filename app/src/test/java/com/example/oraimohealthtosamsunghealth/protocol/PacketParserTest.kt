package com.example.oraimohealthtosamsunghealth.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Parser tests built on synthetic blocks.
 *
 * IMPORTANT: the blocks are *constructed from the documented layout*, not captured from a watch.
 * They prove the parser is self-consistent with analysis/02_ble_protocol.md; only a capture
 * (analysis/04_blocked_on_captures.md) can prove the watch actually sends this.
 */
class PacketParserTest {

    private fun bytes(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** count=2, start 2026-01-14 07:00, interval=5 min, two 6-byte step items. */
    private val stepBlock = bytes(
        "0002" +          // item count
            "340e01a4" +  // 2026-01-14 07:00 (minute precision)
            "0005" +      // interval: 5 minutes
            "0032" + "0000" + "0000" + // steps 50, distance 0 cm, calories 0
            "000c" + "09c4" + "03e8"   // steps 12, distance 2500 cm (25 m), calories 1000 (1 kcal)
    )

    @Test
    fun `step block decodes count start interval and items`() {
        val parser = SyncStreamParser(ItemLayout(stepItemSize = 6))
        parser.currentTypeHint = WatchProtocol.TYPE_STEP
        parser.append(stepBlock)
        val blocks = parser.drain()
        assertEquals(1, blocks.size)
        val (block, samples) = blocks[0]
        assertEquals(2, block.itemCount)
        assertEquals(300, block.intervalSeconds)
        assertEquals(LocalDateTime.of(2026, 1, 14, 7, 0), block.start)
        assertEquals(2, samples.size)

        val first = samples[0] as StepSample
        assertEquals(50, first.steps)
        assertEquals(0, first.distanceMeters)
        assertEquals(0, first.caloriesKcal)
        assertEquals(LocalDateTime.of(2026, 1, 14, 7, 0), first.at)

        val second = samples[1] as StepSample
        assertEquals(12, second.steps)
        assertEquals(25, second.distanceMeters)
        assertEquals(1, second.caloriesKcal)
        assertEquals(LocalDateTime.of(2026, 1, 14, 7, 5), second.at)
    }

    @Test
    fun `block split across two chunks is assembled`() {
        val parser = SyncStreamParser(ItemLayout(stepItemSize = 6))
        parser.currentTypeHint = WatchProtocol.TYPE_STEP
        parser.append(stepBlock.copyOfRange(0, 9))
        assertTrue(parser.drain().isEmpty())
        parser.append(stepBlock.copyOfRange(9, stepBlock.size))
        assertEquals(2, parser.drain().first().second.size)
    }

    @Test
    fun `8-byte step items carry active minutes`() {
        // count=1, 2026-01-14 07:00, interval 1 min, 8-byte item: steps, dist, kcal, activeMinutes
        val block = bytes("0001" + "340e01a4" + "0001" + "0064" + "0000" + "4e20" + "0002")
        val parser = SyncStreamParser(ItemLayout(stepItemSize = 8))
        parser.currentTypeHint = WatchProtocol.TYPE_STEP
        parser.append(block)
        val item = parser.drain().first().second.first() as StepSample
        assertEquals(100, item.steps)
        assertEquals(20, item.caloriesKcal)
        assertEquals(120, item.activeSeconds)
    }

    @Test
    fun `heart rate interval form reads one byte per item and skips zero`() {
        val block = bytes("0003" + "340e01a4" + "0001" + "48" + "00" + "51")
        val parser = SyncStreamParser(ItemLayout(measureFormats = false))
        parser.currentTypeHint = WatchProtocol.TYPE_HEART_RATE
        parser.append(block)
        val samples = parser.drain().first().second
        assertEquals(3, samples.size) // the 0 bpm item is decoded here and filtered later by the mapper
        assertEquals(72, (samples[0] as HeartRateSample).bpm)
        assertEquals(0, (samples[1] as HeartRateSample).bpm) // "no reading"
        assertEquals(81, (samples[2] as HeartRateSample).bpm)
    }

    @Test
    fun `spo2 measure form carries its own timestamp`() {
        // 5-byte item: datetime (second precision) + percent
        val dt = OraimoTime.encodeSecondPrecision(LocalDateTime.of(2026, 1, 14, 7, 15, 30))
        val block = byteArrayOf(0, 1) +
            OraimoTime.encodeMinutePrecision(LocalDateTime.of(2026, 1, 14, 7, 0)) +
            byteArrayOf(0, 5) + dt + byteArrayOf(97)
        val parser = SyncStreamParser(ItemLayout(measureFormats = true))
        parser.currentTypeHint = WatchProtocol.TYPE_OXYGEN
        parser.append(block)
        val sample = parser.drain().first().second.first() as Spo2Sample
        assertEquals(97, sample.percent)
        assertEquals(LocalDateTime.of(2026, 1, 14, 7, 15, 30), sample.at)
    }

    @Test
    fun `new sleep encoding decodes per-minute stages`() {
        val t0 = LocalDateTime.of(2026, 1, 14, 23, 41)
        val block = byteArrayOf(0, 3) +
            OraimoTime.encodeMinutePrecision(t0) +
            byteArrayOf(0, 1) +
            (OraimoTime.encodeMinutePrecision(t0) + byteArrayOf(1)) +
            (OraimoTime.encodeMinutePrecision(t0.plusMinutes(1)) + byteArrayOf(1)) +
            (OraimoTime.encodeMinutePrecision(t0.plusMinutes(2)) + byteArrayOf(0)) // 0 is remapped to awake
        val parser = SyncStreamParser(ItemLayout(sleepNewFormat = true))
        parser.currentTypeHint = WatchProtocol.TYPE_SLEEP
        parser.append(block)
        val samples = parser.drain().first().second.filterIsInstance<SleepSample>()
        assertEquals(3, samples.size)
        assertEquals(SleepStage.DEEP, samples[0].stage)
        assertEquals(0, samples[2].stage)
        assertEquals(0, SleepStage.toAppStage(samples[2].stage)) // awake
        assertEquals(1, SleepStage.toAppStage(SleepStage.LIGHT))
        assertEquals(2, SleepStage.toAppStage(SleepStage.DEEP))
        assertEquals(3, SleepStage.toAppStage(SleepStage.REM))
    }

    @Test
    fun `sync session sends verify ok when byte count matches`() {
        val session = SyncSession(WatchProtocol.TYPE_STEP, ItemLayout(stepItemSize = 6))
        assertEquals(SyncAction.Ignore, session.onPacket(ProtocolPacket(5, 7, ByteArray(0))))
        assertEquals(SyncAction.Ignore, session.onPacket(ProtocolPacket(5, 48, stepBlock)))
        val total = stepBlock.size
        val end = byteArrayOf(
            (total and 0xFF).toByte(),
            ((total shr 8) and 0xFF).toByte(),
            ((total shr 16) and 0xFF).toByte(),
            ((total shr 24) and 0xFF).toByte(),
        )
        val action = session.onPacket(ProtocolPacket(5, 8, end))
        assertEquals(SyncAction.Verify(true), action)
        assertTrue(session.finished)
        assertEquals(1, session.drain().size)
    }

    @Test
    fun `sync session reports mismatch when byte count differs`() {
        val session = SyncSession(WatchProtocol.TYPE_STEP, ItemLayout(stepItemSize = 6))
        session.onPacket(ProtocolPacket(5, 7, ByteArray(0)))
        session.onPacket(ProtocolPacket(5, 48, stepBlock))
        val action = session.onPacket(ProtocolPacket(5, 8, byteArrayOf(0xFF.toByte(), 0, 0, 0)))
        assertEquals(SyncAction.Verify(false), action)
        assertFalse((action as SyncAction.Verify).ok)
    }

    @Test
    fun `future samples are dropped like the vendor does`() {
        val cutoff = LocalDateTime.of(2026, 1, 14, 7, 0)
        val parser = SyncStreamParser(ItemLayout(stepItemSize = 6), futureCutoff = cutoff)
        parser.currentTypeHint = WatchProtocol.TYPE_STEP
        parser.append(stepBlock)
        val samples = parser.drain().first().second
        assertEquals(1, samples.size) // the 07:05 item is in the future relative to the cutoff
    }
}
