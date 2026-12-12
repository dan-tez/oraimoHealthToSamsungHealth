package com.example.oraimohealthtosamsunghealth.sync

import com.example.oraimohealthtosamsunghealth.model.ActivityBucket
import com.example.oraimohealthtosamsunghealth.model.ActivityDay
import com.example.oraimohealthtosamsunghealth.model.HeartRateDay
import com.example.oraimohealthtosamsunghealth.model.HeartRatePoint
import com.example.oraimohealthtosamsunghealth.model.SleepNight
import com.example.oraimohealthtosamsunghealth.model.SleepStageSpan
import com.example.oraimohealthtosamsunghealth.model.Spo2Day
import com.example.oraimohealthtosamsunghealth.model.Spo2Point
import com.example.oraimohealthtosamsunghealth.protocol.HeartRateSample
import com.example.oraimohealthtosamsunghealth.protocol.SleepSample
import com.example.oraimohealthtosamsunghealth.protocol.Spo2Sample
import com.example.oraimohealthtosamsunghealth.protocol.StepSample
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Turns the flat, per-sample output of the wire parser into the day-shaped models the mapper expects.
 *
 * Pure functions: no clock, no zone, no I/O. The day key is the *local* date the sample belongs to,
 * which is how the vendor app buckets too (date string is formatted from the local timestamp,
 * C6082p.java:226).
 */
object SampleAggregator {

    fun activityDays(samples: List<StepSample>, bucketWidthSeconds: Int): List<ActivityDay> =
        samples.groupBy { it.at.toLocalDate() }
            .toSortedMap()
            .map { (date, daySamples) ->
                val start = date.atStartOfDay()
                val buckets = daySamples.map {
                    ActivityBucket(
                        start = it.at,
                        widthSeconds = bucketWidthSeconds,
                        steps = it.steps,
                        kcal = it.caloriesKcal,
                        meters = it.distanceMeters,
                        activeSeconds = it.activeSeconds,
                    )
                }
                ActivityDay(
                    dayStart = start,
                    bucketWidthSeconds = bucketWidthSeconds,
                    buckets = buckets,
                    totalSteps = buckets.sumOf { it.steps },
                    totalKcal = buckets.sumOf { it.kcal },
                    totalMeters = buckets.sumOf { it.meters },
                    totalActiveSeconds = buckets.sumOf { it.activeSeconds },
                )
            }

    fun heartRateDays(samples: List<HeartRateSample>, intervalSeconds: Int): List<HeartRateDay> =
        samples.groupBy { it.at.toLocalDate() }
            .toSortedMap()
            .map { (date, daySamples) ->
                val start = date.atStartOfDay()
                val points = daySamples.sortedBy { it.at }.map { HeartRatePoint(it.at, it.bpm) }
                val latest = points.maxOfOrNull { it.at } ?: start
                HeartRateDay(
                    dayStart = start,
                    samples = points,
                    resting = 0, // only the separate type-254 sync carries resting HR; not requested yet
                    measuredIntervalSeconds = intervalSeconds,
                    latestOffsetMinutes = java.time.Duration.between(start, latest).toMinutes().toInt(),
                )
            }

    fun spo2Days(samples: List<Spo2Sample>, intervalSeconds: Int): List<Spo2Day> =
        samples.groupBy { it.at.toLocalDate() }
            .toSortedMap()
            .map { (date, daySamples) ->
                val start = date.atStartOfDay()
                Spo2Day(
                    dayStart = start,
                    samples = daySamples.sortedBy { it.at }.map { Spo2Point(it.at, it.percent) },
                    measuredIntervalSeconds = intervalSeconds,
                )
            }

    /**
     * Groups per-minute sleep samples into nights and merges them into stage spans.
     * A night belongs to the date of its first sample; the mapper resolves the UTC instant.
     */
    fun sleepNights(
        samples: List<SleepSample>,
        stageOf: (Int) -> Int,
        minuteLength: Int,
    ): List<SleepNight> {
        if (samples.isEmpty()) return emptyList()
        val sorted = samples.sortedBy { it.at }
        val nights = ArrayList<SleepNight>()

        var current = ArrayList<SleepSample>()
        fun flush() {
            if (current.isEmpty()) return
            val first = current.first().at
            val merged = mergeStages(current, stageOf, minuteLength)
            nights.add(
                SleepNight(
                    dayStart = first.toLocalDate().atStartOfDay(),
                    start = first,
                    stages = merged,
                    naps = emptyList(),
                    totalMinutes = merged.sumOf { it.minutes },
                )
            )
            current = ArrayList()
        }

        for (s in sorted) {
            val prev = current.lastOrNull()
            // A gap over 3 h or a new calendar day starts a new sleep session.
            if (prev != null &&
                (java.time.Duration.between(prev.at, s.at).toMinutes() > 180 || prev.at.toLocalDate() != s.at.toLocalDate())
            ) {
                flush()
            }
            current.add(s)
        }
        flush()
        return nights
    }

    private fun mergeStages(
        samples: List<SleepSample>,
        stageOf: (Int) -> Int,
        minuteLength: Int,
    ): List<SleepStageSpan> {
        val out = ArrayList<SleepStageSpan>()
        var runStart: LocalDateTime = samples.first().at
        var runStage = stageOf(samples.first().stage)
        var minutes = 0
        for (s in samples) {
            val stage = stageOf(s.stage)
            if (stage != runStage) {
                if (minutes > 0) out.add(SleepStageSpan(runStart, minutes * minuteLength, runStage))
                runStart = s.at
                runStage = stage
                minutes = 0
            }
            minutes++
        }
        if (minutes > 0) out.add(SleepStageSpan(runStart, minutes * minuteLength, runStage))
        return out
    }

    /** "Batch" day for older firmware that only sends a cumulative today-total block. */
    fun activityDayFromTotal(dayStart: LocalDateTime, steps: Int, kcal: Int, meters: Int): ActivityDay =
        ActivityDay(
            dayStart = dayStart,
            bucketWidthSeconds = 0,
            buckets = emptyList(),
            totalSteps = steps,
            totalKcal = kcal,
            totalMeters = meters,
            totalActiveSeconds = 0,
        )

    fun dayOf(local: LocalDateTime): LocalDate = local.toLocalDate()
}
