package com.example.oraimohealthtosamsunghealth.model

import java.time.LocalDateTime

/**
 * Transport-neutral mirrors of the tables the Oraimo app stores in its greenDAO database
 * (com/transsion/data/model/table — the Daily* and Sport* entities). Units are the ones proven in
 * analysis/03_data_model.md — they are NOT converted here, only in the mapper.
 *
 * Timestamps are [LocalDateTime] on purpose: the wire format has no timezone
 * (analysis/02_ble_protocol.md §7), so the zone is applied once, in the mapper.
 */
data class ActivityBucket(
    val start: LocalDateTime,
    val widthSeconds: Int,
    val steps: Int,
    val kcal: Int,
    val meters: Int,
    val activeSeconds: Int,
)

data class ActivityDay(
    /** Local midnight of the day the buckets belong to. */
    val dayStart: LocalDateTime,
    val bucketWidthSeconds: Int,
    val buckets: List<ActivityBucket>,
    val totalSteps: Int,
    val totalKcal: Int,
    val totalMeters: Int,
    val totalActiveSeconds: Int,
)

data class HeartRatePoint(val at: LocalDateTime, val bpm: Int)

data class HeartRateDay(
    val dayStart: LocalDateTime,
    val samples: List<HeartRatePoint>,
    /** Watch-reported resting HR; 0 = unknown. */
    val resting: Int,
    val measuredIntervalSeconds: Int,
    /** Minutes from dayStart of the last reading ("latestTimeOffset"). */
    val latestOffsetMinutes: Int,
)

/** App stage codes: 0=AWAKE, 1=LIGHT, 2=DEEP, 3=REM (DailySleep.STATE_*, DailySleep.java:12-15). */
data class SleepStageSpan(val at: LocalDateTime, val minutes: Int, val appStage: Int)

data class Nap(val start: LocalDateTime, val minutes: Int)

data class SleepNight(
    val dayStart: LocalDateTime,
    val start: LocalDateTime,
    val stages: List<SleepStageSpan>,
    val naps: List<Nap>,
    /** Minutes; used only as a checksum against the stage list. */
    val totalMinutes: Int,
)

data class Spo2Point(val at: LocalDateTime, val percent: Int)

data class Spo2Day(
    val dayStart: LocalDateTime,
    val samples: List<Spo2Point>,
    val measuredIntervalSeconds: Int,
)

data class WorkoutRecord(
    val start: LocalDateTime,
    val end: LocalDateTime,
    /** Vendor sport type (SportData.sportType). Mapped to a Health Connect type with a heuristic. */
    val sportType: Int,
    val kcal: Int,
    val meters: Int,
    val heartRate: List<HeartRatePoint>,
)
