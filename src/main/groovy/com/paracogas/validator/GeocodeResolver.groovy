package com.paracogas.validator

import groovy.json.JsonSlurper
import groovy.util.logging.Slf4j

import java.net.URLEncoder

/**
 * GeocodeResolver
 *
 * Reads the validation-results-mismatches.csv, takes every DISTANCE_EXCEEDED record,
 * geocodes both the SF and ADDS addresses via an external Go application, and determines
 * which system (Salesforce or ADDS) has the more accurate lat/long.
 *
 * The Go app handles Nominatim + HERE fallback internally. We call it as:
 *   ./geocoder "<address>" "<compositeId>" "<divisionId>"
 *
 * Go app response:
 *   { "lat": 40.92461, "lon": -73.30899, "source": "HERE", "geocodingQuality": "1.00", "locationType": "houseNumber - PA" }
 *
 * Usage:
 *   ./gradlew run -PmainClass=com.paracogas.validator.GeocodeResolver \
 *       --args="./output/validation-results-mismatches.csv"
 *
 *   # With custom geocoder path:
 *   ./gradlew run -PmainClass=com.paracogas.validator.GeocodeResolver \
 *       --args="./output/validation-results-mismatches.csv /path/to/geocoder"
 *
 * Output:
 *   ./output/geocode-analysis.csv
 *   ./output/geocode-analysis-summary.txt
 */
@Slf4j
class GeocodeResolver {

    private final JsonSlurper jsonSlurper = new JsonSlurper()
    private String geocoderUrl
    private AppConfig config

    // Stats
    int totalProcessed = 0
    int sfGeocodeSuccess = 0
    int addsGeocodeSuccess = 0
    int sfGeocodeFailed = 0
    int addsGeocodeFailed = 0
    int sfCloser = 0
    int addsCloser = 0
    int sameDistance = 0
    int skipped = 0
    int outOfBounds = 0

    // Source breakdown
    Map<String, Integer> sfSourceCounts = [:].withDefault { 0 }
    Map<String, Integer> addsSourceCounts = [:].withDefault { 0 }

    // ─── Entry Point ─────────────────────────────────────────────────────────

    static void main(String[] args) {
        if (args.length < 1) {
            println "Usage: GeocodeResolver <run-id|csv-path> [geocoder-path]"
            println ""
            println "Examples:"
            println "  # Read from database using validation run ID:"
            println "  GeocodeResolver run-20260210-143022"
            println ""
            println "  # Read from database using latest run:"
            println "  GeocodeResolver latest"
            println ""
            println "  # Read from CSV file (legacy mode):"
            println "  GeocodeResolver ./output/validation-results-mismatches.csv"
            println ""
            println "  # With custom geocoder path:"
            println "  GeocodeResolver latest /usr/local/bin/geocoder"
            System.exit(1)
        }

        def source = args[0]

        // Load config
        def config = new AppConfig()

        def props = new Properties()
        def stream = GeocodeResolver.class.getResourceAsStream('/application.properties')
        if (stream) props.load(stream)
        def propsFile = new File('application.properties')
        if (propsFile.exists()) propsFile.withInputStream { props.load(it) }
        def geocoderUrl = props.getProperty('geocoder.url', 'http://localhost:8080/geocode')

        log.info("╔══════════════════════════════════════════════════════╗")
        log.info("║   Geocode Resolver - Mismatch Analysis              ║")
        log.info("║   Using Go geocoder app                             ║")
        log.info("╚══════════════════════════════════════════════════════╝")
        log.info("Source:     ${source}")
        log.info("Geocoder:   ${geocoderUrl}")

        new File('./output').mkdirs()

        def resolver = new GeocodeResolver()
        resolver.geocoderUrl = geocoderUrl
        resolver.config = config

        // Determine mode: DB (run ID) or CSV (file path)
        if (source.endsWith('.csv') && new File(source).exists()) {
            log.info("Mode: CSV file")
            resolver.processFromCsv(source)
        } else {
            log.info("Mode: Database")
            resolver.processFromDb(source)
        }
    }

    // ─── DB Mode ─────────────────────────────────────────────────────────────

