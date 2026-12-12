package com.example.oraimohealthtosamsunghealth.sync

import android.content.Context
import com.example.oraimohealthtosamsunghealth.ble.FitCloudBle
import com.example.oraimohealthtosamsunghealth.data.SettingsStore
import com.example.oraimohealthtosamsunghealth.hc.HcType
import com.example.oraimohealthtosamsunghealth.hc.HealthConnectWriter
import com.example.oraimohealthtosamsunghealth.mapper.OraimoToHealthConnectMapper
import com.example.oraimohealthtosamsunghealth.protocol.HeartRateSample
import com.example.oraimohealthtosamsunghealth.protocol.ItemLayout
import com.example.oraimohealthtosamsunghealth.protocol.SleepSample
import com.example.oraimohealthtosamsunghealth.protocol.SleepStage
import com.example.oraimohealthtosamsunghealth.protocol.Spo2Sample
import com.example.oraimohealthtosamsunghealth.protocol.StepSample
import com.example.oraimohealthtosamsunghealth.protocol.WatchProtocol
import java.time.Instant
import java.time.ZoneId

/**
 * Orchestrates one sync: BLE -> parser -> aggregator -> mapper -> Health Connect.
 *
 * The engine itself is Android-bound (BLE + HC client); everything it uses for arithmetic is pure
 * and unit-tested separately.
 */
class SyncEngine(
    private val context: Context,
    private val settings: SettingsStore,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val writerFactory: suspend () -> HealthConnectWriter?,
    private val log: (String) -> Unit = {},
) {
    suspend fun run(types: Set<HcType> = settings.enabledTypes): SyncReport {
        val mac = settings.watchMac
        if (mac.isBlank()) {
            return SyncReport(false, false, 0, emptyMap(), fatalError = "No watch selected yet (setup step 5).")
        }
        val ble = FitCloudBle(
            context = context,
            mac = mac,
            userId = settings.watchUserId,
            layout = ItemLayout(),
            onLog = log,
        )
        val mapper = OraimoToHealthConnectMapper(zone, mac, deviceModel = "Watch 6R (OSW-823)")
        val perType = LinkedHashMap<String, SyncReport.TypeReport>()
        var drift = 0

        try {
            if (!ble.connect()) {
                return SyncReport(settings.dryRun, false, 0, emptyMap(), fatalError = "Could not connect. Is the oraimo Health app holding the connection? (setup step 4)")
            }
            drift = ble.syncTime()
            settings.clockDriftSeconds = drift

            val allRecords = ArrayList<androidx.health.connect.client.records.Record>()
            val now = Instant.now()

            fun add(type: HcType, label: String, blocks: Int, samples: Int, result: OraimoToHealthConnectMapper.Result) {
                perType[label] = SyncReport.TypeReport(blocks, samples, result.records.size, result.issues)
                allRecords.addAll(result.records)
            }

            for (type in WatchProtocol.HEALTH_SYNC_TYPES) {
                when (type) {
                    WatchProtocol.TYPE_STEP -> {
                        if (HcType.STEPS !in types && HcType.CALORIES !in types && HcType.DISTANCE !in types) continue
                        val (blocks, samples) = ble.syncType(type)
                        val steps = samples.filterIsInstance<StepSample>()
                        val width = blocks.firstOrNull()?.intervalSeconds ?: 300
                        val dayResults = SampleAggregator.activityDays(steps, width)
                        val merged = mergeResults(dayResults.map { mapper.mapActivity(it, now) })
                        add(HcType.STEPS, "Steps/calories/distance", blocks.size, samples.size, merged)
                    }

                    WatchProtocol.TYPE_HEART_RATE -> {
                        if (HcType.HEART_RATE !in types && HcType.RESTING_HR !in types) continue
                        val (blocks, samples) = ble.syncType(type)
                        val hr = samples.filterIsInstance<HeartRateSample>()
                        val interval = blocks.firstOrNull()?.intervalSeconds ?: 300
                        val merged = mergeResults(
                            SampleAggregator.heartRateDays(hr, interval).map { mapper.mapHeartRate(it, now) }
                        )
                        add(HcType.HEART_RATE, "Heart rate", blocks.size, samples.size, merged)
                    }

                    WatchProtocol.TYPE_OXYGEN -> {
                        if (HcType.SPO2 !in types) continue
                        val (blocks, samples) = ble.syncType(type)
                        val spo2 = samples.filterIsInstance<Spo2Sample>()
                        val interval = blocks.firstOrNull()?.intervalSeconds ?: 300
                        val merged = mergeResults(
                            SampleAggregator.spo2Days(spo2, interval).map { mapper.mapSpo2(it, now) }
                        )
                        add(HcType.SPO2, "SpO2", blocks.size, samples.size, merged)
                    }

                    WatchProtocol.TYPE_SLEEP -> {
                        if (HcType.SLEEP !in types) continue
                        val (blocks, samples) = ble.syncType(type)
                        val sleep = samples.filterIsInstance<SleepSample>()
                        val nights = SampleAggregator.sleepNights(sleep, SleepStage::toAppStage, minuteLength = 1)
                        val merged = mergeResults(nights.map { mapper.mapSleep(it) })
                        add(HcType.SLEEP, "Sleep", blocks.size, samples.size, merged)
                    }
                }
            }

            if (settings.dryRun) {
                return SyncReport(true, true, drift, perType)
            }
            val writer = writerFactory()
                ?: return SyncReport(false, true, drift, perType, fatalError = "Health Connect is not available (setup step 1).")
            val outcome = writer.write(allRecords)
            settings.lastSyncEpochMs = System.currentTimeMillis()
            return SyncReport(
                dryRun = false,
                connected = true,
                clockDriftSeconds = drift,
                perType = perType,
                written = outcome.written,
                failed = outcome.failed,
                writeErrors = outcome.errors,
            )
        } catch (t: Throwable) {
            log("sync failed: ${t.message}")
            return SyncReport(settings.dryRun, ble.isConnected, drift, perType, fatalError = t.message ?: t::class.simpleName)
        } finally {
            ble.close()
        }
    }

    /** Connect, answer the clock request, report the measured drift. Writes nothing. */
    suspend fun testConnection(): SyncReport {
        val mac = settings.watchMac
        if (mac.isBlank()) return SyncReport(true, false, 0, emptyMap(), fatalError = "No watch selected yet.")
        val ble = FitCloudBle(context, mac, settings.watchUserId, onLog = log)
        return try {
            if (!ble.connect()) {
                SyncReport(true, false, 0, emptyMap(), fatalError = "Not connected. Force-stop oraimo Health and retry.")
            } else {
                val drift = ble.syncTime()
                settings.clockDriftSeconds = drift
                SyncReport(true, true, drift, emptyMap())
            }
        } finally {
            ble.close()
        }
    }

    private fun mergeResults(results: List<OraimoToHealthConnectMapper.Result>) =
        OraimoToHealthConnectMapper.Result(
            records = results.flatMap { it.records },
            issues = results.flatMap { it.issues },
        )
}
