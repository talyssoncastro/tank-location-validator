package com.paracogas.validator

import groovy.util.logging.Slf4j

@Slf4j
class TankLocationValidator {

    private final AppConfig config
    private final DatabaseService databaseService
    private final HttpClientService httpClient
    private final DistanceService distanceService

    TankLocationValidator(AppConfig config) {
        this.config = config
        this.databaseService = new DatabaseService(config)
        this.httpClient = new HttpClientService()
        this.distanceService = new DistanceService(config)
    }

    /**
     * Main validation entry point.
     * 1. Query all divisions from delivery_routing DB
     * 2. For each division, fetch SF tanks and ADDS locations
     * 3. Compare coordinates, flag mismatches > threshold
     *
     * @return ValidationSummary with all results and mismatched composite IDs
     */
    ValidationSummary validate(runId) {
        def summary = new ValidationSummary()
        long startTime = System.currentTimeMillis()

        // Step 1: Get all divisions
        def divisions = databaseService.getAllDivisions()
//        divisions = divisions.findAll { it == "26"}
        log.info("Starting validation for ${divisions.size()} division(s)")

        // Step 2: Process each division
        divisions.each { division ->
            log.info("═══ Division: ${division} ═══")
            summary.divisionsProcessed++

            try {
                def divResult = processDivision(division)
                summary.totalSfRecords += divResult.sfCount
                summary.totalAddsRecords += divResult.addsCount
                summary.totalCompared += divResult.compared
                summary.totalMismatches += divResult.mismatches
                summary.noAddsRecord += divResult.noAdds
                summary.sfMissingCoords += divResult.sfNoCoords
                summary.addsMissingCoords += divResult.addsNoCoords
                summary.distanceExceeded += divResult.distanceExceeded
                summary.withinThreshold += divResult.withinThreshold

                summary.mismatchedCompositeIds.addAll(divResult.mismatchedIds)
                summary.allResults.addAll(divResult.results)
                summary.divisionSummaries << divResult.toMap()

                // Save mismatches to database
                def repository = new MismatchRepository(config)
                def inserted = repository.insertMismatches(divResult.results, runId)
                log.info("Saved ${inserted} mismatches to location_validation table (run=${runId}) for division ${division}")

            } catch (Exception e) {
                log.error("Failed to process division ${division}: ${e.message}", e)
                summary.divisionSummaries << [
                    division: division,
                    error   : e.message
                ]
            }
        }

        summary.durationMs = System.currentTimeMillis() - startTime

        // Log distance service stats
        distanceService.logStats()

        return summary
    }

    /**
     * Process a single division page-by-page:
     *   1. Fetch one SF page (offset + limit)
     *   2. Extract unique account numbers from that page
     *   3. Call ADDS with those account numbers
     *   4. Compare coordinates
     *   5. Move to next SF page
     */
    private DivisionResult processDivision(String division) {
        def result = new DivisionResult(division: division)
        String afterId = null
        int pageNumber = 1

        while (true) {
            log.info("  ── SF page ${pageNumber} (afterId=${afterId ?: 'FIRST_PAGE'}, limit=${config.sfPageSize}) ──")

            // ── 1. Fetch one SF page ─────────────────────────────────────
            def sfRawPage = httpClient.fetchSalesforceDeliveryTanks(
                    config.sfEndpointUrl, division, afterId, config.sfPageSize
            )
            def sfTanks = sfRawPage.collect { SfDeliveryTank.fromMap(it) }
            result.sfCount += sfTanks.size()
            log.info("  SF page ${pageNumber}: ${sfTanks.size()} records")

            if (!sfTanks) {
                if (pageNumber == 1) {
                    log.info("  No SF records for division ${division}, skipping")
                }
                break
            }

            // ── 2. Extract unique account numbers from this page ─────────
            def accountNumbers = sfTanks
                .collect { it.accountNumber }
                .findAll { it != null }
                .unique()

            log.info("  Unique accounts in page: ${accountNumbers.size()}")

            // ── 3. Call ADDS for this page's account numbers ─────────────
            def addsLookup = [:]
            if (accountNumbers) {
                try {
                    def addsRaw = httpClient.fetchAddsLocations(config.addsEndpointUrl, accountNumbers)
                    def addsLocations = addsRaw.collect { AddsDeliveryLocation.fromMap(it) }
                    result.addsCount += addsLocations.size()
                    log.info("  ADDS: ${addsLocations.size()} tank records")

                    // Build lookup: "accountNumber-tankNumber" → AddsDeliveryLocation
                    addsLocations.each { adds ->
                        addsLookup[adds.compositeKey] = adds
                    }
                } catch (Exception e) {
                    log.error("  ADDS call failed for page ${pageNumber}: ${e.message}")
                }
            }

            // ── 4. Compare each SF tank in this page against ADDS ────────
            compareRecords(sfTanks, addsLookup, division, result)

            log.info("  Page ${pageNumber} done: ${sfTanks.size()} compared so far, ${result.mismatches} total mismatches")

            // ── 5. Check if there are more pages ─────────────────────────
            if (sfTanks.size() < config.sfPageSize) {
                break
            }

            // Cursor: use the last record's SF Id for the next page
            afterId = sfTanks.last().id
            pageNumber++
        }

        log.info("  Division ${division} complete: ${result.sfCount} SF records, ${result.compared} compared, ${result.mismatches} mismatches (${pageNumber} page(s))")
        return result
    }

