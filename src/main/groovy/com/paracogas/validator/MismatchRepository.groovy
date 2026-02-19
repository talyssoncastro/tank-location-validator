package com.paracogas.validator

import groovy.sql.Sql
import groovy.util.logging.Slf4j

/**
 * Repository for persisting validation results to the location_validation table.
 *78
 * Phase 1: insert mismatch records
 * Phase 2: update with geocode results (handled by GeocodeResolver)
 */
@Slf4j
class MismatchRepository {

    private final AppConfig config

    MismatchRepository(AppConfig config) {
        this.config = config
    }

    /**
     * Inserts all mismatch results from a validation run into the database.
     * Only inserts records that are actual mismatches (not OK).
     *
     * @param results   All validation results (will be filtered to mismatches)
     * @param runId     Unique validation run ID
     * @return Number of rows inserted
     */
    int insertMismatches(List<ValidationResult> results, String runId) {
        def mismatches = results.findAll { it.isMismatch() }
        if (!mismatches) {
            log.info("No mismatches to insert into database")
            return 0
        }

        log.info("Inserting ${mismatches.size()} mismatches into location_validation (run=${runId})")

        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        int inserted = 0

        try {
            sql.withTransaction {
                sql.withBatch(1000, """
            INSERT INTO location_validation (
                composite_id, division, account_number, tank_number, environment,
                mismatch_reason,
                sf_latitude, sf_longitude, sf_address,
                adds_latitude, adds_longitude, adds_address,
                distance_meters, distance_method,
                validation_run_id, resolution_status
            ) VALUES (
                ?, ?, ?, ?, ?,
                ?,
                ?, ?, ?,
                ?, ?, ?,
                ?, ?,
                ?, 'PENDING'
            )
            ON DUPLICATE KEY UPDATE
                mismatch_reason = VALUES(mismatch_reason),
                sf_latitude = VALUES(sf_latitude),
                sf_longitude = VALUES(sf_longitude),
                sf_address = VALUES(sf_address),
                adds_latitude = VALUES(adds_latitude),
                adds_longitude = VALUES(adds_longitude),
                adds_address = VALUES(adds_address),
                distance_meters = VALUES(distance_meters),
                distance_method = VALUES(distance_method),
                validated_at = CURRENT_TIMESTAMP
        """) { ps ->
                    mismatches.each { vr ->
                        def parts = parseCompositeId(vr.compositeId)

                        ps.addBatch([
                                vr.compositeId,
                                vr.division,
                                parts.accountNumber,
                                parts.tankNumber,
                                config.environment,
                                vr.reason.name(),
                                vr.sfLatitude,
                                vr.sfLongitude,
                                vr.sfAddress,
                                vr.addsLatitude,
                                vr.addsLongitude,
                                vr.addsAddress,
                                vr.distanceMeters,
                                vr.distanceMethod,
                                runId
                        ])
                        inserted++
                        log.info("Inserted ${inserted} records into location_validation")
                    }
                }
            }
        } finally {
            sql.close()
        }

//        try {
//            sql.withTransaction {
//                mismatches.each { vr ->
//                    def parts = parseCompositeId(vr.compositeId)
//
//                    sql.executeInsert("""
//                        INSERT INTO location_validation (
//                            composite_id, division, account_number, tank_number, environment,
//                            mismatch_reason,
//                            sf_latitude, sf_longitude, sf_address,
//                            adds_latitude, adds_longitude, adds_address,
//                            distance_meters, distance_method,
//                            validation_run_id, resolution_status
//                        ) VALUES (
//                            ?, ?, ?, ?, ?,
//                            ?,
//                            ?, ?, ?,
//                            ?, ?, ?,
//                            ?, ?,
//                            ?, 'PENDING'
//                        )
//                        ON DUPLICATE KEY UPDATE
//                            mismatch_reason = VALUES(mismatch_reason),
//                            sf_latitude = VALUES(sf_latitude),
//                            sf_longitude = VALUES(sf_longitude),
//                            sf_address = VALUES(sf_address),
//                            adds_latitude = VALUES(adds_latitude),
//                            adds_longitude = VALUES(adds_longitude),
//                            adds_address = VALUES(adds_address),
//                            distance_meters = VALUES(distance_meters),
//                            distance_method = VALUES(distance_method),
//                            validated_at = CURRENT_TIMESTAMP
//                    """, [
//                        vr.compositeId,
//                        vr.division,
//                        parts.accountNumber,
//                        parts.tankNumber,
//                        config.environment,
//                        vr.reason.name(),
//                        vr.sfLatitude,
//                        vr.sfLongitude,
//                        vr.sfAddress,
//                        vr.addsLatitude,
//                        vr.addsLongitude,
//                        vr.addsAddress,
//                        vr.distanceMeters,
//                        vr.distanceMethod,
//                        runId
//                    ])
//                    inserted++
//                }
//            }
//        } finally {
//            sql.close()
//        }

        log.info("Inserted ${inserted} mismatch records into location_validation")
        return inserted
    }

