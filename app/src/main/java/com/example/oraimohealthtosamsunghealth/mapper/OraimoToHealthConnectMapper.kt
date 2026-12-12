package com.example.oraimohealthtosamsunghealth.mapper

import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length
import androidx.health.connect.client.units.Percentage
import com.example.oraimohealthtosamsunghealth.model.ActivityBucket
import com.example.oraimohealthtosamsunghealth.model.ActivityDay
import com.example.oraimohealthtosamsunghealth.model.HeartRateDay
import com.example.oraimohealthtosamsunghealth.model.SleepNight
import com.example.oraimohealthtosamsunghealth.model.SleepStageSpan
import com.example.oraimohealthtosamsunghealth.model.Spo2Day
import com.example.oraimohealthtosamsunghealth.model.WorkoutRecord
import com.example.oraimohealthtosamsunghealth.protocol.SleepSample
import com.example.oraimohealthtosamsunghealth.protocol.SleepStage
import com.example.oraimohealthtosamsunghealth.protocol.StepSample
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Pure Oraimo -> Health Connect mapping (analysis/05_mapping.md).
 *
 * No Android framework calls and no I/O: every function depends only on its arguments, so the whole
 * mapping table is unit-testable on the JVM.
 */
class OraimoToHealthConnectMapper(
    private val zone: ZoneId,
    deviceMac: String,
    private val deviceModel: String,
) {
    /** "AA:BB:CC:DD:EE:FF" -> "aabbccddeeff". Part of every clientRecordId, so re-flashed MACs collide by design. */
    val deviceKey: String = deviceMac.lowercase().filter { it.isLetterOrDigit() }

    companion object {
        // analysis/05_mapping.md §1.4
        const val MAX_STEPS_PER_5MIN = 3000
        const val MAX_STEPS_PER_HOUR = 20000
        const val MAX_HR_BPM = 300
        const val MIN_RESTING_BPM = 30
        const val MAX_RESTING_BPM = 120
        const val MAX_SPO2 = 100
        const val MIN_SLEEP_MINUTES = 1
        const val MAX_KCAL_PER_HOUR = 2000
        const val MAX_METERS_PER_HOUR = 30_000
        const val FUTURE_SLACK_MINUTES = 15L

        /**
         * Vendor sport type -> Health Connect exercise type.
         * The vendor groups the raw type as (type-1)/4 (C6925e.java:299-301); the exact group
         * meanings are NOT yet proven (analysis/05_mapping.md §2.8) — this mapping is a heuristic
         * and is labelled as such in the app UI.
         */
        fun exerciseTypeFor(sportType: Int): Int = when (sportType) {
            in 1..4 -> ExerciseSessionRecord.EXERCISE_TYPE_WALKING
            in 5..8 -> ExerciseSessionRecord.EXERCISE_TYPE_RUNNING
            in 9..12 -> ExerciseSessionRecord.EXERCISE_TYPE_BIKING
            in 13..16 -> ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL
            else -> ExerciseSessionRecord.EXERCISE_TYPE_OTHER_WORKOUT
        }
    }

    data class Result(val records: List<Record>, val issues: List<String>) {
        inline fun <reified T : Record> of(): List<T> = records.filterIsInstance<T>()
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** Local wall clock -> (instant, offset), offset resolved for THAT instant (never for "now"). */
    fun at(local: LocalDateTime): Pair<Instant, ZoneOffset> {
        val zoned = local.atZone(zone)
        return zoned.toInstant() to zoned.offset
    }

    private fun device() = Device(Device.TYPE_WATCH, "oraimo", deviceModel)

    private fun metadata(clientRecordId: String): Metadata =
        Metadata.autoRecorded(device(), clientRecordId, 1L)

    private fun id(kind: String, anchor: Instant): String =
        "oraimo.$kind.$deviceKey.${anchor.epochSecond}"

    private fun futureCutoff(now: Instant): Instant = now.plusSeconds(FUTURE_SLACK_MINUTES * 60)

    // ---- steps / active calories / distance ------------------------------------------------

    fun mapActivity(day: ActivityDay, now: Instant = Instant.now()): Result {
        val issues = ArrayList<String>()
        val records = ArrayList<Record>()
        val buckets = day.buckets.filter { it.widthSeconds > 0 }

        if (buckets.isNotEmpty()) {
            val sum = buckets.sumOf { it.steps }
            if (day.totalSteps > 0 && kotlin.math.abs(sum - day.totalSteps) > maxOf(5, day.totalSteps / 50)) {
                issues.add("MISMATCH steps: buckets=$sum total=${day.totalSteps} (${day.dayStart})")
            }
        } else if (day.totalSteps > 0) {
            issues.add("UNMAPPED steps: no buckets for ${day.dayStart} (total=${day.totalSteps})")
        }

        val cutoff = futureCutoff(now)
        for (b in buckets) {
            val (start, startOffset) = at(b.start)
            val (end, endOffset) = at(b.start.plusSeconds(b.widthSeconds.toLong()))
            if (start.isAfter(cutoff)) {
                issues.add("SKIP steps bucket in the future: ${b.start}")
                continue
            }
            if (b.steps <= 0) continue

            val hourly = b.widthSeconds >= 3600
            val maxSteps = if (hourly) MAX_STEPS_PER_HOUR else MAX_STEPS_PER_5MIN
            if (b.steps > maxSteps) {
                issues.add("DROP steps ${b.steps} > $maxSteps at ${b.start}")
                continue
            }
            records.add(
                StepsRecord(start, startOffset, end, endOffset, b.steps.toLong(), metadata(id(if (hourly) "stepsHour" else "steps", start)))
            )

            val maxKcal = (MAX_KCAL_PER_HOUR.toLong() * b.widthSeconds / 3600).coerceAtLeast(1).toInt()
            when {
                b.kcal <= 0 -> Unit
                b.kcal > maxKcal -> issues.add("DROP calories ${b.kcal} > $maxKcal at ${b.start}")
                else -> records.add(
                    ActiveCaloriesBurnedRecord(
                        start, startOffset, end, endOffset,
                        Energy.kilocalories(b.kcal.toDouble()), metadata(id("calHour", start)),
                    )
                )
            }

            val maxMeters = (MAX_METERS_PER_HOUR.toLong() * b.widthSeconds / 3600).coerceAtLeast(1).toInt()
            when {
                b.meters <= 0 -> Unit
                b.meters > maxMeters -> issues.add("DROP distance ${b.meters} m > $maxMeters at ${b.start}")
                else -> records.add(
                    DistanceRecord(
                        start, startOffset, end, endOffset,
                        Length.meters(b.meters.toDouble()), metadata(id("distHour", start)),
                    )
                )
            }
        }
        return Result(records, issues)
    }

    fun bucketsFromSamples(
        widthSeconds: Int,
        samples: List<StepSample>,
    ): List<ActivityBucket> = samples.map { s ->
        ActivityBucket(s.at, widthSeconds, s.steps, s.caloriesKcal, s.distanceMeters, s.activeSeconds)
    }

    // ---- heart rate ------------------------------------------------------------------------

    fun mapHeartRate(day: HeartRateDay, now: Instant = Instant.now()): Result {
        val issues = ArrayList<String>()
        val records = ArrayList<Record>()
        val cutoff = futureCutoff(now)

        val samples = ArrayList<HeartRateRecord.Sample>(day.samples.size)
        for (p in day.samples) {
            if (p.bpm <= 0) continue
            if (p.bpm > MAX_HR_BPM) {
                issues.add("DROP hr ${p.bpm} > $MAX_HR_BPM at ${p.at}")
                continue
            }
            val (t, _) = at(p.at)
            if (t.isAfter(cutoff)) {
                issues.add("SKIP hr in the future at ${p.at}")
                continue
            }
            samples.add(HeartRateRecord.Sample(t, p.bpm.toLong()))
        }

        if (samples.isNotEmpty()) {
            val (start, startOffset) = at(day.dayStart)
            val fromLatest = day.dayStart.plusMinutes(day.latestOffsetMinutes.toLong())
            val lastLocal = day.samples.last().at
            val endLocal = if (fromLatest.isAfter(lastLocal)) fromLatest else lastLocal
            val (end, endOffset) = at(endLocal)
            records.add(HeartRateRecord(start, startOffset, end, endOffset, samples, metadata(id("hr", start))))
        }

        when {
            day.resting == 0 -> Unit
            day.resting !in MIN_RESTING_BPM..MAX_RESTING_BPM ->
                issues.add("DROP resting hr ${day.resting} (outside $MIN_RESTING_BPM..$MAX_RESTING_BPM)")
            else -> {
                val atLocal = day.dayStart.plusMinutes(day.latestOffsetMinutes.toLong().coerceAtLeast(0))
                val (t, offset) = at(atLocal)
                val (anchor, _) = at(day.dayStart)
                records.add(
                    RestingHeartRateRecord(t, offset, day.resting.toLong(), metadata(id("resthr", anchor)))
                )
            }
        }
        return Result(records, issues)
    }

    // ---- sleep -----------------------------------------------------------------------------

    fun mapSleep(night: SleepNight): Result {
        val issues = ArrayList<String>()
        val records = ArrayList<Record>()

        val stages = ArrayList<SleepSessionRecord.Stage>(night.stages.size)
        var cursor = night.start
        for (span in night.stages) {
            if (span.minutes <= 0) {
                issues.add("DROP sleep stage ${span.appStage} with ${span.minutes} min")
                continue
            }
            val stageStart = if (span.at.isAfter(cursor)) span.at else cursor
            val stageEnd = stageStart.plusMinutes(span.minutes.toLong())
            val (s, _) = at(stageStart)
            val (e, _) = at(stageEnd)
            if (!e.isAfter(s)) continue
            stages.add(SleepSessionRecord.Stage(s, e, hcStage(span.appStage)))
            cursor = stageEnd
        }

        val stageMinutes = night.stages.sumOf { it.minutes }
        if (night.totalMinutes > 0 && kotlin.math.abs(stageMinutes - night.totalMinutes) > 2) {
            issues.add("MISMATCH sleep: stages=$stageMinutes min total=${night.totalMinutes} min (${night.dayStart})")
        }

        val sessionEndLocal = cursor
        val (start, startOffset) = at(night.start)
        val (end, endOffset) = at(sessionEndLocal)
        val durationMinutes = (end.epochSecond - start.epochSecond) / 60
        if (durationMinutes >= MIN_SLEEP_MINUTES) {
            records.add(
                SleepSessionRecord(
                    start, startOffset, end, endOffset, metadata(id("sleep", start)),
                    title = null, notes = null, stages = stages,
                )
            )
        } else {
            issues.add("DROP sleep session of $durationMinutes min at ${night.start}")
        }

        // Naps fully inside the main session would overlap it in Health Connect -> skipped.
        for (nap in night.naps) {
            val insideMain = !nap.start.isBefore(night.start) && !nap.start.isAfter(sessionEndLocal)
            if (insideMain) {
                issues.add("SKIP nap inside main sleep at ${nap.start}")
                continue
            }
            if (nap.minutes < MIN_SLEEP_MINUTES) continue
            val (ns, no) = at(nap.start)
            val (ne, neo) = at(nap.start.plusMinutes(nap.minutes.toLong()))
            records.add(
                SleepSessionRecord(
                    ns, no, ne, neo, metadata(id("nap", ns)),
                    title = "Nap", notes = null, stages = emptyList(),
                )
            )
        }
        return Result(records, issues)
    }

    private fun hcStage(appStage: Int): Int = when (appStage) {
        0 -> SleepSessionRecord.STAGE_TYPE_AWAKE
        1 -> SleepSessionRecord.STAGE_TYPE_LIGHT
        2 -> SleepSessionRecord.STAGE_TYPE_DEEP
        3 -> SleepSessionRecord.STAGE_TYPE_REM
        else -> SleepSessionRecord.STAGE_TYPE_UNKNOWN
    }

    /**
     * Wire samples (one per minute) -> merged stage spans.
     * SDK stage codes are 1=DEEP, 2=LIGHT, 3=AWAKE, 4=REM and are converted through
     * [SleepStage.toAppStage] (C6925e.java:323-333).
     */
    fun stagesFromSleepSamples(samples: List<SleepSample>, minuteLength: Int = 1): List<SleepStageSpan> {
        if (samples.isEmpty()) return emptyList()
        val out = ArrayList<SleepStageSpan>()
        var runStart = samples.first().at
        var runStage = SleepStage.toAppStage(samples.first().stage)
        var minutes = 0
        for (s in samples) {
            val stage = SleepStage.toAppStage(s.stage)
            if (stage != runStage) {
                out.add(SleepStageSpan(runStart, minutes * minuteLength, runStage))
                runStart = s.at
                runStage = stage
                minutes = 0
            }
            minutes++
        }
        out.add(SleepStageSpan(runStart, minutes * minuteLength, runStage))
        return out
    }

    // ---- SpO2 ------------------------------------------------------------------------------

    fun mapSpo2(day: Spo2Day, now: Instant = Instant.now()): Result {
        val issues = ArrayList<String>()
        val records = ArrayList<Record>()
        val cutoff = futureCutoff(now)
        for (p in day.samples) {
            if (p.percent <= 0) continue
            if (p.percent > MAX_SPO2) {
                issues.add("DROP spo2 ${p.percent} > $MAX_SPO2 at ${p.at}")
                continue
            }
            val (t, offset) = at(p.at)
            if (t.isAfter(cutoff)) {
                issues.add("SKIP spo2 in the future at ${p.at}")
                continue
            }
            records.add(
                OxygenSaturationRecord(t, offset, Percentage(p.percent / 100.0), metadata(id("spo2", t)))
            )
        }
        return Result(records, issues)
    }

    // ---- workouts --------------------------------------------------------------------------

    fun mapWorkout(workout: WorkoutRecord, now: Instant = Instant.now()): Result {
        val issues = ArrayList<String>()
        val records = ArrayList<Record>()
        val (start, startOffset) = at(workout.start)
        val (end, endOffset) = at(workout.end)
        if (!end.isAfter(start)) {
            return Result(emptyList(), listOf("DROP workout with end<=start at ${workout.start}"))
        }
        if (end.isAfter(futureCutoff(now))) {
            return Result(emptyList(), listOf("SKIP workout in the future at ${workout.start}"))
        }
        records.add(
            ExerciseSessionRecord(
                start, startOffset, end, endOffset, metadata(id("ex", start)),
                exerciseTypeFor(workout.sportType),
            )
        )
        val samples = workout.heartRate
            .filter { it.bpm in 1..MAX_HR_BPM }
            .map { val (t, _) = at(it.at); HeartRateRecord.Sample(t, it.bpm.toLong()) }
        if (samples.isNotEmpty()) {
            records.add(HeartRateRecord(start, startOffset, end, endOffset, samples, metadata(id("exhr", start))))
        }
        if (workout.kcal > 0) {
            records.add(
                ActiveCaloriesBurnedRecord(
                    start, startOffset, end, endOffset,
                    Energy.kilocalories(workout.kcal.toDouble()), metadata(id("excal", start)),
                )
            )
        }
        if (workout.meters > 0) {
            records.add(
                DistanceRecord(
                    start, startOffset, end, endOffset,
                    Length.meters(workout.meters.toDouble()), metadata(id("exdist", start)),
                )
            )
        }
        return Result(records, issues)
    }
}
