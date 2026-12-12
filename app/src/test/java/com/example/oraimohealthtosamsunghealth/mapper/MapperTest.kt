package com.example.oraimohealthtosamsunghealth.mapper

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import com.example.oraimohealthtosamsunghealth.model.ActivityBucket
import com.example.oraimohealthtosamsunghealth.model.ActivityDay
import com.example.oraimohealthtosamsunghealth.model.HeartRateDay
import com.example.oraimohealthtosamsunghealth.model.HeartRatePoint
import com.example.oraimohealthtosamsunghealth.model.SleepNight
import com.example.oraimohealthtosamsunghealth.model.SleepStageSpan
import com.example.oraimohealthtosamsunghealth.model.Spo2Day
import com.example.oraimohealthtosamsunghealth.model.Spo2Point
import com.example.oraimohealthtosamsunghealth.model.WorkoutRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Mapping-table tests (analysis/05_mapping.md). Pure JVM: Health Connect record classes are plain
 * Kotlin data classes, so they can be constructed and inspected without an emulator.
 */
class MapperTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val mapper = OraimoToHealthConnectMapper(zone, "AA:BB:CC:DD:EE:FF", "Watch 6R (OSW-823)")
    private val now: Instant = Instant.parse("2026-01-15T12:00:00Z")

    private fun bucket(start: LocalDateTime, steps: Int, kcal: Int = 0, meters: Int = 0) =
        ActivityBucket(start, 3600, steps, kcal, meters, 0)

    @Test
    fun `device key is normalised`() {
        assertEquals("aabbccddeeff", mapper.deviceKey)
        val other = OraimoToHealthConnectMapper(zone, "aa:bb:cc:dd:ee:ff", "Watch 6R")
        assertEquals(mapper.deviceKey, other.deviceKey)
    }

    @Test
    fun `steps become one record per non-empty hour bucket with deterministic ids`() {
        val day = ActivityDay(
            dayStart = LocalDateTime.of(2026, 1, 14, 0, 0),
            bucketWidthSeconds = 3600,
            buckets = listOf(
                bucket(LocalDateTime.of(2026, 1, 14, 7, 0), steps = 0),
                bucket(LocalDateTime.of(2026, 1, 14, 8, 0), steps = 300, kcal = 14, meters = 230),
                bucket(LocalDateTime.of(2026, 1, 14, 9, 0), steps = 120),
            ),
            totalSteps = 420, totalKcal = 14, totalMeters = 230, totalActiveSeconds = 600,
        )
        val result = mapper.mapActivity(day, now)

        val steps = result.of<StepsRecord>()
        assertEquals(2, steps.size) // the empty 07:00 bucket is skipped
        assertEquals(300L, steps[0].count)
        assertEquals(120L, steps[1].count)
        assertEquals("oraimo.stepsHour.aabbccddeeff." + Instant.parse("2026-01-14T07:00:00Z").epochSecond,
            steps[0].metadata.clientRecordId)
        assertEquals(ZoneOffset.ofHours(1), steps[0].startZoneOffset)
        // 08:00 local +01:00 -> 07:00Z, one hour long
        assertEquals(Instant.parse("2026-01-14T08:00:00Z"), steps[0].endTime)

        val kcal = result.of<ActiveCaloriesBurnedRecord>()
        assertEquals(1, kcal.size)
        assertEquals(14.0, kcal[0].energy.inKilocalories, 1e-9)

        val meters = result.of<DistanceRecord>()
        assertEquals(1, meters.size)
        assertEquals(230.0, meters[0].distance.inMeters, 1e-9)
    }

    @Test
    fun `dst boundary uses the offset of each record, not of today`() {
        // 2026-03-29: Europe/Berlin switches from +01:00 to +02:00 at 02:00 local.
        val day = ActivityDay(
            dayStart = LocalDateTime.of(2026, 3, 29, 0, 0),
            bucketWidthSeconds = 3600,
            buckets = listOf(
                bucket(LocalDateTime.of(2026, 3, 29, 1, 0), steps = 100),
                bucket(LocalDateTime.of(2026, 3, 29, 4, 0), steps = 200),
            ),
            totalSteps = 300, totalKcal = 0, totalMeters = 0, totalActiveSeconds = 0,
        )
        val steps = mapper.mapActivity(day, Instant.parse("2026-03-30T12:00:00Z")).of<StepsRecord>()
        assertEquals(ZoneOffset.ofHours(1), steps[0].startZoneOffset)
        assertEquals(ZoneOffset.ofHours(2), steps[1].startZoneOffset)
    }

    @Test
    fun `absurd step values are dropped, mismatch is reported`() {
        val day = ActivityDay(
            dayStart = LocalDateTime.of(2026, 1, 14, 0, 0),
            bucketWidthSeconds = 300,
            buckets = listOf(
                ActivityBucket(LocalDateTime.of(2026, 1, 14, 8, 0), 300, 50_000, 0, 0, 0),
                ActivityBucket(LocalDateTime.of(2026, 1, 14, 8, 5), 300, 120, 0, 0, 0),
            ),
            totalSteps = 500, totalKcal = 0, totalMeters = 0, totalActiveSeconds = 0,
        )
        val result = mapper.mapActivity(day, now)
        assertEquals(1, result.of<StepsRecord>().size)
        assertTrue(result.issues.any { it.startsWith("DROP steps") })
        assertTrue(result.issues.any { it.startsWith("MISMATCH steps") })
    }

    @Test
    fun `heart rate drops zeros and implausible values and sets the window`() {
        val day = HeartRateDay(
            dayStart = LocalDateTime.of(2026, 1, 14, 0, 0),
            samples = listOf(
                HeartRatePoint(LocalDateTime.of(2026, 1, 14, 8, 0), 71),
                HeartRatePoint(LocalDateTime.of(2026, 1, 14, 8, 5), 0),
                HeartRatePoint(LocalDateTime.of(2026, 1, 14, 8, 10), 400),
                HeartRatePoint(LocalDateTime.of(2026, 1, 14, 8, 15), 88),
            ),
            resting = 58,
            measuredIntervalSeconds = 300,
            latestOffsetMinutes = 8 * 60 + 20,
        )
        val result = mapper.mapHeartRate(day, now)
        val hr = result.of<HeartRateRecord>()
        assertEquals(1, hr.size)
        assertEquals(2, hr[0].samples.size)
        assertEquals(71L, hr[0].samples[0].beatsPerMinute)
        assertEquals(88L, hr[0].samples[1].beatsPerMinute)
        // end = max(latestOffset, last sample) = 08:20 local
        assertEquals(Instant.parse("2026-01-14T07:20:00Z"), hr[0].endTime)
        assertEquals(1, result.of<RestingHeartRateRecord>().size)
        assertEquals(58L, result.of<RestingHeartRateRecord>()[0].beatsPerMinute)
    }

    @Test
    fun `sleep stages map to health connect stage types`() {
        val start = LocalDateTime.of(2026, 1, 14, 23, 41)
        val night = SleepNight(
            dayStart = LocalDateTime.of(2026, 1, 14, 0, 0),
            start = start,
            stages = listOf(
                SleepStageSpan(start, 20, 0),                    // awake
                SleepStageSpan(start.plusMinutes(20), 60, 1),    // light
                SleepStageSpan(start.plusMinutes(80), 30, 2),    // deep
                SleepStageSpan(start.plusMinutes(110), 40, 3),   // rem
            ),
            naps = emptyList(),
            totalMinutes = 150,
        )
        val session = mapper.mapSleep(night).of<SleepSessionRecord>().single()
        assertEquals(4, session.stages.size)
        assertEquals(SleepSessionRecord.STAGE_TYPE_AWAKE, session.stages[0].stage)
        assertEquals(SleepSessionRecord.STAGE_TYPE_LIGHT, session.stages[1].stage)
        assertEquals(SleepSessionRecord.STAGE_TYPE_DEEP, session.stages[2].stage)
        assertEquals(SleepSessionRecord.STAGE_TYPE_REM, session.stages[3].stage)
        assertEquals(Instant.parse("2026-01-14T22:41:00Z"), session.startTime)
        assertEquals(Instant.parse("2026-01-15T01:11:00Z"), session.endTime)
        assertEquals("oraimo.sleep.aabbccddeeff." + session.startTime.epochSecond,
            session.metadata.clientRecordId)
    }

    @Test
    fun `nap inside the main session is skipped, separate nap is written`() {
        val start = LocalDateTime.of(2026, 1, 14, 23, 0)
        val night = SleepNight(
            dayStart = LocalDateTime.of(2026, 1, 14, 0, 0),
            start = start,
            stages = listOf(SleepStageSpan(start, 480, 1)),
            naps = listOf(
                com.example.oraimohealthtosamsunghealth.model.Nap(start.plusHours(2), 30),
                com.example.oraimohealthtosamsunghealth.model.Nap(start.plusHours(14), 25),
            ),
            totalMinutes = 480,
        )
        val result = mapper.mapSleep(night)
        assertEquals(2, result.of<SleepSessionRecord>().size) // main + the nap after it
        assertTrue(result.issues.any { it.startsWith("SKIP nap inside main") })
    }

    @Test
    fun `spo2 percent becomes a fraction and out of range values are dropped`() {
        val day = Spo2Day(
            dayStart = LocalDateTime.of(2026, 1, 14, 0, 0),
            samples = listOf(
                Spo2Point(LocalDateTime.of(2026, 1, 14, 8, 0), 97),
                Spo2Point(LocalDateTime.of(2026, 1, 14, 8, 5), 120),
                Spo2Point(LocalDateTime.of(2026, 1, 14, 8, 10), 0),
            ),
            measuredIntervalSeconds = 300,
        )
        val result = mapper.mapSpo2(day, now)
        val records = result.of<OxygenSaturationRecord>()
        assertEquals(1, records.size)
        assertEquals(0.97, records[0].percentage.value, 1e-9)
        assertTrue(result.issues.any { it.startsWith("DROP spo2 120") })
    }

    @Test
    fun `workout becomes a session with type calories and distance`() {
        val start = LocalDateTime.of(2026, 1, 14, 17, 0)
        val workout = WorkoutRecord(
            start = start,
            end = start.plusMinutes(30),
            sportType = 5,
            kcal = 220,
            meters = 3200,
            heartRate = listOf(HeartRatePoint(start.plusMinutes(5), 120)),
        )
        val result = mapper.mapWorkout(workout, now)
        val session = result.of<ExerciseSessionRecord>().single()
        assertEquals(ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, session.exerciseType)
        assertEquals(1, result.of<HeartRateRecord>().size)
        assertEquals(1, result.of<ActiveCaloriesBurnedRecord>().size)
        assertEquals(1, result.of<DistanceRecord>().size)
    }

    @Test
    fun `workout with end before start is dropped`() {
        val start = LocalDateTime.of(2026, 1, 14, 17, 0)
        val result = mapper.mapWorkout(
            WorkoutRecord(start, start, 5, 10, 100, emptyList()), now,
        )
        assertTrue(result.records.isEmpty())
        assertNotNull(result.issues.firstOrNull())
    }

    @Test
    fun `future records are skipped`() {
        val future = ActivityDay(
            dayStart = LocalDateTime.of(2026, 1, 16, 0, 0),
            bucketWidthSeconds = 3600,
            buckets = listOf(bucket(LocalDateTime.of(2026, 1, 16, 8, 0), steps = 100)),
            totalSteps = 100, totalKcal = 0, totalMeters = 0, totalActiveSeconds = 0,
        )
        val result = mapper.mapActivity(future, now)
        assertTrue(result.records.isEmpty())
        assertTrue(result.issues.any { it.startsWith("SKIP steps bucket in the future") })
    }
}
