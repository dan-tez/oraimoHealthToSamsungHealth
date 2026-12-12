package com.example.oraimohealthtosamsunghealth.sync

/**
 * The sync result shown to the user (dry run and real write use the same object, so the numbers are
 * comparable before/after).
 */
data class SyncReport(
    val dryRun: Boolean,
    val connected: Boolean,
    val clockDriftSeconds: Int,
    val perType: Map<String, TypeReport>,
    val written: Int = 0,
    val failed: Int = 0,
    val writeErrors: List<String> = emptyList(),
    val fatalError: String? = null,
) {
    data class TypeReport(
        val blocks: Int,
        val samples: Int,
        val records: Int,
        val issues: List<String>,
    )

    fun toText(): String = buildString {
        appendLine(if (dryRun) "DRY RUN — nothing was written" else "SYNC COMPLETE")
        appendLine(if (connected) "Watch connected" else "Watch NOT connected")
        appendLine("Clock drift measured: ${clockDriftSeconds}s")
        appendLine()
        if (perType.isEmpty()) appendLine("No data received.")
        for ((type, r) in perType) {
            appendLine("$type: ${r.blocks} block(s), ${r.samples} sample(s) -> ${r.records} record(s)")
            r.issues.take(8).forEach { appendLine("    · $it") }
            if (r.issues.size > 8) appendLine("    · … ${r.issues.size - 8} more")
        }
        if (!dryRun) {
            appendLine()
            appendLine("Written: $written record(s), failed: $failed")
            writeErrors.take(5).forEach { appendLine("  · $it") }
        }
        fatalError?.let {
            appendLine()
            appendLine("ERROR: $it")
        }
    }.trimEnd()
}