    /**
     * Compares a list of SF tanks against the ADDS lookup and populates the result.
     */
    private void compareRecords(List<SfDeliveryTank> sfTanks, Map addsLookup, String division, DivisionResult result) {
        sfTanks.each { sfTank ->
            result.compared++
            def compositeId = sfTank.compositeID
            def vr = new ValidationResult(
                compositeId: compositeId,
                division: division,
                sfLatitude: sfTank.latitude,
                sfLongitude: sfTank.longitude,
                sfAddress: [sfTank.street1, sfTank.city, sfTank.state, sfTank.postalCode].findAll { it }.join(', ')
            )

            // Check SF has valid coordinates
            if (!sfTank.hasValidCoordinates()) {
                vr.reason = ValidationResult.MismatchReason.SF_MISSING_COORDINATES
                result.sfNoCoords++
                result.mismatches++
                result.mismatchedIds << compositeId
                result.results << vr
                log.warn("  ⚠ SF missing coords: ${compositeId}")
                return
            }

            // Find matching ADDS record
            def addsRecord = addsLookup[compositeId]
            if (!addsRecord) {
                vr.reason = ValidationResult.MismatchReason.NO_ADDS_RECORD
                result.noAdds++
                result.mismatches++
                result.mismatchedIds << compositeId
                result.results << vr
                log.warn("  ⚠ No ADDS record: ${compositeId}")
                return
            }

            vr.addsAddress = addsRecord.fullAddress

            // Check ADDS has valid coordinates (some records have null lat/long)
            if (addsRecord.latitude == null || addsRecord.latitude == 0 || addsRecord.longitude == null || addsRecord.longitude == 0) {
                vr.reason = ValidationResult.MismatchReason.ADDS_MISSING_COORDINATES
                vr.addsLatitude = addsRecord.latitude
                vr.addsLongitude = addsRecord.longitude
                result.addsNoCoords++
                result.mismatches++
                result.mismatchedIds << compositeId
                result.results << vr
                log.warn("  ⚠ ADDS null coords: ${compositeId} (address: ${addsRecord.fullAddress})")
                return
            }

            vr.addsLatitude = addsRecord.latitude
            vr.addsLongitude = addsRecord.longitude

            // Calculate distance using configured method (Haversine or OSRM)
            def distResult = distanceService.calculateDistance(
                sfTank.latitude, sfTank.longitude,
                addsRecord.latitude, addsRecord.longitude
            )

            vr.distanceMeters = Math.round(distResult.distanceMeters * 100) / 100.0
            vr.distanceMethod = distResult.method

            if (distResult.distanceMeters > config.distanceThresholdMeters) {
                vr.reason = ValidationResult.MismatchReason.DISTANCE_EXCEEDED
                result.distanceExceeded++
                result.mismatches++
                result.mismatchedIds << compositeId
                log.info("  ✗ MISMATCH ${compositeId}: ${String.format('%.1f', distResult.distanceMeters)}m [${distResult.method}] > ${config.distanceThresholdMeters}m")
            } else {
                vr.reason = ValidationResult.MismatchReason.OK
                result.withinThreshold++
                log.debug("  ✓ OK ${compositeId}: ${String.format('%.1f', distResult.distanceMeters)}m [${distResult.method}]")
            }

            result.results << vr
        }
    }

    /**
     * Internal helper class to track per-division results.
     */
    private static class DivisionResult {
        String division
        int sfCount = 0
        int addsCount = 0
        int compared = 0
        int mismatches = 0
        int noAdds = 0
        int sfNoCoords = 0
        int addsNoCoords = 0
        int distanceExceeded = 0
        int withinThreshold = 0
        List<String> mismatchedIds = []
        List<ValidationResult> results = []

        Map toMap() {
            return [
                division         : division,
                sfRecords        : sfCount,
                addsRecords      : addsCount,
                compared         : compared,
                mismatches       : mismatches,
                noAddsRecord     : noAdds,
                sfMissingCoords  : sfNoCoords,
                addsMissingCoords: addsNoCoords,
                distanceExceeded : distanceExceeded,
                withinThreshold  : withinThreshold
            ]
        }
    }
}
