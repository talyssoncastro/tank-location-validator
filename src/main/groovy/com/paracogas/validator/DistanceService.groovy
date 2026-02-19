package com.paracogas.validator

import groovy.json.JsonSlurper
import groovy.util.logging.Slf4j

import java.net.HttpURLConnection

/**
 * Calculates distance between two GPS coordinates using the configured method.
 * 
 * Supports:
 *   - HAVERSINE: Straight-line (great-circle) distance. Fast, no dependencies.
 *   - OSRM: Driving distance via self-hosted OSRM instance. More accurate for
 *           delivery routing since it uses actual road network distances.
 */
@Slf4j
class DistanceService {

    private final AppConfig config
    private final JsonSlurper jsonSlurper = new JsonSlurper()

    // Stats
    int haversineCount = 0
    int osrmCount = 0
    int osrmFallbackCount = 0
    int osrmErrorCount = 0

    DistanceService(AppConfig config) {
        this.config = config
        log.info("DistanceService initialized → method: ${config.distanceMethod}" +
                 (config.distanceMethod == AppConfig.DistanceMethod.OSRM
                     ? " (OSRM: ${config.osrmUrl}, profile: ${config.osrmProfile}, fallback: ${config.osrmFallbackToHaversine})"
                     : ""))
    }

    /**
     * Calculates the distance between two points.
     * 
     * @return DistanceResult with distance in meters and the method used
     */
    DistanceResult calculateDistance(double lat1, double lon1, double lat2, double lon2) {
        switch (config.distanceMethod) {
            case AppConfig.DistanceMethod.OSRM:
                return calculateOsrm(lat1, lon1, lat2, lon2)
            case AppConfig.DistanceMethod.HAVERSINE:
            default:
                return calculateHaversine(lat1, lon1, lat2, lon2)
        }
    }

    private DistanceResult calculateHaversine(double lat1, double lon1, double lat2, double lon2) {
        haversineCount++
        double distance = GeoUtils.haversineDistance(lat1, lon1, lat2, lon2)
        return new DistanceResult(distanceMeters: distance, method: 'HAVERSINE')
    }

    /**
     * Calculates driving distance using OSRM Route service.
     * 
     * OSRM API: GET /route/v1/{profile}/{lon1},{lat1};{lon2},{lat2}?overview=false
     * 
     * Response:
     * {
     *   "code": "Ok",
     *   "routes": [{
     *     "distance": 1234.5,   // meters
     *     "duration": 98.7      // seconds
     *   }]
     * }
     * 
     * Note: OSRM uses lon,lat order (not lat,lon)!
     */
    private DistanceResult calculateOsrm(double lat1, double lon1, double lat2, double lon2) {
        try {
            // OSRM expects coordinates as longitude,latitude
            def url = "${config.osrmUrl}/route/v1/${config.osrmProfile}/${lon1},${lat1};${lon2},${lat2}?overview=false"

            def conn = new URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = 'GET'
            conn.setRequestProperty('Accept', 'application/json')
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000

            try {
                int status = conn.responseCode
                if (status != 200) {
                    throw new RuntimeException("OSRM returned HTTP ${status}")
                }

                def response = jsonSlurper.parseText(conn.inputStream.text)

                if (response.code != 'Ok' || !response.routes || response.routes.isEmpty()) {
                    throw new RuntimeException("OSRM response: code=${response.code}, no valid routes")
                }

                double distance = response.routes[0].distance as double
                osrmCount++

                return new DistanceResult(
                    distanceMeters: distance,
                    method: 'OSRM',
                    drivingDurationSeconds: response.routes[0].duration as double
                )
            } finally {
                conn.disconnect()
            }

        } catch (Exception e) {
            osrmErrorCount++
            log.warn("OSRM calculation failed for (${lat1},${lon1})→(${lat2},${lon2}): ${e.message}")

            if (config.osrmFallbackToHaversine) {
                osrmFallbackCount++
                log.debug("Falling back to Haversine")
                return calculateHaversine(lat1, lon1, lat2, lon2).tap {
                    method = 'HAVERSINE_FALLBACK'
                }
            }

            throw new RuntimeException("OSRM failed and fallback is disabled: ${e.message}", e)
        }
    }

    /**
     * Logs stats about distance calculations performed.
     */
    void logStats() {
        log.info("DistanceService stats → Haversine: ${haversineCount}, OSRM: ${osrmCount}, " +
                 "OSRM fallbacks: ${osrmFallbackCount}, OSRM errors: ${osrmErrorCount}")
    }

    static class DistanceResult {
        double distanceMeters
        String method                       // HAVERSINE, OSRM, HAVERSINE_FALLBACK
        Double drivingDurationSeconds       // Only populated for OSRM
    }
}