    void processFromDb(String sourceArg) {
        def repository = new MismatchRepository(config)

        // Resolve run ID
        def runId = sourceArg
        if (sourceArg == 'latest') {
            runId = repository.getLatestRunId()
            if (!runId) {
                log.error("No validation runs found in database")
                System.exit(1)
            }
            log.info("Latest run ID: ${runId}")
        }

        // Fetch pending records from DB
        def records = repository.getPendingGeocodeRecords(runId)
        log.info("Pending geocode records for run ${runId}: ${records.size()}")

        if (!records) {
            log.info("No records to geocode.")
            return
        }

        def results = []
        records.eachWithIndex { record, idx ->
            totalProcessed++
            log.info("─── [${idx + 1}/${records.size()}] ${record.compositeId} ───")

            def result = processRecord(record)
            results << result

            // Save geocode results back to DB (skip if geocode failed)
            if (!result.confidenceNote?.endsWith('_SKIP')) {
                repository.updateGeocodeResults(record.compositeId, runId, result)
            }

            log.info("  Result: closer=${result.closerSystem ?: 'N/A'}")
        }

        // Write CSV + summary as well
        writeOutputCsv(results)
        writeSummary(results, records.size())
    }

    // ─── CSV Mode (legacy) ───────────────────────────────────────────────────

    void processFromCsv(String csvPath) {
        def csvFile = new File(csvPath)
        if (!csvFile.exists()) {
            log.error("CSV file not found: ${csvPath}")
            System.exit(1)
        }

        def lines = csvFile.readLines()
        if (lines.size() < 2) {
            log.error("CSV is empty or has no data rows")
            System.exit(1)
        }

        def headers = parseCsvLine(lines[0])
        def records = lines[1..-1].collect { line ->
            def values = parseCsvLine(line)
            def record = [:]
            headers.eachWithIndex { header, idx ->
                record[header.trim()] = idx < values.size() ? values[idx]?.trim() : ''
            }
            return record
        }

        def distanceExceeded = records.findAll { it.reason == 'DISTANCE_EXCEEDED' }
        log.info("Total records in CSV: ${records.size()}")
        log.info("DISTANCE_EXCEEDED records: ${distanceExceeded.size()}")

        if (!distanceExceeded) {
            log.info("No DISTANCE_EXCEEDED records to process.")
            return
        }

        def results = []
        distanceExceeded.eachWithIndex { record, idx ->
            totalProcessed++
            log.info("─── [${idx + 1}/${distanceExceeded.size()}] ${record.compositeId} ───")

            def result = processRecord(record)
            results << result

            log.info("  Result: closer=${result.closerSystem ?: 'N/A'}")
        }

        writeOutputCsv(results)
        writeSummary(results, distanceExceeded.size())
    }

    // ─── Process Single Record ───────────────────────────────────────────────

