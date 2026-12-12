package com.example.oraimohealthtosamsunghealth.hc

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import java.time.Instant

/** Which Health Connect record types this app writes, and why (shown in the UI). */
enum class HcType(
    val permission: String,
    val label: String,
    val oraimeSource: String,
) {
    STEPS(
        HealthPermission.getWritePermission(StepsRecord::class),
        "Steps",
        "DAILY_ACTIVE_DATA.hourStepList / originalItems (5-min buckets)",
    ),
    CALORIES(
        HealthPermission.getWritePermission(ActiveCaloriesBurnedRecord::class),
        "Active calories",
        "DAILY_ACTIVE_DATA.hourCalorieList (kcal)",
    ),
    DISTANCE(
        HealthPermission.getWritePermission(DistanceRecord::class),
        "Distance",
        "DAILY_ACTIVE_DATA.hourDistanceList (metres)",
    ),
    HEART_RATE(
        HealthPermission.getWritePermission(HeartRateRecord::class),
        "Heart rate",
        "DAILY_HEART_RATE.items (bpm per measuredInterval)",
    ),
    RESTING_HR(
        HealthPermission.getWritePermission(RestingHeartRateRecord::class),
        "Resting heart rate",
        "DAILY_HEART_RATE.resting (bpm)",
    ),
    SLEEP(
        HealthPermission.getWritePermission(SleepSessionRecord::class),
        "Sleep sessions + stages",
        "DAILY_SLEEP.items {stage, minutes}",
    ),
    SPO2(
        HealthPermission.getWritePermission(OxygenSaturationRecord::class),
        "Oxygen saturation",
        "DAILY_BLOOD_OXYGEN.items (%SpO2)",
    ),
    EXERCISE(
        HealthPermission.getWritePermission(ExerciseSessionRecord::class),
        "Workouts",
        "SPORT_DATA / SPORT_ITEM (seconds, metres, kcal)",
    );

    companion object {
        /** Everything except workouts, which need a capture (analysis/05_mapping.md §2.8). */
        val DEFAULT_ENABLED: Set<HcType> = setOf(STEPS, CALORIES, DISTANCE, HEART_RATE, RESTING_HR, SLEEP, SPO2)
        val ALL_PERMISSIONS: Set<String> = entries.map { it.permission }.toSet()
    }
}

enum class Availability { INSTALLED, UPDATE_REQUIRED, NOT_SUPPORTED }

object HealthConnectGate {

    fun availability(context: Context): Availability {
        val status = HealthConnectClient.getSdkStatus(context)
        return when (status) {
            HealthConnectClient.SDK_AVAILABLE -> Availability.INSTALLED
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Availability.UPDATE_REQUIRED
            else -> Availability.NOT_SUPPORTED
        }
    }
}

/**
 * Thin, defensive wrapper around the Health Connect client.
 *
 * Behaviour that matters (analysis/05_mapping.md §1.5):
 *  - at most [BATCH] records per insert call
 *  - record types are written independently: one failing type never aborts the others
 *  - a record that fails validation is reported, not thrown away silently
 */
class HealthConnectWriter(
    private val client: HealthConnectClient,
) {
    companion object {
        const val BATCH = 500
    }

    data class BatchOutcome(
        val written: Int,
        val failed: Int,
        val errors: List<String>,
    )

    /** Returns the subset of [records] that Health Connect accepted, and the errors. */
    suspend fun write(records: List<Record>): BatchOutcome {
        var written = 0
        var failed = 0
        val errors = ArrayList<String>()
        for (batch in records.chunked(BATCH)) {
            try {
                client.insertRecords(batch)
                written += batch.size
            } catch (t: Throwable) {
                // Retry record-by-record so one bad apple does not lose the batch.
                for (r in batch) {
                    try {
                        client.insertRecords(listOf(r))
                        written++
                    } catch (inner: Throwable) {
                        failed++
                        if (errors.size < 20) {
                            errors.add("${r::class.simpleName}: ${inner.message ?: inner::class.simpleName}")
                        }
                    }
                }
            }
        }
        return BatchOutcome(written, failed, errors)
    }

    suspend fun grantedPermissions(): Set<String> =
        client.permissionController.getGrantedPermissions()
}

/** Keeps the timezone question in one place for the whole app. */
object ZoneClock {
    fun todayAt(instant: Instant): Instant = instant
}
