package com.paracogas.validator

import groovy.util.logging.Slf4j

@Slf4j
class ReprocessWithinBbox {

    private AppConfig config
    private MismatchRepository repository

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

        def reprocessor = new ReprocessWithinBbox()
        reprocessor.config = config
        reprocessor.repository = new MismatchRepository(config)

        reprocessor.run(source)

    }

    void run(source) {

        // Resolve run ID
        def runId = source
        if (source == 'latest') {
            runId = repository.getLatestRunId()
            if (!runId) {
                log.error("No validation runs found in database")
                System.exit(1)
            }
            log.info("Latest run ID: ${runId}")
        }

        // Fetch pending records from DB
        def records = repository.getGeocodeRecords(runId)
        log.info("Pending geocode records for run ${runId}: ${records.size()}")

        if (!records) {
            log.info("No records to geocode.")
            return
        }

        def results = []
        def totalUpdated = 0, totalErrorUpdate = 0
        records.eachWithIndex { record, idx ->
            log.info("─── [${idx + 1}/${records.size()}] ${record.compositeId} ───")

            def result = processGeocodedWithinBboxRecord(record)
            results << result

            // Save geocode results back to DB (skip if geocode failed)
            if (result.isResolved) {
                def isUpdated = repository.resolveGeocode(record.compositeId, runId, result)
                if (isUpdated) {
                    totalUpdated++
                    log.info("─── Tank ${record.compositeId} resolved successfully ───")
                } else {
                    totalErrorUpdate++
                    log.error("─── Tank ${record.compositeId} not able to resolve ───")
                }
                log.info("  Result: ${record.compositeId} closer=${result.closerSystem ?: 'N/A'}")
            }
        }

        log.info("  Result: Records updated = ${totalUpdated}. Records with error = ${totalErrorUpdate}")

    }

    Map processGeocodedWithinBboxRecord(Map record) {
        def compositeId = record.compositeId
        def division = record.division ?: ''
        def sfLat = ValidatorUtils.safeDouble(record.sfLatitude)
        def sfLon = ValidatorUtils.safeDouble(record.sfLongitude)
        def addsLat = ValidatorUtils.safeDouble(record.addsLatitude)
        def addsLon = ValidatorUtils.safeDouble(record.addsLongitude)
        def sfAddress = record.sfAddress ?: ''
        def addsAddress = record.addsAddress ?: ''

        def result = [
                compositeId        : compositeId,
                division           : division,
                distanceMeters     : record.distanceMeters ?: '',
                sfLatitude         : sfLat,
                sfLongitude        : sfLon,
                addsLatitude       : addsLat,
                addsLongitude      : addsLon,
                sfAddress          : sfAddress,
                addsAddress        : addsAddress,
                // Analysis
                closerSystem       : null as String,
                confidenceNote     : null as String,
                isResolved         : false,
                resolvedLatitude   : null as Double,
                resolvedLongitude  : null as Double,
                resolvedSource     : null as String,
                resolvedBy         : null as String,
                resolutionNotes    : null as String,
                targetSystem       : null as String
        ]

        // ── Early bbox check - if one system is out of bounds, use the other ──
        def sfInBox = isWithinBbox(sfLat, sfLon)
        def addsInBox = isWithinBbox(addsLat, addsLon)
        if (addsInBox && !sfInBox) {
            result.closerSystem = 'ADDS'
            result.confidenceNote = 'SF_OUTSIDE_SERVICE_AREA'
            result.isResolved = true
            result.resolvedLatitude = addsLat
            result.resolvedLongitude = addsLon
            result.resolvedSource = 'ADDS'
            result.resolvedBy = 'TANK_VALIDATOR'
            result.resolutionNotes = 'Resolved automatically since Salesforce coordinates is outside of service area'
            result.targetSystem = 'SF'
            log.info("  → Using ADDS coords: SF coords (${sfLat},${sfLon}) outside service area")
            return result
        }
        if (sfInBox && !addsInBox) {
            result.closerSystem = 'SF'
            result.confidenceNote = 'ADDS_OUTSIDE_SERVICE_AREA'
            result.isResolved = true
            result.resolvedLatitude = sfLat
            result.resolvedLongitude = sfLon
            result.resolvedSource = 'SF'
            result.resolvedBy = 'TANK_VALIDATOR'
            result.resolutionNotes = 'Resolved automatically since ADDS coordinates is outside of service area'
            result.targetSystem = 'ADDS'
            log.info("  → Using SF coords: ADDS coords (${addsLat},${addsLon}) outside service area")
            return result
        }
        // Both out of bounds - continue with geocoding logic

        return result

    }

    boolean isWithinBbox(Double lat, Double lon) {
        if (lat == null || lon == null) return false
        return lat >= config.bboxSouth && lat <= config.bboxNorth &&
                lon >= config.bboxWest && lon <= config.bboxEast
    }

}