    Map processRecord(Map record) {
        def compositeId = record.compositeId
        def division = record.division ?: ''
        def sfLat = safeDouble(record.sfLatitude)
        def sfLon = safeDouble(record.sfLongitude)
        def addsLat = safeDouble(record.addsLatitude)
        def addsLon = safeDouble(record.addsLongitude)
        def sfAddress = record.sfAddress ?: ''
        def addsAddress = record.addsAddress ?: ''

        def result = [
            compositeId          : compositeId,
            division             : division,
            distanceMeters       : record.distanceMeters ?: '',
            sfLatitude           : sfLat,
            sfLongitude          : sfLon,
            addsLatitude         : addsLat,
            addsLongitude        : addsLon,
            sfAddress            : sfAddress,
            addsAddress          : addsAddress,
            // SF address geocode result
            sfGeoLat             : null as Double,
            sfGeoLon             : null as Double,
            sfGeoSource          : null as String,
            sfGeoQuality         : null as String,
            sfGeoLocationType    : null as String,
            distSfToSfGeo        : null as Double,
            distAddsToSfGeo      : null as Double,
            // ADDS address geocode result
            addsGeoLat           : null as Double,
            addsGeoLon           : null as Double,
            addsGeoSource        : null as String,
            addsGeoQuality       : null as String,
            addsGeoLocationType  : null as String,
            distSfToAddsGeo      : null as Double,
            distAddsToAddsGeo    : null as Double,
            // Analysis
            closerSystem         : null as String,
            confidenceNote       : null as String,
            isResolved           : false,
        ]

        // ── Early bbox check - if one system is out of bounds, use the other ──
        def sfInBox = isWithinBbox(sfLat, sfLon)
        def addsInBox = isWithinBbox(addsLat, addsLon)
        if (addsInBox && !sfInBox) {
            result.closerSystem = 'ADDS'
            result.confidenceNote = 'SF_OUTSIDE_SERVICE_AREA'
            result.isResolved = true
            result.sfGeoLat = addsLat
            result.sfGeoLon = addsLon
            addsCloser++
            log.info("  → Using ADDS coords: SF coords (${sfLat},${sfLon}) outside service area")
            return result
        }
        if (sfInBox && !addsInBox) {
            result.closerSystem = 'SF'
            result.confidenceNote = 'ADDS_OUTSIDE_SERVICE_AREA'
            result.isResolved = true
            result.addsGeoLat = sfLat
            result.addsGeoLon = sfLon
            sfCloser++
            log.info("  → Using SF coords: ADDS coords (${addsLat},${addsLon}) outside service area")
            return result
        }
        // Both out of bounds - continue with geocoding logic

        // ── Geocode SF address ───────────────────────────────────────────
        def sfGeo = null
        if (sfAddress) {
            sfGeo = callGeocoder(sfAddress, compositeId, division)
            if (sfGeo) {
                sfGeocodeSuccess++
                sfSourceCounts[sfGeo.source]++
                result.sfGeoLat = sfGeo.lat
                result.sfGeoLon = sfGeo.lon
                result.sfGeoSource = sfGeo.source
                result.sfGeoQuality = sfGeo.geocodingQuality
                result.sfGeoLocationType = sfGeo.locationType
                log.info("  SF geocode:   ${sfGeo.lat}, ${sfGeo.lon} [${sfGeo.source}] quality=${sfGeo.geocodingQuality} type=${sfGeo.locationType}")
            } else {
                sfGeocodeFailed++
                log.warn("  ✗ SF geocode failed for '${sfAddress}'")
            }
        }

        // ── Geocode ADDS address ─────────────────────────────────────────
        def addsGeo = null
        if (addsAddress) {
            addsGeo = callGeocoder(addsAddress, compositeId, division)
            if (addsGeo) {
                addsGeocodeSuccess++
                addsSourceCounts[addsGeo.source]++
                result.addsGeoLat = addsGeo.lat
                result.addsGeoLon = addsGeo.lon
                result.addsGeoSource = addsGeo.source
                result.addsGeoQuality = addsGeo.geocodingQuality
                result.addsGeoLocationType = addsGeo.locationType
                log.info("  ADDS geocode: ${addsGeo.lat}, ${addsGeo.lon} [${addsGeo.source}] quality=${addsGeo.geocodingQuality} type=${addsGeo.locationType}")
            } else {
                addsGeocodeFailed++
                log.warn("  ✗ ADDS geocode failed for '${addsAddress}'")
            }
        }

        // ── Calculate distances ──────────────────────────────────────────
        // For each geocoded point, calculate how far SF and ADDS coords are from it

        if (sfGeo && sfLat != null && sfLon != null) {
            result.distSfToSfGeo = roundM(GeoUtils.haversineDistance(sfLat, sfLon, sfGeo.lat, sfGeo.lon))
        }
        if (sfGeo && addsLat != null && addsLon != null) {
            result.distAddsToSfGeo = roundM(GeoUtils.haversineDistance(addsLat, addsLon, sfGeo.lat, sfGeo.lon))
        }
        if (addsGeo && sfLat != null && sfLon != null) {
            result.distSfToAddsGeo = roundM(GeoUtils.haversineDistance(sfLat, sfLon, addsGeo.lat, addsGeo.lon))
        }
        if (addsGeo && addsLat != null && addsLon != null) {
            result.distAddsToAddsGeo = roundM(GeoUtils.haversineDistance(addsLat, addsLon, addsGeo.lat, addsGeo.lon))
        }

        // ── Determine which system is closer ─────────────────────────────
        // Strategy:
        //   - SF address geocoded → which system coords are closer to that point?
        //   - ADDS address geocoded → which system coords are closer to that point?
        //   - If both geocoded, use a scoring approach:
        //       SF "wins" a round if SF coords are closer to that geocoded point
        //       ADDS "wins" if ADDS coords are closer
        //       Best of 2 rounds determines the answer

        if (!sfGeo || !addsGeo) {
            def which = !sfGeo ? 'SF' : 'ADDS'
            log.warn("  ⏭ Skipping ${compositeId}: ${which} geocode failed, will retry later")
            result.confidenceNote = "${which}_GEOCODE_FAILED_SKIP"
            return result
        }

        // ── Calculate distances ──────────────────────────────────────
        if (sfLat != null && sfLon != null) {
            result.distSfToSfGeo = roundM(GeoUtils.haversineDistance(sfLat, sfLon, sfGeo.lat, sfGeo.lon))
        }
        if (addsLat != null && addsLon != null) {
            result.distAddsToSfGeo = roundM(GeoUtils.haversineDistance(addsLat, addsLon, sfGeo.lat, sfGeo.lon))
        }
        if (sfLat != null && sfLon != null) {
            result.distSfToAddsGeo = roundM(GeoUtils.haversineDistance(sfLat, sfLon, addsGeo.lat, addsGeo.lon))
        }
        if (addsLat != null && addsLon != null) {
            result.distAddsToAddsGeo = roundM(GeoUtils.haversineDistance(addsLat, addsLon, addsGeo.lat, addsGeo.lon))
        }

        // ── Both in box: scoring approach ────────────────────────────
        int sfScore = 0
        int addsScore = 0

        // Round 1: SF address geocoded point
        if (result.distSfToSfGeo != null && result.distAddsToSfGeo != null) {
            if (result.distSfToSfGeo < result.distAddsToSfGeo) {
                sfScore++
                log.info("  SF addr geocode → SF closer: ${result.distSfToSfGeo}m vs ADDS ${result.distAddsToSfGeo}m")
            } else if (result.distAddsToSfGeo < result.distSfToSfGeo) {
                addsScore++
                log.info("  SF addr geocode → ADDS closer: ${result.distAddsToSfGeo}m vs SF ${result.distSfToSfGeo}m")
            }
        }

        // Round 2: ADDS address geocoded point
        if (result.distSfToAddsGeo != null && result.distAddsToAddsGeo != null) {
            if (result.distAddsToAddsGeo < result.distSfToAddsGeo) {
                addsScore++
                log.info("  ADDS addr geocode → ADDS closer: ${result.distAddsToAddsGeo}m vs SF ${result.distSfToAddsGeo}m")
            } else if (result.distSfToAddsGeo < result.distAddsToAddsGeo) {
                sfScore++
                log.info("  ADDS addr geocode → SF closer: ${result.distSfToAddsGeo}m vs ADDS ${result.distAddsToAddsGeo}m")
            }
        }

        // Determine winner
        if (sfScore > addsScore) {
            result.closerSystem = 'SF'
            sfCloser++
        } else if (addsScore > sfScore) {
            result.closerSystem = 'ADDS'
            addsCloser++
        } else if (sfScore == 0 && addsScore == 0) {
            result.closerSystem = 'EQUAL'
            sameDistance++
        } else {
            def avgSf = avg(result.distSfToSfGeo, result.distSfToAddsGeo)
            def avgAdds = avg(result.distAddsToSfGeo, result.distAddsToAddsGeo)
            if (avgSf != null && avgAdds != null) {
                if (avgSf < avgAdds) { result.closerSystem = 'SF'; sfCloser++ }
                else if (avgAdds < avgSf) { result.closerSystem = 'ADDS'; addsCloser++ }
                else { result.closerSystem = 'EQUAL'; sameDistance++ }
                result.confidenceNote = 'TIED_USED_AVG_TIEBREAKER'
            } else {
                result.closerSystem = 'INCONCLUSIVE'
                sameDistance++
            }
        }

        // Confidence based on geocoding quality
        if (!result.confidenceNote) {
//            def sfQ = safeDouble(sfGeo?.geocodingQuality)
//            def addsQ = safeDouble(addsGeo?.geocodingQuality)
//            def minQuality = [sfQ, addsQ].findAll { it != null }.min()
//            if (minQuality != null) {
//                if (minQuality >= 0.9) {
//                    result.confidenceNote = 'HIGH_CONFIDENCE'
//                } else if (minQuality >= 0.7) {
//                    result.confidenceNote = 'MODERATE_CONFIDENCE'
//                } else {
//                    result.confidenceNote = 'LOW_CONFIDENCE'
//                }
//            } else if (sfGeo || addsGeo) {
//                result.confidenceNote = 'PARTIAL_GEOCODE'
//            }
            def sfRank = getRank(sfGeo)
            def addsRank = getRank(addsGeo)

            // 3. Determine the best (lowest) rank
            def bestRank = [sfRank, addsRank].max()

            // 4. Map the rank back to your result note
            if (bestRank == 99) {
                if (sfGeo || addsGeo) result.confidenceNote = 'PARTIAL_GEOCODE'
            } else {
                switch(bestRank) {
                    case 1: result.confidenceNote = 'HIGH_CONFIDENCE'; break
                    case 2: result.confidenceNote = 'MODERATE_CONFIDENCE'; break
                    case 3: result.confidenceNote = 'LOW_CONFIDENCE'; break
                }
            }
        }

        log.info("  → Winner: ${result.closerSystem} (SF score=${sfScore}, ADDS score=${addsScore}) [${result.confidenceNote}]")
        return result
    }