    /**
     * Updates a record with geocode analysis results (Phase 2).
     *
     * @param compositeId  The composite ID to update
     * @param runId        The validation run ID
     * @param geocodeData  Map with geocode fields
     * @return true if a row was updated
     */
    boolean updateGeocodeResults(String compositeId, String runId, Map geocodeData) {
        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        try {
            def updated = sql.executeUpdate("""
                UPDATE location_validation SET
                    sf_geo_latitude = ?,
                    sf_geo_longitude = ?,
                    sf_geo_source = ?,
                    sf_geo_quality = ?,
                    sf_geo_location_type = ?,
                    dist_sf_to_sf_geo = ?,
                    dist_adds_to_sf_geo = ?,
                    adds_geo_latitude = ?,
                    adds_geo_longitude = ?,
                    adds_geo_source = ?,
                    adds_geo_quality = ?,
                    adds_geo_location_type = ?,
                    dist_sf_to_adds_geo = ?,
                    dist_adds_to_adds_geo = ?,
                    closer_system = ?,
                    confidence_note = ?,
                    geocoded_at = CURRENT_TIMESTAMP,
                    resolution_status = CASE 
                    WHEN resolution_status = 'PENDING' THEN 
                        CASE WHEN ? = true THEN 'RESOLVED' ELSE 'GEOCODED' END
                        ELSE resolution_status
                    END
                WHERE composite_id = ? AND validation_run_id = ? AND environment = ?
            """, [
                geocodeData.sfGeoLat,
                geocodeData.sfGeoLon,
                geocodeData.sfGeoSource,
                geocodeData.sfGeoQuality,
                geocodeData.sfGeoLocationType,
                geocodeData.distSfToSfGeo,
                geocodeData.distAddsToSfGeo,
                geocodeData.addsGeoLat,
                geocodeData.addsGeoLon,
                geocodeData.addsGeoSource,
                geocodeData.addsGeoQuality,
                geocodeData.addsGeoLocationType,
                geocodeData.distSfToAddsGeo,
                geocodeData.distAddsToAddsGeo,
                geocodeData.closerSystem,
                geocodeData.confidenceNote,
                geocodeData.isResolved,
                compositeId,
                runId,
                config.environment
            ])

            return updated > 0
        } finally {
            sql.close()
        }
    }

    /**
     * Updates a record with geocode analysis results (Phase 2).
     *
     * @param compositeId  The composite ID to update
     * @param runId        The validation run ID
     * @param geocodeData  Map with geocode fields
     * @return true if a row was updated
     */
    boolean resolveGeocode(String compositeId, String runId, Map geocodeData) {
        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        try {
            def updated = sql.executeUpdate("""
                UPDATE location_validation SET
                    resolved_at = CURRENT_TIMESTAMP,
                    resolution_status = 'RESOLVED',
                    closer_system = ?,
                    resolved_latitude = ?,
                    resolved_longitude = ?,
                    resolved_source = ?,
                    resolved_by = ?,
                    resolution_notes = ?,
                    target_system = ?,
                    confidence_note = ?,
                    sync_status = 'PENDING'
                WHERE composite_id = ? AND validation_run_id = ? AND environment = ?
            """, [
                    geocodeData.closerSystem,
                    geocodeData.resolvedLatitude,
                    geocodeData.resolvedLongitude,
                    geocodeData.resolvedSource,
                    geocodeData.resolvedBy,
                    geocodeData.resolutionNotes,
                    geocodeData.targetSystem,
                    geocodeData.confidenceNote,
                    compositeId,
                    runId,
                    config.environment
            ])

            return updated > 0
        } finally {
            sql.close()
        }
    }

