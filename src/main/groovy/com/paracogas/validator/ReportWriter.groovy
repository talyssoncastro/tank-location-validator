package com.paracogas.validator

import groovy.util.logging.Slf4j

@Slf4j
class ReportWriter {

    /**
     * Writes validation results to a CSV file.
     * Two files are generated:
     *   1. Full results CSV (all records)
     *   2. Mismatches-only CSV (just the ones needing reprocessing)
     */
    static void writeCsvReport(ValidationSummary summary, String outputPath) {
        def outputFile = new File(outputPath)
        outputFile.parentFile?.mkdirs()

        // ── Full results CSV ─────────────────────────────────────────────
        outputFile.withWriter('UTF-8') { writer ->
            writer.writeLine('compositeId,division,reason,distanceMethod,sfLatitude,sfLongitude,addsLatitude,addsLongitude,distanceMeters,sfAddress,addsAddress')

            summary.allResults.each { vr ->
                writer.writeLine([
                    csvEscape(vr.compositeId),
                    csvEscape(vr.division),
                    vr.reason,
                    vr.distanceMethod ?: '',
                    vr.sfLatitude ?: '',
                    vr.sfLongitude ?: '',
                    vr.addsLatitude ?: '',
                    vr.addsLongitude ?: '',
                    vr.distanceMeters != null ? String.format('%.2f', vr.distanceMeters) : '',
                    csvEscape(vr.sfAddress ?: ''),
                    csvEscape(vr.addsAddress ?: '')
                ].join(','))
            }
        }
        log.info("Full results written to: ${outputFile.absolutePath}")

        // ── Mismatches-only CSV ──────────────────────────────────────────
        def mismatchFile = new File(outputPath.replace('.csv', '-mismatches.csv'))
        mismatchFile.withWriter('UTF-8') { writer ->
            writer.writeLine('compositeId,division,reason,distanceMethod,sfLatitude,sfLongitude,addsLatitude,addsLongitude,distanceMeters,sfAddress,addsAddress')

            summary.allResults.findAll { it.isMismatch() }.each { vr ->
                writer.writeLine([
                    csvEscape(vr.compositeId),
                    csvEscape(vr.division),
                    vr.reason,
                    vr.distanceMethod ?: '',
                    vr.sfLatitude ?: '',
                    vr.sfLongitude ?: '',
                    vr.addsLatitude ?: '',
                    vr.addsLongitude ?: '',
                    vr.distanceMeters != null ? String.format('%.2f', vr.distanceMeters) : '',
                    csvEscape(vr.sfAddress ?: ''),
                    csvEscape(vr.addsAddress ?: '')
                ].join(','))
            }
        }
        log.info("Mismatches written to: ${mismatchFile.absolutePath}")

        // ── Composite IDs only (for reprocessing) ────────────────────────
        def idsFile = new File(outputPath.replace('.csv', '-reprocess-ids.txt'))
        idsFile.withWriter('UTF-8') { writer ->
            summary.mismatchedCompositeIds.each { id ->
                writer.writeLine(id)
            }
        }
        log.info("Reprocess IDs written to: ${idsFile.absolutePath} (${summary.mismatchedCompositeIds.size()} IDs)")
    }

    /**
     * Prints a summary report to the console.
     */
    static void printSummary(ValidationSummary summary) {
        def duration = String.format('%.1f', summary.durationMs / 1000.0)

        println """
╔════════════════════════════════════════════════════════════════════╗
║              TANK LOCATION VALIDATION REPORT                      ║
╠════════════════════════════════════════════════════════════════════╣
║  Duration:                  ${pad(duration + 's', 37)}║
║  Divisions processed:       ${pad(summary.divisionsProcessed, 37)}║
║                                                                    ║
║  SF records retrieved:      ${pad(summary.totalSfRecords, 37)}║
║  ADDS records retrieved:    ${pad(summary.totalAddsRecords, 37)}║
║  Records compared:          ${pad(summary.totalCompared, 37)}║
║                                                                    ║
║  ✓ Within threshold:        ${pad(summary.withinThreshold, 37)}║
║  ✗ Distance exceeded:       ${pad(summary.distanceExceeded, 37)}║
║  ⚠ No ADDS record:          ${pad(summary.noAddsRecord, 37)}║
║  ⚠ SF missing coordinates:  ${pad(summary.sfMissingCoords, 37)}║
║  ⚠ ADDS missing coordinates:${pad(summary.addsMissingCoords, 37)}║
║                                                                    ║
║  TOTAL MISMATCHES:          ${pad(summary.totalMismatches, 37)}║
║  IDs to reprocess:          ${pad(summary.mismatchedCompositeIds.size(), 37)}║
╚════════════════════════════════════════════════════════════════════╝"""

        if (summary.divisionSummaries) {
            println "\n── Per-Division Breakdown ──"
            println String.format("  %-12s %8s %8s %8s %8s", 'Division', 'SF Recs', 'ADDS', 'Compared', 'Mismatch')
            println "  ${'─' * 48}"
            summary.divisionSummaries.each { ds ->
                if (ds.error) {
                    println String.format("  %-12s ERROR: %s", ds.division, ds.error)
                } else {
                    println String.format("  %-12s %8d %8d %8d %8d",
                        ds.division, ds.sfRecords, ds.addsRecords, ds.compared, ds.mismatches)
                }
            }
        }

        if (summary.mismatchedCompositeIds) {
            def previewCount = Math.min(20, summary.mismatchedCompositeIds.size())
            println "\n── Mismatched Composite IDs (first ${previewCount}) ──"
            summary.mismatchedCompositeIds.take(20).each { id ->
                println "  → ${id}"
            }
            if (summary.mismatchedCompositeIds.size() > 20) {
                println "  ... and ${summary.mismatchedCompositeIds.size() - 20} more"
            }
        }
    }

    private static String csvEscape(Object value) {
        def str = value?.toString() ?: ''
        if (str.contains(',') || str.contains('"') || str.contains('\n')) {
            return '"' + str.replace('"', '""') + '"'
        }
        return str
    }

    private static String pad(Object value, int width) {
        return value.toString().padRight(width)
    }
}