    // ─── Go Geocoder Invocation ──────────────────────────────────────────────

    /**
     * Calls the Go geocoder application as a subprocess.
     *
     * Command: ./geocoder "<address>" "<compositeId>" "<divisionId>"
     *
     * Expected JSON response on stdout:
     * {
     *   "lat": 40.92461,
     *   "lon": -73.30899,
     *   "source": "HERE",
     *   "geocodingQuality": "1.00",
     *   "locationType": "houseNumber - PA"
     * }
     *
     * @return parsed Map with lat, lon, source, geocodingQuality, locationType — or null on failure
     */
    Map callGeocoder(String address, String compositeId, String divisionId) {
        try {
            def url = "${geocoderUrl}?address=${URLEncoder.encode(address, 'UTF-8')}" +
                    "&compositeId=${URLEncoder.encode(compositeId, 'UTF-8')}" +
                    "&divisionId=${URLEncoder.encode(divisionId, 'UTF-8')}"
            log.debug("  Geocoder: GET ${url}")

            def conn = new URL(url).openConnection() as java.net.HttpURLConnection
            conn.requestMethod = 'GET'
            conn.setRequestProperty('Accept', 'application/json')
            conn.connectTimeout = 60_000
            conn.readTimeout = 60_000

            try {
                if (conn.responseCode != 200) {
                    def errorBody = conn.errorStream?.text ?: 'No error body'
                    log.warn("  Geocoder HTTP ${conn.responseCode}: ${errorBody}")
                    return null
                }

                def result = jsonSlurper.parseText(conn.inputStream.text)

                if (result.lat == null || result.lon == null) {
                    log.warn("  Geocoder returned null coordinates")
                    return null
                }

                return [
                        lat             : result.lat as double,
                        lon             : result.lon as double,
                        source          : result.source as String,
                        geocodingQuality: result.geocodingQuality as String,
                        locationType    : result.locationType as String,
                ]
            } finally {
                conn.disconnect()
            }
        } catch (Exception e) {
            log.warn("  Geocoder error: ${e.message}")
            return null
        }
    }