    /**
     * Fetches the latest validation_run_id from the database.
     */
    String getLatestRunId() {
        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        try {
            def row = sql.firstRow("""
                SELECT validation_run_id 
                FROM location_validation 
                ORDER BY validated_at DESC 
                LIMIT 1
            """)
            return row?.validation_run_id
        } finally {
            sql.close()
        }
    }

    /**
     * Fetches all DISTANCE_EXCEEDED records for a given run that need geocoding.
     */
    List<Map> getPendingGeocodeRecords(String runId) {
        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        try {
            def records = []
            sql.eachRow("""
                SELECT 
                    composite_id, division,
                    sf_latitude, sf_longitude, sf_address,
                    adds_latitude, adds_longitude, adds_address,
                    distance_meters
                FROM location_validation
                WHERE validation_run_id = ?
                  AND mismatch_reason = 'DISTANCE_EXCEEDED'
                  AND resolution_status = 'PENDING'
                  AND sf_geo_latitude IS NULL
                  AND environment = ?
                ORDER BY composite_id
            """, [runId, config.environment]) { row ->
                records << [
                    compositeId    : row.composite_id,
                    division       : row.division,
                    sfLatitude     : row.sf_latitude as String,
                    sfLongitude    : row.sf_longitude as String,
                    sfAddress      : row.sf_address,
                    addsLatitude   : row.adds_latitude as String,
                    addsLongitude  : row.adds_longitude as String,
                    addsAddress    : row.adds_address,
                    distanceMeters : row.distance_meters as String,
                    reason         : 'DISTANCE_EXCEEDED'
                ]
            }
            return records
        } finally {
            sql.close()
        }
    }

    List<Map> getGeocodeRecords(String runId) {
        def sql = Sql.newInstance(config.dbUrl, config.dbUser, config.dbPassword, 'com.mysql.cj.jdbc.Driver')
        try {
            def records = []
            sql.eachRow("""
                SELECT 
                    composite_id, division,
                    sf_latitude, sf_longitude, sf_address,
                    adds_latitude, adds_longitude, adds_address,
                    distance_meters
                FROM location_validation
                WHERE validation_run_id = ?
                  AND mismatch_reason = 'DISTANCE_EXCEEDED'
                  AND resolution_status in ('GEOCODED', 'RESOLVED')
                  AND environment = ?
                ORDER BY composite_id
            """, [runId, config.environment]) { row ->
                records << [
                        compositeId    : row.composite_id,
                        division       : row.division,
                        sfLatitude     : row.sf_latitude as String,
                        sfLongitude    : row.sf_longitude as String,
                        sfAddress      : row.sf_address,
                        addsLatitude   : row.adds_latitude as String,
                        addsLongitude  : row.adds_longitude as String,
                        addsAddress    : row.adds_address,
                        distanceMeters : row.distance_meters as String,
                        reason         : 'DISTANCE_EXCEEDED'
                ]
            }
            return records
        } finally {
            sql.close()
        }
    }

    /**
     * Generates a unique run ID based on current timestamp.
     */
    static String generateRunId() {
        return "run-${java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern('yyyyMMdd-HHmmss'))}"
    }

    private static Map parseCompositeId(String compositeId) {
        if (!compositeId) return [accountNumber: null, tankNumber: null]
        def parts = compositeId.split('-', 2)
        return [
            accountNumber: parts[0]?.trim(),
            tankNumber   : parts.length > 1 ? parts[1]?.trim() : null
        ]
    }
}
