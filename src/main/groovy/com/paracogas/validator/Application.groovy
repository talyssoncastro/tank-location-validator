package com.paracogas.validator

import groovy.util.logging.Slf4j

@Slf4j
class Application {

    static void main(String[] args) {
        log.info("╔══════════════════════════════════════════════════════╗")
        log.info("║   Tank Location Validator - Paracogas               ║")
        log.info("║   SF vs ADDS Delivery Location Comparison           ║")
        log.info("╚══════════════════════════════════════════════════════╝")

        // Ensure output directory exists
        new File('./output').mkdirs()

        try {
            // Load configuration
            def config = new AppConfig()

            // Generate a unique run ID for this validation
            def runId = MismatchRepository.generateRunId()
            log.info("Validation run ID: ${runId}")

            // Run validation
            def validator = new TankLocationValidator(config)
            def summary = validator.validate(runId)

            // Print console summary
            ReportWriter.printSummary(summary)

            // Write CSV reports
            ReportWriter.writeCsvReport(summary, config.outputFile)

//            // Save mismatches to database
//            def repository = new MismatchRepository(config)
//            def inserted = repository.insertMismatches(summary.allResults, runId)
//            log.info("Saved ${inserted} mismatches to location_validation table (run=${runId})")

            // Save run ID to file for Phase 2 to pick up
            new File('./output/latest-run-id.txt').text = runId
            log.info("Run ID saved to: ./output/latest-run-id.txt")

            log.info("Validation complete.")

            if (summary.mismatchedCompositeIds) {
                log.info("${summary.mismatchedCompositeIds.size()} composite IDs need delivery routing reprocessing.")
                log.info("IDs saved to: ${config.outputFile.replace('.csv', '-reprocess-ids.txt')}")
                log.info("")
                log.info("Next step: run GeocodeResolver to analyze which system has the correct coordinates:")
                log.info("  ./gradlew run -PmainClass=com.paracogas.validator.GeocodeResolver --args=\"${runId}\"")
            } else {
                log.info("All records are within the ${config.distanceThresholdMeters}m threshold. No reprocessing needed.")
            }

            // Exit with non-zero if there were mismatches (useful for CI/CD or scheduling)
            System.exit(summary.mismatchedCompositeIds ? 1 : 0)

        } catch (Exception e) {
            log.error("Fatal error: ${e.message}", e)
            System.exit(2)
        }
    }
}