    // ─── CSV Output ──────────────────────────────────────────────────────────

    void writeOutputCsv(List<Map> results) {
        def outputFile = new File('./output/geocode-analysis.csv')

        outputFile.withWriter('UTF-8') { writer ->
            writer.writeLine([
                'compositeId', 'division', 'sfVsAddsDistanceM',
                'sfLatitude', 'sfLongitude', 'sfAddress',
                'addsLatitude', 'addsLongitude', 'addsAddress',
                'sfGeoLat', 'sfGeoLon', 'sfGeoSource', 'sfGeoQuality', 'sfGeoLocationType',
                'distSfToSfGeoM', 'distAddsToSfGeoM',
                'addsGeoLat', 'addsGeoLon', 'addsGeoSource', 'addsGeoQuality', 'addsGeoLocationType',
                'distSfToAddsGeoM', 'distAddsToAddsGeoM',
                'closerSystem', 'confidenceNote'
            ].join(','))

            results.each { r ->
                writer.writeLine([
                    csvEscape(r.compositeId),
                    csvEscape(r.division),
                    r.distanceMeters ?: '',
                    r.sfLatitude ?: '',
                    r.sfLongitude ?: '',
                    csvEscape(r.sfAddress),
                    r.addsLatitude ?: '',
                    r.addsLongitude ?: '',
                    csvEscape(r.addsAddress),
                    r.sfGeoLat ?: '',
                    r.sfGeoLon ?: '',
                    r.sfGeoSource ?: '',
                    r.sfGeoQuality ?: '',
                    csvEscape(r.sfGeoLocationType ?: ''),
                    r.distSfToSfGeo != null ? String.format('%.2f', r.distSfToSfGeo) : '',
                    r.distAddsToSfGeo != null ? String.format('%.2f', r.distAddsToSfGeo) : '',
                    r.addsGeoLat ?: '',
                    r.addsGeoLon ?: '',
                    r.addsGeoSource ?: '',
                    r.addsGeoQuality ?: '',
                    csvEscape(r.addsGeoLocationType ?: ''),
                    r.distSfToAddsGeo != null ? String.format('%.2f', r.distSfToAddsGeo) : '',
                    r.distAddsToAddsGeo != null ? String.format('%.2f', r.distAddsToAddsGeo) : '',
                    r.closerSystem ?: '',
                    r.confidenceNote ?: ''
                ].join(','))
            }
        }
        log.info("Results written to: ${outputFile.absolutePath}")
    }

    void writeSummary(List<Map> results, int totalInput) {
        def summaryFile = new File('./output/geocode-analysis-summary.txt')

        def geocodeSuccessTotal = sfGeocodeSuccess + addsGeocodeSuccess
        def text = """
╔════════════════════════════════════════════════════════════════════╗
║              GEOCODE ANALYSIS SUMMARY                             ║
╠════════════════════════════════════════════════════════════════════╣
║  Input records (DISTANCE_EXCEEDED):  ${totalInput.toString().padRight(33)}║
║                                                                    ║
║  SF address geocoded OK:             ${sfGeocodeSuccess.toString().padRight(33)}║
║  SF address geocode failed:          ${sfGeocodeFailed.toString().padRight(33)}║
║  ADDS address geocoded OK:           ${addsGeocodeSuccess.toString().padRight(33)}║
║  ADDS address geocode failed:        ${addsGeocodeFailed.toString().padRight(33)}║
║  Skipped (geocode failed, retry):    ${skipped.toString().padRight(33)}║
║  Out of bounds:                      ${outOfBounds.toString().padRight(33)}║
║                                                                    ║
║  ── Geocoding Sources ──                                           ║
"""
        if (sfSourceCounts) {
            sfSourceCounts.each { source, count ->
                text += "║  SF via ${source}:${' ' * Math.max(1, 30 - source.length())}${count.toString().padRight(33)}║\n"
            }
        }
        if (addsSourceCounts) {
            addsSourceCounts.each { source, count ->
                text += "║  ADDS via ${source}:${' ' * Math.max(1, 28 - source.length())}${count.toString().padRight(33)}║\n"
            }
        }

        text += """║                                                                    ║
║  ── Which system is more accurate? ──                              ║
║  Salesforce closer:                  ${sfCloser.toString().padRight(33)}║
║  ADDS closer:                        ${addsCloser.toString().padRight(33)}║
║  Equal / Inconclusive:               ${sameDistance.toString().padRight(33)}║
╚════════════════════════════════════════════════════════════════════╝
"""

        // Per-record details
        def sfCloserRecords = results.findAll { it.closerSystem == 'SF' }
        def addsCloserRecords = results.findAll { it.closerSystem == 'ADDS' }

        if (sfCloserRecords) {
            text += "\n── SF Closer (${sfCloserRecords.size()} records) ──\n"
            sfCloserRecords.each { r ->
                text += "  ${r.compositeId}:"
                if (r.distSfToSfGeo != null) text += " SFaddr→(SF=${fmt(r.distSfToSfGeo)}m,ADDS=${fmt(r.distAddsToSfGeo)}m)"
                if (r.distSfToAddsGeo != null) text += " ADDSaddr→(SF=${fmt(r.distSfToAddsGeo)}m,ADDS=${fmt(r.distAddsToAddsGeo)}m)"
                text += " [${r.confidenceNote}]\n"
            }
        }

        if (addsCloserRecords) {
            text += "\n── ADDS Closer (${addsCloserRecords.size()} records) ──\n"
            addsCloserRecords.each { r ->
                text += "  ${r.compositeId}:"
                if (r.distSfToSfGeo != null) text += " SFaddr→(SF=${fmt(r.distSfToSfGeo)}m,ADDS=${fmt(r.distAddsToSfGeo)}m)"
                if (r.distSfToAddsGeo != null) text += " ADDSaddr→(SF=${fmt(r.distSfToAddsGeo)}m,ADDS=${fmt(r.distAddsToAddsGeo)}m)"
                text += " [${r.confidenceNote}]\n"
            }
        }

        def skippedRecords = results.findAll { it.confidenceNote?.endsWith('_SKIP') }
        if (skippedRecords) {
            text += "\n── Skipped - Will Retry (${skippedRecords.size()} records) ──\n"
            skippedRecords.each { r ->
                text += "  ${r.compositeId}: SF='${r.sfAddress}', ADDS='${r.addsAddress}'\n"
            }
        }

        // Average distances
        def withSfGeo = results.findAll { it.distSfToSfGeo != null && it.distAddsToSfGeo != null }
        def withAddsGeo = results.findAll { it.distSfToAddsGeo != null && it.distAddsToAddsGeo != null }

        if (withSfGeo || withAddsGeo) {
            text += "\n── Average Distances to Geocoded Points ──\n"
            if (withSfGeo) {
                def avgSf = withSfGeo.sum { it.distSfToSfGeo } / withSfGeo.size()
                def avgAdds = withSfGeo.sum { it.distAddsToSfGeo } / withSfGeo.size()
                text += "  SF address geocode (${withSfGeo.size()} records): SF avg=${fmt(avgSf)}m, ADDS avg=${fmt(avgAdds)}m\n"
            }
            if (withAddsGeo) {
                def avgSf = withAddsGeo.sum { it.distSfToAddsGeo } / withAddsGeo.size()
                def avgAdds = withAddsGeo.sum { it.distAddsToAddsGeo } / withAddsGeo.size()
                text += "  ADDS address geocode (${withAddsGeo.size()} records): SF avg=${fmt(avgSf)}m, ADDS avg=${fmt(avgAdds)}m\n"
            }
        }

        summaryFile.text = text
        log.info("Summary written to: ${summaryFile.absolutePath}")

        println text
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────

    private static Double roundM(double value) {
        return Math.round(value * 100) / 100.0
    }

    private static String fmt(Double value) {
        return value != null ? String.format('%.1f', value) : 'N/A'
    }

    private static Double avg(Double a, Double b) {
        if (a != null && b != null) return (a + b) / 2.0
        return a ?: b
    }

    private static String csvEscape(Object value) {
        def str = value?.toString() ?: ''
        if (str.contains(',') || str.contains('"') || str.contains('\n')) {
            return '"' + str.replace('"', '""') + '"'
        }
        return str
    }

    private static List<String> parseCsvLine(String line) {
        def result = []
        def current = new StringBuilder()
        boolean inQuotes = false
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i)
            if (inQuotes) {
                if (ch == '"' as char && i + 1 < line.length() && line.charAt(i + 1) == '"' as char) {
                    current.append('"')
                    i++
                } else if (ch == '"' as char) {
                    inQuotes = false
                } else {
                    current.append(ch)
                }
            } else {
                if (ch == '"' as char) {
                    inQuotes = true
                } else if (ch == ',' as char) {
                    result << current.toString()
                    current = new StringBuilder()
                } else {
                    current.append(ch)
                }
            }
        }
        result << current.toString()
        return result
    }

    public boolean isWithinBbox(Double lat, Double lon) {
        if (lat == null || lon == null) return false
        return lat >= config.bboxSouth && lat <= config.bboxNorth &&
                lon >= config.bboxWest && lon <= config.bboxEast
    }

    private static def getRank = { geo ->
        if (!geo || geo.geocodingQuality == null) return 99
        def score = geo.geocodingQuality as Double
        def source = geo.source?.toLowerCase()

        if (source == 'nominatim') {
            if (score >= 30) return 1 // HIGH
            if (score >= 26) return 2 // MODERATE
            return 3                  // LOW
        } else if (source == 'here') {
            if (score >= 1.0) return 1  // HIGH
            if (score >= 0.66) return 2 // MODERATE
            return 3                    // LOW
        }
        return 3 // Default for unknown sources
    }
}
